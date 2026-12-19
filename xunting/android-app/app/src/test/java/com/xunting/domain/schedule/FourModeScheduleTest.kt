package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test
import java.time.LocalDateTime
import java.time.ZoneId

class FourModeScheduleTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun slot(
        id: Long,
        time: String,
        mode: ScheduleMode,
        enabled: Boolean = true
    ) = ScheduleSlotEntity(id = id, mode = mode, startTime = time, label = "", enabled = enabled)

    private fun configs(
        school: Int = 0b0011111,
        rest: Int = 0b1100000,
        custom: Int = 0,
        longHoliday: Int = 0b1111111
    ) = mapOf(
        ScheduleMode.SCHOOL_DAY to school,
        ScheduleMode.REST_DAY to rest,
        ScheduleMode.CUSTOM to custom,
        ScheduleMode.LONG_HOLIDAY to longHoliday
    )

    // 1. 三方星期互斥自动迁移
    @Test
    fun `checking wednesday in custom removes wednesday from school day`() {
        val start = configs(school = 0b0011111, rest = 0b1100000, custom = 0)
        val wednesdayBit = 1 shl 2
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.CUSTOM,
            wednesdayBit,
            start
        )
        assertEquals(wednesdayBit, updated[ScheduleMode.CUSTOM])
        assertEquals(0b0011011, updated[ScheduleMode.SCHOOL_DAY])
        assertEquals(0b1100000, updated[ScheduleMode.REST_DAY])
        assertEquals(
            ScheduleMode.CUSTOM,
            ScheduleModeResolver.resolveModeForDay(ScheduleControlState(), updated, wednesdayBit, 0L)
        )
    }

    @Test
    fun `checking wednesday in rest day removes wednesday from custom`() {
        val wednesdayBit = 1 shl 2
        val start = configs(
            school = 0b0011011,
            rest = 0b1100000,
            custom = wednesdayBit
        )
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.REST_DAY,
            0b1100000 or wednesdayBit,
            start
        )
        assertEquals(0, updated[ScheduleMode.CUSTOM])
        assertEquals(0b1100100, updated[ScheduleMode.REST_DAY])
        assertEquals(0b0011011, updated[ScheduleMode.SCHOOL_DAY])
        assertEquals(
            ScheduleMode.REST_DAY,
            ScheduleModeResolver.resolveModeForDay(ScheduleControlState(), updated, wednesdayBit, 0L)
        )
    }

    @Test
    fun `checking wednesday in school day clears both rest and custom`() {
        val wednesdayBit = 1 shl 2
        val start = configs(
            school = 0b0011011,
            rest = 0b1100000 or wednesdayBit,
            custom = wednesdayBit
        )
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.SCHOOL_DAY,
            0b0011011 or wednesdayBit,
            start
        )
        assertEquals(0, (updated[ScheduleMode.REST_DAY] ?: 0) and wednesdayBit)
        assertEquals(0, (updated[ScheduleMode.CUSTOM] ?: 0) and wednesdayBit)
        assertEquals(wednesdayBit, (updated[ScheduleMode.SCHOOL_DAY] ?: 0) and wednesdayBit)
    }

    @Test
    fun `unchecking a weekday is allowed to form an unassigned day`() {
        val start = configs(school = 0b0011111, rest = 0b1100000, custom = 0)
        // 取消上学日周一，周一在三方中均未勾选
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.SCHOOL_DAY,
            0b0011110,
            start
        )
        assertNull(
            ScheduleModeResolver.resolveModeForDay(ScheduleControlState(), updated, 1 shl 0, 0L)
        )
        // 周四仍归属上学日
        assertEquals(
            ScheduleMode.SCHOOL_DAY,
            ScheduleModeResolver.resolveModeForDay(ScheduleControlState(), updated, 1 shl 3, 0L)
        )
    }

    // 2. 长假期对自定义模式的覆盖与恢复
    @Test
    fun `long holiday takes over custom wednesday and restores after closing`() {
        // 长假期掩码故意只勾周一，验证开启时仍整周完全接管
        val configs = configs(
            school = 0b0011011,
            rest = 0b1100000,
            custom = 1 shl 2,
            longHoliday = 0b0000001
        )
        val slotsByMode = mapOf(
            ScheduleMode.SCHOOL_DAY to listOf(slot(1, "07:00", ScheduleMode.SCHOOL_DAY)),
            ScheduleMode.CUSTOM to listOf(slot(2, "19:00", ScheduleMode.CUSTOM)),
            ScheduleMode.LONG_HOLIDAY to listOf(slot(3, "09:00", ScheduleMode.LONG_HOLIDAY))
        )
        val provider: (ScheduleMode) -> List<ScheduleSlotEntity> = { slotsByMode[it].orEmpty() }
        // 2026-12-16 周三 18:00
        val wednesdayEvening = LocalDateTime.of(2026, 12, 16, 18, 0)

        // 长假期关闭：周三命中 CUSTOM 19:00
        val before = ScheduleModeResolver.findNextTrigger(
            now = wednesdayEvening,
            control = ScheduleControlState(isLongHoliday = false),
            configs = configs,
            slotsProvider = provider,
            zone = zone
        )!!
        assertEquals(ScheduleMode.CUSTOM, before.slot.mode)
        assertEquals(LocalDateTime.of(2026, 12, 16, 19, 0), before.triggerAt)

        // 长假期开启：周三整周被 LONG_HOLIDAY 接管，下一场为周四 09:00
        val holidayControl = ScheduleControlState(isLongHoliday = true)
        assertEquals(
            ScheduleMode.LONG_HOLIDAY,
            ScheduleModeResolver.resolveModeForDay(holidayControl, configs, 1 shl 2, 0L)
        )
        val during = ScheduleModeResolver.findNextTrigger(
            now = wednesdayEvening,
            control = holidayControl,
            configs = configs,
            slotsProvider = provider,
            zone = zone
        )!!
        assertEquals(ScheduleMode.LONG_HOLIDAY, during.slot.mode)
        assertEquals(LocalDateTime.of(2026, 12, 17, 9, 0), during.triggerAt)

        // 长假期关闭后：周三自动恢复 CUSTOM 19:00
        val after = ScheduleModeResolver.findNextTrigger(
            now = wednesdayEvening,
            control = ScheduleControlState(isLongHoliday = false),
            configs = configs,
            slotsProvider = provider,
            zone = zone
        )!!
        assertEquals(ScheduleMode.CUSTOM, after.slot.mode)
        assertEquals(LocalDateTime.of(2026, 12, 16, 19, 0), after.triggerAt)
    }

    @Test
    fun `unassigned day has no schedule and next search skips to next valid day`() {
        val configs = configs(
            school = 1 shl 0, // 周一
            rest = 0,
            custom = 1 shl 2 // 周三
        )
        val slotsByMode = mapOf(
            ScheduleMode.SCHOOL_DAY to listOf(slot(1, "07:00", ScheduleMode.SCHOOL_DAY)),
            ScheduleMode.CUSTOM to listOf(slot(2, "19:00", ScheduleMode.CUSTOM))
        )
        val provider: (ScheduleMode) -> List<ScheduleSlotEntity> = { slotsByMode[it].orEmpty() }
        // 2026-12-17 周四 10:00：三方均未勾选周四/周五/周六/周日
        val thursday = LocalDateTime.of(2026, 12, 17, 10, 0)
        assertNull(
            ScheduleModeResolver.resolveModeForDay(
                ScheduleControlState(),
                configs,
                1 shl 3,
                0L
            )
        )
        val next = ScheduleModeResolver.findNextTrigger(
            now = thursday,
            control = ScheduleControlState(),
            configs = configs,
            slotsProvider = provider,
            zone = zone
        )!!
        // 跳过周五~周日无排课日，命中下周一 07:00 上学日
        assertEquals(ScheduleMode.SCHOOL_DAY, next.slot.mode)
        assertEquals(LocalDateTime.of(2026, 12, 21, 7, 0), next.triggerAt)
    }
}
