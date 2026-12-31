package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 两套课表与 daysOfWeek 领域辅助函数单元测试：
 * - 非空校验、越界拦截、去重升序规范化
 * - 新建默认星期（REGULAR 空 / HOLIDAY 全选）
 * - 星期徽章格式化全分支
 * - 稳定排序规则（HH:mm 升序 -> min(daysOfWeek) 升序 -> id 升序）
 * - Room TypeConverter 异常空值兜底
 * - 空白态模板推荐（常规含工作日/周末，假期默认每天）
 */
class ScheduleDaysOfWeekTest {

    @Test
    fun `normalizeStrict deduplicates sorts and rejects empty or out-of-range days`() {
        assertEquals(listOf(1, 3, 5), ScheduleDaysOfWeek.normalizeStrict(listOf(5, 1, 3, 1, 5)))
        assertEquals(listOf(7), ScheduleDaysOfWeek.normalizeStrict(setOf(7)))

        try {
            ScheduleDaysOfWeek.normalizeStrict(emptyList())
            fail("空星期集合必须抛出异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("至少选择一天"))
        }

        for (bad in listOf(listOf(0), listOf(8), listOf(-1, 2), listOf(1, 9))) {
            try {
                ScheduleDaysOfWeek.normalizeStrict(bad)
                fail("非法星期 $bad 必须抛出异常")
            } catch (_: IllegalArgumentException) {
                // expected
            }
        }

        assertNull(ScheduleDaysOfWeek.normalizeOrNull(emptyList()))
        assertNull(ScheduleDaysOfWeek.normalizeOrNull(listOf(1, 8)))
        assertEquals(listOf(2, 4), ScheduleDaysOfWeek.normalizeOrNull(listOf(4, 2, 2)))
    }

    @Test
    fun `default days for new slot matches dual-table UX rules`() {
        assertTrue(ScheduleDaysOfWeek.defaultDaysForNewSlot(ScheduleTable.REGULAR).isEmpty())
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, ScheduleDaysOfWeek.defaultDaysForNewSlot(ScheduleTable.HOLIDAY))
        assertTrue(ScheduleDaysOfWeek.defaultDaysForNewSlot(ScheduleMode.REGULAR).isEmpty())
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, ScheduleDaysOfWeek.defaultDaysForNewSlot(ScheduleMode.HOLIDAY))
    }

    @Test
    fun `formatBadge covers everyday weekdays weekend single day and custom combinations`() {
        assertEquals("每天", ScheduleDaysOfWeek.formatBadge(listOf(1, 2, 3, 4, 5, 6, 7)))
        assertEquals("每天", ScheduleDaysOfWeek.formatBadge(listOf(7, 6, 5, 4, 3, 2, 1, 1)))
        assertEquals("工作日", ScheduleDaysOfWeek.formatBadge(listOf(1, 2, 3, 4, 5)))
        assertEquals("周末", ScheduleDaysOfWeek.formatBadge(listOf(7, 6)))
        assertEquals("仅周三", ScheduleDaysOfWeek.formatBadge(listOf(3)))
        assertEquals("仅周日", ScheduleDaysOfWeek.formatBadge(listOf(7)))
        assertEquals("周一、三、五", ScheduleDaysOfWeek.formatBadge(listOf(5, 1, 3)))
        assertEquals("周二、四、六、日", ScheduleDaysOfWeek.formatBadge(listOf(2, 4, 6, 7)))
        assertEquals("", ScheduleDaysOfWeek.formatBadge(emptyList()))
    }

    @Test
    fun `stable sort orders by normalized time then min day then id`() {
        val s1 = ScheduleSlotEntity(id = 10L, mode = ScheduleMode.REGULAR, startTime = "08:05", daysOfWeek = listOf(2, 4))
        val s2 = ScheduleSlotEntity(id = 20L, mode = ScheduleMode.REGULAR, startTime = "8:05", daysOfWeek = listOf(1, 3, 5))
        val s3 = ScheduleSlotEntity(id = 5L, mode = ScheduleMode.REGULAR, startTime = "08:05", daysOfWeek = listOf(1, 7))
        val s4 = ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "19:30", daysOfWeek = listOf(1))
        val s5 = ScheduleSlotEntity(id = 99L, mode = ScheduleMode.REGULAR, startTime = "7:00", daysOfWeek = listOf(6, 7))

        val sorted = ScheduleDaysOfWeek.sortSlots(listOf(s1, s2, s3, s4, s5))
        assertEquals(listOf(99L, 5L, 20L, 10L, 1L), sorted.map { it.id })
    }

    @Test
    fun `weekday mask roundtrip and room converter fallback`() {
        assertEquals(listOf(1, 2, 3, 4, 5), ScheduleDaysOfWeek.fromWeekdayMask(0b0011111))
        assertEquals(listOf(6, 7), ScheduleDaysOfWeek.fromWeekdayMask(0b1100000))
        assertEquals(0b0101010, ScheduleDaysOfWeek.toWeekdayMask(listOf(2, 4, 6)))

        val converter = ScheduleDaysOfWeekConverters()
        assertEquals("1,3,5", converter.fromDaysList(listOf(5, 1, 3, 1)))
        assertEquals("1,2,3,4,5,6,7", converter.fromDaysList(emptyList()))
        assertEquals("1,2,3,4,5,6,7", converter.fromDaysList(null))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), converter.toDaysList(null))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), converter.toDaysList("  "))
        assertEquals(listOf(1, 2, 3, 4, 5, 6, 7), converter.toDaysList("invalid"))
        assertEquals(listOf(1, 3, 5), converter.toDaysList("[5, 1, 3]"))
    }

    @Test
    fun `dual table templates include valid daysOfWeek`() {
        val regular = ScheduleSlotTemplatePolicy.presetsFor(ScheduleTable.REGULAR)
        val holiday = ScheduleSlotTemplatePolicy.presetsFor(ScheduleTable.HOLIDAY)
        assertTrue(regular.any { it.daysOfWeek == ScheduleDaysOfWeek.WEEKDAYS })
        assertTrue(regular.any { it.daysOfWeek == ScheduleDaysOfWeek.WEEKEND })
        assertTrue(holiday.all { it.daysOfWeek == ScheduleDaysOfWeek.ALL_DAYS })
        (regular + holiday).forEach { tpl ->
            assertTrue("模板校验应通过: $tpl", ScheduleSlotTemplatePolicy.isValidTemplate(tpl))
        }
        assertFalse(
            ScheduleSlotTemplatePolicy.isValidTemplate(
                regular.first().copy(daysOfWeek = emptyList())
            )
        )
    }
}
