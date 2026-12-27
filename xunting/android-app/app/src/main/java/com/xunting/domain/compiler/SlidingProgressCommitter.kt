package com.xunting.domain.compiler

import android.util.Log
import androidx.room.withTransaction
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.XuntingDatabase
import com.xunting.domain.schedule.PlanBinding
import com.xunting.domain.schedule.SeqResumeState
import com.xunting.domain.schedule.SlidingRoundUnitMark
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingRoundsStore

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
    val expectedStepSize: Int? = null
)

/**
 * 滑动窗口进度统一落盘器（覆盖 DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL 的心跳、切歌、完播、暂停、销毁与延迟推进）：
 * - 乐观锁：库内 cursor_index 必须仍等于本单元所属窗口（断点）或编译期基准游标（推进），
 *   库内打卡日期 / 已播天数必须仍等于编译期基准；任一漂移（手调起始集数、编辑结构、其它会话已写）即静默放弃；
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
        val runtime: SlidingRoundsRuntime?
    )

    /** 纯判定（可纯 JVM 单测）：返回应落库的状态；null = 放弃本次写回 */
    fun shouldWrite(
        dbPlan: ListeningPlanEntity,
        pending: PendingDailyAdvance?,
        breakpoint: SlidingBreakpointWrite?,
        expectedWindowAdvance: String? = null,
        expectedWindowSize: Int? = null,
        expectedStepSize: Int? = null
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
        if (breakpoint != null) return resolveBreakpoint(base, breakpoint)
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
        bp: SlidingBreakpointWrite
    ): SlidingWriteDecision? {
        // 乐观锁：库内窗口游标必须仍是本单元所属窗口，否则视为手调 / 旧会话，放弃写回
        if (dbPlan.cursorIndex != bp.mark.cursorIndex) return null
        val safePos = bp.positionMs.coerceAtLeast(0L)
        val nearEnd = bp.completedUnit ||
            (bp.durationMs > 0L && (bp.durationMs - safePos) <= SeqResumeState.TAIL_TOLERANCE_MS)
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

    /**
     * 事务落盘：读取库内最新行 → 校验源目录 → 乐观锁判定 → 写 listening_plans 与 strategy_states。
     * 返回是否实际写入；失配一律静默跳过并打日志，绝不反写旧游标或旧载荷。
     */
    suspend fun commit(
        db: XuntingDatabase,
        request: SlidingProgressWriteRequest,
        scene: String
    ): Boolean = db.withTransaction {
        val dao = db.listeningPlanDao()
        val plan = dao.getById(request.planId) ?: return@withTransaction false
        if (!PlanBinding.isSamePlanSource(plan, request.sourceUri, request.source)) {
            Log.w(
                TAG,
                "跳过陈旧滑窗进度写回($scene): plan=${plan.id} expected=[${request.source}:${request.sourceUri}] actual=[${plan.source}:${plan.sourceUri}]"
            )
            return@withTransaction false
        }
        val decision = shouldWrite(
            dbPlan = plan,
            pending = request.pending,
            breakpoint = request.breakpoint,
            expectedWindowAdvance = request.expectedWindowAdvance,
            expectedWindowSize = request.expectedWindowSize,
            expectedStepSize = request.expectedStepSize
        )
        if (decision == null) {
            Log.i(
                TAG,
                "滑窗进度写回乐观锁跳过($scene): plan=${plan.id} db=${plan.cursorIndex}/${plan.lastPlayedDate}/${plan.windowPlayedDays}" +
                    " pending=${request.pending?.let { "${it.baseCursorIndex}->${it.targetCursorIndex}" }}" +
                    " mark=${request.breakpoint?.mark?.cursorIndex}"
            )
            return@withTransaction false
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
        true
    }
}
