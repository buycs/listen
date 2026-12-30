package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 首页顶栏状态副标精简规则单元测试。
 */
class HomeTopBarStatusTest {

    @Test
    fun `全部状态分支返回预期精简文案且不超过 3 个字`() {
        val paused = resolveHomeTopBarStatusSubtitle(
            schedulePaused = true,
            isLongHoliday = false,
            hasTodayMode = true
        )
        assertEquals("暂停中", paused)
        assertTrue(paused.length <= 3)

        val pausedOverridesHoliday = resolveHomeTopBarStatusSubtitle(
            schedulePaused = true,
            isLongHoliday = true,
            hasTodayMode = false
        )
        assertEquals("暂停中", pausedOverridesHoliday)
        assertTrue(pausedOverridesHoliday.length <= 3)

        val holiday = resolveHomeTopBarStatusSubtitle(
            schedulePaused = false,
            isLongHoliday = true,
            hasTodayMode = false
        )
        assertEquals("假期中", holiday)
        assertTrue(holiday.length <= 3)

        val scheduled = resolveHomeTopBarStatusSubtitle(
            schedulePaused = false,
            isLongHoliday = false,
            hasTodayMode = true
        )
        assertEquals("排课中", scheduled)
        assertTrue(scheduled.length <= 3)

        val idle = resolveHomeTopBarStatusSubtitle(
            schedulePaused = false,
            isLongHoliday = false,
            hasTodayMode = false
        )
        assertEquals("无排课", idle)
        assertTrue(idle.length <= 3)
    }
}
