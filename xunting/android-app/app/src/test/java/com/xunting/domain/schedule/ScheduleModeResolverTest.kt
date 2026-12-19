package com.xunting.domain.schedule

import com.xunting.data.db.ModeWeekdayConfigEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class ScheduleModeResolverTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    private fun configs(
        school: Int = 0b0011111,
        rest: Int = 0b1100000,
        longHoliday: Int = 0b1111111
    ) = mapOf(
        ScheduleMode.SCHOOL_DAY to school,
        ScheduleMode.REST_DAY to rest,
        ScheduleMode.LONG_HOLIDAY to longHoliday
    )

    private fun slot(time: String, mode: ScheduleMode = ScheduleMode.SCHOOL_DAY, enabled: Boolean = true) =
        ScheduleSlotEntity(id = 1, mode = mode, startTime = time, label = "", enabled = enabled)

    private fun epoch(dateTime: LocalDateTime): Long = dateTime.atZone(zone).toEpochSecond()

    // 第 7 组：三级优先级瀑布
    @Test
    fun `paused suppresses long holiday and normal modes`() {
        val control = ScheduleControlState(isPaused = true, isLongHoliday = true)
        val monday = ScheduleModeResolver.dayOfWeekBit(LocalDate.of(2026, 12, 14))
        assertNull(
            ScheduleModeResolver.resolveModeForDay(control, configs(), monday, epoch(LocalDateTime.of(2026, 12, 14, 9, 0)))
        )
    }

    @Test
    fun `long holiday overrides school and rest`() {
        val control = ScheduleControlState(isLongHoliday = true)
        val monday = ScheduleModeResolver.dayOfWeekBit(LocalDate.of(2026, 12, 14))
        assertEquals(
            ScheduleMode.LONG_HOLIDAY,
            ScheduleModeResolver.resolveModeForDay(control, configs(), monday, epoch(LocalDateTime.of(2026, 12, 14, 9, 0)))
        )
    }

    @Test
    fun `school day wins when masks overlap`() {
        val monday = ScheduleModeResolver.dayOfWeekBit(LocalDate.of(2026, 12, 14))
        assertEquals(
            ScheduleMode.SCHOOL_DAY,
            ScheduleModeResolver.resolveModeForDay(
                ScheduleControlState(), configs(school = 127, rest = 127), monday, 0L
            )
        )
    }

    @Test
    fun `silent day resolves to null`() {
        val monday = ScheduleModeResolver.dayOfWeekBit(LocalDate.of(2026, 12, 14))
        assertNull(
            ScheduleModeResolver.resolveModeForDay(
                ScheduleControlState(), configs(school = 0, rest = 0), monday, 0L
            )
        )
    }

    @Test
    fun `expired pause is treated as running`() {
        val now = epoch(LocalDateTime.of(2026, 12, 14, 9, 0))
        val control = ScheduleControlState(isPaused = true, pausedUntilEpochSec = now - 60)
        val monday = ScheduleModeResolver.dayOfWeekBit(LocalDate.of(2026, 12, 14))
        assertEquals(
            ScheduleMode.SCHOOL_DAY,
            ScheduleModeResolver.resolveModeForDay(control, configs(), monday, now)
        )
        assertFalse(control.clearedIfExpired(now).isPaused)
    }

    // 第 8 组：星期互斥
    @Test
    fun `school saturday clears rest saturday`() {
        val start = configs(school = 0b0011111, rest = 0b1100000)
        val saturdayBit = 1 shl 5
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.SCHOOL_DAY, 0b0011111 or saturdayBit, start
        )
        assertEquals(0b0111111, updated[ScheduleMode.SCHOOL_DAY])
        assertEquals(0b1000000, updated[ScheduleMode.REST_DAY])
    }

    @Test
    fun `rest sunday clears school sunday`() {
        val start = configs(school = 0b0111111, rest = 0b1000000)
        val updated = ScheduleModeResolver.applyWeekdayUpdate(
            ScheduleMode.REST_DAY, 0b1100000, start
        )
        assertEquals(0b0011111, updated[ScheduleMode.SCHOOL_DAY])
        assertEquals(0b1100000, updated[ScheduleMode.REST_DAY])
    }

    @Test
    fun `long holiday weekdays are independent`() {
        val start = configs()
        val updated = ScheduleModeResolver.applyWeekdayUpdate(ScheduleMode.LONG_HOLIDAY, 0b0000001, start)
        assertEquals(0b0011111, updated[ScheduleMode.SCHOOL_DAY])
        assertEquals(0b1100000, updated[ScheduleMode.REST_DAY])
        assertEquals(0b0000001, updated[ScheduleMode.LONG_HOLIDAY])
    }

    // 第 7 组：幂等默认配置（四模式含 CUSTOM 空星期）
    @Test
    fun `default configs are inserted idempotently`() {
        assertEquals(4, ScheduleModeResolver.missingDefaults(emptyList()).size)
        val all = listOf(
            ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
            ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000),
            ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 0),
            ModeWeekdayConfigEntity(ScheduleMode.LONG_HOLIDAY, 0b1111111)
        )
        assertTrue(ScheduleModeResolver.missingDefaults(all).isEmpty())
        val partial = ScheduleModeResolver.missingDefaults(all.take(1))
        assertEquals(3, partial.size)
        assertEquals(
            setOf(ScheduleMode.REST_DAY, ScheduleMode.CUSTOM, ScheduleMode.LONG_HOLIDAY),
            partial.map { it.mode }.toSet()
        )
        // 旧库升级：仅有 3 条旧模式时静默补齐 CUSTOM 空星期，不覆盖原有配置
        val legacy = all.filter { it.mode != ScheduleMode.CUSTOM }
        val backfilled = ScheduleModeResolver.missingDefaults(legacy)
        assertEquals(listOf(ScheduleMode.CUSTOM), backfilled.map { it.mode })
        assertEquals(0, backfilled.single().weekdaysMask)
    }

    // 第 8 组：静默日顺延 7 天
    @Test
    fun `silent days are skipped up to seven days ahead`() {
        val now = LocalDateTime.of(2026, 12, 15, 10, 0) // 周二
        val mondayOnly = configs(school = 1 shl 0, rest = 0)
        val trigger = ScheduleModeResolver.findNextTrigger(
            now = now,
            control = ScheduleControlState(),
            configs = mondayOnly,
            slotsProvider = { mode -> if (mode == ScheduleMode.SCHOOL_DAY) listOf(slot("07:00")) else emptyList() },
            zone = zone
        )!!
        assertEquals(LocalDateTime.of(2026, 12, 21, 7, 0), trigger.triggerAt)
    }

    // 第 8 组：防早响重播
    @Test
    fun `early alarm does not replay the same slot`() {
        val now = LocalDateTime.of(2026, 12, 14, 6, 59, 59, 950_000_000)
        val trigger = ScheduleModeResolver.findNextTrigger(
            now = now,
            control = ScheduleControlState(lastFiredTriggerAt = "2026-12-14T07:00"),
            configs = configs(),
            slotsProvider = { listOf(slot("07:00")) },
            zone = zone
        )!!
        assertEquals(LocalDateTime.of(2026, 12, 15, 7, 0), trigger.triggerAt)
    }

    @Test
    fun `disabled slots are ignored`() {
        val now = LocalDateTime.of(2026, 12, 14, 6, 0)
        assertNull(
            ScheduleModeResolver.findNextTrigger(
                now = now,
                control = ScheduleControlState(),
                configs = configs(),
                slotsProvider = { listOf(slot("07:00", enabled = false)) },
                zone = zone
            )
        )
    }

    // 定案补充 2：定时暂停超过 7 天也要挂上恢复后的首场闹钟
    @Test
    fun `pause with expiry beyond seven days still schedules the resume slot`() {
        val now = LocalDateTime.of(2026, 12, 12, 10, 0) // 周六
        val resumeAt = now.plusDays(10) // 2026-12-22 10:00 周二
        val control = ScheduleControlState(isPaused = true, pausedUntilEpochSec = epoch(resumeAt))
        val trigger = ScheduleModeResolver.findNextTrigger(
            now = now,
            control = control,
            configs = configs(),
            slotsProvider = { listOf(slot("07:00")) },
            zone = zone
        )
        assertEquals(LocalDateTime.of(2026, 12, 23, 7, 0), trigger?.triggerAt)
    }

    @Test
    fun `pause ending before a slot can fire that slot on the same day`() {
        val now = LocalDateTime.of(2026, 12, 12, 6, 0)
        val resumeAt = LocalDateTime.of(2026, 12, 14, 7, 0) // 周一 07:00 整恢复
        val control = ScheduleControlState(isPaused = true, pausedUntilEpochSec = epoch(resumeAt))
        val trigger = ScheduleModeResolver.findNextTrigger(
            now = now,
            control = control,
            configs = configs(),
            slotsProvider = { listOf(slot("07:00")) },
            zone = zone
        )
        assertEquals(LocalDateTime.of(2026, 12, 14, 7, 0), trigger?.triggerAt)
    }

    @Test
    fun `indefinite pause cancels the alarm`() {
        val now = LocalDateTime.of(2026, 12, 14, 6, 0)
        assertNull(
            ScheduleModeResolver.findNextTrigger(
                now = now,
                control = ScheduleControlState(isPaused = true, pausedUntilEpochSec = null),
                configs = configs(),
                slotsProvider = { listOf(slot("07:00")) },
                zone = zone
            )
        )
    }
}
