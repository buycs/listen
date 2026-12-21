package com.xunting.domain.compiler

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanTrackComposerTest {

    private fun track(id: Long, order: Int = id.toInt()) = TrackEntity(
        id = id,
        folderId = 1,
        title = "曲目$id",
        fileName = "t$id.mp3",
        localPath = "/sdcard/Xunting/t$id.mp3",
        sortOrder = order,
        durationMs = 60_000L
    )

    private val tracks = (0 until 10).map { track(it.toLong()) }

    private fun plan(
        mode: String = PlaybackMode.ALL,
        cursor: Int = 0,
        positionMs: Long = 0L,
        windowSize: Int = 3,
        stepSize: Int = 1,
        advance: String = WindowAdvance.MANUAL,
        oldRepeat: Int = 1,
        newRepeat: Int = 1,
        lastPlayed: String? = null
    ) = ListeningPlanEntity(
        id = 1,
        name = "测试计划",
        sourceUri = "baidu/test",
        playMode = mode,
        windowSize = windowSize,
        stepSize = stepSize,
        windowAdvance = advance,
        oldTrackRepeat = oldRepeat,
        newTrackRepeat = newRepeat,
        cursorIndex = cursor,
        positionMs = positionMs,
        lastPlayedDate = lastPlayed
    )

    private fun step(
        repeatCount: Int = 1,
        durationMin: Int = 0,
        stopType: String = StepStopType.BY_ROUNDS
    ) = ScheduleStepEntity(
        id = 11,
        slotId = 1,
        orderIndex = 0,
        planId = 1,
        stopType = stopType,
        repeatCount = repeatCount,
        durationLimitMin = durationMin
    )

    @Test
    fun `all mode plays the folder in order`() {
        val composed = PlanTrackComposer.compose(plan(), step(), tracks)!!
        assertEquals(tracks.map { it.id }, composed.tracks.map { it.id })
        assertEquals(0, composed.startIndex)
        assertFalse(composed.atEnd)
    }

    @Test
    fun `all mode repeats the whole list by rounds`() {
        val composed = PlanTrackComposer.compose(
            plan(),
            step(repeatCount = 2, stopType = StepStopType.BY_ROUNDS),
            tracks.take(2)
        )!!
        assertEquals(listOf(0L, 1L, 0L, 1L), composed.tracks.map { it.id })
    }

    @Test
    fun `per track repeat loops each track before moving on`() {
        val composed = PlanTrackComposer.compose(
            plan(),
            step(repeatCount = 2, stopType = StepStopType.BY_PER_TRACK),
            tracks.take(2)
        )!!
        assertEquals(listOf(0L, 0L, 1L, 1L), composed.tracks.map { it.id })
    }

    @Test
    fun `duration stop expands the list to cover the limit`() {
        // 10 首 x 60 秒 = 每轮 10 分钟；目标 20 + 15 分钟余量 => 4 轮 40 首
        val composed = PlanTrackComposer.compose(
            plan(),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION),
            tracks
        )!!
        assertEquals(40, composed.tracks.size)
    }

    @Test
    fun `seq resume starts at the saved cursor and rewinds position`() {
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SEQ_RESUME, cursor = 4, positionMs = 10_000L),
            step(),
            tracks
        )!!
        assertEquals(4, composed.startIndex)
        assertEquals(7_000L, composed.startPositionMs)
    }

    @Test
    fun `seq resume clamps an out of range cursor`() {
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SEQ_RESUME, cursor = 99),
            step(),
            tracks
        )!!
        assertEquals(9, composed.startIndex)
    }

    @Test
    fun `sliding window plays the slice and reports the next cursor`() {
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SLIDING_WINDOW, cursor = 0, windowSize = 3, stepSize = 1),
            step(),
            tracks
        )!!
        assertEquals(listOf(0L, 1L, 2L), composed.tracks.map { it.id })
        assertEquals(1, composed.nextCursorIndex)
        assertFalse(composed.atEnd)
    }

    @Test
    fun `sliding window at the tail stays put`() {
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SLIDING_WINDOW, cursor = 8, windowSize = 3, stepSize = 2),
            step(),
            tracks
        )!!
        assertEquals(listOf(8L, 9L), composed.tracks.map { it.id })
        assertEquals(8, composed.nextCursorIndex)
        assertTrue(composed.atEnd)
    }

    @Test
    fun `sliding window expands old and new repeats`() {
        val composed = PlanTrackComposer.compose(
            plan(
                mode = PlaybackMode.SLIDING_WINDOW, cursor = 8, windowSize = 3, stepSize = 2,
                oldRepeat = 1, newRepeat = 2
            ),
            step(),
            tracks
        )!!
        assertEquals(listOf(8L, 9L, 9L), composed.tracks.map { it.id })
    }

    @Test
    fun `shuffle is deterministic for the same seed and keeps every track`() {
        val first = PlanTrackComposer.compose(plan(mode = PlaybackMode.SHUFFLE), step(), tracks, seed = 42L)!!
        val second = PlanTrackComposer.compose(plan(mode = PlaybackMode.SHUFFLE), step(), tracks, seed = 42L)!!
        assertEquals(first.tracks.map { it.id }, second.tracks.map { it.id })
        assertEquals(tracks.map { it.id }.toSet(), first.tracks.map { it.id }.toSet())
    }

    @Test
    fun `shuffle reshuffles every round without repeating boundary track across all looping stop types`() {
        val pool = tracks.take(5)
        // BY_ROUNDS：每轮都是完整目录排列，跨轮首尾不同，且至少有两轮顺序不同
        val byRounds = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(repeatCount = 6, stopType = StepStopType.BY_ROUNDS),
            pool,
            seed = 2026L
        )!!
        assertEquals(30, byRounds.tracks.size)
        val roundChunks = byRounds.tracks.chunked(5)
        roundChunks.forEach { chunk ->
            assertEquals(pool.map { it.id }.toSet(), chunk.map { it.id }.toSet())
        }
        for (i in 0 until roundChunks.lastIndex) {
            assertTrue(
                "第 ${i + 1} 轮末曲与第 ${i + 2} 轮首曲不应重复",
                roundChunks[i].last().id != roundChunks[i + 1].first().id
            )
        }
        assertTrue(roundChunks.map { chunk -> chunk.map { it.id } }.toSet().size > 1)

        // BY_TOTAL_PLAYS
        val byTotal = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(repeatCount = 25, stopType = StepStopType.BY_TOTAL_PLAYS),
            pool,
            seed = 2026L
        )!!
        assertEquals(25, byTotal.tracks.size)
        val totalChunks = byTotal.tracks.chunked(5)
        for (i in 0 until totalChunks.lastIndex) {
            assertTrue(totalChunks[i].last().id != totalChunks[i + 1].first().id)
        }
        assertTrue(totalChunks.map { chunk -> chunk.map { it.id } }.toSet().size > 1)

        // BY_DURATION & BY_DURATION_HARD
        val bySoft = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION),
            pool,
            seed = 99L
        )!!
        val byHard = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION_HARD),
            pool,
            seed = 99L
        )!!
        assertEquals(bySoft.tracks.map { it.id }, byHard.tracks.map { it.id })
        val durChunks = bySoft.tracks.chunked(5)
        assertTrue(durChunks.size >= 4)
        for (i in 0 until durChunks.lastIndex) {
            assertTrue(durChunks[i].last().id != durChunks[i + 1].first().id)
        }
        assertTrue(durChunks.map { chunk -> chunk.map { it.id } }.toSet().size > 1)
    }

    @Test
    fun `shuffle boundary guard works with two tracks and single track does not loop forever`() {
        val twoTracks = tracks.take(2)
        val composedTwo = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(repeatCount = 10, stopType = StepStopType.BY_ROUNDS),
            twoTracks,
            seed = 7L
        )!!
        val twoRounds = composedTwo.tracks.chunked(2)
        for (i in 0 until twoRounds.lastIndex) {
            assertTrue(twoRounds[i].last().id != twoRounds[i + 1].first().id)
        }

        val single = tracks.take(1)
        val composedOne = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(repeatCount = 5, stopType = StepStopType.BY_ROUNDS),
            single,
            seed = 7L
        )!!
        assertEquals(5, composedOne.tracks.size)
        assertTrue(composedOne.tracks.all { it.id == 0L })
    }

    @Test
    fun `shuffle per track keeps one shuffle and repeats each track consecutively`() {
        val pool = tracks.take(4)
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(repeatCount = 3, stopType = StepStopType.BY_PER_TRACK),
            pool,
            seed = 123L
        )!!
        assertEquals(12, composed.tracks.size)
        val groups = composed.tracks.chunked(3)
        groups.forEach { g ->
            assertEquals(1, g.map { it.id }.toSet().size)
        }
        assertEquals(pool.map { it.id }.toSet(), groups.map { it.first().id }.toSet())
    }

    @Test
    fun `shuffle respects MAX_UNITS cap`() {
        val shortTrack = listOf(track(0L).copy(durationMs = 5_000L))
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.SHUFFLE),
            step(durationMin = 120, stopType = StepStopType.BY_DURATION),
            shortTrack,
            seed = 1L
        )!!
        assertEquals(PlanTrackComposer.MAX_UNITS, composed.tracks.size)
    }

    @Test
    fun `empty folder yields no composition`() {
        assertNull(PlanTrackComposer.compose(plan(), step(), emptyList()))
    }

    @Test
    fun `ebbinghaus is handled by the db layer adapter`() {
        assertNull(PlanTrackComposer.compose(plan(mode = PlaybackMode.EBBINGHAUS), step(), tracks))
    }

    @Test
    fun `total plays stops at the exact requested count across rounds`() {
        val composed = PlanTrackComposer.compose(
            plan(),
            step(repeatCount = 5, stopType = StepStopType.BY_TOTAL_PLAYS),
            tracks.take(2)
        )!!
        assertEquals(listOf(0L, 1L, 0L, 1L, 0L), composed.tracks.map { it.id })
    }

    @Test
    fun `total plays keeps looping a single track to the requested count`() {
        val composed = PlanTrackComposer.compose(
            plan(),
            step(repeatCount = 60, stopType = StepStopType.BY_TOTAL_PLAYS),
            tracks.take(1)
        )!!
        assertEquals(60, composed.tracks.size)
        assertEquals(0L, composed.tracks.last().id)
    }

    @Test
    fun `hard duration expands the list like soft duration`() {
        val soft = PlanTrackComposer.compose(
            plan(),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION),
            tracks
        )!!
        val hard = PlanTrackComposer.compose(
            plan(),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION_HARD),
            tracks
        )!!
        assertEquals(soft.tracks.size, hard.tracks.size)
        assertEquals(40, hard.tracks.size)
    }

    @Test
    fun `duration expansion uses the folder default when step speed follows folder`() {
        val composed = PlanTrackComposer.compose(
            plan(),
            step(durationMin = 20, stopType = StepStopType.BY_DURATION),
            tracks,
            folderDefaultSpeed = 2.0f
        )!!
        assertEquals(70, composed.tracks.size)
    }

    @Test
    fun `seq resume supports looping ring with accurate trackIndices and all stop types`() {
        val p = plan(mode = PlaybackMode.SEQ_RESUME, cursor = 3, positionMs = 20_000L)
            .copy(modeParamsJson = """{"loopAtEnd":true,"resumeRewindSec":5}""")
        val subset = tracks.take(5)

        // 按总首数 7 首：从下标 3 起环形折返 -> [3, 4, 0, 1, 2, 3, 4]
        val byTotal = PlanTrackComposer.composeSeqResume(
            p, step(repeatCount = 7, stopType = StepStopType.BY_TOTAL_PLAYS), subset
        )!!
        assertEquals(listOf(3, 4, 0, 1, 2, 3, 4), byTotal.trackIndices)
        assertEquals(15_000L, byTotal.startPositionMs)
        assertEquals(20_000L, byTotal.originPositionMs)

        // 整体轮数 2 轮
        val byRounds = PlanTrackComposer.composeSeqResume(
            p, step(repeatCount = 2, stopType = StepStopType.BY_ROUNDS), subset
        )!!
        assertEquals(listOf(3, 4, 0, 1, 2, 3, 4, 0, 1, 2), byRounds.trackIndices)

        // 每首连播 2 遍
        val byPerTrack = PlanTrackComposer.composeSeqResume(
            p, step(repeatCount = 2, stopType = StepStopType.BY_PER_TRACK), subset
        )!!
        assertEquals(listOf(3, 3, 4, 4, 0, 0, 1, 1, 2, 2), byPerTrack.trackIndices)
    }

    @Test
    fun `seq resume and all respect loopAtEnd false without wrapping`() {
        val subset = tracks.take(5)
        val seqNoLoop = plan(mode = PlaybackMode.SEQ_RESUME, cursor = 3, positionMs = 0L)
            .copy(modeParamsJson = """{"loopAtEnd":false}""")
        val seqDur = PlanTrackComposer.composeSeqResume(
            seqNoLoop, step(durationMin = 30, stopType = StepStopType.BY_DURATION), subset
        )!!
        assertEquals(listOf(3, 4), seqDur.trackIndices)

        val seqTotal = PlanTrackComposer.composeSeqResume(
            seqNoLoop, step(repeatCount = 10, stopType = StepStopType.BY_TOTAL_PLAYS), subset
        )!!
        assertEquals(listOf(3, 4), seqTotal.trackIndices)

        val allNoLoop = plan(mode = PlaybackMode.ALL)
            .copy(modeParamsJson = """{"loopAtEnd":false}""")
        val allDur = PlanTrackComposer.compose(
            allNoLoop, step(durationMin = 30, stopType = StepStopType.BY_DURATION), subset
        )!!
        assertEquals(5, allDur.tracks.size)
    }

    @Test
    fun `short single track duration expansion is not truncated at 50 rounds`() {
        val shortTrack = listOf(track(0L).copy(durationMs = 10_000L))
        // 30 + 15 分钟 = 2700 秒 / 10 秒 = 270 轮（远超旧 50 轮硬上限）
        val composed = PlanTrackComposer.compose(
            plan(mode = PlaybackMode.ALL),
            step(durationMin = 30, stopType = StepStopType.BY_DURATION),
            shortTrack
        )!!
        assertEquals(270, composed.tracks.size)
    }
}
