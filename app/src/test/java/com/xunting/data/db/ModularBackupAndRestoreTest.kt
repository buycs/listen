package com.xunting.data.db

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.compiler.CompiledPlayUnit
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 模块化备份与恢复全链路单元测试：
 * 1. v2/v3 历史备份兼容与模块自动推导；
 * 2. 导出默认勾选区分、本地备份凭据开关（默认关闭 vs 开启）、分享导出强制零敏感；
 * 3. 追加合并 ID 重映射闭环（含先插步骤后映射 continue_daily_snapshots.sourceStepId）；
 * 4. 防孤儿联动与无计划旧包兜底；
 * 5. 追加合并保护本机 mode_weekday_configs 与多孩角色增量合并；
 * 6. 同名计划 (导入)/(导入 2) 与撞时间排课顺延+默认关闭；
 * 7. 账本重映射、主键避让与幂等去重；
 * 8. 凭据保护红线（非凭据恢复绝不清空本机敏感凭据与居家网络）。
 */
class ModularBackupAndRestoreTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        prettyPrint = true
    }

    private val validAesKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="

    /** 内存自增存储：模拟 Room 真实自增主键与事务入库顺序 */
    private class InMemoryAppendStore : BackupAppendStore {
        val cloudSources = mutableListOf<CloudSourceEntity>()
        val folders = mutableListOf<FolderEntity>()
        val tracks = mutableListOf<TrackEntity>()
        val plans = mutableListOf<ListeningPlanEntity>()
        val strategyStates = linkedMapOf<Long, StrategyStateEntity>()
        val weekdayConfigs = linkedMapOf<ScheduleMode, ModeWeekdayConfigEntity>()
        val slots = mutableListOf<ScheduleSlotEntity>()
        val steps = mutableListOf<ScheduleStepEntity>()
        val continueSnapshots = linkedMapOf<Long, ContinueDailySnapshotEntity>()
        val playLogs = mutableListOf<PlayLogEntity>()
        val opLog = mutableListOf<String>()

        private var nextSourceId = 1L
        private var nextFolderId = 1L
        private var nextTrackId = 1L
        private var nextPlanId = 1L
        private var nextSlotId = 1L
        private var nextStepId = 1L
        private var nextLogId = 1L

        fun seedCloudSource(entity: CloudSourceEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextSourceId
            if (id >= nextSourceId) nextSourceId = id + 1L
            cloudSources.add(entity.copy(id = id))
            return id
        }

        fun seedFolder(entity: FolderEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextFolderId
            if (id >= nextFolderId) nextFolderId = id + 1L
            folders.add(entity.copy(id = id))
            return id
        }

        fun seedTrack(entity: TrackEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextTrackId
            if (id >= nextTrackId) nextTrackId = id + 1L
            tracks.add(entity.copy(id = id))
            return id
        }

        fun seedPlan(entity: ListeningPlanEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextPlanId
            if (id >= nextPlanId) nextPlanId = id + 1L
            plans.add(entity.copy(id = id))
            return id
        }

        fun seedSlot(entity: ScheduleSlotEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextSlotId
            if (id >= nextSlotId) nextSlotId = id + 1L
            slots.add(entity.copy(id = id))
            return id
        }

        fun seedStep(entity: ScheduleStepEntity): Long {
            val id = if (entity.id > 0L) entity.id else nextStepId
            if (id >= nextStepId) nextStepId = id + 1L
            steps.add(entity.copy(id = id))
            return id
        }

        fun seedWeekdayConfig(config: ModeWeekdayConfigEntity) {
            weekdayConfigs[config.mode] = config
        }

        fun seedPlayLog(log: PlayLogEntity): Long {
            val id = if (log.id > 0L) log.id else nextLogId
            if (id >= nextLogId) nextLogId = id + 1L
            playLogs.add(log.copy(id = id))
            return id
        }

        override suspend fun getAllCloudSources(): List<CloudSourceEntity> = cloudSources.toList()
        override suspend fun getAllFolders(): List<FolderEntity> = folders.toList()
        override suspend fun getAllTracks(): List<TrackEntity> = tracks.toList()
        override suspend fun getAllPlans(): List<ListeningPlanEntity> = plans.toList()
        override suspend fun getAllSlots(): List<ScheduleSlotEntity> = slots.toList()
        override suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity> =
            steps.filter { it.slotId == slotId }.sortedBy { it.orderIndex }
        override suspend fun getAllPlayLogs(): List<PlayLogEntity> = playLogs.toList()

        override suspend fun insertCloudSource(entity: CloudSourceEntity): Long {
            val id = nextSourceId++
            cloudSources.add(entity.copy(id = id))
            opLog.add("insertCloudSource:$id")
            return id
        }

        override suspend fun updateCloudSource(entity: CloudSourceEntity) {
            val idx = cloudSources.indexOfFirst { it.id == entity.id }
            if (idx >= 0) cloudSources[idx] = entity
            opLog.add("updateCloudSource:${entity.id}")
        }

        override suspend fun insertFolder(entity: FolderEntity): Long {
            val id = nextFolderId++
            folders.add(entity.copy(id = id))
            opLog.add("insertFolder:$id")
            return id
        }

        override suspend fun insertTrack(entity: TrackEntity): Long {
            val id = nextTrackId++
            tracks.add(entity.copy(id = id))
            opLog.add("insertTrack:$id")
            return id
        }

        override suspend fun insertPlan(entity: ListeningPlanEntity): Long {
            val id = nextPlanId++
            plans.add(entity.copy(id = id))
            opLog.add("insertPlan:$id")
            return id
        }

        override suspend fun upsertStrategyState(entity: StrategyStateEntity) {
            strategyStates[entity.scheduleItemId] = entity
            opLog.add("upsertStrategyState:${entity.scheduleItemId}")
        }

        override suspend fun insertIgnoreWeekdayConfigs(rows: List<ModeWeekdayConfigEntity>) {
            rows.forEach { row ->
                weekdayConfigs.putIfAbsent(row.mode, row)
            }
            opLog.add("insertIgnoreWeekdayConfigs")
        }

        override suspend fun insertSlot(entity: ScheduleSlotEntity): Long {
            val id = nextSlotId++
            slots.add(entity.copy(id = id))
            opLog.add("insertSlot:$id")
            return id
        }

        override suspend fun updateSlot(entity: ScheduleSlotEntity) {
            val idx = slots.indexOfFirst { it.id == entity.id }
            if (idx >= 0) slots[idx] = entity
            opLog.add("updateSlot:${entity.id}")
        }

        override suspend fun deleteSlot(slotId: Long) {
            slots.removeAll { it.id == slotId }
            opLog.add("deleteSlot:$slotId")
        }

        override suspend fun insertStep(entity: ScheduleStepEntity): Long {
            val id = nextStepId++
            steps.add(entity.copy(id = id))
            opLog.add("insertStep:$id")
            return id
        }

        override suspend fun deleteStepsBySlot(slotId: Long) {
            steps.removeAll { it.slotId == slotId }
            opLog.add("deleteStepsBySlot:$slotId")
        }

        override suspend fun upsertContinueSnapshot(entity: ContinueDailySnapshotEntity) {
            continueSnapshots[entity.planId] = entity
            opLog.add("upsertContinueSnapshot:${entity.planId}")
        }

        override suspend fun insertPlayLog(entity: PlayLogEntity): Long {
            val id = nextLogId++
            playLogs.add(entity.copy(id = id))
            opLog.add("insertPlayLog:$id")
            return id
        }
    }

    private fun richPayloadWithCredentials(): XuntingBackupPayload = XuntingBackupPayload(
        schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
        exportedAt = 1_765_900_000_000L,
        exportProfile = BackupExportProfile.LOCAL_WITH_CREDENTIALS.name,
        modules = BackupModule.entries.map { it.wireName },
        cloudSources = listOf(
            CloudSourceEntity(
                id = 1L,
                type = "WEBDAV",
                name = "家庭网盘",
                baseUrl = "http://127.0.0.1:5244/dav",
                username = "cloud-secret-user",
                password = "cloud-secret-password"
            )
        ),
        folders = listOf(
            FolderEntity(
                id = 1L,
                name = "Story",
                relativePath = "English/Story",
                isAlbum = 1,
                lastTrackIndex = 2,
                lastPositionMs = 30_000L
            )
        ),
        tracks = listOf(
            TrackEntity(
                id = 10L,
                folderId = 1L,
                title = "01",
                fileName = "01.mp3",
                localPath = "/sdcard/Xunting/English/Story/01.mp3",
                isCached = 1,
                durationMs = 120_000L,
                playCount = 3
            )
        ),
        plans = listOf(
            ListeningPlanEntity(
                id = 1L,
                name = "英语晨听",
                sourceUri = "English/Story",
                targetType = TargetType.SPECIFIC_TRACKS,
                trackIdsJson = "[10]",
                cursorIndex = 2,
                positionMs = 15_000L
            )
        ),
        slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:20", label = "早间", enabled = true)
        ),
        steps = listOf(
            ScheduleStepEntity(id = 1L, slotId = 1L, orderIndex = 0, planId = 1L, durationLimitMin = 20)
        ),
        weekdayConfigs = listOf(
            ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
            ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000)
        ),
        strategyStates = listOf(
            StrategyStateEntity(
                scheduleItemId = 1L,
                cursorIndex = 2,
                ebbinghausHistoryJson = """{"10":"1"}"""
            )
        ),
        continueDailySnapshots = listOf(
            ContinueDailySnapshotEntity(
                planId = 1L,
                snapshotDate = "2026-12-30",
                unitsJson = json.encodeToString(
                    listOf(
                        CompiledPlayUnit(
                            trackId = 10L,
                            folderId = 1L,
                            title = "01",
                            folderName = "Story",
                            localPath = "/sdcard/Xunting/English/Story/01.mp3",
                            durationMs = 120_000L,
                            sourceStepId = 1L
                        )
                    )
                )
            )
        ),
        playLogs = listOf(
            PlayLogEntity(
                id = 100L,
                trackId = 10L,
                rootFolderName = "English",
                scheduleId = 1L,
                playedAt = 1_765_900_000_000L,
                effectiveDurationSec = 600
            )
        ),
        preferences = BackupPreferencesSnapshot(
            dailyTargetMinutes = 50,
            playbackQueueSnapshotJson = """{"units":[]}""",
            childRolesJson = ChildRolePolicy.encodeRolesJson(
                listOf(ChildRole(id = "r_import", name = "二宝", dailyTargetMinutes = 40))
            ),
            homeWifiSsid = "HomeSecretWiFi",
            homeWifiBssid = "AA:BB:CC:DD:EE:FF",
            homeGatewayIp = "192.168.50.1",
            homeSubnetPrefix = "192.168.50"
        ),
        credentials = BackupCredentialsSnapshot(
            cloudSourceCredentials = listOf(
                CloudSourceEntity(
                    id = 1L,
                    type = "WEBDAV",
                    name = "家庭网盘",
                    baseUrl = "http://127.0.0.1:5244/dav",
                    username = "cloud-secret-user",
                    password = "cloud-secret-password"
                )
            ),
            openListAdminPassword = "openlist-secret-password",
            remoteEnabled = true,
            mqttMode = "private",
            mqttTlsUrl = "ssl://mqtt.example.com:8883",
            mqttWssUrl = "wss://mqtt.example.com:8084/mqtt",
            mqttUsername = "mqtt-secret-user",
            mqttPassword = "mqtt-secret-password",
            remoteAesKey = validAesKey,
            pin = "8642",
            publicWebBaseUrl = "https://custom.example.com",
            homeWifiSsid = "HomeSecretWiFi",
            homeWifiBssid = "AA:BB:CC:DD:EE:FF",
            homeGatewayIp = "192.168.50.1",
            homeSubnetPrefix = "192.168.50"
        )
    )

    @Test
    fun `default export selections match local vs share product rules`() {
        assertEquals(
            setOf(
                BackupModule.PLANS,
                BackupModule.SCHEDULES,
                BackupModule.PLAY_LOGS,
                BackupModule.PREFERENCES
            ),
            BackupModule.DEFAULT_LOCAL_MODULES
        )
        assertEquals(
            setOf(BackupModule.PLANS, BackupModule.SCHEDULES),
            BackupModule.DEFAULT_SHARE_MODULES
        )

        val localDefault = BackupExportOptions.forLocal(BackupModule.DEFAULT_LOCAL_MODULES, includeCredentials = false)
        assertEquals(BackupExportProfile.LOCAL_SANITIZED, localDefault.profile)
        assertFalse(BackupModule.CREDENTIALS in localDefault.modules)

        val localWithCreds = BackupExportOptions.forLocal(BackupModule.DEFAULT_LOCAL_MODULES, includeCredentials = true)
        assertEquals(BackupExportProfile.LOCAL_WITH_CREDENTIALS, localWithCreds.profile)
        assertTrue(BackupModule.CREDENTIALS in localWithCreds.modules)

        // 即使强行传入 CREDENTIALS，SHARE 模式也必须彻底剔除
        val shareForced = BackupExportOptions.forShare(BackupModule.entries.toSet())
        assertEquals(BackupExportProfile.SHARE, shareForced.profile)
        assertFalse(BackupModule.CREDENTIALS in shareForced.modules)
    }

    @Test
    fun `share export forcibly strips credentials home network local paths and queue snapshot`() {
        val raw = richPayloadWithCredentials()
        val sanitized = PortableBackupSanitizer.sanitize(raw, BackupExportProfile.SHARE)
        val encoded = json.encodeToString(sanitized)

        assertNull(sanitized.credentials)
        assertNull(sanitized.cloudSources.single().username)
        assertNull(sanitized.cloudSources.single().password)
        assertNull(sanitized.tracks.single().localPath)
        assertEquals(0, sanitized.tracks.single().isCached)
        assertNull(sanitized.preferences?.playbackQueueSnapshotJson)
        assertEquals("", sanitized.preferences?.homeWifiSsid)
        assertEquals("", sanitized.preferences?.homeWifiBssid)

        val sentinels = mapOf(
            "网盘账号" to "cloud-secret-user",
            "网盘密码" to "cloud-secret-password",
            "OpenList口令" to "openlist-secret-password",
            "MQTT账号" to "mqtt-secret-user",
            "MQTT密码" to "mqtt-secret-password",
            "AES密钥" to validAesKey,
            "居家Wi-Fi" to "HomeSecretWiFi",
            "居家BSSID" to "AA:BB:CC:DD:EE:FF",
            "本地绝对路径" to "/sdcard/Xunting/English/Story/01.mp3"
        )
        assertTrue(PortableBackupSanitizer.findCredentialLeaks(encoded, sentinels).isEmpty())
    }

    @Test
    fun `local sanitized vs local with credentials respects switch and never writes deviceId`() {
        val raw = richPayloadWithCredentials()
        val sanitizedText = json.encodeToString(
            PortableBackupSanitizer.sanitize(raw, BackupExportProfile.LOCAL_SANITIZED)
        )
        assertFalse(sanitizedText.contains("cloud-secret-password"))
        assertFalse(sanitizedText.contains("openlist-secret-password"))
        assertFalse(sanitizedText.contains("mqtt-secret-password"))
        assertFalse(sanitizedText.contains(validAesKey))
        assertFalse(sanitizedText.contains("HomeSecretWiFi"))
        assertFalse(sanitizedText.contains("\"deviceId\""))

        val withCredsText = json.encodeToString(
            PortableBackupSanitizer.sanitize(raw, BackupExportProfile.LOCAL_WITH_CREDENTIALS)
        )
        assertTrue(withCredsText.contains("cloud-secret-password"))
        assertTrue(withCredsText.contains("openlist-secret-password"))
        assertTrue(withCredsText.contains("mqtt-secret-password"))
        assertTrue(withCredsText.contains(validAesKey))
        assertTrue(withCredsText.contains("HomeSecretWiFi"))
        assertFalse("任何导出模式都不得写入 deviceId", withCredsText.contains("\"deviceId\""))
    }

    @Test
    fun `legacy v2 and v3 backups auto detect modules and normalize v2 speed`() {
        val legacyV2 = """
            {"schemaVersion": 2, "exportedAt": 1765900000000,
             "folders": [], "tracks": [],
             "plans": [{"id": 1, "name": "旧计划", "sourceUri": "library/sample", "playMode": "SEQ_RESUME"}],
             "slots": [{"id": 1, "mode": "SCHOOL_DAY", "startTime": "07:20"}],
             "steps": [{"id": 1, "slotId": 1, "orderIndex": 0, "planId": 1, "speed": 1.0}],
             "weekdayConfigs": [{"mode": "SCHOOL_DAY", "weekdaysMask": 31}],
             "cloudSources": [{"id": 1, "type": "WEBDAV", "name": "NAS", "baseUrl": "http://nas/dav", "username": "u1", "password": "p1"}],
             "preferences": {"dailyTargetMinutes": 45, "homeWifiSsid": "OldHomeWiFi"}}
        """.trimIndent()
        val (rootV2, payloadV2) = BackupPayloadCodec.parse(legacyV2)
        BackupRestoreValidator.validate(payloadV2, rootV2)
        assertNull(payloadV2.steps.single().speed)

        val preview = ModularBackupPreview.from(payloadV2, BackupSourceType.LOCAL_FILE, "legacy-v2.json")
        assertTrue(BackupModule.PLANS in preview.availableModules)
        assertTrue(BackupModule.SCHEDULES in preview.availableModules)
        assertTrue(BackupModule.PREFERENCES in preview.availableModules)
        assertTrue(BackupModule.CREDENTIALS in preview.availableModules)
        assertTrue(preview.canAppendSchedules)

        // 追加合并默认勾选 PLANS / SCHEDULES / PLAY_LOGS（此包无 PLAY_LOGS），默认不勾 PREFERENCES / CREDENTIALS
        val appendDefaults = BackupSelectionPolicy.defaultSelection(preview, BackupRestoreMode.APPEND_MERGE)
        assertEquals(setOf(BackupModule.PLANS, BackupModule.SCHEDULES), appendDefaults)

        // 全量覆盖默认不勾 CREDENTIALS（保护本机凭据）
        val overwriteDefaults = BackupSelectionPolicy.defaultSelection(preview, BackupRestoreMode.OVERWRITE)
        assertEquals(
            setOf(BackupModule.PLANS, BackupModule.SCHEDULES, BackupModule.PREFERENCES),
            overwriteDefaults
        )
    }

    @Test
    fun `v4 partial modular backup passes validation even without full three sections`() {
        val plansOnlyJson = """
            {
              "schemaVersion": 4,
              "exportedAt": 1765900000000,
              "modules": ["PLANS"],
              "plans": [{"id": 1, "name": "仅计划包", "sourceUri": "English/Story"}]
            }
        """.trimIndent()
        val (root, payload) = BackupPayloadCodec.parse(plansOnlyJson)
        BackupRestoreValidator.validate(payload, root)
        val preview = ModularBackupPreview.from(payload, BackupSourceType.REMOTE_URL, "https://example.com/p.json")
        assertEquals(setOf(BackupModule.PLANS), preview.availableModules)
        assertEquals(setOf(BackupModule.PLANS), BackupSelectionPolicy.defaultSelection(preview, BackupRestoreMode.APPEND_MERGE))
    }

    @Test
    fun `append merge remaps plan slot step and continue snapshot sourceStepId in strict order`() = runBlocking {
        val store = InMemoryAppendStore()
        // 本机已有计划 id=1（同名）、id=2，以及常规课表 07:20（每天）排课与自定义星期绑定
        store.seedPlan(ListeningPlanEntity(id = 1L, name = "英语晨听", sourceUri = "Local/Old1"))
        store.seedPlan(ListeningPlanEntity(id = 2L, name = "睡前故事", sourceUri = "Local/Old2"))
        store.seedSlot(
            ScheduleSlotEntity(
                id = 1L,
                mode = ScheduleMode.REGULAR,
                startTime = "07:20",
                label = "本机早读",
                enabled = true,
                daysOfWeek = com.xunting.domain.schedule.ScheduleDaysOfWeek.ALL_DAYS
            )
        )
        store.seedStep(ScheduleStepEntity(id = 1L, slotId = 1L, orderIndex = 0, planId = 1L, durationLimitMin = 15))
        // 本机星期配置：SCHOOL_DAY = 周一~周四 (0b0001111)，测试追加后不得被导入包 0b0011111 覆盖
        store.seedWeekdayConfig(ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0001111))

        val incoming = richPayloadWithCredentials()
        val result = BackupAppendMerger.executeAppend(
            backup = incoming,
            selectedModules = setOf(BackupModule.PLANS, BackupModule.SCHEDULES, BackupModule.PLAY_LOGS),
            store = store,
            localFileExists = { false }
        )

        // 1. 新计划拿到全新自增 id=3，重名自动追加 `(导入)`，保留 sourceUri 与 cursorIndex
        val newPlanId = result.planIdMap.getValue(1L)
        assertEquals(3L, newPlanId)
        val importedPlan = store.plans.single { it.id == newPlanId }
        assertEquals("英语晨听 (导入)", importedPlan.name)
        assertEquals("English/Story", importedPlan.sourceUri)
        assertEquals(2, importedPlan.cursorIndex)
        assertEquals(1, result.renamedPlanCount)
        // 原老计划未被修改
        assertEquals("英语晨听", store.plans.single { it.id == 1L }.name)
        assertEquals("Local/Old1", store.plans.single { it.id == 1L }.sourceUri)

        // 2. 旧包 SCHOOL_DAY(1..5) 07:20 经统一迁移器迁为 REGULAR [1..5] 后，走精准扣减内核：
        //    本机 REGULAR 07:20 [1..7] 被扣减保留周末 [6,7]，新源时段原样插入 [1..5]
        val newSlotId = result.slotIdMap.getValue(1L)
        val importedSlot = store.slots.single { it.id == newSlotId }
        assertEquals(ScheduleMode.REGULAR, importedSlot.mode)
        assertEquals("07:20", importedSlot.startTime)
        assertEquals(listOf(1, 2, 3, 4, 5), importedSlot.daysOfWeek)
        assertTrue(importedSlot.enabled)
        assertEquals(1, result.conflictedSlotCount)
        // 本机原时段 07:20 保留周末 [6,7] 且保持开启不受影响
        val shrunkLocalSlot = store.slots.single { it.id == 1L }
        assertEquals(listOf(6, 7), shrunkLocalSlot.daysOfWeek)
        assertTrue(shrunkLocalSlot.enabled)

        // 3. 新步骤 100% 绑定新 planId=3 与新 slotId，绝不误挂本机老计划 id=1
        val newStepId = result.stepIdMap.getValue(1L)
        val importedStep = store.steps.single { it.id == newStepId }
        assertEquals(newSlotId, importedStep.slotId)
        assertEquals(newPlanId, importedStep.planId)

        // 4. 校验入库顺序：upsertContinueSnapshot 必须严格晚于 insertStep，且 unitsJson 内 sourceStepId 已重映射为 newStepId
        val stepOpIdx = store.opLog.indexOf("insertStep:$newStepId")
        val snapOpIdx = store.opLog.indexOf("upsertContinueSnapshot:$newPlanId")
        assertTrue("快照必须在步骤入库后执行", stepOpIdx >= 0 && snapOpIdx > stepOpIdx)
        val remappedUnits = json.decodeFromString<List<CompiledPlayUnit>>(
            store.continueSnapshots.getValue(newPlanId).unitsJson
        )
        assertEquals(newStepId, remappedUnits.single().sourceStepId)
        assertEquals(result.trackIdMap.getValue(10L), remappedUnits.single().trackId)

        // 5. 策略状态跟新 planId 和 ebbinghausHistoryJson 的 trackId
        val remappedState = store.strategyStates.getValue(newPlanId)
        assertEquals(2, remappedState.cursorIndex)
        assertEquals(
            mapOf(result.trackIdMap.getValue(10L).toString() to "1"),
            json.decodeFromString<Map<String, String>>(remappedState.ebbinghausHistoryJson!!)
        )

        // 6. 保护本机星期配置：SCHOOL_DAY 仍为 0b0001111，未被覆盖；缺失的 REST_DAY 被补齐
        assertEquals(0b0001111, store.weekdayConfigs.getValue(ScheduleMode.SCHOOL_DAY).weekdaysMask)
        assertEquals(0b1100000, store.weekdayConfigs.getValue(ScheduleMode.REST_DAY).weekdaysMask)

        // 7. 账本重映射 trackId/scheduleId 且再次追加同一备份时幂等去重
        assertEquals(1, result.playLogCount)
        val importedLog = store.playLogs.single()
        assertEquals(result.trackIdMap.getValue(10L), importedLog.trackId)
        assertEquals(newSlotId, importedLog.scheduleId)

        val secondResult = BackupAppendMerger.executeAppend(
            backup = incoming,
            selectedModules = setOf(BackupModule.PLANS, BackupModule.SCHEDULES, BackupModule.PLAY_LOGS),
            store = store,
            localFileExists = { false }
        )
        // 第二次追加：同名递增为 `(导入 2)`，重复账本全部跳过不翻倍
        assertEquals("英语晨听 (导入 2)", store.plans.single { it.id == secondResult.planIdMap.getValue(1L) }.name)
        assertEquals(0, secondResult.playLogCount)
        assertEquals(1, secondResult.skippedDuplicateLogCount)
        assertEquals(1, store.playLogs.size)
    }

    @Test
    fun `anti orphan rule auto links plans and blocks schedules only packages in append mode`() = runBlocking {
        val fullPreview = ModularBackupPreview.from(
            richPayloadWithCredentials(),
            BackupSourceType.LOCAL_FILE,
            "full.json"
        )
        // 追加模式下勾选排课自动联动计划库
        val afterCheckSchedule = BackupSelectionPolicy.toggleModule(
            current = emptySet(),
            target = BackupModule.SCHEDULES,
            checked = true,
            preview = fullPreview,
            mode = BackupRestoreMode.APPEND_MERGE
        )
        assertEquals(setOf(BackupModule.SCHEDULES, BackupModule.PLANS), afterCheckSchedule)

        // 追加模式下取消计划库同步取消排课
        val afterUncheckPlan = BackupSelectionPolicy.toggleModule(
            current = afterCheckSchedule,
            target = BackupModule.PLANS,
            checked = false,
            preview = fullPreview,
            mode = BackupRestoreMode.APPEND_MERGE
        )
        assertTrue(afterUncheckPlan.isEmpty())

        // 仅含排课无计划的包：追加模式禁用排课且底层合并器拒绝入库
        val schedulesOnly = XuntingBackupPayload(
            schemaVersion = 4,
            modules = listOf("SCHEDULES"),
            slots = listOf(ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "08:00")),
            steps = listOf(ScheduleStepEntity(id = 1L, slotId = 1L, orderIndex = 0, planId = 99L))
        )
        val schedulesOnlyPreview = ModularBackupPreview.from(schedulesOnly, BackupSourceType.LOCAL_FILE, "s.json")
        assertFalse(schedulesOnlyPreview.canAppendSchedules)
        assertTrue(BackupSelectionPolicy.defaultSelection(schedulesOnlyPreview, BackupRestoreMode.APPEND_MERGE).isEmpty())

        val store = InMemoryAppendStore()
        try {
            BackupAppendMerger.executeAppend(
                backup = schedulesOnly,
                selectedModules = setOf(BackupModule.SCHEDULES),
                store = store
            )
            fail("无计划包在追加模式下必须被拦截")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("计划库"))
        }
        assertTrue(store.slots.isEmpty())
        assertTrue(store.steps.isEmpty())
    }

    @Test
    fun `preferences modular restore preserves credentials home wifi and appends child roles`() = runBlocking {
        val dir = Files.createTempDirectory("xunting-modular-prefs").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val dataStore = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(dir, "xunting-test.preferences_pb") }
            )
            val prefs = XuntingPreferences(dataStore)
            // 先写入本机敏感凭据、居家网络与已有角色
            prefs.saveEmqxConfig(
                tlsUrl = "ssl://local-keep.example.com:8883",
                wssUrl = "wss://local-keep.example.com:8084/mqtt",
                username = "local-mqtt-user",
                password = "local-mqtt-password",
                pin = "1357"
            )
            prefs.saveOpenListAdminPassword("local-openlist-password")
            prefs.setHomeNetworkFingerprint(
                ssid = "LocalHomeWiFi",
                bssid = "11:22:33:44:55:66",
                gatewayIp = "192.168.1.1",
                subnetPrefix = "192.168.1"
            )
            prefs.saveChildRoles(listOf(ChildRole(id = "r_local", name = "大宝", dailyTargetMinutes = 60)))

            // 用含他人 homeWifi 的偏好快照执行 OVERWRITE（不调 credentials 回填）
            val incomingPrefs = BackupPreferencesSnapshot(
                dailyTargetMinutes = 40,
                customModeName = "周末",
                speakerDefaultVolPercent = 70,
                childRolesJson = ChildRolePolicy.encodeRolesJson(
                    listOf(ChildRole(id = "r_import", name = "二宝", dailyTargetMinutes = 45))
                ),
                homeWifiSsid = "ForeignWiFi",
                homeWifiBssid = "AA:AA:AA:AA:AA:AA",
                homeGatewayIp = "10.0.0.1",
                homeSubnetPrefix = "10.0.0"
            )
            prefs.applyBackupPreferencesModular(incomingPrefs, BackupRestoreMode.APPEND_MERGE)

            val afterAppend = prefs.getSettings()
            assertEquals(40, afterAppend.dailyTargetMinutes)
            assertEquals("周末", afterAppend.customModeName)
            assertEquals(70, afterAppend.speakerDefaultVolPercent)
            // 追加合并保留已有角色「大宝」并新增「二宝」
            assertEquals(listOf("大宝", "二宝"), afterAppend.childRoles.map { it.name })
            // 凭据与居家网络 100% 未受影响
            assertEquals("local-mqtt-user", afterAppend.mqttUsername)
            assertEquals("local-mqtt-password", afterAppend.mqttPassword)
            assertEquals("local-openlist-password", afterAppend.openListAdminPassword)
            assertEquals("1357", afterAppend.pin)
            assertEquals("LocalHomeWiFi", afterAppend.homeWifiSsid)
            assertEquals("192.168.1.1", afterAppend.homeGatewayIp)

            // 即使用 OVERWRITE 模式恢复偏好模块，也绝不覆写本机居家网络与凭据
            prefs.applyBackupPreferencesModular(incomingPrefs, BackupRestoreMode.OVERWRITE)
            val afterOverwrite = prefs.getSettings()
            assertEquals(listOf("二宝"), afterOverwrite.childRoles.map { it.name })
            assertEquals("LocalHomeWiFi", afterOverwrite.homeWifiSsid)
            assertEquals("192.168.1.1", afterOverwrite.homeGatewayIp)
            assertEquals("local-mqtt-password", afterOverwrite.mqttPassword)
            assertEquals("local-openlist-password", afterOverwrite.openListAdminPassword)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `unmapped play log scheduleId becomes null in append mode`() = runBlocking {
        val store = InMemoryAppendStore()
        store.seedSlot(ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:20", label = "本机时段"))
        val logsOnly = XuntingBackupPayload(
            schemaVersion = 4,
            modules = listOf("PLAY_LOGS"),
            playLogs = listOf(
                PlayLogEntity(
                    id = 5L,
                    trackId = 10L,
                    rootFolderName = "English",
                    scheduleId = 1L, // 与本机 slot id=1 撞号，但未导入排课，必须置 null
                    playedAt = 1_765_900_000_000L,
                    effectiveDurationSec = 300
                )
            )
        )
        BackupAppendMerger.executeAppend(
            backup = logsOnly,
            selectedModules = setOf(BackupModule.PLAY_LOGS),
            store = store
        )
        assertNull(store.playLogs.single().scheduleId)
    }

    @Test
    fun `append merge without credentials module never modifies existing cloud source credentials`() = runBlocking {
        val store = InMemoryAppendStore()
        store.seedCloudSource(
            CloudSourceEntity(
                id = 1L,
                type = "WEBDAV",
                name = "本机网盘",
                baseUrl = "http://127.0.0.1:5244/dav",
                username = "keep-user",
                password = "keep-password"
            )
        )
        BackupAppendMerger.executeAppend(
            backup = richPayloadWithCredentials(),
            selectedModules = setOf(BackupModule.PLANS),
            store = store,
            localFileExists = { false }
        )
        val source = store.cloudSources.single()
        assertEquals("keep-user", source.username)
        assertEquals("keep-password", source.password)
        assertNotNull(store.plans.singleOrNull())
    }
}
