package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime

/**
 * 下一场预告与播放计划 Hero 共用倒计时格式化器单测（对齐 Web v230 口径）。
 */
class ScheduleCountdownFormatterTest {

    private val baseNow = LocalDateTime.of(2026, 12, 24, 22, 16, 0)

    @Test
    fun `formatCountdownDuration covers seconds minutes hours and days`() {
        assertEquals("", ScheduleCountdownFormatter.formatCountdownDuration(0))
        assertEquals("", ScheduleCountdownFormatter.formatCountdownDuration(-5))
        assertEquals("即将开始", ScheduleCountdownFormatter.formatCountdownDuration(1))
        assertEquals("即将开始", ScheduleCountdownFormatter.formatCountdownDuration(59))
        assertEquals("1分钟", ScheduleCountdownFormatter.formatCountdownDuration(60))
        assertEquals("45分钟", ScheduleCountdownFormatter.formatCountdownDuration(45 * 60L))
        assertEquals("2小时", ScheduleCountdownFormatter.formatCountdownDuration(2 * 3600L))
        assertEquals("8小时54分", ScheduleCountdownFormatter.formatCountdownDuration((8 * 60L + 54L) * 60L))
        assertEquals("1天", ScheduleCountdownFormatter.formatCountdownDuration(24 * 3600L))
        assertEquals("2天3小时", ScheduleCountdownFormatter.formatCountdownDuration((51 * 3600L) + 120L))
    }

    @Test
    fun `dayPrefix follows calendar day offsets`() {
        assertEquals("", ScheduleCountdownFormatter.dayPrefix(baseNow.plusMinutes(30), baseNow))
        assertEquals("明天", ScheduleCountdownFormatter.dayPrefix(LocalDateTime.of(2026, 12, 25, 7, 10), baseNow))
        assertEquals("后天", ScheduleCountdownFormatter.dayPrefix(LocalDateTime.of(2026, 12, 26, 7, 10), baseNow))
        assertEquals("12-27", ScheduleCountdownFormatter.dayPrefix(LocalDateTime.of(2026, 12, 27, 7, 10), baseNow))
    }

    @Test
    fun `playerNext texts combine day prefix time slot name and countdown`() {
        val tomorrow = LocalDateTime.of(2026, 12, 25, 7, 10)
        assertEquals("明天 07:10", ScheduleCountdownFormatter.playerNextTimeText(tomorrow, baseNow))
        assertEquals(
            "早起·大宝 · 还有 8小时54分",
            ScheduleCountdownFormatter.playerNextSummaryText("早起·大宝", tomorrow, baseNow)
        )

        val sameDay = LocalDateTime.of(2026, 12, 24, 23, 30)
        assertEquals("23:30", ScheduleCountdownFormatter.playerNextTimeText(sameDay, baseNow))
        assertEquals(
            "睡前 · 还有 1小时14分",
            ScheduleCountdownFormatter.playerNextSummaryText("睡前", sameDay, baseNow)
        )

        val soon = baseNow.plusSeconds(30)
        assertEquals(
            "午休 · 即将开始",
            ScheduleCountdownFormatter.playerNextSummaryText("午休", soon, baseNow)
        )
    }

    @Test
    fun `scheduleHeroSubText handles paused empty sameDay and crossDay`() {
        assertEquals("手动点播不受影响", ScheduleCountdownFormatter.scheduleHeroSubText(true, baseNow.plusHours(2), baseNow))
        assertEquals("暂无下一场排期", ScheduleCountdownFormatter.scheduleHeroSubText(false, null, baseNow))
        assertEquals(
            "还有 1小时14分",
            ScheduleCountdownFormatter.scheduleHeroSubText(false, LocalDateTime.of(2026, 12, 24, 23, 30), baseNow)
        )
        assertEquals(
            "即将开始",
            ScheduleCountdownFormatter.scheduleHeroSubText(false, baseNow.plusSeconds(40), baseNow)
        )
        assertEquals(
            "明天 · 还有 8小时54分",
            ScheduleCountdownFormatter.scheduleHeroSubText(false, LocalDateTime.of(2026, 12, 25, 7, 10), baseNow)
        )
    }

    @Test
    fun `validOfflineBadge requires positive denominator`() {
        assertNull(ScheduleCountdownFormatter.validOfflineBadge(null))
        assertNull(ScheduleCountdownFormatter.validOfflineBadge(""))
        assertNull(ScheduleCountdownFormatter.validOfflineBadge("0/0"))
        assertNull(ScheduleCountdownFormatter.validOfflineBadge("abc"))
        assertEquals("3/5", ScheduleCountdownFormatter.validOfflineBadge("3/5"))
        assertEquals("0/4", ScheduleCountdownFormatter.validOfflineBadge(" 0/4 "))
    }
}
