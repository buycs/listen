package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.WindowAdvance

/** 跨日虚拟预览结果：仅内存副本，不写数据库 */
data class CrossDayPlanPreview(
    val plan: ListeningPlanEntity,
    val pending: Boolean
)

/**
 * 跨日虚拟预览（SPEC 7.3）：
 * - SLIDING_WINDOW(DAILY)：按 advanceEveryNDays / windowPlayedDays 判断今天是否会推进
 * - EBBINGHAUS：strategy_states.lastAdvanceDate 早于今天时，虚拟学习日 +1
 */
object CrossDayPreview {

    fun sliding(
        plan: ListeningPlanEntity,
        totalTracks: Int,
        today: String
    ): CrossDayPlanPreview {
        if (plan.playMode != PlaybackMode.SLIDING_WINDOW) {
            return CrossDayPlanPreview(plan, false)
        }
        val (cursor, pending) = SlidingWindowCalculator.previewNextStart(
            totalTracks = totalTracks,
            windowSize = plan.windowSize,
            stepSize = plan.stepSize,
            cursorIndex = plan.cursorIndex,
            windowAdvance = plan.windowAdvance,
            lastPlayedDate = plan.lastPlayedDate,
            today = today,
            windowPlayedDays = plan.windowPlayedDays,
            advanceEveryNDays = plan.advanceEveryNDays
        )
        return CrossDayPlanPreview(
            plan = if (pending) plan.copy(cursorIndex = cursor) else plan,
            pending = pending
        )
    }

    fun ebbinghaus(
        plan: ListeningPlanEntity,
        lastAdvanceDate: String?,
        today: String
    ): CrossDayPlanPreview {
        if (plan.playMode != PlaybackMode.EBBINGHAUS) {
            return CrossDayPlanPreview(plan, false)
        }
        val pending = !lastAdvanceDate.isNullOrBlank() && lastAdvanceDate < today
        val nextDay = if (pending) plan.ebbinghausDayIndex.coerceAtLeast(0) + 1 else plan.ebbinghausDayIndex
        return CrossDayPlanPreview(
            plan = if (pending) plan.copy(ebbinghausDayIndex = nextDay) else plan,
            pending = pending
        )
    }

    /** 计划卡片轻量判断：不加载曲目，只决定是否显示「跨日待推进」 */
    fun pendingForPlan(plan: ListeningPlanEntity, lastAdvanceDate: String?, today: String): Boolean =
        when (plan.playMode) {
            PlaybackMode.SLIDING_WINDOW -> {
                plan.windowAdvance == WindowAdvance.DAILY &&
                    !plan.lastPlayedDate.isNullOrBlank() &&
                    plan.lastPlayedDate < today &&
                    plan.windowPlayedDays.coerceAtLeast(1) >= plan.advanceEveryNDays.coerceAtLeast(1)
            }
            PlaybackMode.EBBINGHAUS -> !lastAdvanceDate.isNullOrBlank() && lastAdvanceDate < today
            else -> false
        }
}
