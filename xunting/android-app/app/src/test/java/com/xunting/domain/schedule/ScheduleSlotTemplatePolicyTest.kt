package com.xunting.domain.schedule

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 空白页排课样板与空状态分流策略单测（纯 JVM）。
 */
class ScheduleSlotTemplatePolicyTest {

    @Test
    fun `presets contain three valid family listening templates in expected order`() {
        val presets = ScheduleSlotTemplatePolicy.PRESETS
        assertEquals(3, presets.size)
        assertEquals(
            listOf("早起磨耳朵", "放学熏听", "睡前故事"),
            presets.map { it.name }
        )
        assertEquals(
            listOf("07:15 - 07:45", "17:30 - 18:10", "20:30 - 21:00"),
            presets.map { it.timeRangeText }
        )
        presets.forEach { tpl ->
            assertTrue("样板应合法: $tpl", ScheduleSlotTemplatePolicy.isValidTemplate(tpl))
        }
    }

    @Test
    fun `template validation rejects invalid times, reversed ranges, and blank names`() {
        assertNull(ScheduleSlotTemplatePolicy.parseMinutesOfDay("24:00"))
        assertNull(ScheduleSlotTemplatePolicy.parseMinutesOfDay("7:15"))
        assertEquals(7 * 60 + 15, ScheduleSlotTemplatePolicy.parseMinutesOfDay("07:15"))

        val valid = ScheduleSlotTemplatePolicy.PRESETS.first()
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(name = "  ")))
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(name = "一二三四五六七八九十一二三四五六七")))
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(subtitle = "")))
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(startTime = "08:00", endTime = "07:30")))
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(startTime = "08:00", endTime = "08:00")))
        assertFalse(ScheduleSlotTemplatePolicy.isValidTemplate(valid.copy(startTime = "99:00")))
    }

    @Test
    fun `empty guide mode shows templates only when all modes are empty`() {
        assertEquals(
            ScheduleEmptyGuideMode.SHOW_TEMPLATES,
            ScheduleSlotTemplatePolicy.resolveEmptyGuideMode(
                currentModeSlotCount = 0,
                totalSlotCountAcrossAllModes = 0
            )
        )
        assertEquals(
            ScheduleEmptyGuideMode.SHOW_COPY_FROM_OTHER,
            ScheduleSlotTemplatePolicy.resolveEmptyGuideMode(
                currentModeSlotCount = 0,
                totalSlotCountAcrossAllModes = 2
            )
        )
        assertEquals(
            ScheduleEmptyGuideMode.NONE,
            ScheduleSlotTemplatePolicy.resolveEmptyGuideMode(
                currentModeSlotCount = 1,
                totalSlotCountAcrossAllModes = 2
            )
        )
    }

    @Test
    fun `home template guide shows only when no slots exist and schedule is not paused`() {
        assertTrue(ScheduleSlotTemplatePolicy.shouldShowHomeTemplateGuide(0, schedulePaused = false))
        assertFalse(ScheduleSlotTemplatePolicy.shouldShowHomeTemplateGuide(0, schedulePaused = true))
        assertFalse(ScheduleSlotTemplatePolicy.shouldShowHomeTemplateGuide(1, schedulePaused = false))
        assertFalse(ScheduleSlotTemplatePolicy.shouldShowHomeTemplateGuide(3, schedulePaused = true))
    }
}
