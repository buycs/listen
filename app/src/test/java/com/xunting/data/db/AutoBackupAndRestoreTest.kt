package com.xunting.data.db

import com.xunting.data.scanner.MediaFilter
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.media.PlaybackSessionSnapshot
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.ZoneId

/**
 * 重装防丢与跨自增 ID 恢复全链路测试：
 * 1. 模拟「卸载清库 + 重建全新自增 ID 目录树（含未扫到的网盘目录/曲目）+ 触发恢复」；
 * 2. 验证断点位置、滑动窗口游标、策略状态、当日接力快照、DataStore 队列与目标、今日熏听分钟数与账本 100% 还原；
 * 3. 验证重装待恢复态与初始化空库绝对禁止覆写外置备份文件。
 */
class AutoBackupAndRestoreTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `reinstall with brand new autoincrement IDs restores local and cloud progress, cursor, logs and datastore`() {
        val todayStartMs = LocalDate.now()
            .atStartOfDay(ZoneId.systemDefault())
            .toInstant()
            .toEpochMilli()

        // 卸载前真实备份载荷（旧自增 ID：folders=1..4, tracks=10,11,20, plans=1,2, slot=1, step=1）
        val oldQueueUnit = CompiledPlayUnit(
            trackId = 11L,
            folderId = 2L,
            title = "02",
            folderName = "ForestStory",
            localPath = "/sdcard/Xunting/English/ForestStory/02.mp3",
            durationMs = 180_000L,
            speed = 1.15f,
            sourceStepId = 1L
        )
        val oldPlaybackQueueJson = json.encodeToString(
            PlaybackSessionSnapshot(
                units = listOf(oldQueueUnit),
                index = 0,
                positionMs = 45_000L,
                speed = 1.15f,
                savedAt = todayStartMs + 3_600_000L,
                activeScheduleName = "早间熏听",
                activeSlotId = 1L,
                activeStepId = 1L
            )
        )
        val backupPayload = XuntingBackupPayload(
            schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
            exportedAt = todayStartMs + 7_200_000L,
            cloudSources = listOf(
                CloudSourceEntity(id = 1L, type = "WEBDAV", name = "本机 OpenList", baseUrl = "http://127.0.0.1:5244/dav")
            ),
            folders = listOf(
                FolderEntity(id = 1L, parentId = null, name = "English", relativePath = "English", isAlbum = 0),
                FolderEntity(
                    id = 2L,
                    parentId = 1L,
                    name = "ForestStory",
                    relativePath = "English/ForestStory",
                    isAlbum = 1,
                    lastTrackIndex = 3,
                    lastPositionMs = 45_000L,
                    defaultSpeed = 1.15f,
                    totalPlayCount = 12
                ),
                // 网盘目录（重装后尚未扫描入库）
                FolderEntity(
                    id = 3L,
                    parentId = null,
                    name = "baidu",
                    relativePath = "baidu",
                    isAlbum = 0,
                    sourceId = 1L,
                    remotePath = "/baidu"
                ),
                FolderEntity(
                    id = 4L,
                    parentId = 3L,
                    name = "Stories",
                    relativePath = "baidu/Stories",
                    isAlbum = 1,
                    sourceId = 1L,
                    remotePath = "/baidu/Stories",
                    lastTrackIndex = 1,
                    lastPositionMs = 66_000L,
                    totalPlayCount = 5
                )
            ),
            tracks = listOf(
                TrackEntity(
                    id = 10L,
                    folderId = 2L,
                    title = "01",
                    fileName = "01.mp3",
                    localPath = "/sdcard/Xunting/English/ForestStory/01.mp3",
                    isCached = 1,
                    durationMs = 120_000L,
                    playCount = 4
                ),
                TrackEntity(
                    id = 11L,
                    folderId = 2L,
                    title = "02",
                    fileName = "02.mp3",
                    localPath = "/sdcard/Xunting/English/ForestStory/02.mp3",
                    isCached = 1,
                    durationMs = 180_000L,
                    playCount = 7
                ),
                // 网盘曲目（重装后磁盘不存在缓存文件，也未扫入库）
                TrackEntity(
                    id = 20L,
                    folderId = 4L,
                    title = "s01",
                    fileName = "s01.mp3",
                    localPath = "/sdcard/Xunting/baidu/Stories/s01.mp3",
                    remotePath = "/baidu/Stories/s01.mp3",
                    isCached = 1,
                    durationMs = 240_000L,
                    playCount = 5
                )
            ),
            plans = listOf(
                ListeningPlanEntity(
                    id = 1L,
                    name = "森林故事滑窗",
                    sourceUri = "English/ForestStory",
                    targetType = TargetType.SPECIFIC_TRACKS,
                    trackIdsJson = "[10,11]",
                    playMode = PlaybackMode.SLIDING_WINDOW,
                    windowSize = 3,
                    stepSize = 1,
                    windowAdvance = WindowAdvance.DAILY,
                    cursorIndex = 2,
                    positionMs = 45_000L,
                    lastPlayedDate = "2026-12-15"
                ),
                ListeningPlanEntity(
                    id = 2L,
                    name = "网盘故事续播",
                    sourceUri = "baidu/Stories",
                    playMode = PlaybackMode.SEQ_RESUME,
                    cursorIndex = 1,
                    positionMs = 66_000L
                )
            ),
            slots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:20", label = "早间熏听")
            ),
            steps = listOf(
                ScheduleStepEntity(id = 1L, slotId = 1L, orderIndex = 0, planId = 1L, stopType = StepStopType.BY_DURATION, durationLimitMin = 20)
            ),
            strategyStates = listOf(
                StrategyStateEntity(
                    scheduleItemId = 1L,
                    cursorIndex = 2,
                    lastAdvanceDate = "2026-12-15",
                    ebbinghausHistoryJson = "{\"done\":[1,2]}",
                    dailyQueueSnapshotJson = "{\"round\":2,\"trackIndexInWindow\":1}",
                    dailySnapshotDate = "2026-12-15"
                )
            ),
            continueDailySnapshots = listOf(
                ContinueDailySnapshotEntity(
                    planId = 1L,
                    snapshotDate = "2026-12-15",
                    unitsJson = json.encodeToString(listOf(oldQueueUnit)),
                    updatedAt = todayStartMs + 1_000L
                )
            ),
            playLogs = listOf(
                PlayLogEntity(
                    id = 100L,
                    trackId = 11L,
                    rootFolderName = "English",
                    scheduleId = 1L,
                    playedAt = todayStartMs + 600_000L,
                    effectiveDurationSec = 600,
                    speedUsed = 1.15f
                ),
                PlayLogEntity(
                    id = 101L,
                    trackId = 20L,
                    rootFolderName = "Stories",
                    scheduleId = null,
                    playedAt = todayStartMs + 1_200_000L,
                    effectiveDurationSec = 480,
                    speedUsed = 1.0f
                )
            ),
            preferences = BackupPreferencesSnapshot(
                dailyTargetMinutes = 45,
                playbackQueueSnapshotJson = oldPlaybackQueueJson,
                schedulePaused = false,
                speakerDefaultVolPercent = 65
            )
        )

        // 模拟卸载重装后：本地扫描生成了全新的自增 ID（folders=500,501; tracks=800,801），进度均为 0，且网盘尚未扫描
        val freshLocalScanState = ExistingLibraryState(
            cloudSources = listOf(
                CloudSourceEntity(id = 99L, type = "WEBDAV", name = "本机 OpenList", baseUrl = "http://127.0.0.1:5244/dav")
            ),
            folders = listOf(
                FolderEntity(id = 500L, parentId = null, name = "English", relativePath = "English", isAlbum = 0),
                FolderEntity(
                    id = 501L,
                    parentId = 500L,
                    name = "ForestStory",
                    relativePath = "English/ForestStory",
                    isAlbum = 1,
                    lastTrackIndex = 0,
                    lastPositionMs = 0L,
                    defaultSpeed = null,
                    totalPlayCount = 0
                )
            ),
            tracks = listOf(
                TrackEntity(
                    id = 800L,
                    folderId = 501L,
                    title = "01",
                    fileName = "01.mp3",
                    localPath = "/storage/emulated/0/Xunting/English/ForestStory/01.mp3",
                    isCached = 1,
                    durationMs = 0L,
                    playCount = 0
                ),
                TrackEntity(
                    id = 801L,
                    folderId = 501L,
                    title = "02",
                    fileName = "02.mp3",
                    localPath = "/storage/emulated/0/Xunting/English/ForestStory/02.mp3",
                    isCached = 1,
                    durationMs = 0L,
                    playCount = 0
                )
            )
        )

        val merged = BackupMergePlanner.planMerge(
            backup = backupPayload,
            existing = freshLocalScanState,
            // 模拟网盘缓存文件在重装后已不在磁盘上
            localFileExists = { false }
        )

        // 1. 本地目录保留全新自增 ID 501，同时完整还原断点、倍速与总播放次数
        val restoredForestStory = merged.folders.first { it.relativePath == "English/ForestStory" }
        assertEquals(501L, restoredForestStory.id)
        assertEquals(500L, restoredForestStory.parentId)
        assertEquals(3, restoredForestStory.lastTrackIndex)
        assertEquals(45_000L, restoredForestStory.lastPositionMs)
        assertEquals(1.15f, restoredForestStory.defaultSpeed)
        assertEquals(12, restoredForestStory.totalPlayCount)

        // 2. 本地曲目保留全新自增 ID 800/801 与新扫描出的真实 localPath，同时还原 playCount 与 durationMs
        val restoredTrack01 = merged.tracks.first { it.folderId == 501L && it.fileName == "01.mp3" }
        val restoredTrack02 = merged.tracks.first { it.folderId == 501L && it.fileName == "02.mp3" }
        assertEquals(800L, restoredTrack01.id)
        assertEquals(4, restoredTrack01.playCount)
        assertEquals(120_000L, restoredTrack01.durationMs)
        assertEquals(801L, restoredTrack02.id)
        assertEquals("/storage/emulated/0/Xunting/English/ForestStory/02.mp3", restoredTrack02.localPath)
        assertEquals(7, restoredTrack02.playCount)
        assertEquals(180_000L, restoredTrack02.durationMs)

        // 3. 尚未扫描入库的网盘目录与曲目元数据及进度完整重建，不丢弃
        val restoredCloudRoot = merged.folders.firstOrNull { it.relativePath == "baidu" }
        val restoredCloudAlbum = merged.folders.firstOrNull { it.relativePath == "baidu/Stories" }
        assertNotNull(restoredCloudRoot)
        assertNotNull(restoredCloudAlbum)
        assertEquals(restoredCloudRoot!!.id, restoredCloudAlbum!!.parentId)
        assertEquals(99L, restoredCloudAlbum.sourceId)
        assertEquals("/baidu/Stories", restoredCloudAlbum.remotePath)
        assertEquals(1, restoredCloudAlbum.lastTrackIndex)
        assertEquals(66_000L, restoredCloudAlbum.lastPositionMs)

        val restoredCloudTrack = merged.tracks.firstOrNull { it.folderId == restoredCloudAlbum.id && it.fileName == "s01.mp3" }
        assertNotNull(restoredCloudTrack)
        assertEquals("/baidu/Stories/s01.mp3", restoredCloudTrack!!.remotePath)
        assertEquals(5, restoredCloudTrack.playCount)
        assertEquals(240_000L, restoredCloudTrack.durationMs)
        assertNull(restoredCloudTrack.localPath)
        assertEquals(0, restoredCloudTrack.isCached)

        // 4. 滑动窗口游标、断点与 SPECIFIC_TRACKS 映射后的新 trackId 100% 还原
        val restoredPlan = merged.plans.first { it.sourceUri == "English/ForestStory" }
        assertEquals(2, restoredPlan.cursorIndex)
        assertEquals(45_000L, restoredPlan.positionMs)
        assertEquals("[800,801]", restoredPlan.trackIdsJson)

        // 5. strategy_states 全部字段完整还原
        val restoredStrategy = merged.strategyStates.first { it.scheduleItemId == restoredPlan.id }
        assertEquals(2, restoredStrategy.cursorIndex)
        assertEquals("2026-12-15", restoredStrategy.lastAdvanceDate)
        assertEquals("{\"done\":[1,2]}", restoredStrategy.ebbinghausHistoryJson)
        assertEquals("{\"round\":2,\"trackIndexInWindow\":1}", restoredStrategy.dailyQueueSnapshotJson)
        assertEquals("2026-12-15", restoredStrategy.dailySnapshotDate)

        // 6. 当日接力快照与 DataStore 手动队列快照均重映射到全新自增 ID 与最新磁盘路径
        val restoredContinueUnits = json.decodeFromString<List<CompiledPlayUnit>>(
            merged.continueDailySnapshots.first().unitsJson
        )
        assertEquals(801L, restoredContinueUnits.first().trackId)
        assertEquals(501L, restoredContinueUnits.first().folderId)
        assertEquals("/storage/emulated/0/Xunting/English/ForestStory/02.mp3", restoredContinueUnits.first().localPath)

        assertNotNull(merged.preferences)
        assertEquals(45, merged.preferences!!.dailyTargetMinutes)
        assertEquals(65, merged.preferences!!.speakerDefaultVolPercent)
        val restoredQueue = json.decodeFromString<PlaybackSessionSnapshot>(
            merged.preferences!!.playbackQueueSnapshotJson!!
        )
        assertEquals(45_000L, restoredQueue.positionMs)
        assertEquals("早间熏听", restoredQueue.activeScheduleName)
        assertEquals(801L, restoredQueue.units.first().trackId)
        assertEquals(501L, restoredQueue.units.first().folderId)

        // 7. 熏听账本 play_logs 全部重映射到全新 trackId，今日熏听分钟数 100% 还原为 18 分钟
        assertEquals(2, merged.playLogs.size)
        assertEquals(801L, merged.playLogs[0].trackId)
        assertEquals(restoredCloudTrack.id, merged.playLogs[1].trackId)
        val restoredSummary = AutoBackupGuard.summarize(
            payload = backupPayload.copy(playLogs = merged.playLogs),
            backupFilePath = "/sdcard/Xunting/_backup/auto_backup_latest.json",
            todayStartEpochMs = todayStartMs
        )
        assertEquals(18, restoredSummary.todayMinutes)
        assertEquals(2, restoredSummary.playLogCount)
    }

    @Test
    fun `empty fresh database or pending restore decision never overwrites existing external backup`() {
        val existingDiskBackup = XuntingBackupPayload(
            folders = listOf(
                FolderEntity(id = 1L, name = "ForestStory", relativePath = "ForestStory", isAlbum = 1, lastPositionMs = 30_000L)
            ),
            tracks = listOf(
                TrackEntity(id = 1L, folderId = 1L, title = "01", fileName = "01.mp3", playCount = 3)
            ),
            playLogs = listOf(
                PlayLogEntity(id = 1L, trackId = 1L, rootFolderName = "ForestStory", playedAt = 1_700_000_000_000L, effectiveDurationSec = 300)
            )
        )

        // 场景 1：重装后仅初始化默认网盘源/星期配置并扫出零进度目录
        val freshEmptyDb = XuntingBackupPayload(
            cloudSources = listOf(CloudSourceEntity(id = 1L, name = "本机 OpenList", baseUrl = "http://127.0.0.1:5244/dav")),
            weekdayConfigs = listOf(ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111)),
            folders = listOf(FolderEntity(id = 10L, name = "ForestStory", relativePath = "ForestStory", isAlbum = 1, lastPositionMs = 0L)),
            tracks = listOf(TrackEntity(id = 20L, folderId = 10L, title = "01", fileName = "01.mp3", playCount = 0))
        )
        assertFalse(AutoBackupGuard.hasMeaningfulUserData(freshEmptyDb))
        assertFalse(
            AutoBackupGuard.canOverwriteBackup(
                pendingRestoreDecision = false,
                currentPayload = freshEmptyDb,
                existingDiskPayload = existingDiskBackup
            )
        )

        // 场景 2：处于重装待恢复决策状态时，即使库里有数据也绝对禁止覆写已有外置备份
        assertFalse(
            AutoBackupGuard.canOverwriteBackup(
                pendingRestoreDecision = true,
                currentPayload = existingDiskBackup,
                existingDiskPayload = existingDiskBackup
            )
        )

        // 场景 3：即使新建了空计划但 play_logs 为空且所有进度/播放次数为 0，也禁止覆写磁盘上已含账本与进度的备份
        val planOnlyNoProgress = freshEmptyDb.copy(
            plans = listOf(ListeningPlanEntity(id = 1L, name = "空计划", sourceUri = "ForestStory", cursorIndex = 0, positionMs = 0L))
        )
        assertFalse(
            AutoBackupGuard.canOverwriteBackup(
                pendingRestoreDecision = false,
                currentPayload = planOnlyNoProgress,
                existingDiskPayload = existingDiskBackup
            )
        )

        // 场景 4：已完成恢复决策且确实产生了新的有效进度/账本，允许写入
        val validUpdatedDb = existingDiskBackup.copy(
            playLogs = existingDiskBackup.playLogs + PlayLogEntity(
                id = 2L,
                trackId = 1L,
                rootFolderName = "ForestStory",
                playedAt = 1_700_000_600_000L,
                effectiveDurationSec = 420
            )
        )
        assertTrue(
            AutoBackupGuard.canOverwriteBackup(
                pendingRestoreDecision = false,
                currentPayload = validUpdatedDb,
                existingDiskPayload = existingDiskBackup
            )
        )

        // 场景 5：验证 _backup 目录被扫描器忽略，避免被当成音频目录
        assertTrue(MediaFilter.isIgnoredDirectory(AutoBackupManager.BACKUP_SUBDIR))
    }

    @Test
    fun `remapEbbinghausHistoryJson remaps trackIds drops orphans and preserves non-standard json`() {
        val idMap = mapOf(10L to 800L, 11L to 801L)
        // 新学习日序号格式：有效键映射，孤儿键 999 丢弃
        val remappedNew = BackupMergePlanner.remapEbbinghausHistoryJson(
            rawJson = """{"10":"0","11":"1","999":"2"}""",
            trackIdMap = idMap
        )
        assertEquals(
            mapOf("800" to "0", "801" to "1"),
            json.decodeFromString<Map<String, String>>(remappedNew!!)
        )

        // 老 ISO 日期格式：值原样保留，有效键映射，孤儿键 888 丢弃
        val remappedLegacy = BackupMergePlanner.remapEbbinghausHistoryJson(
            rawJson = """{"10":"2026-12-10","888":"2026-12-11","11":"2026-12-12"}""",
            trackIdMap = idMap
        )
        assertEquals(
            mapOf("800" to "2026-12-10", "801" to "2026-12-12"),
            json.decodeFromString<Map<String, String>>(remappedLegacy!!)
        )

        // 非标准占位 JSON：原样透传
        val passthrough = BackupMergePlanner.remapEbbinghausHistoryJson(
            rawJson = """{"done":[1,2]}""",
            trackIdMap = idMap
        )
        assertEquals("""{"done":[1,2]}""", passthrough)
    }
}
