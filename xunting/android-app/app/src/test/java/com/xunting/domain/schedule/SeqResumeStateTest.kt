package com.xunting.domain.schedule

import org.junit.Assert.assertEquals
import org.junit.Test

class SeqResumeStateTest {

    // 第 6 组：末尾 3 秒容错切下一集
    @Test
    fun `near end moves to the next track start`() {
        assertEquals(4 to 0L, SeqResumeState.resolveResumeStateToSave(3, 5_000L, 8_000L, 6))
    }

    @Test
    fun `near end on the last track wraps to the beginning`() {
        assertEquals(0 to 0L, SeqResumeState.resolveResumeStateToSave(5, 59_500L, 60_000L, 6))
    }

    @Test
    fun `far from end keeps exact position`() {
        assertEquals(3 to 5_000L, SeqResumeState.resolveResumeStateToSave(3, 5_000L, 60_000L, 6))
    }

    @Test
    fun `empty folder never touches the stored progress`() {
        assertEquals(0 to 0L, SeqResumeState.resolveResumeStateToSave(3, 5_000L, 60_000L, 0))
    }

    @Test
    fun `start position rewinds three seconds without going negative`() {
        assertEquals(2 to 7_000L, SeqResumeState.resolveStartState(2, 10_000L, 6))
        assertEquals(2 to 0L, SeqResumeState.resolveStartState(2, 1_000L, 6))
    }

    @Test
    fun `out of range cursor is clamped on start`() {
        assertEquals(4 to 0L, SeqResumeState.resolveStartState(99, 0L, 5))
        assertEquals(0 to 0L, SeqResumeState.resolveStartState(0, 5_000L, 0))
    }

    @Test
    fun `transition flush always saves the new track start`() {
        assertEquals(
            3 to 0L,
            SeqResumeState.resolveForFlush(
                SeqResumeFlushReason.TRANSITION, 3, 59_900L, 60_000L, 6
            )
        )
    }

    @Test
    fun `pause flush keeps current position`() {
        assertEquals(
            3 to 12_000L,
            SeqResumeState.resolveForFlush(
                SeqResumeFlushReason.PAUSE, 3, 12_000L, 60_000L, 6
            )
        )
    }

    @Test
    fun `destroy flush applies tail tolerance`() {
        assertEquals(
            4 to 0L,
            SeqResumeState.resolveForFlush(
                SeqResumeFlushReason.DESTROY, 3, 59_000L, 60_000L, 6
            )
        )
    }

    @Test
    fun `heartbeat flush keeps exact position away from the end`() {
        assertEquals(
            2 to 15_000L,
            SeqResumeState.resolveForFlush(
                SeqResumeFlushReason.HEARTBEAT, 2, 15_000L, 60_000L, 6
            )
        )
    }

    @Test
    fun `completed unit advances or wraps to zero even when duration is unknown`() {
        // 模拟播放器返回 C.TIME_UNSET (durationMs = 0L)
        assertEquals(
            4 to 0L,
            SeqResumeState.resolveResumeStateToSave(3, 55_000L, 0L, 6, completedUnit = true)
        )
        assertEquals(
            0 to 0L,
            SeqResumeState.resolveResumeStateToSave(5, 55_000L, 0L, 6, completedUnit = true)
        )
        assertEquals(
            0 to 0L,
            SeqResumeState.resolveForFlush(
                SeqResumeFlushReason.HEARTBEAT, 5, 55_000L, 0L, 6, completedUnit = true
            )
        )
    }
}
