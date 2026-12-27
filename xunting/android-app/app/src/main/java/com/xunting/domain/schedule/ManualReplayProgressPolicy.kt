package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.WindowAdvance

/**
 * 时间槽手动补听的进度结算策略（顺序续播与按场推进）。
 *
 * 手动触发时编译器不预先写库；只有本次会话达到有效完成门槛后，
 * 才按自动到点播完相同的规则结算一次。
 *
 * 滑动窗口 DAILY 不再在此结算：手动试播与自动到点一样直接预演今日窗口（SlotSessionCompiler 统一挂载
 * PendingDailyAdvance），由 SlidingProgressCommitter 在达到有效门槛后与断点同一事务落盘。
 */
object ManualReplayProgressPolicy {

    fun settle(
        activeSlotId: Long?,
        isManualSession: Boolean,
        plan: ListeningPlanEntity,
        playMode: String,
        windowAdvance: String,
        totalTracks: Int,
        nextCursorIndex: Int,
        today: String,
        currentIndex: Int,
        positionMs: Long,
        durationMs: Long,
        effective: Boolean,
        perTriggerAlreadyAdvanced: Boolean = false,
        completedUnit: Boolean = false
    ): ListeningPlanEntity? {
        // 资源库点播没有时间槽会话；自动课表不经过本策略。
        if (activeSlotId == null || !isManualSession || !effective) return null
        if (totalTracks <= 0) return null

        return when (playMode) {
            PlaybackMode.SEQ_RESUME -> {
                val (index, position) = SeqResumeState.resolveResumeStateToSave(
                    currentIndex = currentIndex,
                    currentPosMs = positionMs,
                    durationMs = durationMs,
                    totalTracks = totalTracks,
                    completedUnit = completedUnit
                )
                plan.copy(cursorIndex = index, positionMs = position)
            }

            PlaybackMode.SLIDING_WINDOW -> when (windowAdvance) {
                WindowAdvance.PER_TRIGGER -> {
                    if (perTriggerAlreadyAdvanced) {
                        null
                    } else {
                        plan.copy(cursorIndex = nextCursorIndex.coerceAtLeast(0))
                    }
                }

                // DAILY 由 SlidingProgressCommitter 在断点事务内统一结算；
                // 手动控制只认用户手动指令，不自动推进；BY_ROUNDS 由断点锚点递增。
                else -> null
            }

            else -> null
        }
    }
}
