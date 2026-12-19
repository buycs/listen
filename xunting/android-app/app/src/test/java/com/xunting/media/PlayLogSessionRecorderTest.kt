package com.xunting.media

import com.xunting.data.db.PlayLogEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 账本（play_logs）按单次收听过程合并更新核心场景单元测试：
 * 1) 播 10 分钟中断再续播 5 分钟完播 -> 仅 1 条 15 分钟记录，completed=1，playCount 仅 +1；
 * 2) 周期增量落盘 + 强杀重启快照恢复 / 无快照 >15s 断点兜底认领 -> 不丢时长且合并为 1 条；
 * 3) 跨零点续播 -> 按自然日拆为昨天/今天各 1 条，严禁跨零点合并；
 * 4) 播完后重听第二遍 -> 生成第 2 条独立记录且 playCount 准确累加为 2。
 */
class PlayLogSessionRecorderTest {

    private val zone: ZoneId = ZoneId.of("Asia/Shanghai")

    private fun wall(year: Int, month: Int, day: Int, hour: Int, minute: Int, second: Int = 0): Long =
        LocalDateTime.of(year, month, day, hour, minute, second)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun localDateOf(ms: Long): String =
        Instant.ofEpochMilli(ms).atZone(zone).toLocalDate().toString()

    private class InMemoryPlayLogLedgerStore : PlayLogLedgerStore {
        val logs = mutableListOf<PlayLogEntity>()
        val trackPlayCounts = mutableMapOf<Long, Int>()
        val folderPlayCounts = mutableMapOf<Long, Int>()
        var insertCalls: Int = 0
        private var nextId: Long = 1L

        override suspend fun insertPlayLog(log: PlayLogEntity): Long {
            insertCalls++
            val id = if (log.id > 0L) log.id else nextId++
            if (id >= nextId) nextId = id + 1L
            logs += log.copy(id = id)
            return id
        }

        override suspend fun getPlayLog(id: Long): PlayLogEntity? =
            logs.firstOrNull { it.id == id }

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
        ): PlayLogEntity? =
            logs.filter {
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
            folderPlayCounts[folderId] = (folderPlayCounts[folderId] ?: 0) + 1
            return true
        }
    }

    private suspend fun playTicks(
        recorder: PlayLogSessionRecorder,
        startWallMs: Long,
        startPositionMs: Long,
        durationMs: Long,
        playMs: Long,
        stepMs: Long = 1_000L
    ): Pair<Long, Long> {
        var now = startWallMs
        var pos = startPositionMs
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
    fun `same track 10min interrupted then resume 5min to end keeps one row and counts play once`() = runBlocking {
        val store = InMemoryPlayLogLedgerStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val start = wall(2026, 12, 16, 8, 0, 0)
        val durationMs = 15 * 60_000L

        recorder.onTrackStarted(
            trackId = 101L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = 7L,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start
        )

        // 第 1 段：播放 10 分钟
        val (pauseAt, posAtPause) = playTicks(recorder, start, 0L, durationMs, 10 * 60_000L)
        recorder.settle(
            ended = false,
            positionMs = posAtPause,
            durationMs = durationMs,
            nowMs = pauseAt,
            clearBinding = false
        )
        assertEquals(1, store.logs.size)
        assertEquals(600, store.logs.single().effectiveDurationSec)
        assertEquals(0, store.logs.single().completed)
        assertTrue(store.trackPlayCounts.isEmpty())

        // 中断 5 分钟后从断点续播同一曲目
        val resumeAt = pauseAt + 5 * 60_000L
        recorder.onTrackStarted(
            trackId = 101L,
            folderId = 10L,
            rootFolderName = "英语",
            scheduleId = 7L,
            speed = 1.0f,
            startPositionMs = posAtPause,
            durationMs = durationMs,
            nowMs = resumeAt
        )
        val (endAt, endPos) = playTicks(recorder, resumeAt, posAtPause, durationMs, 5 * 60_000L)
        recorder.settle(
            ended = true,
            positionMs = endPos,
            durationMs = durationMs,
            nowMs = endAt,
            clearBinding = true
        )

        // 仅 1 条 15 分钟记录，完播且 playCount 仅 +1
        assertEquals(1, store.logs.size)
        val row = store.logs.single()
        assertEquals(101L, row.trackId)
        assertEquals(900, row.effectiveDurationSec)
        assertEquals(1, row.completed)
        assertEquals(1, store.insertCalls)
        assertEquals(1, store.trackPlayCounts[101L])
        assertEquals(1, store.folderPlayCounts[10L])
        assertNull(recorder.state.activePlayLogId)
    }

    @Test
    fun `periodic flush crash restart resumes same row via snapshot and fallback claim without snapshot`() = runBlocking {
        val store = InMemoryPlayLogLedgerStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val start = wall(2026, 12, 16, 9, 0, 0)
        val durationMs = 2 * 60_000L

        recorder.onTrackStarted(
            trackId = 202L,
            folderId = 20L,
            rootFolderName = "数学",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start
        )

        // 播放 45 秒：35 秒已周期落盘，10 秒尚在内存未落盘
        val (killAt, posAtKill) = playTicks(recorder, start, 0L, durationMs, 45_000L)
        assertEquals(1, store.logs.size)
        assertEquals(35, store.logs.single().effectiveDurationSec)
        assertEquals(0, store.logs.single().completed)
        val snapshotState = recorder.state
        assertEquals(store.logs.single().id, snapshotState.activePlayLogId)
        assertEquals(202L, snapshotState.trackId)
        assertEquals("2026-12-16", snapshotState.dateStr)
        assertEquals(45, snapshotState.accumulatedSec)

        // 模拟进程强杀：新协调器从持久化快照恢复 activePlayLogId，并用快照累计秒数补齐未落盘部分
        val recorderAfterKill = PlayLogSessionRecorder(store = store, zone = zone)
        val restartAt = killAt + 60_000L
        recorderAfterKill.onTrackStarted(
            trackId = 202L,
            folderId = 20L,
            rootFolderName = "数学",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = posAtKill,
            durationMs = durationMs,
            nowMs = restartAt,
            restoredState = snapshotState
        )
        assertEquals(1, store.logs.size)
        assertEquals(1, store.insertCalls)
        assertEquals(45, store.logs.single().effectiveDurationSec)
        assertEquals(store.logs.single().id, recorderAfterKill.state.activePlayLogId)

        // 续播剩余 75 秒到结尾：仍然合并为同一条 120 秒记录
        val (endAt, endPos) = playTicks(recorderAfterKill, restartAt, posAtKill, durationMs, 75_000L)
        recorderAfterKill.settle(
            ended = true,
            positionMs = endPos,
            durationMs = durationMs,
            nowMs = endAt,
            clearBinding = true
        )
        assertEquals(1, store.logs.size)
        assertEquals(1, store.insertCalls)
        assertEquals(120, store.logs.single().effectiveDurationSec)
        assertEquals(1, store.logs.single().completed)
        assertEquals(1, store.trackPlayCounts[202L])
        assertEquals(1, store.folderPlayCounts[20L])

        // 无快照场景：activePlayLogId 丢失，但起播位置 > 15 秒 -> 当天同曲目最近未完结记录兜底认领
        val fallbackStore = InMemoryPlayLogLedgerStore()
        val existingId = fallbackStore.insertPlayLog(
            PlayLogEntity(
                trackId = 303L,
                rootFolderName = "语文",
                scheduleId = null,
                playedAt = wall(2026, 12, 16, 10, 0, 0),
                effectiveDurationSec = 30,
                speedUsed = 1.0f,
                endedAt = wall(2026, 12, 16, 10, 0, 30),
                completed = 0
            )
        )
        // 仅统计新协调器产生的 INSERT
        fallbackStore.insertCalls = 0
        val fallbackRecorder = PlayLogSessionRecorder(store = fallbackStore, zone = zone)
        val fallbackStart = wall(2026, 12, 16, 10, 5, 0)
        fallbackRecorder.onTrackStarted(
            trackId = 303L,
            folderId = 30L,
            rootFolderName = "语文",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 30_000L,
            durationMs = 60_000L,
            nowMs = fallbackStart,
            restoredState = null
        )
        assertEquals(existingId, fallbackRecorder.state.activePlayLogId)
        val (fbEndAt, fbEndPos) = playTicks(fallbackRecorder, fallbackStart, 30_000L, 60_000L, 30_000L)
        fallbackRecorder.settle(
            ended = true,
            positionMs = fbEndPos,
            durationMs = 60_000L,
            nowMs = fbEndAt,
            clearBinding = true
        )
        assertEquals(1, fallbackStore.logs.size)
        assertEquals(0, fallbackStore.insertCalls)
        assertEquals(60, fallbackStore.logs.single().effectiveDurationSec)
        assertEquals(1, fallbackStore.logs.single().completed)
        assertEquals(1, fallbackStore.trackPlayCounts[303L])
        assertEquals(1, fallbackStore.folderPlayCounts[30L])
    }

    @Test
    fun `cross midnight continuous playback splits into yesterday and today rows`() = runBlocking {
        val store = InMemoryPlayLogLedgerStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val start = wall(2026, 12, 16, 23, 55, 0)
        val durationMs = 30 * 60_000L

        recorder.onTrackStarted(
            trackId = 404L,
            folderId = 40L,
            rootFolderName = "英语",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start
        )

        // 23:55 -> 00:05 连续播放 10 分钟
        val (endAt, endPos) = playTicks(recorder, start, 0L, durationMs, 10 * 60_000L)
        recorder.settle(
            ended = false,
            positionMs = endPos,
            durationMs = durationMs,
            nowMs = endAt,
            clearBinding = true
        )

        assertEquals(2, store.logs.size)
        val yesterday = store.logs.first { localDateOf(it.playedAt) == "2026-12-16" }
        val today = store.logs.first { localDateOf(it.playedAt) == "2026-12-17" }
        assertEquals(300, yesterday.effectiveDurationSec)
        assertEquals(300, today.effectiveDurationSec)
        assertEquals(0, yesterday.completed)
        assertEquals(0, today.completed)
        assertEquals("2026-12-16", localDateOf(yesterday.playedAt))
        assertEquals("2026-12-17", localDateOf(today.playedAt))
        assertTrue(store.trackPlayCounts.isEmpty())
        assertNull(recorder.state.activePlayLogId)
    }

    @Test
    fun `replaying completed track creates a second independent row and playCount becomes two`() = runBlocking {
        val store = InMemoryPlayLogLedgerStore()
        val recorder = PlayLogSessionRecorder(store = store, zone = zone)
        val start = wall(2026, 12, 16, 11, 0, 0)
        val durationMs = 10 * 60_000L

        // 第一遍：完整播完
        recorder.onTrackStarted(
            trackId = 505L,
            folderId = 50L,
            rootFolderName = "英语",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = start
        )
        val (firstEndAt, firstEndPos) = playTicks(recorder, start, 0L, durationMs, durationMs)
        recorder.settle(
            ended = true,
            positionMs = firstEndPos,
            durationMs = durationMs,
            nowMs = firstEndAt,
            clearBinding = true
        )
        assertEquals(1, store.logs.size)
        assertEquals(1, store.logs.single().completed)
        assertEquals(600, store.logs.single().effectiveDurationSec)
        assertEquals(1, store.trackPlayCounts[505L])

        // 第二遍：从头重听
        val secondStart = firstEndAt + 30 * 60_000L
        recorder.onTrackStarted(
            trackId = 505L,
            folderId = 50L,
            rootFolderName = "英语",
            scheduleId = null,
            speed = 1.0f,
            startPositionMs = 0L,
            durationMs = durationMs,
            nowMs = secondStart
        )
        val (secondEndAt, secondEndPos) = playTicks(recorder, secondStart, 0L, durationMs, durationMs)
        recorder.settle(
            ended = true,
            positionMs = secondEndPos,
            durationMs = durationMs,
            nowMs = secondEndAt,
            clearBinding = true
        )

        assertEquals(2, store.logs.size)
        assertEquals(2, store.insertCalls)
        assertEquals(2, store.logs.map { it.id }.distinct().size)
        assertTrue(store.logs.all { it.completed == 1 && it.effectiveDurationSec == 600 })
        assertEquals(2, store.trackPlayCounts[505L])
        assertEquals(2, store.folderPlayCounts[50L])
        assertNull(recorder.state.activePlayLogId)
        assertNotNull(store.logs.firstOrNull())
    }
}
