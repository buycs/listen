package com.xunting.data.db

import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 手动备份与恢复门禁：
 * 1. 导出完整覆盖排课、进度、角色与账本，且不含任何凭据与本机网络标识；
 * 2. 损坏 / 空文件 / 非本应用文件在触碰数据库之前被拦截；
 * 3. 合法备份恢复后数据完整还原，并且只在此后触发一次重编译。
 */
class PortableBackupPolicyTest {

    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 仅用于断言「不得出现」的哨兵值，全部为虚构占位字符串 */
    private val sentinels = mapOf(
        "网盘源1账号" to "nas-user-sentinel",
        "网盘源1密码" to "nas-password-sentinel",
        "MQTT 账号" to "mqtt-user-sentinel",
        "MQTT 密码" to "mqtt-password-sentinel",
        "OpenList 管理员口令" to "openlist-password-sentinel",
        "远程控制 AES 密钥" to "aes-key-sentinel-0123456789abcdef",
        "远程控制 PIN" to "pin-sentinel"
    )

    /** 与生产接线一致：通用解析 → 手动恢复严格校验 */
    private val strictValidate: (String) -> XuntingBackupPayload = { raw ->
        val (root, payload) = BackupPayloadCodec.parse(raw)
        BackupRestoreValidator.validate(payload, root)
        payload
    }

    /** 内存假库：代表「当前数据库」，apply 会整体覆盖它 */
    private class FakeDatabase(initial: XuntingBackupPayload) {
        var data: XuntingBackupPayload = initial
        var applyCount: Int = 0
    }

    private fun fullPayload(): XuntingBackupPayload {
        val roles = listOf(
            ChildRole(id = "role-a", name = "角色甲"),
            ChildRole(id = "role-b", name = "角色乙")
        )
        return XuntingBackupPayload(
            schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAt = 1_765_900_000_000L,
            folders = listOf(
                FolderEntity(
                    id = 1L,
                    name = "示例目录",
                    relativePath = "library/sample",
                    isAlbum = 1,
                    lastTrackIndex = 3,
                    lastPositionMs = 45_000L,
                    totalPlayCount = 8
                )
            ),
            tracks = listOf(
                TrackEntity(
                    id = 10L,
                    folderId = 1L,
                    title = "第 1 段",
                    fileName = "01.mp3",
                    playCount = 4,
                    durationMs = 120_000L
                ),
                TrackEntity(
                    id = 11L,
                    folderId = 1L,
                    title = "第 2 段",
                    fileName = "02.mp3",
                    playCount = 2,
                    durationMs = 130_000L
                )
            ),
            plans = listOf(
                ListeningPlanEntity(
                    id = 1L,
                    name = "示例计划",
                    sourceUri = "library/sample",
                    playMode = PlaybackMode.SLIDING_WINDOW,
                    windowSize = 3,
                    stepSize = 1,
                    windowAdvance = WindowAdvance.DAILY,
                    advanceEveryNDays = 2,
                    windowPlayedDays = 1,
                    cursorIndex = 2,
                    lastPlayedDate = "2026-12-18",
                    positionMs = 20_000L
                )
            ),
            slots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:20", label = "早间"),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REST_DAY, startTime = "08:00", label = "晨间")
            ),
            steps = listOf(
                ScheduleStepEntity(
                    id = 1L,
                    slotId = 1L,
                    orderIndex = 0,
                    planId = 1L,
                    durationLimitMin = 20,
                    roleIdsJson = "[\"role-a\"]"
                ),
                ScheduleStepEntity(
                    id = 2L,
                    slotId = 2L,
                    orderIndex = 0,
                    planId = 1L,
                    durationLimitMin = 30,
                    roleIdsJson = "[\"role-b\"]"
                )
            ),
            weekdayConfigs = ScheduleMode.entries.map { ModeWeekdayConfigEntity(it, 0b0011111) },
            strategyStates = listOf(
                StrategyStateEntity(scheduleItemId = 1L, cursorIndex = 2, lastAdvanceDate = "2026-12-18")
            ),
            cloudSources = listOf(
                CloudSourceEntity(
                    id = 1L,
                    name = "本机网盘",
                    baseUrl = "http://127.0.0.1:5244/dav",
                    username = sentinels.getValue("网盘源1账号"),
                    password = sentinels.getValue("网盘源1密码")
                )
            ),
            playLogs = listOf(
                PlayLogEntity(
                    id = 100L,
                    trackId = 10L,
                    rootFolderName = "示例目录",
                    scheduleId = 1L,
                    playedAt = 1_765_900_000_000L,
                    effectiveDurationSec = 600,
                    speedUsed = 1.15f
                ),
                PlayLogEntity(
                    id = 101L,
                    trackId = 11L,
                    rootFolderName = "示例目录",
                    scheduleId = 2L,
                    playedAt = 1_765_900_600_000L,
                    effectiveDurationSec = 300,
                    roleIdsJson = "[\"role-b\"]"
                )
            ),
            preferences = BackupPreferencesSnapshot(
                dailyTargetMinutes = 45,
                speakerDefaultVolPercent = 65,
                childRolesJson = ChildRolePolicy.encodeRolesJson(roles),
                homeWifiSsid = "home-ssid-sentinel",
                homeWifiBssid = "AA:BB:CC:DD:EE:FF",
                homeGatewayIp = "192.168.50.1",
                homeSubnetPrefix = "192.168.50"
            )
        )
    }

    @Test
    fun `export keeps schedule progress roles and ledger but never carries credentials`() {
        val raw = fullPayload()
        val exported = json.encodeToString(PortableBackupSanitizer.sanitize(raw))

        // 脱敏前的原始文本确实带有凭据，证明兜底自检能抓到泄露
        val leakedBefore = PortableBackupSanitizer.findCredentialLeaks(json.encodeToString(raw), sentinels)
        assertEquals(setOf("网盘源1密码", "网盘源1账号"), leakedBefore.toSet())

        val parsed = BackupPayloadCodec.parseAndValidatePayload(exported)

        // 模式配置、时间槽、步骤、计划进度、角色与账本完整保留
        assertEquals(raw.weekdayConfigs, parsed.weekdayConfigs)
        assertEquals(raw.slots, parsed.slots)
        assertEquals(raw.steps, parsed.steps)
        assertEquals(raw.plans, parsed.plans)
        assertEquals(raw.strategyStates, parsed.strategyStates)
        assertEquals(raw.folders, parsed.folders)
        assertEquals(raw.tracks, parsed.tracks)
        assertEquals(raw.playLogs, parsed.playLogs)
        assertEquals(45, parsed.preferences?.dailyTargetMinutes)
        assertEquals(65, parsed.preferences?.speakerDefaultVolPercent)
        assertEquals(2, ChildRolePolicy.parseRolesJson(parsed.preferences?.childRolesJson).size)

        // 网盘源只留结构，凭据置空；恢复后重新登录即可沿用
        val source = parsed.cloudSources.single()
        assertEquals(1L, source.id)
        assertEquals("http://127.0.0.1:5244/dav", source.baseUrl)
        assertNull(source.username)
        assertNull(source.password)

        // 居家网络指纹属本机配置，不随备份外传
        assertEquals("", parsed.preferences?.homeWifiSsid)
        assertEquals("", parsed.preferences?.homeWifiBssid)
        assertEquals("", parsed.preferences?.homeGatewayIp)
        assertEquals("", parsed.preferences?.homeSubnetPrefix)

        // 任何敏感哨兵值与敏感字段名都不得出现在导出文本里
        assertTrue(PortableBackupSanitizer.findCredentialLeaks(exported, sentinels).isEmpty())
        listOf(
            "nas-user-sentinel", "nas-password-sentinel", "mqtt-user-sentinel", "mqtt-password-sentinel",
            "openlist-password-sentinel", "aes-key-sentinel", "pin-sentinel",
            "home-ssid-sentinel", "AA:BB:CC:DD:EE:FF", "192.168.50",
            "\"pin\"", "\"mqttPassword\"", "\"mqttUsername\"", "\"openListAdminPassword\"",
            "\"remoteAesKey\"", "\"deviceId\"", "\"password\": \"", "\"username\": \""
        ).forEach { forbidden ->
            assertFalse("导出文本不应包含: $forbidden", exported.contains(forbidden))
        }
    }

    @Test
    fun `corrupted empty or foreign files are rejected before touching the database`() = runBlocking {
        val current = fullPayload().copy(plans = emptyList(), playLogs = emptyList())
        val db = FakeDatabase(current)
        var recompiles = 0
        val restore = ManualBackupRestore(
            validate = strictValidate,
            apply = {
                db.data = it
                db.applyCount++
            },
            onRestored = { recompiles++ }
        )

        val rejected = linkedMapOf(
            "" to "备份文件为空",
            "   \n\t" to "备份文件为空",
            "{\"schemaVersion\": 3, \"plans\": [" to "不是有效的 JSON 文件",
            "[1, 2, 3]" to "不是本应用的备份文件",
            "{\"foo\": \"bar\"}" to "缺少版本信息",
            "{\"schemaVersion\": 1, \"slots\": [], \"plans\": [], \"weekdayConfigs\": []}" to "备份版本过旧",
            "{\"schemaVersion\": 99, \"slots\": [], \"plans\": [], \"weekdayConfigs\": []}" to "更新版本",
            "{\"schemaVersion\": 3}" to "缺少 weekdayConfigs、slots、plans 数据",
            "{\"schemaVersion\": 3, \"slots\": [], \"plans\": [{}], \"weekdayConfigs\": []}" to "结构损坏",
            "{\"schemaVersion\": 3, \"slots\": [], \"plans\": [], \"weekdayConfigs\": []}" to "没有可恢复"
        )

        rejected.forEach { (raw, expectedReason) ->
            try {
                restore.restore(raw)
                fail("应当拒绝该文件: [$raw]")
            } catch (e: IllegalArgumentException) {
                assertTrue("拒绝原因应具体: ${e.message}", e.message.orEmpty().contains(expectedReason))
            }
            try {
                restore.preview(raw)
                fail("预览阶段同样应当拒绝该文件: [$raw]")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains(expectedReason))
            }
        }

        // 原库零改动：覆盖从未执行，重编译从未触发
        assertEquals(0, db.applyCount)
        assertEquals(0, recompiles)
        assertEquals(current, db.data)
    }

    @Test
    fun `valid backup restores everything and triggers exactly one recompile`() = runBlocking {
        val backupJson = json.encodeToString(PortableBackupSanitizer.sanitize(fullPayload()))
        val db = FakeDatabase(XuntingBackupPayload(exportedAt = 1L))
        var recompiles = 0
        val restore = ManualBackupRestore(
            validate = strictValidate,
            apply = {
                db.data = it
                db.applyCount++
            },
            onRestored = { recompiles++ }
        )

        // 预览：只校验并生成摘要，不触碰数据库也不触发重编译
        val preview = restore.preview(backupJson)
        assertEquals(
            BackupRestorePreview(
                exportedAtMs = 1_765_900_000_000L,
                planCount = 1,
                slotCount = 2,
                stepCount = 2,
                folderCount = 1,
                trackCount = 2,
                playLogCount = 2,
                roleCount = 2
            ),
            preview
        )
        assertEquals(0, db.applyCount)
        assertEquals(0, recompiles)

        // 确认恢复：整体覆盖还原，并且恰好触发一次重编译
        assertEquals(preview, restore.restore(backupJson))
        assertEquals(1, db.applyCount)
        assertEquals(1, recompiles)
        assertEquals(BackupPayloadCodec.parseAndValidatePayload(backupJson), db.data)
    }

    @Test
    fun `failed overwrite never triggers recompile`() = runBlocking {
        var recompiles = 0
        val restore = ManualBackupRestore(
            validate = strictValidate,
            apply = { error("模拟事务失败") },
            onRestored = { recompiles++ }
        )
        try {
            restore.restore(json.encodeToString(PortableBackupSanitizer.sanitize(fullPayload())))
            fail("覆盖失败应当向上抛出")
        } catch (e: IllegalStateException) {
            assertTrue(e.message.orEmpty().contains("模拟事务失败"))
        }
        assertEquals(0, recompiles)
    }

    @Test
    fun `legacy backups and files with BOM still pass manual validation`() {
        val current = json.encodeToString(PortableBackupSanitizer.sanitize(fullPayload()))
        val withBom = BackupRestorePreview.from(strictValidate("\uFEFF$current"))
        assertEquals(BackupRestorePreview.from(BackupPayloadCodec.parseAndValidatePayload(current)), withBom)

        val legacyV2 = """
            {"schemaVersion": 2, "exportedAt": 1765900000000,
             "folders": [], "tracks": [],
             "plans": [{"id": 1, "name": "旧计划", "sourceUri": "library/sample", "playMode": "SEQ_RESUME"}],
             "slots": [{"id": 1, "mode": "SCHOOL_DAY", "startTime": "07:20"}],
             "steps": [{"id": 1, "slotId": 1, "orderIndex": 0, "planId": 1, "speed": 1.0}],
             "weekdayConfigs": [{"mode": "SCHOOL_DAY", "weekdaysMask": 31}]}
        """.trimIndent()
        val legacy = strictValidate(legacyV2)
        assertEquals(1, legacy.plans.size)
        // v2 的 1.0 倍速迁移为「跟随目录」
        assertNull(legacy.steps.single().speed)
    }

    @Test
    fun `credential leak detector catches json-escaped values and ignores too-short values`() {
        val tricky = "ab\"cd\\ef-0123456789"
        val text = json.encodeToString(mapOf("password" to tricky))
        assertEquals(
            listOf("网盘源1密码"),
            PortableBackupSanitizer.findCredentialLeaks(text, mapOf("网盘源1密码" to tricky))
        )
        assertTrue(
            PortableBackupSanitizer.findCredentialLeaks(
                text,
                mapOf("远程控制 PIN" to "1234", "过短值" to "ab")
            ).isEmpty()
        )
    }

    @Test
    fun `local auto profile shares identical sanitization boundary with portable profile`() {
        val raw = fullPayload()
        val portable = PortableBackupSanitizer.sanitize(raw, BackupExportProfile.PORTABLE)
        val localAuto = PortableBackupSanitizer.sanitize(raw, BackupExportProfile.LOCAL_AUTO)

        assertEquals(portable, localAuto)
        val encoded = json.encodeToString(localAuto)
        assertTrue(PortableBackupSanitizer.findCredentialLeaks(encoded, sentinels).isEmpty())
        val source = localAuto.cloudSources.single()
        assertNull(source.username)
        assertNull(source.password)
        assertEquals("", localAuto.preferences?.homeWifiSsid)
        assertEquals("", localAuto.preferences?.homeWifiBssid)
        assertEquals("", localAuto.preferences?.homeGatewayIp)
        assertEquals("", localAuto.preferences?.homeSubnetPrefix)
    }

    @Test
    fun `restoring sanitized backup preserves existing local cloud source credentials`() {
        val existingSource = CloudSourceEntity(
            id = 1L,
            type = "WEBDAV",
            name = "本机 OpenList",
            baseUrl = "http://127.0.0.1:5244/dav",
            username = "admin",
            password = "existing-local-password",
            enabled = 1
        )
        val sanitizedBackup = PortableBackupSanitizer.sanitize(fullPayload(), BackupExportProfile.LOCAL_AUTO)
        val merged = BackupMergePlanner.planMerge(
            backup = sanitizedBackup,
            existing = ExistingLibraryState(cloudSources = listOf(existingSource)),
            localFileExists = { false }
        )
        val mergedSource = merged.cloudSources.single()
        assertEquals("admin", mergedSource.username)
        assertEquals("existing-local-password", mergedSource.password)
    }

    @Test
    fun `unredacted legacy v2 and v3 backups remain restorable`() {
        val legacyUnredactedV3 = json.encodeToString(fullPayload())
        val parsedV3 = BackupPayloadCodec.parseAndValidatePayload(legacyUnredactedV3)
        assertEquals("nas-user-sentinel", parsedV3.cloudSources.single().username)
        assertEquals("nas-password-sentinel", parsedV3.cloudSources.single().password)
        assertEquals("home-ssid-sentinel", parsedV3.preferences?.homeWifiSsid)
    }
}
