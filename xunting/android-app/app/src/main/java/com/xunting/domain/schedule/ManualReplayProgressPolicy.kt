package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.WindowAdvance

/**
 * 时间槽手动补听的进度结算策略。
 *
 * 手动触发时编译器不预先推进；只有本次会话达到有效完成门槛后，
 * 才按自动到点播完相同的规则结算一次。
 */
object ManualReplayProgressPolicy {

    /**
     * 手动补听编译期预演：只算今天应使用的窗口，不写数据库。
     * 使用与自动播放完全相同的 advanceOnPlayDay，保证 10 秒无效停止后下次仍预演到同一窗口。
     */
    fun previewForManual(
        plan: ListeningPlanEntity,
        playMode: String,
        totalTracks: Int,
        today: String
    ): ListeningPlanEntity {
        if (playMode != PlaybackMode.SLIDING_WINDOW ||
            plan.playMode != PlaybackMode.SLIDING_WINDOW ||
            plan.windowAdvance != WindowAdvance.DAILY ||
            totalTracks <= 0
        ) {
            return plan
        }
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
        return plan.copy(
            cursorIndex = advanced.cursorIndex,
            windowPlayedDays = advanced.windowPlayedDays,
            lastPlayedDate = advanced.lastPlayedDate
        )
    }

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
                WindowAdvance.DAILY -> {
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
                    plan.copy(
                        cursorIndex = advanced.cursorIndex,
                        windowPlayedDays = advanced.windowPlayedDays,
                        lastPlayedDate = advanced.lastPlayedDate
                    )
                }

                WindowAdvance.PER_TRIGGER -> {
                    if (perTriggerAlreadyAdvanced) {
                        null
                    } else {
                        plan.copy(cursorIndex = nextCursorIndex.coerceAtLeast(0))
                    }
                }

                // 手动控制只认用户手动指令，不自动推进；BY_ROUNDS 通过 settleSlidingByRounds 专用方法结算。
                else -> null
            }

            else -> null
        }
    }

    /** 滑窗「遍数（BY_ROUNDS）」手动补听结算结果 */
    data class SlidingByRoundsSettlement(
        val cursorIndex: Int,
        val positionMs: Long,
        val runtime: SlidingRoundsRuntime
    )

    /**
     * 滑窗 BY_ROUNDS 的手动补听结算：
     * - 未达到有效完成门槛（如 10 秒试听）返回 null，绝不推进遍数或覆写断点；
     * - resumeEnabled == false 时仅在完整播完一整遍（isFullRoundCompletion）时才结算遍数/推进窗口，且窗内进度归零；
     * - 达到有效门槛且开启续播后，按当前播放单元锚点与末尾 3 秒容错结算 (cursorIndex, positionMs, runtime)。
     */
    fun settleSlidingByRounds(
        activeSlotId: Long?,
        isManualSession: Boolean,
        effective: Boolean,
        mark: SlidingRoundUnitMark?,
        positionMs: Long,
        durationMs: Long,
        completedUnit: Boolean,
        resumeEnabled: Boolean = true
    ): SlidingByRoundsSettlement? {
        if (activeSlotId == null || !isManualSession || !effective || mark == null) return null
        if (!resumeEnabled) {
            return if (completedUnit && SlidingRoundsEngine.isFullRoundCompletion(mark)) {
                SlidingByRoundsSettlement(
                    cursorIndex = mark.nextCursorIndex,
                    positionMs = 0L,
                    runtime = SlidingRoundsRuntime(
                        v = 2,
                        currentRound = mark.nextRound,
                        trackIndexInWindow = 0,
                        windowCursorIndex = mark.nextCursorIndex
                    )
                )
            } else {
                null
            }
        }
        val safePos = positionMs.coerceAtLeast(0L)
        val nearEnd = completedUnit || (durationMs > 0L && (durationMs - safePos) <= SeqResumeState.TAIL_TOLERANCE_MS)
        return if (nearEnd) {
            SlidingByRoundsSettlement(
                cursorIndex = mark.nextCursorIndex,
                positionMs = 0L,
                runtime = SlidingRoundsRuntime(
                    v = 2,
                    currentRound = mark.nextRound,
                    trackIndexInWindow = mark.nextTrackIndexInWindow,
                    windowCursorIndex = mark.nextCursorIndex
                )
            )
        } else {
            SlidingByRoundsSettlement(
                cursorIndex = mark.cursorIndex,
                positionMs = safePos,
                runtime = SlidingRoundsRuntime(
                    v = 2,
                    currentRound = mark.currentRound,
                    trackIndexInWindow = mark.trackIndexInWindow,
                    windowCursorIndex = mark.cursorIndex
                )
            )
        }
    }
}
