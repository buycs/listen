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

class StepPreviewTest {

    private fun track(id: Long) = TrackEntity(
        id = id,
        folderId = 1L,
        title = "曲目$id",
        fileName = "t$id.mp3",
        localPath = "/sdcard/Xunting/t$id.mp3",
        sortOrder = id.toInt(),
        durationMs = 60_000L
    )

    private val tracks = (0L until 10L).map { track(it) }

    private fun slidingPlan(
        lastPlayedDate: String? = "2026-12-12",
        windowPlayedDays: Int = 1,
        advanceEveryNDays: Int = 1
    ) = ListeningPlanEntity(
        id = 1L,
        name = "滑动窗口",
        sourceUri = "test",
        playMode = PlaybackMode.SLIDING_WINDOW,
        windowSize = 3,
        stepSize = 2,
        windowAdvance = WindowAdvance.DAILY,
        advanceEveryNDays = advanceEveryNDays,
        windowPlayedDays = windowPlayedDays,
        cursorIndex = 0,
        lastPlayedDate = lastPlayedDate
    )

    private fun ebbinghausPlan() = ListeningPlanEntity(
        id = 2L,
        name = "艾宾浩斯",
        sourceUri = "test",
        playMode = PlaybackMode.EBBINGHAUS,
        modeParamsJson = """{"dailyNew":2,"intervals":[1]}"""
    )

    private fun step(planId: Long) = ScheduleStepEntity(
        slotId = 1L,
        orderIndex = 0,
        planId = planId,
        stopType = StepStopType.BY_ROUNDS,
        repeatCount = 1
    )

    @Test
    fun `daily sliding preview advances virtually and marks pending`() {
        val plan = slidingPlan()
        val preview = StepPreviewPlanner.build(
            plan = plan,
            step = step(plan.id),
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13"
        )!!
        assertTrue(preview.pendingCrossDay)
        assertEquals(listOf("曲目2", "曲目3", "曲目4"), preview.items.map { it.title })
        // 纯内存：原计划游标不变
        assertEquals(0, plan.cursorIndex)
    }

    @Test
    fun `sliding preview waits when N day threshold is not reached`() {
        val plan = slidingPlan(windowPlayedDays = 1, advanceEveryNDays = 2)
        val preview = StepPreviewPlanner.build(
            plan = plan,
            step = step(plan.id),
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13"
        )!!
        assertFalse(preview.pendingCrossDay)
        assertEquals("曲目0", preview.items.first().title)
    }

    @Test
    fun `ebbinghaus preview includes cross day virtual review queue`() {
        val plan = ebbinghausPlan()
        val preview = StepPreviewPlanner.build(
            plan = plan,
            step = step(2L),
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13",
            ebbinghausHistoryJson = """{"0":"2026-12-12"}""",
            ebbinghausCursorIndex = 0,
            ebbinghausLastAdvanceDate = "2026-12-12"
        )!!
        assertTrue(preview.pendingCrossDay)
        assertEquals("曲目0", preview.items.first().title)
        assertTrue(preview.totalCount >= 1)
        // 纯内存：原计划学习日不被预览改写
        assertEquals(0, plan.ebbinghausDayIndex)
        assertNull(plan.lastPlayedDate)
    }

    @Test
    fun `seq resume preview respects loopAtEnd and all stop types`() {
        val loopingPlan = ListeningPlanEntity(
            id = 3L,
            name = "顺序续播循环",
            sourceUri = "seq",
            playMode = PlaybackMode.SEQ_RESUME,
            cursorIndex = 8,
            modeParamsJson = """{"loopAtEnd":true}"""
        )
        val totalStep = ScheduleStepEntity(
            slotId = 1L,
            orderIndex = 0,
            planId = 3L,
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 4
        )
        val loopingPreview = StepPreviewPlanner.build(
            plan = loopingPlan,
            step = totalStep,
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13"
        )!!
        assertEquals(listOf("曲目8", "曲目9", "曲目0", "曲目1"), loopingPreview.items.map { it.title })

        val noLoopPreview = StepPreviewPlanner.build(
            plan = loopingPlan.copy(modeParamsJson = """{"loopAtEnd":false}"""),
            step = totalStep,
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13"
        )!!
        assertEquals(listOf("曲目8", "曲目9"), noLoopPreview.items.map { it.title })
        assertTrue(noLoopPreview.note.orEmpty().contains("从第 9 集续播"))
    }

    @Test
    fun `sliding daily preview reflects mid-window track cursor when same day`() {
        val plan = slidingPlan(lastPlayedDate = "2026-12-13")
        val preview = StepPreviewPlanner.build(
            plan = plan,
            step = step(plan.id),
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13",
            slidingRoundsRuntime = com.xunting.domain.schedule.SlidingRoundsRuntime(
                v = 2,
                currentRound = 0,
                trackIndexInWindow = 2,
                windowCursorIndex = 0
            )
        )!!
        assertFalse(preview.pendingCrossDay)
        assertEquals("曲目2", preview.items.first().title)
        assertTrue(preview.note.orEmpty().contains("窗内第 3 首续播"))
    }

    @Test
    fun `ebbinghaus preview supports all five step stop types`() {
        val plan = ebbinghausPlan()
        val ctx = StepPreviewPlanner.context(
            plan = plan,
            tracks = tracks,
            today = "2026-12-13",
            ebbinghausHistoryJson = """{"0":"0"}""",
            ebbinghausCursorIndex = 1,
            ebbinghausLastAdvanceDate = "2026-12-12"
        )
        // 当日池子 = 曲目0(复习) + 曲目1, 曲目2(新学) = 3 首
        assertEquals(3, ctx.ebbinghausTracks!!.size)

        val byRounds = StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step(2L).copy(stopType = StepStopType.BY_ROUNDS, repeatCount = 2),
            tracks = tracks,
            ebbinghausTracks = ctx.ebbinghausTracks
        )!!
        assertEquals(6, byRounds.totalCount)

        val byPerTrack = StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step(2L).copy(stopType = StepStopType.BY_PER_TRACK, repeatCount = 2),
            tracks = tracks,
            ebbinghausTracks = ctx.ebbinghausTracks
        )!!
        assertEquals(listOf("曲目0", "曲目0", "曲目1", "曲目1", "曲目2", "曲目2"), byPerTrack.items.map { it.title })

        val byTotal = StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step(2L).copy(stopType = StepStopType.BY_TOTAL_PLAYS, repeatCount = 5),
            tracks = tracks,
            ebbinghausTracks = ctx.ebbinghausTracks
        )!!
        assertEquals(5, byTotal.totalCount)

        val bySoft = StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step(2L).copy(stopType = StepStopType.BY_DURATION, durationLimitMin = 10),
            tracks = tracks,
            ebbinghausTracks = ctx.ebbinghausTracks
        )!!
        assertEquals(10, bySoft.totalCount)

        val byHard = StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step(2L).copy(stopType = StepStopType.BY_DURATION_HARD, durationLimitMin = 10),
            tracks = tracks,
            ebbinghausTracks = ctx.ebbinghausTracks
        )!!
        assertEquals(10, byHard.totalCount)
    }

    @Test
    fun `sliding preview hides mid-window resume note and restarts from window head when resume disabled`() {
        val plan = slidingPlan(lastPlayedDate = "2026-12-13").copy(
            modeParamsJson = """{"resumeEnabled":false}"""
        )
        val preview = StepPreviewPlanner.build(
            plan = plan,
            step = step(plan.id),
            tracks = tracks,
            folderDefaultSpeed = 1.0f,
            today = "2026-12-13",
            slidingRoundsRuntime = com.xunting.domain.schedule.SlidingRoundsRuntime(
                v = 2,
                currentRound = 0,
                trackIndexInWindow = 2,
                windowCursorIndex = 0
            )
        )!!
        assertFalse(preview.pendingCrossDay)
        assertEquals("曲目0", preview.items.first().title)
        assertFalse(preview.note.orEmpty().contains("窗内第"))
    }
}
