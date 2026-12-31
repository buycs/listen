package com.xunting.domain.schedule

import com.xunting.data.db.ModeWeekdayConfigEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 统一排课迁移器全场景单元测试（Room 升级 + 旧版备份/分享导入共用同一套逻辑）。
 */
class LegacyScheduleMigratorTest {

    @Test
    fun `default school rest and unbound custom migrate cleanly to regular and holiday`() {
        val result = LegacyScheduleMigrator.migrate(
            LegacyScheduleMigrationInput(
                weekdayConfigs = listOf(
                    ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
                    ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000),
                    ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 0),
                    ModeWeekdayConfigEntity(ScheduleMode.LONG_HOLIDAY, 0b1111111)
                ),
                slots = listOf(
                    ScheduleSlotEntity(
                        id = 1L,
                        mode = ScheduleMode.SCHOOL_DAY,
                        startTime = "7:20",
                        label = "上学早读",
                        enabled = true,
                        speakerVolOverride = 40,
                        headsetVolOverride = 55
                    ),
                    ScheduleSlotEntity(
                        id = 2L,
                        mode = ScheduleMode.REST_DAY,
                        startTime = "07:20",
                        label = "周末早听",
                        enabled = false
                    ),
                    ScheduleSlotEntity(
                        id = 3L,
                        mode = ScheduleMode.CUSTOM,
                        startTime = "10:00",
                        label = "未绑自定义",
                        enabled = true
                    )
                ),
                steps = listOf(
                    ScheduleStepEntity(id = 11L, slotId = 1L, orderIndex = 0, planId = 100L, roleIdsJson = """["r_1"]""", speed = 1.2f),
                    ScheduleStepEntity(id = 12L, slotId = 2L, orderIndex = 0, planId = 101L, stopType = StepStopType.BY_ROUNDS, repeatCount = 2),
                    ScheduleStepEntity(id = 13L, slotId = 3L, orderIndex = 0, planId = 102L, durationLimitMin = 30)
                ),
                legacyLongHolidayEnabled = false
            )
        )

        assertEquals(SCHEDULE_SCHEMA_VERSION_V2, result.scheduleSchemaVersion)
        assertFalse(result.holidayModeEnabled)
        assertEquals(0, result.antiMuteFallbackCopiedSlots)

        val regular = result.slots.filter { it.mode == ScheduleMode.REGULAR }
        val holiday = result.slots.filter { it.mode == ScheduleMode.HOLIDAY }

        // SCHOOL_DAY(1..5) 与 REST_DAY(6..7) 同在 07:20，但星期天然互斥共存于 REGULAR
        assertEquals(2, regular.size)
        assertEquals("07:20", regular[0].startTime)
        assertEquals(listOf(1, 2, 3, 4, 5), regular[0].daysOfWeek)
        assertEquals("上学早读", regular[0].label)
        assertEquals(40, regular[0].speakerVolOverride)
        assertEquals(55, regular[0].headsetVolOverride)
        assertEquals(listOf(6, 7), regular[1].daysOfWeek)
        assertFalse(regular[1].enabled)

        // 未绑定 CUSTOM 迁入 HOLIDAY 且为每天
        assertEquals(1, holiday.size)
        assertEquals("10:00", holiday[0].startTime)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, holiday[0].daysOfWeek)

        // 步骤与参数无损保留
        val step1 = result.steps.single { it.id == 11L }
        assertEquals("""["r_1"]""", step1.roleIdsJson)
        assertEquals(1.2f, step1.speed)
        assertEquals(100L, step1.planId)
    }

    @Test
    fun `custom bound to partial weekdays migrates into regular with exact days`() {
        val result = LegacyScheduleMigrator.migrate(
            LegacyScheduleMigrationInput(
                weekdayConfigs = listOf(
                    ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011011), // 一二四五
                    ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000),   // 六日
                    ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 0b0000100)      // 周三
                ),
                slots = listOf(
                    ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "08:00", label = "平日"),
                    ScheduleSlotEntity(id = 2L, mode = ScheduleMode.CUSTOM, startTime = "08:00", label = "周三专题")
                ),
                steps = listOf(
                    ScheduleStepEntity(id = 10L, slotId = 1L, orderIndex = 0, planId = 1L),
                    ScheduleStepEntity(id = 20L, slotId = 2L, orderIndex = 0, planId = 2L)
                )
            )
        )

        val regular = result.slots.filter { it.mode == ScheduleMode.REGULAR }
        assertEquals(2, regular.size)
        assertEquals(listOf(1, 2, 4, 5), regular[0].daysOfWeek)
        assertEquals(listOf(3), regular[1].daysOfWeek)
        assertTrue(result.slots.none { it.mode == ScheduleMode.HOLIDAY })
    }

    @Test
    fun `multiple unbound legacy modes colliding at same time merge deterministically without losing steps`() {
        val result = LegacyScheduleMigrator.migrate(
            LegacyScheduleMigrationInput(
                weekdayConfigs = listOf(
                    ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
                    ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0),
                    ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 0)
                ),
                slots = listOf(
                    ScheduleSlotEntity(id = 1L, mode = ScheduleMode.CUSTOM, startTime = "09:00", label = "自定义", enabled = false),
                    ScheduleSlotEntity(id = 2L, mode = ScheduleMode.LONG_HOLIDAY, startTime = "9:00", label = "长假主槽", enabled = true),
                    ScheduleSlotEntity(id = 3L, mode = ScheduleMode.REST_DAY, startTime = "09:00", label = "休息日", enabled = true)
                ),
                steps = listOf(
                    ScheduleStepEntity(id = 101L, slotId = 2L, orderIndex = 0, planId = 20L),
                    ScheduleStepEntity(id = 102L, slotId = 1L, orderIndex = 0, planId = 10L),
                    ScheduleStepEntity(id = 103L, slotId = 3L, orderIndex = 0, planId = 30L)
                ),
                legacyLongHolidayEnabled = true
            )
        )

        val holiday = result.slots.filter { it.mode == ScheduleMode.HOLIDAY }
        assertEquals(1, holiday.size)
        assertEquals("09:00", holiday[0].startTime)
        assertEquals(2L, holiday[0].id) // LONG_HOLIDAY 优先级最高
        assertEquals("长假主槽", holiday[0].label)
        assertTrue(holiday[0].enabled)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, holiday[0].daysOfWeek)
        assertEquals(2, result.holidayCollisionMergedCount)

        // 3 条步骤全部合并保留，顺序 LONG_HOLIDAY -> CUSTOM -> REST_DAY
        val mergedSteps = result.steps.filter { it.slotId == 2L }.sortedBy { it.orderIndex }
        assertEquals(listOf(20L, 10L, 30L), mergedSteps.map { it.planId })
        assertEquals(listOf(0, 1, 2), mergedSteps.map { it.orderIndex })
        // 碰撞的旧 slotId 均映射到主时段 2L
        assertEquals(2L, result.slotIdMap[1L])
        assertEquals(2L, result.slotIdMap[2L])
        assertEquals(2L, result.slotIdMap[3L])
    }

    @Test
    fun `long holiday enabled with bound target mode triggers anti-mute fallback copy to holiday`() {
        val result = LegacyScheduleMigrator.migrate(
            LegacyScheduleMigrationInput(
                weekdayConfigs = listOf(
                    ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
                    ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000)
                ),
                slots = listOf(
                    ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:30", label = "上学"),
                    ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REST_DAY, startTime = "09:00", label = "休息晨听")
                ),
                steps = listOf(
                    ScheduleStepEntity(id = 10L, slotId = 1L, orderIndex = 0, planId = 1L),
                    ScheduleStepEntity(id = 20L, slotId = 2L, orderIndex = 0, planId = 2L)
                ),
                legacyLongHolidayEnabled = true,
                legacyHolidayTargetMode = ScheduleMode.REST_DAY
            )
        )

        assertTrue(result.holidayModeEnabled)
        assertEquals(1, result.antiMuteFallbackCopiedSlots)
        val regular = result.slots.filter { it.mode == ScheduleMode.REGULAR }
        val holiday = result.slots.filter { it.mode == ScheduleMode.HOLIDAY }
        assertEquals(2, regular.size)
        assertEquals(1, holiday.size)
        assertEquals("09:00", holiday[0].startTime)
        assertEquals("休息晨听", holiday[0].label)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, holiday[0].daysOfWeek)
        assertTrue(holiday[0].id != 2L)
        assertEquals(2L, result.steps.single { it.slotId == holiday[0].id }.planId)
    }

    @Test
    fun `empty database migrates cleanly without errors`() {
        val result = LegacyScheduleMigrator.migrate(
            LegacyScheduleMigrationInput(
                slots = emptyList(),
                steps = emptyList(),
                weekdayConfigs = emptyList(),
                legacyLongHolidayEnabled = false
            )
        )
        assertEquals(SCHEDULE_SCHEMA_VERSION_V2, result.scheduleSchemaVersion)
        assertTrue(result.slots.isEmpty())
        assertTrue(result.steps.isEmpty())
        assertFalse(result.holidayModeEnabled)
    }
}
