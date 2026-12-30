package com.xunting.domain.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EbbinghausProgressTest {

    // 第 5 组：同日多场不重复推进
    @Test
    fun `same day sessions do not advance the learning day`() {
        assertEquals(3, EbbinghausProgress.advanceIfNewDay(3, "2026-12-12", "2026-12-12"))
        assertFalse(EbbinghausProgress.shouldStampToday("2026-12-12", "2026-12-12"))
    }

    @Test
    fun `next day advances exactly one learning day`() {
        assertEquals(4, EbbinghausProgress.advanceIfNewDay(3, "2026-12-11", "2026-12-12"))
        assertTrue(EbbinghausProgress.shouldStampToday("2026-12-11", "2026-12-12"))
    }

    // 暂停 5 天后恢复仍只前进 1 个学习日
    @Test
    fun `pause for several days still advances only once`() {
        assertEquals(4, EbbinghausProgress.advanceIfNewDay(3, "2026-12-07", "2026-12-12"))
    }

    @Test
    fun `first play or manual reset does not advance`() {
        assertEquals(3, EbbinghausProgress.advanceIfNewDay(3, null, "2026-12-12"))
        assertEquals(0, EbbinghausProgress.advanceIfNewDay(0, null, "2026-12-12"))
    }

    @Test
    fun `manual change clears the stamp`() {
        val (day, stamp) = EbbinghausProgress.resetForManualChange(6)
        assertEquals(6, day)
        assertNull(stamp)
    }

    @Test
    fun `clock rollback does not advance day or overwrite newer stamp`() {
        assertEquals(3, EbbinghausProgress.advanceIfNewDay(3, "2026-12-20", "2026-12-12"))
        assertFalse(EbbinghausProgress.shouldStampToday("2026-12-20", "2026-12-12"))
        assertFalse(EbbinghausProgress.isNewDay("2026-12-20", "2026-12-12"))
        assertEquals("2026-12-20", EbbinghausProgress.effectiveStampDate("2026-12-20", "2026-12-12"))
        assertEquals("2026-12-22", EbbinghausProgress.effectiveStampDate("2026-12-20", "2026-12-22"))
    }
}
