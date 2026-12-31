package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.StopType
import com.xunting.data.db.TargetType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.domain.compiler.CompiledSlotStep
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.compiler.SlidingBreakpointWrite
import com.xunting.domain.compiler.SlidingProgressCommitter
import com.xunting.domain.compiler.SlidingRoundSettlementGuard
import com.xunting.media.PlaybackRestoreStalenessPolicy
import com.xunting.media.PlaybackSessionSnapshot
import com.xunting.media.PlaybackSessionSnapshotPolicy
import com.xunting.media.SlidingStepSnapshotConfig
import com.xunting.ui.PlanModeDraftSnapshot
import com.xunting.ui.buildUpdatedPlanFromEditor
import com.xunting.ui.resolveDisplayedByRounds
import com.xunting.ui.willResetSlidingOnSave
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 专项单测：
 * 1. 保存时 4 档重置裁决全分支（跨模式/换源、滑窗改结构/推进/游标、仅调目标并截断越界遍数、仅改名零变动）；
 * 2. 前端无损草稿默认参数、展示归属校验与归零轻提示；
 * 3. 解耦后的 BY_ROUNDS 计数状态机（快切不刷遍、回拖不倒写、跳第 1 遍末曲后仍可正常 +1、
 *    播放中改 targetRounds 3→4 不提前滑窗、单场防双计锁、书尾原地循环、Mutex 串行并发无竞态）；
 * 4. PlaybackRestoreStalenessPolicy 校验 windowAdvance / targetRounds 与 referencesPlan。
 */
class ByRoundsDecoupleAndResetRulesTest {

    private fun baseSlidingPlan(
        id: Long = 10L,
        cursorIndex: Int = 2,
        positionMs: Long = 40_000L,
        windowSize: Int = 2,
        stepSize: Int = 1,
        windowAdvance: String = WindowAdvance.BY_ROUNDS,
        targetRounds: Int = 3,
        windowPlayedDays: Int = 2,
        advanceEveryNDays: Int = 2,
        lastPlayedDate: String? = "2026-12-30"
    ) = ListeningPlanEntity(
        id = id,
        name = "滑窗遍数测试",
        sourceUri = "english/level1",
        playMode = PlaybackMode.SLIDING_WINDOW,
        windowSize = windowSize,
        stepSize = stepSize,
        windowAdvance = windowAdvance,
        advanceEveryNDays = advanceEveryNDays,
        windowPlayedDays = windowPlayedDays,
        cursorIndex = cursorIndex,
        positionMs = positionMs,
        ebbinghausDayIndex = 0,
        lastPlayedDate = lastPlayedDate,
        modeParamsJson = PlanModeParams.encode(ModeParams(targetRounds = targetRounds, resumeRewindSec = 10))
    )

    private fun tracks(count: Int) = (0 until count).map {
        TrackEntity(
            id = (it + 1).toLong(),
            folderId = 1L,
            title = "EP-${it + 1}",
            fileName = "ep${it + 1}.mp3",
            durationMs = 120_000L
        )
    }

    private fun unit(trackId: Long, stepId: Long = 100L, mark: SlidingRoundUnitMark? = null) = CompiledPlayUnit(
        trackId = trackId,
        folderId = 1L,
        title = "T$trackId",
        folderName = "english/level1",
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

    // ==================== 1. 保存时 4 档重置裁决全分支 ====================

    @Test
    fun `tier 1 cross mode and source change reset all progress`() {
        val old = baseSlidingPlan(cursorIndex = 5, positionMs = 99_000L, windowPlayedDays = 3)
            .copy(ebbinghausDayIndex = 4)

        // 跨大模式：滑窗 -> 艾宾浩斯
        val toEbb = old.copy(playMode = PlaybackMode.EBBINGHAUS, cursorIndex = 0, ebbinghausDayIndex = 0)
        assertEquals(PlanEditResetTier.TIER_1_CROSS_MODE_OR_SOURCE, PlanBinding.classifyPlanEditTier(old, toEbb))
        val appliedEbb = PlanBinding.applyPlanEdit(old, toEbb)
        assertEquals(0, appliedEbb.cursorIndex)
        assertEquals(0L, appliedEbb.positionMs)
        assertEquals(0, appliedEbb.windowPlayedDays)
        assertNull(appliedEbb.lastPlayedDate)
        assertEquals(0, appliedEbb.ebbinghausDayIndex)

        // 换音频源
        val newSrc = old.copy(sourceUri = "english/level2")
        assertEquals(PlanEditResetTier.TIER_1_CROSS_MODE_OR_SOURCE, PlanBinding.classifyPlanEditTier(old, newSrc))
        val appliedSrc = PlanBinding.applyPlanEdit(old, newSrc)
        assertEquals(0, appliedSrc.cursorIndex)
        assertEquals(0L, appliedSrc.positionMs)
        assertEquals(0, appliedSrc.windowPlayedDays)
        assertNull(appliedSrc.lastPlayedDate)
        assertEquals(0, appliedSrc.ebbinghausDayIndex)
    }

    @Test
    fun `tier 2 sliding structure advance or cursor change resets window progress`() {
        val old = baseSlidingPlan(windowAdvance = WindowAdvance.DAILY, windowPlayedDays = 2, lastPlayedDate = "2026-12-30")

        // 推进方式 DAILY -> BY_ROUNDS
        val switchAdv = old.copy(windowAdvance = WindowAdvance.BY_ROUNDS)
        assertEquals(PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR, PlanBinding.classifyPlanEditTier(old, switchAdv))
        val appliedAdv = PlanBinding.applyPlanEdit(old, switchAdv)
        assertEquals(0L, appliedAdv.positionMs)
        assertEquals(0, appliedAdv.windowPlayedDays)
        assertNull(appliedAdv.lastPlayedDate)

        // 窗口大小变化
        val resizeWin = old.copy(windowSize = 4)
        assertEquals(PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR, PlanBinding.classifyPlanEditTier(old, resizeWin))
        assertEquals(0L, PlanBinding.applyPlanEdit(old, resizeWin).positionMs)

        // 游标变化
        val moveCursor = old.copy(cursorIndex = 4)
        assertEquals(PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR, PlanBinding.classifyPlanEditTier(old, moveCursor))
        assertEquals(4, PlanBinding.applyPlanEdit(old, moveCursor).cursorIndex)
        assertEquals(0L, PlanBinding.applyPlanEdit(old, moveCursor).positionMs)
    }

    @Test
    fun `tier 3 targetRounds change preserves progress and clamps out of range currentRound`() {
        val old = baseSlidingPlan(targetRounds = 3, cursorIndex = 2, positionMs = 55_000L)
        val raised = old.copy(modeParamsJson = PlanModeParams.encode(ModeParams(targetRounds = 4, resumeRewindSec = 10)))

        assertEquals(PlanEditResetTier.TIER_3_TARGET_OR_BEHAVIOR_ONLY, PlanBinding.classifyPlanEditTier(old, raised))
        val appliedRaised = PlanBinding.applyPlanEdit(old, raised)
        assertEquals(2, appliedRaised.cursorIndex)
        assertEquals(55_000L, appliedRaised.positionMs)
        assertEquals("2026-12-30", appliedRaised.lastPlayedDate)

        // 调小目标 4 -> 2，当前已在第 3 遍（currentRound = 2） -> 安全截断至第 2 遍（currentRound = 1）
        val lowered = old.copy(modeParamsJson = PlanModeParams.encode(ModeParams(targetRounds = 2, resumeRewindSec = 10)))
        val rt = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 1, windowCursorIndex = 2)
        val reconciled = ListeningPlanRepository.reconcileSlidingRuntimeOnTier3(lowered, rt, slidingResumeTurnedOff = false)
        assertNotNull(reconciled)
        assertEquals(1, reconciled!!.currentRound)
        assertEquals(1, reconciled.trackIndexInWindow)
        assertEquals(2, reconciled.windowCursorIndex)

        // 若运行态归属旧窗口（windowCursorIndex != cursorIndex） -> 返回 null 清理脏状态
        val dirtyRt = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 1, windowCursorIndex = 0)
        assertNull(ListeningPlanRepository.reconcileSlidingRuntimeOnTier3(lowered, dirtyRt, slidingResumeTurnedOff = false))
    }

    @Test
    fun `tier 4 rename only leaves every progress field untouched`() {
        val old = baseSlidingPlan(cursorIndex = 3, positionMs = 66_000L, windowPlayedDays = 2)
        val renamed = old.copy(name = "新计划名称")
        assertEquals(PlanEditResetTier.TIER_4_NAME_OR_NOOP, PlanBinding.classifyPlanEditTier(old, renamed))
        val applied = PlanBinding.applyPlanEdit(old, renamed)
        assertEquals("新计划名称", applied.name)
        assertEquals(3, applied.cursorIndex)
        assertEquals(66_000L, applied.positionMs)
        assertEquals(2, applied.windowPlayedDays)
        assertEquals("2026-12-30", applied.lastPlayedDate)
    }

    // ==================== 2. 前端无损草稿与展示辅助 ====================

    @Test
    fun `clean mode draft defaults to episode 1 and editor display checks windowCursorIndex`() {
        val cleanSliding = PlanModeDraftSnapshot.cleanDefaultFor(PlaybackMode.SLIDING_WINDOW)
        assertEquals("1", cleanSliding.cursor)
        assertEquals("3", cleanSliding.windowSize)
        assertEquals("1", cleanSliding.stepSize)

        val plan = baseSlidingPlan(cursorIndex = 4, targetRounds = 4)
        // 第 3 档调目标：不触发重置提示，直接展示真实遍数
        assertFalse(
            willResetSlidingOnSave(
                originalPlan = plan,
                currentMode = PlaybackMode.SLIDING_WINDOW,
                advance = WindowAdvance.BY_ROUNDS,
                windowSizeValue = plan.windowSize,
                stepSizeValue = plan.stepSize,
                oldRepeatValue = plan.oldTrackRepeat,
                newRepeatValue = plan.newTrackRepeat,
                cursorValue = 5
            )
        )
        // windowCursorIndex 匹配 -> 第 3/4 遍
        val matchRt = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 0, windowCursorIndex = 4)
        assertEquals(3, resolveDisplayedByRounds(plan, matchRt, targetRounds = 4, willReset = false))
        // windowCursorIndex 不匹配 -> 按第 1 遍展示
        val mismatchRt = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 0, windowCursorIndex = 1)
        assertEquals(1, resolveDisplayedByRounds(plan, mismatchRt, targetRounds = 4, willReset = false))
        // 触发第 1/2 档待重置 -> 展示第 1 遍
        assertEquals(1, resolveDisplayedByRounds(plan, matchRt, targetRounds = 4, willReset = true))

        // 跨大模式保存：从顺序第 8 集切到随机，不带入旧游标
        val seqPlan = plan.copy(playMode = PlaybackMode.SEQ_RESUME, cursorIndex = 7)
        val built = buildUpdatedPlanFromEditor(
            plan = seqPlan,
            initialPlanParams = PlanModeParams.parse(seqPlan.modeParamsJson),
            name = seqPlan.name,
            targetType = TargetType.FOLDER,
            rangeStart = "1",
            rangeEnd = "10",
            trackIdsInOrder = emptyList(),
            selectedTrackIds = emptySet(),
            mode = PlaybackMode.SHUFFLE,
            resumeEnabled = false,
            slidingResumeEnabled = true,
            windowSize = "3",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "1",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "10",
            cursor = "1",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1",
            originalUiMode = PlaybackMode.ALL
        )
        assertEquals(0, built.cursorIndex)
    }

    // ==================== 3. 解耦后的 BY_ROUNDS 计数状态机 ====================

    @Test
    fun `fast manual skip and seek back never increment or regress currentRound`() {
        val dbPlan = baseSlidingPlan(cursorIndex = 0, windowSize = 2, stepSize = 1, targetRounds = 4)
        val existingRt = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 0, windowCursorIndex = 0)

        // 快切到编译期标注为「第 4 遍（currentRound=3）」的单元，但 !nearEnd -> 必须保持库内 existingRound = 2
        val jumpedMark = SlidingRoundUnitMark(
            cursorIndex = 0, currentRound = 3, trackIndexInWindow = 0,
            nextCursorIndex = 0, nextRound = 3, nextTrackIndexInWindow = 1,
            isWindowLastTrack = false
        )
        val fastSkipDecision = SlidingProgressCommitter.shouldWrite(
            dbPlan = dbPlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(jumpedMark, positionMs = 0L, durationMs = 120_000L, completedUnit = false),
            existingRuntime = existingRt,
            totalTracks = 10
        )!!
        assertEquals(2, fastSkipDecision.runtime!!.currentRound)
        assertEquals(0, fastSkipDecision.runtime!!.trackIndexInWindow)

        // 回拖进度 / 暂停（mark.currentRound = 0 落后于库内 currentRound = 2） -> 不得倒写，仍为 2
        val olderMark = SlidingRoundUnitMark(
            cursorIndex = 0, currentRound = 0, trackIndexInWindow = 1,
            nextCursorIndex = 0, nextRound = 1, nextTrackIndexInWindow = 0,
            isWindowLastTrack = true
        )
        val seekBackDecision = SlidingProgressCommitter.shouldWrite(
            dbPlan = dbPlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(olderMark, positionMs = 45_000L, durationMs = 120_000L, completedUnit = false),
            existingRuntime = existingRt,
            totalTracks = 10
        )!!
        assertEquals(2, seekBackDecision.runtime!!.currentRound)
        assertEquals(45_000L, seekBackDecision.positionMs)
    }

    @Test
    fun `completing round 2 last track increments live counter even after skipping round 1 and honors live target 4`() {
        // 播放期间用户把 targetRounds 从 3 改成 4；编译期 mark 写死了 nextCursorIndex=1 / nextRound=0
        val livePlan = baseSlidingPlan(cursorIndex = 0, windowSize = 2, stepSize = 1, targetRounds = 4)
        val staleCompiledLastMark = SlidingRoundUnitMark(
            cursorIndex = 0, currentRound = 2, trackIndexInWindow = 1,
            nextCursorIndex = 1, nextRound = 0, nextTrackIndexInWindow = 0,
            isWindowLastTrack = true
        )

        // 跳过第 1 遍末曲后库内停在 currentRound=0，播完第 2 遍末曲 -> 正常 +1 至 currentRound=1
        val afterSkip = SlidingProgressCommitter.shouldWrite(
            dbPlan = livePlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(staleCompiledLastMark, 120_000L, 120_000L, completedUnit = true),
            existingRuntime = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 1, windowCursorIndex = 0),
            totalTracks = 10
        )!!
        assertEquals(0, afterSkip.cursorIndex)
        assertEquals(1, afterSkip.runtime!!.currentRound)
        assertEquals(0, afterSkip.runtime!!.trackIndexInWindow)
        assertTrue(afterSkip.settledWindowLastTrack)

        // 第 3 遍末曲播完（currentRound=2）对照最新目标 4 -> 进第 4 遍（currentRound=3），不提前滑窗
        val liveTargetApplied = SlidingProgressCommitter.shouldWrite(
            dbPlan = livePlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(staleCompiledLastMark, 120_000L, 120_000L, completedUnit = true),
            existingRuntime = SlidingRoundsRuntime(v = 2, currentRound = 2, trackIndexInWindow = 1, windowCursorIndex = 0),
            totalTracks = 10
        )!!
        assertEquals(0, liveTargetApplied.cursorIndex)
        assertEquals(3, liveTargetApplied.runtime!!.currentRound)
        assertEquals(0, liveTargetApplied.runtime!!.trackIndexInWindow)

        // 第 4 遍末曲播完（currentRound=3） -> 满 4 遍滑窗至 cursor=1
        val advanceDecision = SlidingProgressCommitter.shouldWrite(
            dbPlan = livePlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(staleCompiledLastMark, 120_000L, 120_000L, completedUnit = true),
            existingRuntime = SlidingRoundsRuntime(v = 2, currentRound = 3, trackIndexInWindow = 1, windowCursorIndex = 0),
            totalTracks = 10
        )!!
        assertEquals(1, advanceDecision.cursorIndex)
        assertEquals(0, advanceDecision.runtime!!.currentRound)
        assertEquals(1, advanceDecision.runtime!!.windowCursorIndex)
    }

    @Test
    fun `tail window stays put when target rounds completed and settlement guard prevents double count`() {
        // 总共 5 首、窗口 2、起点 3（最后窗口 [3,4] 触底）
        val tailPlan = baseSlidingPlan(cursorIndex = 3, windowSize = 2, stepSize = 1, targetRounds = 2)
        val lastMark = SlidingRoundUnitMark(
            cursorIndex = 3, currentRound = 1, trackIndexInWindow = 1,
            nextCursorIndex = 3, nextRound = 0, nextTrackIndexInWindow = 0,
            isWindowLastTrack = true
        )
        val rt = SlidingRoundsRuntime(v = 2, currentRound = 1, trackIndexInWindow = 1, windowCursorIndex = 3)
        val guard = SlidingRoundSettlementGuard()

        // 首次 nearEnd 结算允许
        val first = SlidingProgressCommitter.shouldWrite(
            dbPlan = tailPlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(lastMark, 118_500L, 120_000L, completedUnit = false),
            existingRuntime = rt,
            totalTracks = 5,
            allowRoundSettlement = !guard.isSettled(sessionGeneration = 1L, queueIndex = 3)
        )
        assertNotNull(first)
        assertEquals(3, first!!.cursorIndex) // 书尾原地停留
        assertEquals(0, first.runtime!!.currentRound)
        guard.markSettled(sessionGeneration = 1L, queueIndex = 3)

        // 同一 queueIndex 再次触发 completedUnit -> 防双计锁拦截返回 null
        val second = SlidingProgressCommitter.shouldWrite(
            dbPlan = tailPlan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(lastMark, 120_000L, 120_000L, completedUnit = true),
            existingRuntime = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 0, windowCursorIndex = 3),
            totalTracks = 5,
            allowRoundSettlement = !guard.isSettled(sessionGeneration = 1L, queueIndex = 3)
        )
        assertNull(second)
    }

    @Test
    fun `serialized mutex commit prevents concurrent window-end and next-track race`() = runBlocking {
        var dbPlan = baseSlidingPlan(cursorIndex = 0, windowSize = 2, stepSize = 1, targetRounds = 2)
        var dbRuntime = SlidingRoundsRuntime(v = 2, currentRound = 1, trackIndexInWindow = 1, windowCursorIndex = 0)
        val mutex = Mutex()

        val endOfWindowMark = SlidingRoundUnitMark(0, 1, 1, 1, 0, 0, isWindowLastTrack = true)
        val nextWindowMark = SlidingRoundUnitMark(1, 0, 0, 1, 0, 1, isWindowLastTrack = false)

        val jobs = listOf(
            async {
                mutex.withLock {
                    val d = SlidingProgressCommitter.shouldWrite(
                        dbPlan, null,
                        SlidingBreakpointWrite(endOfWindowMark, 120_000L, 120_000L, completedUnit = true),
                        existingRuntime = dbRuntime, totalTracks = 10
                    )
                    if (d != null) {
                        dbPlan = dbPlan.copy(cursorIndex = d.cursorIndex, positionMs = d.positionMs)
                        d.runtime?.let { dbRuntime = it }
                    }
                }
            },
            async {
                mutex.withLock {
                    val d = SlidingProgressCommitter.shouldWrite(
                        dbPlan, null,
                        SlidingBreakpointWrite(nextWindowMark, 0L, 120_000L, completedUnit = false),
                        existingRuntime = dbRuntime, totalTracks = 10
                    )
                    if (d != null) {
                        dbPlan = dbPlan.copy(cursorIndex = d.cursorIndex, positionMs = d.positionMs)
                        d.runtime?.let { dbRuntime = it }
                    }
                }
            }
        )
        jobs.awaitAll()
        assertEquals(1, dbPlan.cursorIndex)
        assertEquals(0, dbRuntime.currentRound)
        assertEquals(0, dbRuntime.trackIndexInWindow)
    }

    // ==================== 4. 快照过期检测与 plan 引用判定 ====================

    @Test
    fun `restore staleness detects windowAdvance and targetRounds changes and referencesPlan matches`() {
        val units = listOf(unit(1L, stepId = 100L, mark = SlidingRoundUnitMark(2, 1, 0, 2, 1, 1, false)))
        val freshBinding = CompiledSlotStep(
            stepId = 100L,
            planId = 10L,
            orderIndex = 0,
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowAdvance = WindowAdvance.BY_ROUNDS,
            nextCursorIndex = 2,
            atEnd = false,
            baseCursorIndex = 2,
            windowSize = 2,
            stepSize = 1,
            targetRounds = 4
        )
        val sameCfg = mapOf(100L to SlidingStepSnapshotConfig(10L, WindowAdvance.BY_ROUNDS, targetRounds = 4, windowSize = 2, stepSize = 1))
        val oldTargetCfg = mapOf(100L to SlidingStepSnapshotConfig(10L, WindowAdvance.BY_ROUNDS, targetRounds = 3, windowSize = 2, stepSize = 1))
        val oldAdvCfg = mapOf(100L to SlidingStepSnapshotConfig(10L, WindowAdvance.DAILY, targetRounds = 4, windowSize = 2, stepSize = 1))

        assertFalse(PlaybackRestoreStalenessPolicy.isStale(units, listOf(freshBinding), 0, sameCfg))
        assertTrue(PlaybackRestoreStalenessPolicy.isStale(units, listOf(freshBinding), 0, oldTargetCfg))
        assertTrue(PlaybackRestoreStalenessPolicy.isStale(units, listOf(freshBinding), 0, oldAdvCfg))

        val snapshot = PlaybackSessionSnapshot(units = units, index = 0, slidingStepConfigs = sameCfg)
        assertTrue(PlaybackSessionSnapshotPolicy.referencesPlan(snapshot, 10L, emptySet()))
        assertTrue(PlaybackSessionSnapshotPolicy.referencesPlan(snapshot, 99L, setOf(100L)))
        assertFalse(PlaybackSessionSnapshotPolicy.referencesPlan(snapshot, 99L, setOf(200L)))
    }
}
