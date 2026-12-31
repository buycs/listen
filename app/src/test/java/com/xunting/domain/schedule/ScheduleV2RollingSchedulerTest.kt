package com.xunting.domain.schedule

import com.xunting.data.db.PlayLogEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.remote.StatsAggregator
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 排课 v2 双课表 + daysOfWeek 跨天滚动调度、今日课表与战报健康度同源单测。
 */
class ScheduleV2RollingSchedulerTest {

    private val zone = ZoneId.of("Asia/Shanghai")

    @Test
    fun `hits remaining slot today and skips disabled slot`() {
        val monday = LocalDateTime.of(2026, 12, 14, 7, 10) // 周一
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "07:00", daysOfWeek = listOf(1, 2, 3, 4, 5)),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "07:30", enabled = false, daysOfWeek = listOf(1)),
            ScheduleSlotEntity(id = 3L, mode = ScheduleMode.REGULAR, startTime = "08:00", enabled = true, daysOfWeek = listOf(1))
        )

        val next = ScheduleModeResolver.findNextTriggerV2(monday, ScheduleControlState(), slots, zone)
        assertNotNull(next)
        assertEquals(3L, next!!.slot.id)
        assertEquals(LocalDateTime.of(2026, 12, 14, 8, 0), next.triggerAt)
    }

    @Test
    fun `rolls across week boundary from sunday to monday ISO 7 to 1`() {
        // 2026-12-16 是周三 20:00，仅有周一 07:30 启用 → 应跨周四/五/六/日(ISO 7)命中下周一 2026-12-21 07:30
        val wedNight = LocalDateTime.of(2026, 12, 16, 20, 0)
        val slots = listOf(
            ScheduleSlotEntity(id = 10L, mode = ScheduleMode.REGULAR, startTime = "07:30", daysOfWeek = listOf(1))
        )

        val next = ScheduleModeResolver.findNextTriggerV2(wedNight, ScheduleControlState(), slots, zone)
        assertNotNull(next)
        assertEquals(10L, next!!.slot.id)
        assertEquals(LocalDateTime.of(2026, 12, 21, 7, 30), next.triggerAt)
    }

    @Test
    fun `same HHmm with disjoint days hits exact slotId for each weekday`() {
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "一三五", daysOfWeek = listOf(1, 3, 5)),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "二四", daysOfWeek = listOf(2, 4))
        )

        val monMorning = LocalDateTime.of(2026, 12, 14, 7, 50) // 周一
        val nextMon = ScheduleModeResolver.findNextTriggerV2(monMorning, ScheduleControlState(), slots, zone)
        assertEquals(1L, nextMon!!.slot.id)
        assertEquals(LocalDateTime.of(2026, 12, 14, 8, 0), nextMon.triggerAt)

        val monAfter = LocalDateTime.of(2026, 12, 14, 8, 1) // 周一 08:01 -> 周二 08:00 命中 slot 2
        val nextTue = ScheduleModeResolver.findNextTriggerV2(monAfter, ScheduleControlState(), slots, zone)
        assertEquals(2L, nextTue!!.slot.id)
        assertEquals(LocalDateTime.of(2026, 12, 15, 8, 0), nextTue.triggerAt)
    }

    @Test
    fun `switching holiday mode immediately switches active table and empty table cancels alarm`() {
        val monMorning = LocalDateTime.of(2026, 12, 14, 7, 0)
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "07:30", daysOfWeek = ScheduleDaysOfWeek.WEEKDAYS),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.HOLIDAY, startTime = "09:00", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
        )

        val regularNext = ScheduleModeResolver.findNextTriggerV2(
            monMorning,
            ScheduleControlState(isLongHoliday = false),
            slots,
            zone
        )
        assertEquals(1L, regularNext!!.slot.id)

        val holidayNext = ScheduleModeResolver.findNextTriggerV2(
            monMorning,
            ScheduleControlState(isLongHoliday = true),
            slots,
            zone
        )
        assertEquals(2L, holidayNext!!.slot.id)

        // 假期课表为空时干净返回 null（取消闹钟）
        val emptyHolidayNext = ScheduleModeResolver.findNextTriggerV2(
            monMorning,
            ScheduleControlState(isLongHoliday = true),
            slots.filter { it.mode == ScheduleMode.REGULAR },
            zone
        )
        assertNull(emptyHolidayNext)
    }

    @Test
    fun `paused until exact resume moment triggers that slot and lastFired avoids replay`() {
        val now = LocalDateTime.of(2026, 12, 14, 7, 0)
        val resumeAt = LocalDateTime.of(2026, 12, 14, 8, 0)
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", daysOfWeek = listOf(1))
        )

        val resumed = ScheduleModeResolver.findNextTriggerV2(
            now = now,
            control = ScheduleControlState(
                isPaused = true,
                pausedUntilEpochSec = resumeAt.atZone(zone).toEpochSecond()
            ),
            allSlots = slots,
            zone = zone
        )
        assertNotNull(resumed)
        assertEquals(resumeAt, resumed!!.triggerAt)

        // lastFiredTriggerAt 等于 08:00 时绝不重复触发当天 08:00，自动滚动至下周一
        val afterFired = ScheduleModeResolver.findNextTriggerV2(
            now = LocalDateTime.of(2026, 12, 14, 7, 59, 59),
            control = ScheduleControlState(lastFiredTriggerAt = resumeAt.toString()),
            allSlots = slots,
            zone = zone
        )
        assertNotNull(afterFired)
        assertEquals(LocalDateTime.of(2026, 12, 21, 8, 0), afterFired!!.triggerAt)
    }

    @Test
    fun `todaySlots and StatsAggregator dual-table health match active table and daysOfWeek`() {
        val sunday = LocalDate.of(2026, 12, 20) // 周日
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "19:00", label = "周末", daysOfWeek = listOf(6, 7)),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "工作日", daysOfWeek = listOf(1, 2, 3, 4, 5)),
            ScheduleSlotEntity(id = 3L, mode = ScheduleMode.HOLIDAY, startTime = "10:00", label = "假期", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
        )

        // 周日仅命中「周末」常规时段
        val sundaySlots = ScheduleModeResolver.todaySlots(sunday, ScheduleControlState(), slots, nowEpochSec = 0L)
        assertEquals(listOf(1L), sundaySlots.map { it.id })
        // 假期模式仅命中假期课表时段
        val holidaySlots = ScheduleModeResolver.todaySlots(sunday, ScheduleControlState(isLongHoliday = true), slots, nowEpochSec = 0L)
        assertEquals(listOf(3L), holidaySlots.map { it.id })
        // 暂停时返回空
        assertTrue(ScheduleModeResolver.todaySlots(sunday, ScheduleControlState(isPaused = true), slots, nowEpochSec = 0L).isEmpty())

        // StatsAggregator 按双课表过去 7 天计算 expectedDays（工作日 5 天，周末 2 天），且不包含未激活的 HOLIDAY
        val logs = listOf(
            PlayLogEntity(
                id = 1L,
                trackId = 1L,
                rootFolderName = "English",
                scheduleId = 1L,
                playedAt = sunday.atTime(19, 5).atZone(zone).toInstant().toEpochMilli(),
                effectiveDurationSec = 600
            )
        )
        val stats = StatsAggregator.compute(
            logs = logs,
            tracks = emptyList(),
            folders = emptyList(),
            now = sunday.atTime(20, 0),
            zone = zone,
            slots = slots,
            scheduleControl = ScheduleControlState(isLongHoliday = false)
        )
        val hits = stats.scheduleHealth!!.slotHits
        assertEquals(listOf(2L, 1L), hits.map { it.slotId })
        assertEquals(5, hits.single { it.slotId == 2L }.expectedDays)
        assertEquals(2, hits.single { it.slotId == 1L }.expectedDays)
        assertEquals(1, hits.single { it.slotId == 1L }.hitDays)
    }
}
