package com.xunting.media

import com.xunting.data.db.PlayLogEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 账本角色标签测试：
 * 1) 同一遍音频中断续播合并更新已有 play_logs 时保留原有 roleIdsJson（不被覆盖清空）；
 * 2) 手点单曲默认未指定 roleIdsJson = "[]"；
 * 3) 恢复已有 activePlayLogId 的行时保留数据库行原有角色标签；
 * 4) 账本单条改标（去重/去空规范化）仅更新目标记录，不影响其他历史记录。
 */
class PlayLogRoleCarryTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun wall(hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(2026, 12, 17, hour, minute, second)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private class InMemoryStore : PlayLogLedgerStore {
        val logs = mutableListOf<PlayLogEntity>()
        val trackPlayCounts = mutableMapOf<Long, Int>()
        var insertCalls = 0
        private var nextId = 1L

        override suspend fun insertPlayLog(log: PlayLogEntity): Long {
            insertCalls++
            val id = if (log.id > 0L) log.id else nextId++
            if (id >= nextId) nextId = id + 1L
            logs += log.copy(id = id)
            return id
        }

        override suspend fun getPlayLog(id: Long): PlayLogEntity? = logs.firstOrNull { it.id == id }

        override suspend fun incrementDuration(id: Long, deltaSec: Int, endedAtMs: Long) {
            val idx = logs.indexOfFirst { it.id == id }
            if (idx < 0) return
            val old = logs[idx]
            logs[idx] = old.copy(
                effectiveDurationSec = old.effectiveDurationSec + deltaSec,
                endedAt = endedAtMs
            )
        }

        override suspend fun findLatestUnfinishedInDay(
            trackId: Long,
            dayStartMs: Long,
            dayEndMs: Long
        ): PlayLogEntity? = logs.filter {
            it.trackId == trackId && it.completed == 0 &&
                it.playedAt >= dayStartMs && it.playedAt < dayEndMs
        }.maxWithOrNull(compareBy<PlayLogEntity> { it.playedAt }.thenBy { it.id })

        override suspend fun markCompletedOnce(
            logId: Long,
            trackId: Long,
            folderId: Long,
            endedAtMs: Long
        ): Boolean {
            val idx = logs.indexOfFirst { it.id == logId }
            if (idx < 0) return false
            if (logs[idx].completed == 1) return false
            logs[idx] = logs[idx].copy(completed = 1, endedAt = endedAtMs)
            trackPlayCounts[trackId] = (trackPlayCounts[trackId] ?: 0) + 1
            return true
        }

        override suspend fun updateRoleIds(logId: Long, roleIdsJson: String) {
            val idx = logs.indexOfFirst { it.id == logId }
            if (idx >= 0) logs[idx] = logs[idx].copy(roleIdsJson = roleIdsJson)
        }
    }

    private suspend fun play(
        recorder: PlayLogSessionRecorder,
        startAt: Long,
        startPos: Long,
        durationMs: Long,
        playMs: Long,
        stepMs: Long = 1_000L
    ): Pair<Long, Long> {
        var now = startAt
        var pos = startPos
        var remaining = playMs
        while (remaining > 0L) {
            val step = minOf(stepMs, remaining)
            now += step
            pos += step
            recorder.onPlayingDelta(
                deltaMs = step,
                nowMs = now,
                positionMs = pos,
                durationMs = durationMs
            )
            remaining -= step
        }
        return now to pos
    }

    @Test
    fun `same listening pass interrupted and resumed keeps original roleIdsJson`() = runBlocking {
        val store = InMemoryStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val durationMs = 15 * 60_000L
        val start = wall(8, 0)

        recorder.onTrackStarted(
            trackId = 101L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = 7L,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start,
            roleIdsJson = """["r_1","r_2"]"""
        )
        val (pauseAt, posAtPause) = play(recorder, start, 0L, durationMs, 10 * 60_000L)
        recorder.settle(
            ended = false,
            positionMs = posAtPause,
            durationMs = durationMs,
            nowMs = pauseAt,
            clearBinding = false
        )
        assertEquals("""["r_1","r_2"]""", store.logs.single().roleIdsJson)

        // 续播时即使调用方未携带标签或携带不同标签，复用已有记录必须保留原有标签
        val resumeAt = pauseAt + 5 * 60_000L
        recorder.onTrackStarted(
            trackId = 101L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = 7L,
            speed = 1.0f,
            startPositionMs = posAtPause,
            durationMs = durationMs,
            nowMs = resumeAt,
            roleIdsJson = "[]"
        )
        val (endAt, endPos) = play(recorder, resumeAt, posAtPause, durationMs, 5 * 60_000L)
        recorder.settle(
            ended = true,
            positionMs = endPos,
            durationMs = durationMs,
            nowMs = endAt,
            clearBinding = true
        )

        assertEquals(1, store.logs.size)
        assertEquals(1, store.insertCalls)
        assertEquals(900, store.logs.single().effectiveDurationSec)
        assertEquals(1, store.logs.single().completed)
        assertEquals("""["r_1","r_2"]""", store.logs.single().roleIdsJson)
        // 完播结算并清空绑定后，内存状态已解绑新一轮，角色标签回退空；数据库行标签保持不变
        assertEquals("[]", recorder.state.roleIdsJson)
    }

    @Test
    fun `restored active log row keeps its existing database role tags`() = runBlocking {
        val store = InMemoryStore()
        val existingId = store.insertPlayLog(
            PlayLogEntity(
                trackId = 202L,
                rootFolderName = "英语",
                playedAt = wall(8, 0),
                effectiveDurationSec = 120,
                completed = 0,
                roleIdsJson = """["r_1"]"""
            )
        )
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        recorder.onTrackStarted(
            trackId = 202L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = wall(8, 5) - wall(8, 0),
            durationMs = 600_000L,
            nowMs = wall(8, 5),
            restoredState = PlayLogSessionState(
                activePlayLogId = existingId,
                trackId = 202L,
                dateStr = "2026-12-17",
                accumulatedSec = 120,
                roleIdsJson = """["r_2"]"""
            ),
            roleIdsJson = """["r_2"]"""
        )
        assertEquals(existingId, recorder.state.activePlayLogId)
        assertEquals("""["r_1"]""", recorder.state.roleIdsJson)
        val (endAt, endPos) = play(recorder, wall(8, 5), 300_000L, 600_000L, 10_000L)
        recorder.settle(ended = true, positionMs = endPos, durationMs = 600_000L, nowMs = endAt, clearBinding = true)
        assertEquals(1, store.logs.size)
        assertEquals("""["r_1"]""", store.logs.single().roleIdsJson)
        assertEquals(existingId, store.logs.single().id)
    }

    @Test
    fun `manual playback without role params defaults to unassigned empty array`() = runBlocking {
        val store = InMemoryStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val durationMs = 300_000L
        val start = wall(10, 0)
        recorder.onTrackStarted(
            trackId = 303L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start
        )
        val (endAt, endPos) = play(recorder, start, 0L, durationMs, 6_000L)
        recorder.settle(ended = true, positionMs = endPos, durationMs = durationMs, nowMs = endAt, clearBinding = true)

        assertEquals(1, store.logs.size)
        assertEquals("[]", store.logs.single().roleIdsJson)
        assertEquals("[]", recorder.state.roleIdsJson)
    }

    @Test
    fun `single play log retag updates only target row and normalizes role ids json`() = runBlocking {
        val store = InMemoryStore()
        val id1 = store.insertPlayLog(
            PlayLogEntity(
                trackId = 1L,
                rootFolderName = "英语",
                playedAt = wall(8, 0),
                effectiveDurationSec = 600,
                roleIdsJson = "[]"
            )
        )
        val id2 = store.insertPlayLog(
            PlayLogEntity(
                trackId = 2L,
                rootFolderName = "英语",
                playedAt = wall(9, 0),
                effectiveDurationSec = 300,
                roleIdsJson = """["r_1"]"""
            )
        )
        val normalized = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(
            """[" r_2 ","","r_1","r_2"]"""
        )
        assertEquals("""["r_2","r_1"]""", normalized)

        store.updateRoleIds(id1, normalized)
        assertEquals("""["r_2","r_1"]""", store.logs.first { it.id == id1 }.roleIdsJson)
        assertEquals("""["r_1"]""", store.logs.first { it.id == id2 }.roleIdsJson)
        assertEquals(2, store.logs.size)

        // 清空标签回退未指定
        store.updateRoleIds(id1, com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson("[]"))
        assertEquals("[]", store.logs.first { it.id == id1 }.roleIdsJson)
    }
}
