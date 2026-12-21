package com.xunting.domain.schedule

/** SEQ_RESUME 断点刷盘时机 */
enum class SeqResumeFlushReason {
    HEARTBEAT,
    TRANSITION,
    PAUSE,
    DESTROY
}

/**
 * 顺序续播断点的落库与接续（SPEC 2.5）。
 */
object SeqResumeState {

    /** 单集末尾 3 秒容错：接近结尾视为本集播完，直接落到下一集开头 */
    const val TAIL_TOLERANCE_MS = 3_000L

    /**
     * 切歌即落库：新媒体项已开始，断点固定为新集开头，不能再走末尾容错。
     */
    fun resolveTransitionState(currentIndex: Int, totalTracks: Int): Pair<Int, Long> {
        if (totalTracks <= 0) return 0 to 0L
        return currentIndex.coerceIn(0, totalTracks - 1) to 0L
    }

    /** 按刷盘原因选择断点算法：切歌强制新集开头，其余保留末尾 3 秒容错（自然播完即使 durationMs<=0 也强制推进/归零）。 */
    fun resolveForFlush(
        reason: SeqResumeFlushReason,
        currentIndex: Int,
        currentPosMs: Long,
        durationMs: Long,
        totalTracks: Int,
        completedUnit: Boolean = false
    ): Pair<Int, Long> = when (reason) {
        SeqResumeFlushReason.TRANSITION -> resolveTransitionState(currentIndex, totalTracks)
        else -> resolveResumeStateToSave(currentIndex, currentPosMs, durationMs, totalTracks, completedUnit)
    }

    /**
     * 计算应落库的 (index, positionMs)。
     * - 自然播完（completedUnit = true）或剩余 <= 3 秒：切到下一集开头；最后一集则归零到 (0, 0)
     * - 其余情况：原样保存
     */
    fun resolveResumeStateToSave(
        currentIndex: Int,
        currentPosMs: Long,
        durationMs: Long,
        totalTracks: Int,
        completedUnit: Boolean = false
    ): Pair<Int, Long> {
        if (totalTracks <= 0) return 0 to 0L
        val safeIndex = currentIndex.coerceIn(0, totalTracks - 1)
        val safePos = currentPosMs.coerceAtLeast(0L)
        val isNearEnd = completedUnit || (durationMs > 0L && (durationMs - safePos) <= TAIL_TOLERANCE_MS)
        return if (isNearEnd) {
            val nextIndex = if (safeIndex + 1 >= totalTracks) 0 else safeIndex + 1
            nextIndex to 0L
        } else {
            safeIndex to safePos
        }
    }

    /**
     * 起播状态：在本曲内按 rewindMs 回退（默认 3 秒，支持计划级 3~600 秒），
     * 钳制在 0ms 绝不跨曲回退到上一首；目录为空时返回 (0, 0)，越界钳制到末尾。
     */
    fun resolveStartState(
        cursorIndex: Int,
        positionMs: Long,
        totalTracks: Int,
        rewindMs: Long = TAIL_TOLERANCE_MS
    ): Pair<Int, Long> {
        if (totalTracks <= 0) return 0 to 0L
        val index = cursorIndex.coerceIn(0, totalTracks - 1)
        val safeRewind = rewindMs.coerceAtLeast(0L)
        val position = (positionMs.coerceAtLeast(0L) - safeRewind).coerceAtLeast(0L)
        return index to position
    }
}
