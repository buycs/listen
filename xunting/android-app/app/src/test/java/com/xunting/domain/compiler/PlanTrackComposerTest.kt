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
}
