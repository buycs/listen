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
 * - EBBINGHAUS：统一取 plan.lastPlayedDate 与 strategy_states.lastAdvanceDate 中较新的有效 ISO 日期，
 *   严格按 LocalDate 判定跨日（时钟回拨或全新计划均为 false）
 */
object CrossDayPreview {

    /** 统一解析艾宾浩斯最近一次有效学习日期（两源取较新者，防单源缺失或时钟回拨误判） */
    fun resolveEbbinghausLastDate(lastPlayedDate: String?, lastAdvanceDate: String?): String? {
        val candidates = listOfNotNull(
            EbbinghausProgress.parseIsoDateOrNull(lastPlayedDate),
            EbbinghausProgress.parseIsoDateOrNull(lastAdvanceDate)
        )
        return candidates.maxOrNull()?.toString()
    }

    /**
     * 跨日虚拟预览：真正换窗时同步把预览 positionMs 归零（与 SlotSessionCompiler 实际编译一致）；
     * 触底原地停留时 pending=false，保留断点继续同窗续播。
     */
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
            plan = if (pending) plan.copy(cursorIndex = cursor, positionMs = 0L) else plan,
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
        val effectiveLast = resolveEbbinghausLastDate(plan.lastPlayedDate, lastAdvanceDate)
        val pending = EbbinghausProgress.isNewDay(effectiveLast, today)
        val nextDay = if (pending) plan.ebbinghausDayIndex.coerceAtLeast(0) + 1 else plan.ebbinghausDayIndex.coerceAtLeast(0)
        return CrossDayPlanPreview(
            plan = if (pending) plan.copy(ebbinghausDayIndex = nextDay) else plan,
            pending = pending
        )
    }

    /**
     * 计划卡片轻量判断：不加载曲目，只决定是否显示「跨日待推进」。
     * 滑窗传入 totalTracks 时套用引擎触底规则（start + window >= total 原地停留 → 不显示待推进）；
     * 曲目数未知（0）时退化为仅看日期与天数。
     */
    fun pendingForPlan(
        plan: ListeningPlanEntity,
        lastAdvanceDate: String?,
        today: String,
        totalTracks: Int = 0
    ): Boolean =
        when (plan.playMode) {
            PlaybackMode.SLIDING_WINDOW -> {
                val atTail = totalTracks > 0 &&
                    SlidingWindowCalculator.calculateWindow(
                        totalTracks = totalTracks,
                        windowSize = plan.windowSize,
                        stepSize = plan.stepSize,
                        cursorIndex = plan.cursorIndex
                    )?.isAtEnd == true
                plan.windowAdvance == WindowAdvance.DAILY &&
                    !atTail &&
                    !plan.lastPlayedDate.isNullOrBlank() &&
                    plan.lastPlayedDate < today &&
                    plan.windowPlayedDays.coerceAtLeast(1) >= plan.advanceEveryNDays.coerceAtLeast(1)
            }
            PlaybackMode.EBBINGHAUS -> {
                val effectiveLast = resolveEbbinghausLastDate(plan.lastPlayedDate, lastAdvanceDate)
                EbbinghausProgress.isNewDay(effectiveLast, today)
            }
            else -> false
        }
}
