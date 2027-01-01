package com.xunting.domain.compiler

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.StopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.schedule.CrossDayPreview
import com.xunting.domain.schedule.SlidingRoundUnitMark
import com.xunting.domain.schedule.SlidingRoundsEngine
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingWindowCalculator
import com.xunting.media.PlaybackRestoreStalenessPolicy
import com.xunting.remote.ListeningPlanDto
import com.xunting.ui.planSummary
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滑窗并发乐观锁、手动试播跨日单事务、冷启动快照过期判定、触底预览一致与 DTO 兼容专项单测（T1–T6、T9–T11、T14–T16、T18）。
 */
class SlidingWindowHardeningTest {

    private fun slidingPlan(
        id: Long = 1L,
        cursorIndex: Int = 2,
        positionMs: Long = 45_000L,
        windowSize: Int = 3,
        stepSize: Int = 1,
        windowAdvance: String = WindowAdvance.DAILY,
        windowPlayedDays: Int = 1,
        advanceEveryNDays: Int = 1,
        lastPlayedDate: String? = "2026-12-25"
    ) = ListeningPlanEntity(
        id = id,
        name = "滑窗加固测试",
        sourceUri = "english/level_a",
        playMode = PlaybackMode.SLIDING_WINDOW,
        windowSize = windowSize,
        stepSize = stepSize,
        windowAdvance = windowAdvance,
        windowPlayedDays = windowPlayedDays,
        advanceEveryNDays = advanceEveryNDays,
        cursorIndex = cursorIndex,
        positionMs = positionMs,
        lastPlayedDate = lastPlayedDate
    )

    private fun track(id: Long, idx: Int) = TrackEntity(
        id = id,
        folderId = 1L,
        title = "EP-$idx",
        fileName = "ep$idx.mp3",
        durationMs = 120_000L
    )

    private fun unit(
        trackId: Long,
        stepId: Long = 10L,
        mark: SlidingRoundUnitMark? = null
    ) = CompiledPlayUnit(
        trackId = trackId,
        folderId = 1L,
        title = "T$trackId",
        folderName = "english/level_a",
        source = "LOCAL",
        localPath = "/sdcard/ep$trackId.mp3",
        remotePath = null,
        durationMs = 120_000L,
        speed = 1.0f,
        gapAfterMs = 0L,
        startPositionMs = 0L,
        stepOrder = 0,
        sourceStepId = stepId,
        stopType = StopType.BY_DURATION_SOFT,
        stopValue = 20,
        slidingRoundMark = mark
    )

    private fun stepBinding(
        stepId: Long = 10L,
        playMode: String = PlaybackMode.SLIDING_WINDOW,
        baseCursorIndex: Int = 2,
        pendingDailyAdvance: PendingDailyAdvance? = null
    ) = CompiledSlotStep(
        stepId = stepId,
        planId = 1L,
        orderIndex = 0,
        playMode = playMode,
        windowAdvance = WindowAdvance.DAILY,
        nextCursorIndex = baseCursorIndex,
        atEnd = false,
        baseCursorIndex = baseCursorIndex,
        windowSize = 3,
        stepSize = 1,
        pendingDailyAdvance = pendingDailyAdvance
    )

    // T1–T3：运行中会话心跳/完播、结构变更、多步槽延迟载荷乐观锁拒绝反写
    @Test
    fun `T1 heartbeat and completion reject write when db cursor drifted`() {
        val drifted = slidingPlan(cursorIndex = 5)
        val mark = SlidingRoundUnitMark(2, 0, 0, 2, 0, 1)
        val bp = SlidingBreakpointWrite(mark, 50_000L, 120_000L, completedUnit = false)
        assertNull(SlidingProgressCommitter.shouldWrite(drifted, pending = null, breakpoint = bp))
        assertNull(
            SlidingProgressCommitter.shouldWrite(
                drifted,
                pending = null,
                breakpoint = bp.copy(completedUnit = true)
            )
        )
    }

    @Test
    fun `T2 committer rejects write when window structure changed during session`() {
        val plan = slidingPlan(cursorIndex = 2, windowSize = 3, stepSize = 1, windowAdvance = WindowAdvance.DAILY)
        val mark = SlidingRoundUnitMark(2, 0, 0, 2, 0, 1)
        val bp = SlidingBreakpointWrite(mark, 30_000L, 120_000L, completedUnit = false)

        // 切换推进方式
        assertNull(
            SlidingProgressCommitter.shouldWrite(
                dbPlan = plan.copy(windowAdvance = WindowAdvance.BY_ROUNDS),
                pending = null,
                breakpoint = bp,
                expectedWindowAdvance = WindowAdvance.DAILY,
                expectedWindowSize = 3,
                expectedStepSize = 1
            )
        )
        // 修改窗口大小
        assertNull(
            SlidingProgressCommitter.shouldWrite(
                dbPlan = plan.copy(windowSize = 5),
                pending = null,
                breakpoint = bp,
                expectedWindowAdvance = WindowAdvance.DAILY,
                expectedWindowSize = 3,
                expectedStepSize = 1
            )
        )
        // 修改步长
        assertNull(
            SlidingProgressCommitter.shouldWrite(
                dbPlan = plan.copy(stepSize = 2),
                pending = null,
                breakpoint = bp,
                expectedWindowAdvance = WindowAdvance.DAILY,
                expectedWindowSize = 3,
                expectedStepSize = 1
            )
        )
    }

    @Test
    fun `T3 pending daily advance rejects overwrite when cursor drifted or stamp cleared manually`() {
        val pending = PendingDailyAdvance(
            planId = 1L,
            targetCursorIndex = 3,
            targetWindowPlayedDays = 1,
            targetLastPlayedDate = "2026-12-26",
            windowChanged = true,
            baseCursorIndex = 2,
            baseLastPlayedDate = "2026-12-25",
            baseWindowPlayedDays = 1
        )
        // 库内游标已手调为 6 且打卡日清空为 null -> 必须拒绝反写
        val handTuned = slidingPlan(cursorIndex = 6, lastPlayedDate = null, windowPlayedDays = 0)
        assertNull(SlidingProgressCommitter.shouldWrite(handTuned, pending = pending, breakpoint = null))

        // 仅游标漂移 -> 拒绝反写
        val cursorDrifted = slidingPlan(cursorIndex = 4, lastPlayedDate = "2026-12-25", windowPlayedDays = 1)
        assertNull(SlidingProgressCommitter.shouldWrite(cursorDrifted, pending = pending, breakpoint = null))

        // 仅打卡日被清空为 null（同一游标） -> 拒绝反写
        val stampCleared = slidingPlan(cursorIndex = 2, lastPlayedDate = null, windowPlayedDays = 0)
        assertNull(SlidingProgressCommitter.shouldWrite(stampCleared, pending = pending, breakpoint = null))
    }

    // T4–T5 & T14 & T15 & T18：单事务推进+断点、幂等跳过、跨零点按开播日记账、关闭续播仅提交推进
    @Test
    fun `T4 T5 manual cross day advance and breakpoint commit atomically using compile date`() {
        val dbPlan = slidingPlan(cursorIndex = 2, positionMs = 80_000L, lastPlayedDate = "2026-12-25", windowPlayedDays = 1)
        // 23:55 编译锚定 2026-12-26；00:15 结算仍记 2026-12-26
        val pending = PendingDailyAdvance(
            planId = 1L,
            targetCursorIndex = 3,
            targetWindowPlayedDays = 1,
            targetLastPlayedDate = "2026-12-26",
            windowChanged = true,
            baseCursorIndex = 2,
            baseLastPlayedDate = "2026-12-25",
            baseWindowPlayedDays = 1
        )
        val newWindowMark = SlidingRoundUnitMark(3, 0, 0, 3, 0, 1)
        val decision = SlidingProgressCommitter.shouldWrite(
            dbPlan = dbPlan,
            pending = pending,
            breakpoint = SlidingBreakpointWrite(newWindowMark, 22_000L, 120_000L, completedUnit = false),
            expectedWindowAdvance = WindowAdvance.DAILY,
            expectedWindowSize = 3,
            expectedStepSize = 1
        )
        assertNotNull(decision)
        assertEquals(3, decision!!.cursorIndex)
        assertEquals(22_000L, decision.positionMs)
        assertEquals(1, decision.windowPlayedDays)
        assertEquals("2026-12-26", decision.lastPlayedDate)
        assertEquals(3, decision.runtime?.windowCursorIndex)
        assertEquals(0, decision.runtime?.trackIndexInWindow)
    }

    @Test
    fun `T14 T15 resume disabled commits daily advance once and skips duplicate`() {
        val dbPlan = slidingPlan(cursorIndex = 2, positionMs = 60_000L, lastPlayedDate = "2026-12-25", windowPlayedDays = 1)
        val pending = PendingDailyAdvance(
            planId = 1L,
            targetCursorIndex = 3,
            targetWindowPlayedDays = 1,
            targetLastPlayedDate = "2026-12-26",
            windowChanged = true,
            baseCursorIndex = 2,
            baseLastPlayedDate = "2026-12-25",
            baseWindowPlayedDays = 1
        )
        // 关闭断点续播：breakpoint = null，仍提交推进载荷并清零旧窗 positionMs
        val first = SlidingProgressCommitter.shouldWrite(dbPlan, pending = pending, breakpoint = null)
        assertNotNull(first)
        assertEquals(3, first!!.cursorIndex)
        assertEquals(0L, first.positionMs)
        assertEquals("2026-12-26", first.lastPlayedDate)

        // 再次提交（同日已落盘）：幂等返回 null
        val alreadyAdvanced = dbPlan.copy(
            cursorIndex = first.cursorIndex,
            positionMs = first.positionMs,
            windowPlayedDays = first.windowPlayedDays,
            lastPlayedDate = first.lastPlayedDate
        )
        assertNull(SlidingProgressCommitter.shouldWrite(alreadyAdvanced, pending = pending, breakpoint = null))
    }

    // T6：冷启动恢复过期判定
    @Test
    fun `T6 restore staleness detects cross day drift mode change and allows valid multi-window BY_ROUNDS`() {
        val markWin2 = SlidingRoundUnitMark(2, 0, 0, 2, 0, 1)
        val markWin3 = SlidingRoundUnitMark(3, 0, 0, 3, 0, 1)
        val units = listOf(unit(1, 10L, markWin2), unit(2, 10L, markWin3))

        // 1. 跨日挂起 -> stale
        val pending = PendingDailyAdvance(1L, 3, 1, "2026-12-26", true, baseCursorIndex = 2, baseLastPlayedDate = "2026-12-25", baseWindowPlayedDays = 1)
        assertTrue(PlaybackRestoreStalenessPolicy.isStale(units, listOf(stepBinding(pendingDailyAdvance = pending)), snapshotIndex = 0))

        // 2. 库内游标漂移 -> stale
        assertTrue(PlaybackRestoreStalenessPolicy.isStale(units, listOf(stepBinding(baseCursorIndex = 5)), snapshotIndex = 0))

        // 3. 模式已切出滑窗 -> stale
        assertTrue(PlaybackRestoreStalenessPolicy.isStale(units, listOf(stepBinding(playMode = PlaybackMode.SEQ_RESUME)), snapshotIndex = 0))

        // 4. BY_ROUNDS 多窗连播停在第 2 窗（snapshotIndex=1），库内游标已推进到 3 -> 合法不误杀
        assertFalse(PlaybackRestoreStalenessPolicy.isStale(units, listOf(stepBinding(baseCursorIndex = 3)), snapshotIndex = 1))

        // 5. 未跨日且游标一致 -> 合法
        assertFalse(PlaybackRestoreStalenessPolicy.isStale(units, listOf(stepBinding(baseCursorIndex = 2)), snapshotIndex = 0))
    }

    // T9–T11 & T16：触底停留、换窗预览归零、窗内回绕不污染推进账本、DTO windowCursorIndex 兼容
    @Test
    fun `T9 T10 tail window stays put across preview and planSummary and real advance zeroes positionMs`() {
        val tailPlan = slidingPlan(cursorIndex = 7, positionMs = 55_000L, windowSize = 3, stepSize = 2, lastPlayedDate = "2026-12-25")
        val (previewStart, pending) = SlidingWindowCalculator.previewNextStart(
            totalTracks = 10, windowSize = 3, stepSize = 2, cursorIndex = 7,
            windowAdvance = WindowAdvance.DAILY, lastPlayedDate = "2026-12-25", today = "2026-12-26"
        )
        assertEquals(7, previewStart)
        assertFalse(pending)
        assertFalse(CrossDayPreview.pendingForPlan(tailPlan, null, "2026-12-26", totalTracks = 10))
        val tailPreview = CrossDayPreview.sliding(tailPlan, totalTracks = 10, today = "2026-12-26")
        assertFalse(tailPreview.pending)
        assertEquals(55_000L, tailPreview.plan.positionMs)

        val rt = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 1, windowCursorIndex = 7)
        val summary = planSummary(tailPlan, step = null, roundsRuntime = rt, totalTracks = 10, today = "2026-12-26")
        assertTrue("触底不应显示跨日待推进: $summary", !summary.contains("跨日待推进"))
        assertTrue("触底应保留起始第 8 集: $summary", summary.contains("起始第 8 集"))
        assertTrue("触底应保留窗内第 2 集: $summary", summary.contains("窗内第 2 集"))

        // 真正发生换窗预览时，positionMs 必须归零
        val normalPlan = slidingPlan(cursorIndex = 2, positionMs = 66_000L, windowSize = 3, stepSize = 2, lastPlayedDate = "2026-12-25")
        val advancePreview = CrossDayPreview.sliding(normalPlan, totalTracks = 10, today = "2026-12-26")
        assertTrue(advancePreview.pending)
        assertEquals(4, advancePreview.plan.cursorIndex)
        assertEquals(0L, advancePreview.plan.positionMs)
    }

    @Test
    fun `T16 daily window wrap around never advances cursorIndex`() {
        val tracks = (0 until 10).map { track(it.toLong() + 1, it) }
        val plan = slidingPlan(cursorIndex = 2, positionMs = 0L, windowSize = 3, stepSize = 1, windowAdvance = WindowAdvance.DAILY)
        val step = ScheduleStepEntity(slotId = 1L, orderIndex = 0, planId = 1L, stopType = StepStopType.BY_TOTAL_PLAYS, repeatCount = 8)
        val comp = SlidingRoundsEngine.compose(plan, step, tracks, SlidingRoundsRuntime(v = 2, windowCursorIndex = 2))!!
        assertEquals(8, comp.marks.size)
        assertTrue(comp.marks.all { it.cursorIndex == 2 && it.nextCursorIndex == 2 })
    }

    @Test
    fun `T11 ListeningPlanDto serializes windowCursorIndex and stays backward compatible`() {
        val json = Json { ignoreUnknownKeys = true }
        val dto = ListeningPlanDto(
            id = 1L,
            name = "测试",
            sourceUri = "english/level_a",
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursorIndex = 4,
            trackIndexInWindow = 2,
            windowCursorIndex = 4
        )
        val encoded = json.encodeToString(dto)
        assertTrue(encoded.contains("\"windowCursorIndex\":4"))
        val decoded = json.decodeFromString<ListeningPlanDto>(encoded)
        assertEquals(4, decoded.windowCursorIndex)

        // 旧报文缺省 windowCursorIndex 时默认 null
        val legacyJson = """{"id":1,"name":"旧","sourceUri":"a","playMode":"SLIDING_WINDOW","cursorIndex":2}"""
        val legacy = json.decodeFromString<ListeningPlanDto>(legacyJson)
        assertNull(legacy.windowCursorIndex)
    }
}
