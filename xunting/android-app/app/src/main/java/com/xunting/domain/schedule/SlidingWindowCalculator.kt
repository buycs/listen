package com.xunting.domain.schedule

/**
 * 滑动窗口切片、推进与新旧曲展开（SPEC 2.3 / 7.5）。
 */
data class WindowSliceResult(
    val startIndex: Int,
    val endExclusive: Int,
    val count: Int,
    val nextCursorIndex: Int,
    val isAtEnd: Boolean
)

object SlidingWindowCalculator {

    /**
     * 尾部余数铁律：不回绕第 1 集、不向前倒补凑数、触底原地停留。
     */
    fun calculateWindow(
        totalTracks: Int,
        windowSize: Int,
        stepSize: Int,
        cursorIndex: Int
    ): WindowSliceResult? {
        if (totalTracks <= 0) return null
        val window = windowSize.coerceAtLeast(1)
        val step = stepSize.coerceAtLeast(1)
        val start = cursorIndex.coerceIn(0, totalTracks - 1)
        val endExclusive = minOf(start + window, totalTracks)
        val isAtEnd = start + window >= totalTracks
        val nextCursor = if (isAtEnd) start else minOf(start + step, totalTracks - 1)
        return WindowSliceResult(
            startIndex = start,
            endExclusive = endExclusive,
            count = endExclusive - start,
            nextCursorIndex = nextCursor,
            isAtEnd = isAtEnd
        )
    }

    /**
     * 新旧曲展开：首轮全按新曲；其余轮次中，落在上一窗口范围内的曲目按旧曲遍数，其余按新曲。
     * 严禁引入切片之外的曲目。
     */
    fun expandWindowTracks(
        sliceIndices: List<Int>,
        startIndex: Int,
        stepSize: Int,
        windowSize: Int,
        oldTrackRepeat: Int,
        newTrackRepeat: Int
    ): List<Int> {
        if (sliceIndices.isEmpty()) return emptyList()
        val oldRep = oldTrackRepeat.coerceAtLeast(1)
        val newRep = newTrackRepeat.coerceAtLeast(1)
        val step = stepSize.coerceAtLeast(1)
        val window = windowSize.coerceAtLeast(1)

        // 本轮与上一轮没有重叠（首轮，或步进不小于窗口）：全部按新曲展开
        if (startIndex <= 0 || step >= window) {
            val result = ArrayList<Int>(sliceIndices.size * newRep)
            sliceIndices.forEach { index -> repeat(newRep) { result.add(index) } }
            return result
        }

        if (oldRep == 1 && newRep == 1) return sliceIndices

        val prevEndExclusive = maxOf(0, startIndex - step) + window
        val result = ArrayList<Int>(sliceIndices.size)
        sliceIndices.forEach { index ->
            val repeat = if (index < prevEndExclusive) oldRep else newRep
            repeat(repeat) { result.add(index) }
        }
        return result
    }

    data class DailyAdvanceResult(
        val cursorIndex: Int,
        val windowPlayedDays: Int,
        val lastPlayedDate: String?
    )

    /**
     * 滑动窗口按实际播放日推进（advanceEveryNDays）：
     * - 同一天第 2 场及以后：不增加天数、不推进；
     * - 首次播放（lastPlayedDate == null）：不推进，记 1 天；
     * - 跨到新的播放日且未满 N 天：天数 +1，不推进；
     * - 已满 N 天：按尾部余数规则推进 1 步，天数重置为 1。
     * 暂停期间不产生播放日，因此恢复后最多只推进 1 步，不会按自然日多跳。
     */
    fun advanceOnPlayDay(
        totalTracks: Int,
        windowSize: Int,
        stepSize: Int,
        cursorIndex: Int,
        lastPlayedDate: String?,
        today: String,
        windowPlayedDays: Int,
        advanceEveryNDays: Int
    ): DailyAdvanceResult {
        val everyNDays = advanceEveryNDays.coerceAtLeast(1)
        if (lastPlayedDate == today) {
            return DailyAdvanceResult(cursorIndex, windowPlayedDays.coerceAtLeast(1), today)
        }
        if (lastPlayedDate == null) {
            return DailyAdvanceResult(cursorIndex, 1, today)
        }
        val played = windowPlayedDays.coerceAtLeast(1)
        if (played < everyNDays) {
            return DailyAdvanceResult(cursorIndex, played + 1, today)
        }
        val slice = calculateWindow(totalTracks, windowSize, stepSize, cursorIndex)
        val nextCursor = slice?.nextCursorIndex ?: cursorIndex
        return DailyAdvanceResult(nextCursor, 1, today)
    }

    /**
     * 跨日虚拟预览：DAILY 且上个播放日早于今天、已满 N 天时，内存中预推进 1 步，不改数据库。
     * 返回 (预览游标, 是否真正换窗)：
     * - 触底（start + window >= total）时引擎原地停留，游标不变且 pending=false，卡片/预览不得显示"前移"或"跨日待推进"；
     * - 与 advanceOnPlayDay 共用 calculateWindow.nextCursorIndex，保证预览与实际编译同口径。
     */
    fun previewNextStart(
        totalTracks: Int,
        windowSize: Int,
        stepSize: Int,
        cursorIndex: Int,
        windowAdvance: String,
        lastPlayedDate: String?,
        today: String,
        windowPlayedDays: Int = 1,
        advanceEveryNDays: Int = 1
    ): Pair<Int, Boolean> {
        if (windowAdvance != com.xunting.data.db.WindowAdvance.DAILY) return cursorIndex to false
        if (lastPlayedDate.isNullOrBlank() || lastPlayedDate >= today) return cursorIndex to false
        // 与 advanceOnPlayDay 保持一致：已累计天数达到 N 才在新播放日推进
        val playedDays = windowPlayedDays.coerceAtLeast(1)
        if (playedDays < advanceEveryNDays.coerceAtLeast(1)) return cursorIndex to false
        val slice = calculateWindow(totalTracks, windowSize, stepSize, cursorIndex) ?: return cursorIndex to false
        val nextCursor = slice.nextCursorIndex
        return nextCursor to (nextCursor != slice.startIndex)
    }
}
