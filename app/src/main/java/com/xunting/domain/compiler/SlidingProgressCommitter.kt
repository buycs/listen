package com.xunting.domain.compiler

import android.util.Log
import androidx.room.withTransaction
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.WindowAdvance
import com.xunting.data.db.XuntingDatabase
import com.xunting.domain.schedule.ListeningPlanRepository
import com.xunting.domain.schedule.PlanBinding
import com.xunting.domain.schedule.SeqResumeState
import com.xunting.domain.schedule.SlidingRoundUnitMark
import com.xunting.domain.schedule.SlidingRoundsCodec
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingRoundsStore
import com.xunting.domain.schedule.SlidingWindowCalculator

/** 单场防双计锁：按 (会话代际, 队列下标) 记录已结算过本窗末曲遍数的单元 */
class SlidingRoundSettlementGuard {
    private val settledKeys = mutableSetOf<String>()

    fun keyOf(sessionGeneration: Long, queueIndex: Int): String = "$sessionGeneration#$queueIndex"

    @Synchronized
    fun isSettled(sessionGeneration: Long, queueIndex: Int): Boolean =
        keyOf(sessionGeneration, queueIndex) in settledKeys

    @Synchronized
    fun markSettled(sessionGeneration: Long, queueIndex: Int) {
        settledKeys += keyOf(sessionGeneration, queueIndex)
    }

    @Synchronized
    fun clear() {
        settledKeys.clear()
    }
}

/** 滑窗断点写入载荷：positionMs 为已过高水位处理的毫秒位置（completedUnit = true 时忽略） */
data class SlidingBreakpointWrite(
    val mark: SlidingRoundUnitMark,
    val positionMs: Long,
    val durationMs: Long,
    val completedUnit: Boolean
)

/**
 * 一次滑窗进度写回请求：DAILY 跨日推进载荷与断点可任选其一或同时提供。
 * 同时提供时在同一 Room 事务内顺序落盘（先推进、后断点），消除两条协程竞态互覆。
 */
data class SlidingProgressWriteRequest(
    val planId: Long,
    val sourceUri: String,
    val source: String,
    /** 编译期挂载的 DAILY 跨日推进载荷；null 表示本次无需推进 */
    val pending: PendingDailyAdvance? = null,
    val breakpoint: SlidingBreakpointWrite? = null,
    /** 编译期结构基准（乐观锁）：推进方式 / 窗口大小 / 步长任一漂移即放弃写回 */
    val expectedWindowAdvance: String? = null,
    val expectedWindowSize: Int? = null,
    val expectedStepSize: Int? = null,
    /** 可播曲目总数（BY_ROUNDS 动态计算满遍滑窗游标用；<=0 时事务内现查） */
    val totalTracks: Int = 0,
    /** 是否允许本窗末曲触发遍数 +1 / 满遍滑窗（防双计锁拦截时传 false） */
    val allowRoundSettlement: Boolean = true
)

/** 滑窗事务落盘结果：供播放服务决定是否标记防双计锁与触发远端排课推送 */
data class SlidingCommitResult(
    val committed: Boolean,
    val cursorChanged: Boolean = false,
    val roundChanged: Boolean = false,
    val settledWindowLastTrack: Boolean = false
)

/**
 * 滑动窗口进度统一落盘器（覆盖 DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL 的心跳、切音频、完播、暂停、销毁与延迟推进）：
 * - 乐观锁：库内 cursor_index 必须仍等于本单元所属窗口（断点）或编译期基准游标（推进），
 *   库内打卡日期 / 已播天数必须仍等于编译期基准；任一漂移（手调起始集数、编辑结构、其它会话已写）即静默放弃；
 * - BY_ROUNDS 解耦：只认数据库最新 currentRound 与 targetRounds（不信任编译期写死的 nextRound/nextCursorIndex），
 *   普通写回（!nearEnd）绝不修改 currentRound，封死快切音频刷遍和回拖倒写；
 * - 推进与断点同事务：手动试播跨日时先把窗口推进到今日新窗，再写入锚定在新窗上的断点，二者不会互相回滚；
 * - 幂等：同日其它场次已推进（lastPlayedDate == target）时跳过推进仅落断点。
 */
object SlidingProgressCommitter {

    private const val TAG = "SlidingProgressCommitter"

    data class SlidingWriteDecision(
        val cursorIndex: Int,
        val positionMs: Long,
        val windowPlayedDays: Int,
        val lastPlayedDate: String?,
        /** null = 本次不触碰 strategy_states */
        val runtime: SlidingRoundsRuntime?,
        /** 本次决策是否完成了本窗末曲的一次遍数结算（供防双计锁标记） */
        val settledWindowLastTrack: Boolean = false
    )

    /** 纯判定（可纯 JVM 单测）：返回应落库的状态；null = 放弃本次写回 */
    fun shouldWrite(
        dbPlan: ListeningPlanEntity,
        pending: PendingDailyAdvance?,
        breakpoint: SlidingBreakpointWrite?,
        expectedWindowAdvance: String? = null,
        expectedWindowSize: Int? = null,
        expectedStepSize: Int? = null,
        existingRuntime: SlidingRoundsRuntime? = null,
        totalTracks: Int = 0,
        allowRoundSettlement: Boolean = true
    ): SlidingWriteDecision? {
        if (dbPlan.playMode != PlaybackMode.SLIDING_WINDOW) return null
        if (expectedWindowAdvance != null && dbPlan.windowAdvance != expectedWindowAdvance) return null
        if (expectedWindowSize != null && expectedWindowSize > 0 && dbPlan.windowSize != expectedWindowSize) return null
        if (expectedStepSize != null && expectedStepSize > 0 && dbPlan.stepSize != expectedStepSize) return null
        var base = dbPlan
        var pendingApplied = false
        if (pending != null) {
            if (pendingMatchesBase(dbPlan, pending)) {
                base = dbPlan.copy(
                    cursorIndex = pending.targetCursorIndex,
                    windowPlayedDays = pending.targetWindowPlayedDays,
                    lastPlayedDate = pending.targetLastPlayedDate,
                    // 跨日触发窗口推进时内存中同步清零旧断点，避免误读旧窗 positionMs
                    positionMs = if (pending.windowChanged) 0L else dbPlan.positionMs
                )
                pendingApplied = true
            } else if (dbPlan.lastPlayedDate != pending.targetLastPlayedDate) {
                // 库内状态与编译期基准不符：手调游标 / 打卡被清空 / 结构变更，放弃写回
                return null
            }
            // 否则：同日其它场次已推进，幂等跳过推进，仅落断点
        }
        if (breakpoint != null) {
            return resolveBreakpoint(
                dbPlan = base,
                bp = breakpoint,
                existingRuntime = existingRuntime,
                totalTracks = totalTracks,
                allowRoundSettlement = allowRoundSettlement
            )
        }
        if (!pendingApplied) return null
        return SlidingWriteDecision(
            cursorIndex = base.cursorIndex,
            positionMs = base.positionMs,
            windowPlayedDays = base.windowPlayedDays,
            lastPlayedDate = base.lastPlayedDate,
            runtime = if (pending!!.windowChanged) {
                SlidingRoundsRuntime(
                    v = 2,
                    currentRound = 0,
                    trackIndexInWindow = 0,
                    windowCursorIndex = pending.targetCursorIndex
                )
            } else {
                null
            }
        )
    }

    private fun pendingMatchesBase(dbPlan: ListeningPlanEntity, pending: PendingDailyAdvance): Boolean =
        dbPlan.cursorIndex == pending.baseCursorIndex &&
            dbPlan.lastPlayedDate == pending.baseLastPlayedDate &&
            dbPlan.windowPlayedDays == pending.baseWindowPlayedDays

    private fun resolveBreakpoint(
        dbPlan: ListeningPlanEntity,
        bp: SlidingBreakpointWrite,
        existingRuntime: SlidingRoundsRuntime?,
        totalTracks: Int,
        allowRoundSettlement: Boolean
    ): SlidingWriteDecision? {
        // 乐观锁：库内窗口游标必须仍是本单元所属窗口，否则视为手调 / 旧会话，放弃写回
        if (dbPlan.cursorIndex != bp.mark.cursorIndex) return null
        val safePos = bp.positionMs.coerceAtLeast(0L)
        val nearEnd = bp.completedUnit ||
            (bp.durationMs > 0L && (bp.durationMs - safePos) <= SeqResumeState.TAIL_TOLERANCE_MS)

        // BY_ROUNDS 解耦：只认库内实时 currentRound 与 targetRounds
        if (dbPlan.windowAdvance == WindowAdvance.BY_ROUNDS) {
            val rawExistingRound = if (
                existingRuntime != null &&
                (existingRuntime.windowCursorIndex == null || existingRuntime.windowCursorIndex == dbPlan.cursorIndex)
            ) {
                existingRuntime.currentRound.coerceAtLeast(0)
            } else {
                0
            }
            val liveTargetRounds = PlanModeParams.targetRounds(dbPlan.modeParamsJson)
            val safeExistingRound = rawExistingRound.coerceIn(0, (liveTargetRounds - 1).coerceAtLeast(0))

            // 普通写回（!nearEnd：心跳、暂停、手动切音频）：绝不修改 currentRound，封死快切刷遍与回拖倒写
            if (!nearEnd) {
                return SlidingWriteDecision(
                    cursorIndex = dbPlan.cursorIndex,
                    positionMs = safePos,
                    windowPlayedDays = dbPlan.windowPlayedDays,
                    lastPlayedDate = dbPlan.lastPlayedDate,
                    runtime = SlidingRoundsRuntime(
                        v = 2,
                        currentRound = safeExistingRound,
                        trackIndexInWindow = bp.mark.trackIndexInWindow,
                        windowCursorIndex = dbPlan.cursorIndex
                    )
                )
            }

            // 完播 / 尾容差推进（nearEnd == true）
            if (!bp.mark.resolvedIsWindowLastTrack()) {
                // 非本窗末曲：保持 currentRound，仅推进窗内曲目下标
                return SlidingWriteDecision(
                    cursorIndex = dbPlan.cursorIndex,
                    positionMs = 0L,
                    windowPlayedDays = dbPlan.windowPlayedDays,
                    lastPlayedDate = dbPlan.lastPlayedDate,
                    runtime = SlidingRoundsRuntime(
                        v = 2,
                        currentRound = safeExistingRound,
                        trackIndexInWindow = bp.mark.nextTrackIndexInWindow,
                        windowCursorIndex = dbPlan.cursorIndex
                    )
                )
            }

            // 本窗末曲：先检查单场防双计锁
            if (!allowRoundSettlement) return null
            val nextRoundCandidate = safeExistingRound + 1
            return if (nextRoundCandidate < liveTargetRounds) {
                SlidingWriteDecision(
                    cursorIndex = dbPlan.cursorIndex,
                    positionMs = 0L,
                    windowPlayedDays = dbPlan.windowPlayedDays,
                    lastPlayedDate = dbPlan.lastPlayedDate,
                    runtime = SlidingRoundsRuntime(
                        v = 2,
                        currentRound = nextRoundCandidate,
                        trackIndexInWindow = 0,
                        windowCursorIndex = dbPlan.cursorIndex
                    ),
                    settledWindowLastTrack = true
                )
            } else {
                // 满遍滑窗：优先以实时可播曲目总数经 SlidingWindowCalculator 计算（保留书尾原地停留铁律）
                val nextCursor = if (totalTracks > 0) {
                    SlidingWindowCalculator.calculateWindow(
                        totalTracks = totalTracks,
                        windowSize = dbPlan.windowSize,
                        stepSize = dbPlan.stepSize,
                        cursorIndex = dbPlan.cursorIndex
                    )?.nextCursorIndex ?: dbPlan.cursorIndex
                } else {
                    bp.mark.nextCursorIndex
                }
                SlidingWriteDecision(
                    cursorIndex = nextCursor,
                    positionMs = 0L,
                    windowPlayedDays = dbPlan.windowPlayedDays,
                    lastPlayedDate = dbPlan.lastPlayedDate,
                    runtime = SlidingRoundsRuntime(
                        v = 2,
                        currentRound = 0,
                        trackIndexInWindow = 0,
                        windowCursorIndex = nextCursor
                    ),
                    settledWindowLastTrack = true
                )
            }
        }

        // DAILY / PER_TRIGGER / MANUAL：保持既有语义不变
        return if (nearEnd) {
            SlidingWriteDecision(
                cursorIndex = bp.mark.nextCursorIndex,
                positionMs = 0L,
                windowPlayedDays = dbPlan.windowPlayedDays,
                lastPlayedDate = dbPlan.lastPlayedDate,
                runtime = SlidingRoundsRuntime(
                    v = 2,
                    currentRound = bp.mark.nextRound,
                    trackIndexInWindow = bp.mark.nextTrackIndexInWindow,
                    windowCursorIndex = bp.mark.nextCursorIndex
                )
            )
        } else {
            SlidingWriteDecision(
                cursorIndex = bp.mark.cursorIndex,
                positionMs = safePos,
                windowPlayedDays = dbPlan.windowPlayedDays,
                lastPlayedDate = dbPlan.lastPlayedDate,
                runtime = SlidingRoundsRuntime(
                    v = 2,
                    currentRound = bp.mark.currentRound,
                    trackIndexInWindow = bp.mark.trackIndexInWindow,
                    windowCursorIndex = bp.mark.cursorIndex
                )
            )
        }
    }

    /** 兼容既有 Boolean 调用方 */
    suspend fun commit(
        db: XuntingDatabase,
        request: SlidingProgressWriteRequest,
        scene: String
    ): Boolean = commitWithResult(db, request, scene).committed

    /**
     * 事务落盘：读取库内最新行与运行态 → 校验源目录 → 乐观锁判定 → 写 listening_plans 与 strategy_states。
     * 返回提交明细（含是否发生 cursorIndex / currentRound 变更与是否完成末曲结算）。
     */
    suspend fun commitWithResult(
        db: XuntingDatabase,
        request: SlidingProgressWriteRequest,
        scene: String
    ): SlidingCommitResult = db.withTransaction {
        val dao = db.listeningPlanDao()
        val plan = dao.getById(request.planId) ?: return@withTransaction SlidingCommitResult(false)
        if (!PlanBinding.isSamePlanSource(plan, request.sourceUri, request.source)) {
            Log.w(
                TAG,
                "跳过陈旧滑窗进度写回($scene): plan=${plan.id} expected=[${request.source}:${request.sourceUri}] actual=[${plan.source}:${plan.sourceUri}]"
            )
            return@withTransaction SlidingCommitResult(false)
        }
        val existingState = db.strategyStateDao().getByItemId(request.planId)
        val existingRuntime = existingState?.dailyQueueSnapshotJson?.let(SlidingRoundsCodec::decode)
        val effectiveTotalTracks = if (
            plan.windowAdvance == WindowAdvance.BY_ROUNDS && request.totalTracks <= 0
        ) {
            ListeningPlanRepository(db).playableTrackCount(plan)
        } else {
            request.totalTracks
        }
        val decision = shouldWrite(
            dbPlan = plan,
            pending = request.pending,
            breakpoint = request.breakpoint,
            expectedWindowAdvance = request.expectedWindowAdvance,
            expectedWindowSize = request.expectedWindowSize,
            expectedStepSize = request.expectedStepSize,
            existingRuntime = existingRuntime,
            totalTracks = effectiveTotalTracks,
            allowRoundSettlement = request.allowRoundSettlement
        )
        if (decision == null) {
            Log.i(
                TAG,
                "滑窗进度写回乐观锁跳过($scene): plan=${plan.id} db=${plan.cursorIndex}/${plan.lastPlayedDate}/${plan.windowPlayedDays}" +
                    " pending=${request.pending?.let { "${it.baseCursorIndex}->${it.targetCursorIndex}" }}" +
                    " mark=${request.breakpoint?.mark?.cursorIndex}"
            )
            return@withTransaction SlidingCommitResult(false)
        }
        dao.update(
            plan.copy(
                cursorIndex = decision.cursorIndex,
                positionMs = decision.positionMs,
                windowPlayedDays = decision.windowPlayedDays,
                lastPlayedDate = decision.lastPlayedDate,
                updatedAt = System.currentTimeMillis()
            )
        )
        decision.runtime?.let { SlidingRoundsStore(db).save(plan.id, decision.cursorIndex, it) }
        val prevRound = if (
            existingRuntime != null &&
            (existingRuntime.windowCursorIndex == null || existingRuntime.windowCursorIndex == plan.cursorIndex)
        ) {
            existingRuntime.currentRound
        } else {
            0
        }
        val cursorChanged = decision.cursorIndex != plan.cursorIndex
        val roundChanged = decision.runtime != null && decision.runtime.currentRound != prevRound
        SlidingCommitResult(
            committed = true,
            cursorChanged = cursorChanged,
            roundChanged = roundChanged,
            settledWindowLastTrack = decision.settledWindowLastTrack
        )
    }
}
