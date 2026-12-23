package com.xunting.media

import androidx.media3.common.Player
import com.xunting.domain.compiler.CompiledPlayUnit
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 实时播放现场快照（手动点播 + 定时计划统一覆盖）与强杀重启还原单元测试：
 * 模拟定时计划播到第 2 首 04:18（258_000ms）时进程被强杀重启（不走 onDestroy），
 * 验证冷启动门禁防止空态/position==0 覆盖旧快照，并完整还原队列索引、计划元数据与毫秒进度。
 */
class PlaybackSessionSnapshotTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun sampleScheduledUnits(): List<CompiledPlayUnit> = listOf(
        CompiledPlayUnit(trackId = 101L, folderId = 10L, title = "第1集", folderName = "森林故事", durationMs = 300_000L, speed = 1.10f, sourceStepId = 7L),
        CompiledPlayUnit(trackId = 102L, folderId = 10L, title = "第2集", folderName = "森林故事", durationMs = 360_000L, speed = 1.10f, sourceStepId = 7L),
        CompiledPlayUnit(trackId = 103L, folderId = 10L, title = "第3集", folderName = "森林故事", durationMs = 320_000L, speed = 1.10f, sourceStepId = 8L),
        CompiledPlayUnit(trackId = 104L, folderId = 10L, title = "第4集", folderName = "森林故事", durationMs = 280_000L, speed = 1.10f, sourceStepId = 8L)
    )

    @Test
    fun `scheduled playback at track 2 of 4 at 04_18 survives process kill and cold-start guard`() {
        val units = sampleScheduledUnits()
        val savedAtMs = 1_765_843_500_000L
        val pos0418Ms = (4 * 60 + 18) * 1_000L // 258_000ms

        // 1. 播放中每 5 秒高频落盘：定时计划播到第 2 首（index=1，即 2/4）04:18 时写入 DataStore
        assertTrue(PlaybackSessionSnapshotPolicy.canPersistSnapshot(isRestoringSession = false, units = units, currentIndex = 1))
        val persisted = PlaybackSessionSnapshotPolicy.createSnapshot(
            units = units,
            currentIndex = 1,
            playbackState = Player.STATE_READY,
            playerPositionMs = pos0418Ms,
            lastKnownPositionMs = pos0418Ms,
            durationMs = 360_000L,
            manualSpeedOverride = 1.15f,
            activeScheduleName = "早间熏听",
            activeSlotId = 3L,
            activeStepId = 7L,
            activeSlotManual = false,
            speakerDefaultVol = 65,
            headsetMaxVol = 45,
            planStepIds = listOf(7L, 8L),
            nowMs = savedAtMs
        )
        assertNotNull(persisted)
        val rawStoredJson = json.encodeToString(persisted!!)

        // 2. 模拟进程被系统强杀重启（不走 onDestroy），冷启动进入 isRestoringSession = true 门禁
        // 初始空队列 / STATE_IDLE / position==0 绝对禁止覆写已保存的快照
        assertFalse(
            PlaybackSessionSnapshotPolicy.canPersistSnapshot(
                isRestoringSession = true,
                units = emptyList(),
                currentIndex = -1
            )
        )
        assertFalse(
            PlaybackSessionSnapshotPolicy.canPersistSnapshot(
                isRestoringSession = true,
                units = units,
                currentIndex = 1
            )
        )
        assertFalse(
            PlaybackSessionSnapshotPolicy.canPersistSnapshot(
                isRestoringSession = false,
                units = emptyList(),
                currentIndex = 0
            )
        )

        // 3. 冷启动从 DataStore 反序列化并校验快照合法性
        val restored = json.decodeFromString<PlaybackSessionSnapshot>(rawStoredJson)
        assertTrue(PlaybackSessionSnapshotPolicy.isSnapshotValid(restored, nowMs = savedAtMs + 60_000L))
        assertEquals(4, restored.units.size)
        assertEquals(1, restored.index) // 队列第 2/4 首
        assertEquals("第2集", restored.units[restored.index].title)
        assertEquals(pos0418Ms, restored.positionMs) // 04:18
        assertEquals("早间熏听", restored.activeScheduleName)
        assertEquals(3L, restored.activeSlotId)
        assertEquals(7L, restored.activeStepId)
        assertEquals(1.15f, restored.speed)
        assertEquals(65, restored.speakerDefaultVol)
        assertEquals(45, restored.headsetMaxVol)
        assertEquals(listOf(7L, 8L), restored.planStepIds)

        // 4. 暂停态刚调用 player.prepare()（STATE_BUFFERING 且 player.currentPosition==0）时：
        // 首页显示与二次落盘仍必须保持 04:18，绝不能被冲成 00:00
        assertEquals(
            pos0418Ms,
            PlaybackSessionSnapshotPolicy.resolveDisplayPositionMs(
                playbackState = Player.STATE_BUFFERING,
                playerPositionMs = 0L,
                lastKnownPositionMs = restored.positionMs,
                durationMs = 360_000L
            )
        )
        assertEquals(
            pos0418Ms,
            PlaybackSessionSnapshotPolicy.resolveSafePositionToPersist(
                playbackState = Player.STATE_IDLE,
                playerPositionMs = 0L,
                lastKnownPositionMs = restored.positionMs,
                durationMs = 360_000L
            )
        )
    }

    @Test
    fun `legacy manual queue snapshot json remains 100 percent readable`() {
        val legacyJson = """
            {
              "units": [
                {"trackId":1,"folderId":2,"title":"OldTrack","folderName":"FolderA","durationMs":120000}
              ],
              "index": 0,
              "positionMs": 65000,
              "speed": 1.25,
              "savedAt": 1765843500000
            }
        """.trimIndent()
        val parsed = json.decodeFromString<PlaybackSessionSnapshot>(legacyJson)
        assertEquals(1, parsed.units.size)
        assertEquals(65_000L, parsed.positionMs)
        assertEquals(null, parsed.activeSlotId)
        assertEquals(null, parsed.activeScheduleName)
        assertEquals(null, parsed.activePlayLogId)
        assertEquals(0, parsed.activePlayLogAccumulatedSec)
        assertFalse(parsed.activePlayLogCountedCompleted)
    }

    @Test
    fun `active play log binding fields survive snapshot json roundtrip`() {
        val snapshot = PlaybackSessionSnapshot(
            units = sampleScheduledUnits(),
            index = 1,
            positionMs = 45_000L,
            savedAt = 1_765_843_500_000L,
            activePlayLogId = 77L,
            activePlayLogTrackId = 102L,
            activePlayLogDateStr = "2026-12-16",
            activePlayLogAccumulatedSec = 45,
            activePlayLogCountedCompleted = false
        )
        val restored = json.decodeFromString<PlaybackSessionSnapshot>(json.encodeToString(snapshot))
        assertEquals(77L, restored.activePlayLogId)
        assertEquals(102L, restored.activePlayLogTrackId)
        assertEquals("2026-12-16", restored.activePlayLogDateStr)
        assertEquals(45, restored.activePlayLogAccumulatedSec)
        assertFalse(restored.activePlayLogCountedCompleted)
    }

    @Test
    fun `snapshot keeps speed null when no manual speed override is active`() {
        val snapshot = PlaybackSessionSnapshotPolicy.createSnapshot(
            units = sampleScheduledUnits(),
            currentIndex = 0,
            playbackState = Player.STATE_READY,
            playerPositionMs = 10_000L,
            lastKnownPositionMs = 10_000L,
            durationMs = 300_000L,
            manualSpeedOverride = null,
            activeScheduleName = "早间熏听",
            activeSlotId = 3L,
            activeStepId = 7L,
            activeSlotManual = false,
            speakerDefaultVol = 60,
            headsetMaxVol = 45,
            planStepIds = listOf(7L, 8L),
            nowMs = 1_765_843_500_000L
        )
        assertNotNull(snapshot)
        assertEquals(null, snapshot!!.speed)
    }
}
