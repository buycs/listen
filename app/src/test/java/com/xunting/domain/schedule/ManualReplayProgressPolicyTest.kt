package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.PendingDailyAdvance
import com.xunting.domain.compiler.SlidingBreakpointWrite
import com.xunting.domain.compiler.SlidingProgressCommitter
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 手动补听结算策略单测：排课手动触发（整段/单步）现已统一走闹钟自动推进链路（manual = false），
 * 本策略与 activeSlotManual 机制仅保留用于冷启动过期快照重编待播时的防误扣护栏。
 */
class ManualReplayProgressPolicyTest {

    private val today = "2026-12-13"

    private fun plan(
        playMode: String,
        cursorIndex: Int = 0,
        windowAdvance: String = WindowAdvance.DAILY,
        windowPlayedDays: Int = 0,
        advanceEveryNDays: Int = 1,
        lastPlayedDate: String? = null
    ) = ListeningPlanEntity(
        id = 1,
        name = "测试计划",
        sourceUri = "root",
        playMode = playMode,
        windowSize = 2,
        stepSize = 1,
        windowAdvance = windowAdvance,
        advanceEveryNDays = advanceEveryNDays,
        windowPlayedDays = windowPlayedDays,
        cursorIndex = cursorIndex,
        lastPlayedDate = lastPlayedDate
    )

    @Test
    fun `manual effective completion advances sliding window via committer and records valid day`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 3,
            windowPlayedDays = 2,
            advanceEveryNDays = 2,
            lastPlayedDate = "2026-12-12"
        )
        val pending = compilePendingDaily(p, totalTracks = 10, today = today)
        val mark = SlidingRoundUnitMark(
            cursorIndex = pending.targetCursorIndex,
            currentRound = 0,
            trackIndexInWindow = 0,
            nextCursorIndex = pending.targetCursorIndex,
            nextRound = 0,
            nextTrackIndexInWindow = 1
        )
        val decision = SlidingProgressCommitter.shouldWrite(
            dbPlan = p,
            pending = pending,
            breakpoint = SlidingBreakpointWrite(mark = mark, positionMs = 30_000L, durationMs = 60_000L, completedUnit = false)
        )!!

        assertEquals(4, decision.cursorIndex)
        assertEquals(1, decision.windowPlayedDays)
        assertEquals(today, decision.lastPlayedDate)
        assertEquals(30_000L, decision.positionMs)
    }

    @Test
    fun `manual effective completion saves seq resume breakpoint`() {
        val p = plan(playMode = PlaybackMode.SEQ_RESUME, cursorIndex = 0)

        val settled = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SEQ_RESUME,
            windowAdvance = WindowAdvance.DAILY,
            totalTracks = 6,
            nextCursorIndex = 0,
            today = today,
            currentIndex = 2,
            positionMs = 12_000L,
            durationMs = 60_000L,
            effective = true
        )!!

        assertEquals(2, settled.cursorIndex)
        assertEquals(12_000L, settled.positionMs)
    }

    @Test
    fun `manual per trigger advances once and never double jumps`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 2,
            windowAdvance = WindowAdvance.PER_TRIGGER
        )

        val first = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.PER_TRIGGER,
            totalTracks = 10,
            nextCursorIndex = 3,
            today = today,
            currentIndex = 0,
            positionMs = 30_000L,
            durationMs = 60_000L,
            effective = true,
            perTriggerAlreadyAdvanced = false
        )!!
        val second = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = first,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.PER_TRIGGER,
            totalTracks = 10,
            nextCursorIndex = 3,
            today = today,
            currentIndex = 0,
            positionMs = 40_000L,
            durationMs = 60_000L,
            effective = true,
            perTriggerAlreadyAdvanced = true
        )

        assertEquals(3, first.cursorIndex)
        assertNull(second)
    }

    @Test
    fun `same day automatic and manual replay never count twice`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 4,
            windowPlayedDays = 1,
            advanceEveryNDays = 1,
            lastPlayedDate = today
        )
        val pendingFromEarlier = PendingDailyAdvance(
            planId = p.id,
            targetCursorIndex = 4,
            targetWindowPlayedDays = 1,
            targetLastPlayedDate = today,
            windowChanged = true,
            baseCursorIndex = 3,
            baseLastPlayedDate = "2026-12-12",
            baseWindowPlayedDays = 1
        )
        val mark = SlidingRoundUnitMark(4, 0, 0, 4, 0, 1)
        val decision = SlidingProgressCommitter.shouldWrite(
            dbPlan = p,
            pending = pendingFromEarlier,
            breakpoint = SlidingBreakpointWrite(mark, 30_000L, 60_000L, completedUnit = false)
        )!!

        assertEquals(4, decision.cursorIndex)
        assertEquals(1, decision.windowPlayedDays)
        assertEquals(today, decision.lastPlayedDate)
        assertEquals(30_000L, decision.positionMs)
    }

    @Test
    fun `short audition below effective threshold never advances or saves`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 3,
            windowPlayedDays = 1,
            lastPlayedDate = "2026-12-12"
        )

        val settled = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.DAILY,
            totalTracks = 10,
            nextCursorIndex = 4,
            today = today,
            currentIndex = 0,
            positionMs = 10_000L,
            durationMs = 60_000L,
            effective = false
        )

        assertNull(settled)
    }

    @Test
    fun `short audition never overwrites seq resume breakpoint`() {
        val p = plan(playMode = PlaybackMode.SEQ_RESUME, cursorIndex = 4).copy(positionMs = 18_000L)

        val settled = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SEQ_RESUME,
            windowAdvance = WindowAdvance.DAILY,
            totalTracks = 6,
            nextCursorIndex = 0,
            today = today,
            currentIndex = 2,
            positionMs = 10_000L,
            durationMs = 60_000L,
            effective = false
        )

        assertNull(settled)
    }

    @Test
    fun `resource library playback has no slot session and cannot settle plan progress`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 3,
            windowPlayedDays = 1,
            lastPlayedDate = "2026-12-12"
        )

        val settled = ManualReplayProgressPolicy.settle(
            activeSlotId = null,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.DAILY,
            totalTracks = 10,
            nextCursorIndex = 4,
            today = today,
            currentIndex = 0,
            positionMs = 60_000L,
            durationMs = 60_000L,
            effective = true
        )

        assertNull(settled)
    }

    @Test
    fun `three day manual replay keeps daily window continuity for n 1`() {
        val day1 = "2026-12-11"
        val day2 = "2026-12-12"
        val day3 = "2026-12-13"
        val initial = plan(playMode = PlaybackMode.SLIDING_WINDOW, cursorIndex = 0).copy(
            windowSize = 1,
            stepSize = 1,
            advanceEveryNDays = 1
        )

        val afterDay1Auto = autoAdvance(initial, day1)
        assertEquals(0, afterDay1Auto.cursorIndex)
        assertEquals(day1, afterDay1Auto.lastPlayedDate)

        // 第 2 天先只试听 10 秒：编译期只生成待提交载荷，库内仍停留在第 1 天。
        val day2Pending = compilePendingDaily(afterDay1Auto, totalTracks = 4, today = day2)
        assertEquals(1, day2Pending.targetCursorIndex)
        assertEquals(day1, afterDay1Auto.lastPlayedDate)

        // 第 2 天再次补听达到门槛：由 SlidingProgressCommitter 单事务落库窗口 1。
        val day2Decision = SlidingProgressCommitter.shouldWrite(
            dbPlan = afterDay1Auto,
            pending = day2Pending,
            breakpoint = SlidingBreakpointWrite(
                mark = SlidingRoundUnitMark(1, 0, 0, 1, 0, 0),
                positionMs = 35_000L,
                durationMs = 60_000L,
                completedUnit = false
            )
        )!!
        val afterDay2Manual = afterDay1Auto.copy(
            cursorIndex = day2Decision.cursorIndex,
            windowPlayedDays = day2Decision.windowPlayedDays,
            lastPlayedDate = day2Decision.lastPlayedDate
        )
        assertEquals(1, afterDay2Manual.cursorIndex)
        assertEquals(day2, afterDay2Manual.lastPlayedDate)

        // 第 3 天自动播：窗口 2，不跳窗。
        val afterDay3Auto = autoAdvance(afterDay2Manual, day3)
        assertEquals(2, afterDay3Auto.cursorIndex)
        assertEquals(day3, afterDay3Auto.lastPlayedDate)
    }

    @Test
    fun `three day manual replay keeps daily window continuity for n 2`() {
        val day1 = "2026-12-11"
        val day2 = "2026-12-12"
        val day3 = "2026-12-13"
        val initial = plan(playMode = PlaybackMode.SLIDING_WINDOW, cursorIndex = 0).copy(
            windowSize = 1,
            stepSize = 1,
            advanceEveryNDays = 2
        )

        val afterDay1Auto = autoAdvance(initial, day1)
        assertEquals(0, afterDay1Auto.cursorIndex)
        assertEquals(1, afterDay1Auto.windowPlayedDays)

        val day2Pending = compilePendingDaily(afterDay1Auto, totalTracks = 4, today = day2)
        assertEquals(0, day2Pending.targetCursorIndex)
        assertEquals(2, day2Pending.targetWindowPlayedDays)
        assertEquals(day1, afterDay1Auto.lastPlayedDate)

        val day2Decision = SlidingProgressCommitter.shouldWrite(
            dbPlan = afterDay1Auto,
            pending = day2Pending,
            breakpoint = SlidingBreakpointWrite(
                mark = SlidingRoundUnitMark(0, 0, 0, 0, 0, 0),
                positionMs = 35_000L,
                durationMs = 60_000L,
                completedUnit = false
            )
        )!!
        val afterDay2Manual = afterDay1Auto.copy(
            cursorIndex = day2Decision.cursorIndex,
            windowPlayedDays = day2Decision.windowPlayedDays,
            lastPlayedDate = day2Decision.lastPlayedDate
        )
        assertEquals(0, afterDay2Manual.cursorIndex)
        assertEquals(2, afterDay2Manual.windowPlayedDays)
        assertEquals(day2, afterDay2Manual.lastPlayedDate)

        // 第 3 天满 N 天，才推进到窗口 1；第 2 天不会提前跳窗。
        val afterDay3Auto = autoAdvance(afterDay2Manual, day3)
        assertEquals(1, afterDay3Auto.cursorIndex)
        assertEquals(1, afterDay3Auto.windowPlayedDays)
        assertEquals(day3, afterDay3Auto.lastPlayedDate)
    }

    @Test
    fun `manual controlled sliding window never auto advances`() {
        val p = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 3,
            windowAdvance = WindowAdvance.MANUAL
        )

        val settled = ManualReplayProgressPolicy.settle(
            activeSlotId = 21,
            isManualSession = true,
            plan = p,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.MANUAL,
            totalTracks = 10,
            nextCursorIndex = 4,
            today = today,
            currentIndex = 0,
            positionMs = 60_000L,
            durationMs = 60_000L,
            effective = true
        )

        assertNull(settled)
    }

    private fun compilePendingDaily(
        plan: ListeningPlanEntity,
        totalTracks: Int,
        today: String
    ): PendingDailyAdvance {
        val advanced = SlidingWindowCalculator.advanceOnPlayDay(
            totalTracks = totalTracks,
            windowSize = plan.windowSize,
            stepSize = plan.stepSize,
            cursorIndex = plan.cursorIndex,
            lastPlayedDate = plan.lastPlayedDate,
            today = today,
            windowPlayedDays = plan.windowPlayedDays,
            advanceEveryNDays = plan.advanceEveryNDays
        )
        return PendingDailyAdvance(
            planId = plan.id,
            targetCursorIndex = advanced.cursorIndex,
            targetWindowPlayedDays = advanced.windowPlayedDays,
            targetLastPlayedDate = advanced.lastPlayedDate ?: today,
            windowChanged = advanced.cursorIndex != plan.cursorIndex,
            baseCursorIndex = plan.cursorIndex,
            baseLastPlayedDate = plan.lastPlayedDate,
            baseWindowPlayedDays = plan.windowPlayedDays
        )
    }

    private fun autoAdvance(
        plan: ListeningPlanEntity,
        today: String
    ): ListeningPlanEntity {
        val advanced = SlidingWindowCalculator.advanceOnPlayDay(
            totalTracks = 4,
            windowSize = plan.windowSize,
            stepSize = plan.stepSize,
            cursorIndex = plan.cursorIndex,
            lastPlayedDate = plan.lastPlayedDate,
            today = today,
            windowPlayedDays = plan.windowPlayedDays,
            advanceEveryNDays = plan.advanceEveryNDays
        )
        return plan.copy(
            cursorIndex = advanced.cursorIndex,
            windowPlayedDays = advanced.windowPlayedDays,
            lastPlayedDate = advanced.lastPlayedDate
        )
    }
}
