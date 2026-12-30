package com.xunting.domain.schedule

import com.xunting.data.db.WindowAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SlidingWindowCalculatorTest {

    // 第 1 组：尾部余数 —— 不回绕、不倒补、原地停留
    @Test
    fun `tail remainder stays at the end without wrapping`() {
        val result = SlidingWindowCalculator.calculateWindow(
            totalTracks = 10,
            windowSize = 3,
            stepSize = 2,
            cursorIndex = 8
        )!!
        assertEquals(8, result.startIndex)
        assertEquals(10, result.endExclusive)
        assertEquals(2, result.count)
        assertEquals(8, result.nextCursorIndex)
        assertTrue(result.isAtEnd)
    }

    // 第 2 组：游标越界夹紧
    @Test
    fun `cursor beyond total is clamped to the last track`() {
        val result = SlidingWindowCalculator.calculateWindow(
            totalTracks = 5,
            windowSize = 3,
            stepSize = 2,
            cursorIndex = 15
        )!!
        assertEquals(4, result.startIndex)
        assertEquals(5, result.endExclusive)
        assertEquals(1, result.count)
        assertTrue(result.isAtEnd)
    }

    @Test
    fun `normal window advances by step size`() {
        val result = SlidingWindowCalculator.calculateWindow(
            totalTracks = 20,
            windowSize = 3,
            stepSize = 1,
            cursorIndex = 0
        )!!
        assertEquals(0, result.startIndex)
        assertEquals(3, result.count)
        assertEquals(1, result.nextCursorIndex)
        assertFalse(result.isAtEnd)
    }

    @Test
    fun `empty folder returns null`() {
        assertNull(SlidingWindowCalculator.calculateWindow(0, 3, 1, 0))
    }

    // 第 4 组：新旧曲展开
    @Test
    fun `first round expands every track with new repeat`() {
        val expanded = SlidingWindowCalculator.expandWindowTracks(
            sliceIndices = listOf(0, 1, 2),
            startIndex = 0,
            stepSize = 2,
            windowSize = 3,
            oldTrackRepeat = 1,
            newTrackRepeat = 2
        )
        assertEquals(listOf(0, 0, 1, 1, 2, 2), expanded)
    }

    @Test
    fun `step equal to window treats every track as new`() {
        val expanded = SlidingWindowCalculator.expandWindowTracks(
            sliceIndices = listOf(4, 5),
            startIndex = 4,
            stepSize = 2,
            windowSize = 2,
            oldTrackRepeat = 5,
            newTrackRepeat = 2
        )
        assertEquals(listOf(4, 4, 5, 5), expanded)
    }

    @Test
    fun `step larger than window skips old classification`() {
        val expanded = SlidingWindowCalculator.expandWindowTracks(
            sliceIndices = listOf(6, 7),
            startIndex = 6,
            stepSize = 4,
            windowSize = 2,
            oldTrackRepeat = 5,
            newTrackRepeat = 3
        )
        assertEquals(listOf(6, 6, 6, 7, 7, 7), expanded)
    }

    @Test
    fun `tail window marks only the new part with new repeat`() {
        // N=10, W=3, S=2, c=8, old=1, new=2 → 切片 [8,9]，仅第 9 集按新曲
        val expanded = SlidingWindowCalculator.expandWindowTracks(
            sliceIndices = listOf(8, 9),
            startIndex = 8,
            stepSize = 2,
            windowSize = 3,
            oldTrackRepeat = 1,
            newTrackRepeat = 2
        )
        assertEquals(listOf(8, 9, 9), expanded)
    }

    @Test
    fun `equal repeats keep the raw slice`() {
        val slice = listOf(8, 9)
        assertEquals(
            slice,
            SlidingWindowCalculator.expandWindowTracks(slice, 8, 2, 3, 1, 1)
        )
    }

    // 第 3 组：DAILY 推进与防误推
    @Test
    fun `daily advance happens only once per day`() {
        val today = "2026-12-12"
        val (sameDayCursor, sameDayPending) = SlidingWindowCalculator.previewNextStart(
            totalTracks = 10, windowSize = 3, stepSize = 2, cursorIndex = 0,
            windowAdvance = WindowAdvance.DAILY, lastPlayedDate = today, today = today
        )
        assertEquals(0, sameDayCursor)
        assertFalse(sameDayPending)

        val (nextDayCursor, nextDayPending) = SlidingWindowCalculator.previewNextStart(
            totalTracks = 10, windowSize = 3, stepSize = 2, cursorIndex = 0,
            windowAdvance = WindowAdvance.DAILY, lastPlayedDate = "2026-12-11", today = today
        )
        assertEquals(2, nextDayCursor)
        assertTrue(nextDayPending)
    }

    @Test
    fun `manual change clears stamp so next session does not advance again`() {
        val today = "2026-12-12"
        // 手动改起始集数后 lastPlayedDate 被清空（null），当天下一场不再推进
        val (cursor, pending) = SlidingWindowCalculator.previewNextStart(
            totalTracks = 10, windowSize = 3, stepSize = 2, cursorIndex = 4,
            windowAdvance = WindowAdvance.DAILY, lastPlayedDate = null, today = today
        )
        assertEquals(4, cursor)
        assertFalse(pending)
    }

    @Test
    fun `per trigger and manual modes never auto advance on date change`() {
        val (perTrigger, p1) = SlidingWindowCalculator.previewNextStart(
            10, 3, 2, 0, WindowAdvance.PER_TRIGGER, "2026-12-01", "2026-12-12"
        )
        assertEquals(0, perTrigger)
        assertFalse(p1)

        val (manual, p2) = SlidingWindowCalculator.previewNextStart(
            10, 3, 2, 0, WindowAdvance.MANUAL, "2026-12-01", "2026-12-12"
        )
        assertEquals(0, manual)
        assertFalse(p2)
    }
    // 第 5 组：每 N 个播放日推进（暂停冻结）
    @Test
    fun `advance every two play days waits then advances once`() {
        var cursor = 0
        var playedDays = 0
        var lastPlayedDate: String? = null

        fun play(day: String) {
            val result = SlidingWindowCalculator.advanceOnPlayDay(
                totalTracks = 10,
                windowSize = 3,
                stepSize = 1,
                cursorIndex = cursor,
                lastPlayedDate = lastPlayedDate,
                today = day,
                windowPlayedDays = playedDays,
                advanceEveryNDays = 2
            )
            cursor = result.cursorIndex
            playedDays = result.windowPlayedDays
            lastPlayedDate = result.lastPlayedDate
        }

        play("2026-12-01")
        assertEquals(0, cursor)
        assertEquals(1, playedDays)

        play("2026-12-01")
        assertEquals(0, cursor)
        assertEquals(1, playedDays)

        play("2026-12-02")
        assertEquals(0, cursor)
        assertEquals(2, playedDays)

        play("2026-12-02")
        assertEquals(0, cursor)
        assertEquals(2, playedDays)

        // 中间暂停 5 天，Day 8 恢复：只推进 1 步，不按日历多跳
        play("2026-12-08")
        assertEquals(1, cursor)
        assertEquals(1, playedDays)
    }

    @Test
    fun `manual reset starts a fresh window count`() {
        val result = SlidingWindowCalculator.advanceOnPlayDay(
            totalTracks = 10,
            windowSize = 3,
            stepSize = 1,
            cursorIndex = 5,
            lastPlayedDate = null,
            today = "2026-12-10",
            windowPlayedDays = 0,
            advanceEveryNDays = 2
        )
        assertEquals(5, result.cursorIndex)
        assertEquals(1, result.windowPlayedDays)
    }

    @Test
    fun `advance every day degenerates to the previous behavior`() {
        val day1 = SlidingWindowCalculator.advanceOnPlayDay(
            totalTracks = 10,
            windowSize = 3,
            stepSize = 1,
            cursorIndex = 0,
            lastPlayedDate = null,
            today = "2026-12-01",
            windowPlayedDays = 0,
            advanceEveryNDays = 1
        )
        assertEquals(0, day1.cursorIndex)
        assertEquals(1, day1.windowPlayedDays)

        val day2 = SlidingWindowCalculator.advanceOnPlayDay(
            totalTracks = 10,
            windowSize = 3,
            stepSize = 1,
            cursorIndex = day1.cursorIndex,
            lastPlayedDate = day1.lastPlayedDate,
            today = "2026-12-02",
            windowPlayedDays = day1.windowPlayedDays,
            advanceEveryNDays = 1
        )
        assertEquals(1, day2.cursorIndex)
        assertEquals(1, day2.windowPlayedDays)
    }

}
