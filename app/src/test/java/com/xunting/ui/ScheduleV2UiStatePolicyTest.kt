package com.xunting.ui

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.domain.schedule.ScheduleBatchWriteResult
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleSlotTemplatePolicy
import com.xunting.domain.schedule.ScheduleTable
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排课重构阶段三 UI 状态机、筛选、双空态、默认星期与复制预检策略单元测试。
 */
class ScheduleV2UiStatePolicyTest {

    private fun slot(
        id: Long,
        mode: ScheduleMode,
        startTime: String,
        daysOfWeek: List<Int>,
        label: String = "测试",
        enabled: Boolean = true
    ) = ScheduleSlotEntity(
        id = id,
        mode = mode,
        startTime = startTime,
        daysOfWeek = daysOfWeek,
        label = label,
        enabled = enabled
    )

    @Test
    fun initialViewState_followsActiveTableAndToday() {
        val regularState = ScheduleV2UiStatePolicy.initialViewState(isHolidayMode = false, todayIsoDay = 3)
        assertEquals(ScheduleTable.REGULAR, regularState.viewingTable)
        assertEquals(3, regularState.selectedDay)

        val holidayState = ScheduleV2UiStatePolicy.initialViewState(isHolidayMode = true, todayIsoDay = 7)
        assertEquals(ScheduleTable.HOLIDAY, holidayState.viewingTable)
        assertEquals(7, holidayState.selectedDay)
    }

    @Test
    fun tabSwitch_preservesDayFilterAndHolidayToggleSwitchesViewingTab() {
        val start = ScheduleV2ViewState(viewingTable = ScheduleTable.REGULAR, selectedDay = null)
        // 在「全部」下切到假期 Tab，继续停留在「全部」
        val switched = ScheduleV2UiStatePolicy.onSelectTab(start, ScheduleTable.HOLIDAY)
        assertEquals(ScheduleTable.HOLIDAY, switched.viewingTable)
        assertNull(switched.selectedDay)

        // 指定周二筛选下切回常规 Tab，保持周二
        val tueState = ScheduleV2UiStatePolicy.onSelectDayFilter(switched, 2)
        val backToRegular = ScheduleV2UiStatePolicy.onSelectTab(tueState, ScheduleTable.REGULAR)
        assertEquals(ScheduleTable.REGULAR, backToRegular.viewingTable)
        assertEquals(2, backToRegular.selectedDay)

        // 拨动假期模式开关同步切查看 Tab，且保留星期筛选
        val turnedOn = ScheduleV2UiStatePolicy.onHolidayModeToggled(backToRegular, newHolidayMode = true)
        assertEquals(ScheduleTable.HOLIDAY, turnedOn.viewingTable)
        assertEquals(2, turnedOn.selectedDay)

        val turnedOff = ScheduleV2UiStatePolicy.onHolidayModeToggled(turnedOn, newHolidayMode = false)
        assertEquals(ScheduleTable.REGULAR, turnedOff.viewingTable)
        assertEquals(2, turnedOff.selectedDay)
    }

    @Test
    fun filterTableSlots_filtersByDayAndUsesStableSort() {
        val slots = listOf(
            slot(3L, ScheduleMode.REGULAR, "08:30", listOf(2, 4), "周二四"),
            slot(2L, ScheduleMode.REGULAR, "08:30", listOf(1, 3, 5), "周一三五"),
            slot(1L, ScheduleMode.REGULAR, "07:00", listOf(1, 2, 3, 4, 5), "早听"),
            slot(4L, ScheduleMode.HOLIDAY, "09:00", ScheduleDaysOfWeek.ALL_DAYS, "假期")
        )

        val allRegular = ScheduleV2UiStatePolicy.filterTableSlots(ScheduleTable.REGULAR, null, slots)
        assertEquals(listOf(1L, 2L, 3L), allRegular.map { it.id })

        val wedRegular = ScheduleV2UiStatePolicy.filterTableSlots(ScheduleTable.REGULAR, 3, slots)
        assertEquals(listOf(1L, 2L), wedRegular.map { it.id })

        val satRegular = ScheduleV2UiStatePolicy.filterTableSlots(ScheduleTable.REGULAR, 6, slots)
        assertTrue(satRegular.isEmpty())
    }

    @Test
    fun resolveEmptyState_distinguishesWholeTableEmptyAndDayFilterEmpty() {
        assertEquals(
            ScheduleV2EmptyState.WHOLE_TABLE_EMPTY,
            ScheduleV2UiStatePolicy.resolveEmptyState(tableSlotCount = 0, filteredSlotCount = 0)
        )
        assertEquals(
            ScheduleV2EmptyState.DAY_FILTER_EMPTY,
            ScheduleV2UiStatePolicy.resolveEmptyState(tableSlotCount = 3, filteredSlotCount = 0)
        )
        assertEquals(
            ScheduleV2EmptyState.NONE,
            ScheduleV2UiStatePolicy.resolveEmptyState(tableSlotCount = 3, filteredSlotCount = 1)
        )
    }

    @Test
    fun defaultDaysAndValidation_enforcesRegularEmptyAndHolidayAll() {
        assertTrue(ScheduleV2UiStatePolicy.defaultDaysForEditor(ScheduleTable.REGULAR, null, null).isEmpty())
        assertEquals(
            ScheduleDaysOfWeek.ALL_DAYS,
            ScheduleV2UiStatePolicy.defaultDaysForEditor(ScheduleTable.HOLIDAY, null, null)
        )

        val existing = slot(10L, ScheduleMode.REGULAR, "08:00", listOf(2, 4))
        assertEquals(
            listOf(2, 4),
            ScheduleV2UiStatePolicy.defaultDaysForEditor(ScheduleTable.REGULAR, existing, null)
        )

        val regularTpl = ScheduleSlotTemplatePolicy.presetsFor(ScheduleTable.REGULAR).first()
        assertEquals(
            regularTpl.daysOfWeek,
            ScheduleV2UiStatePolicy.defaultDaysForEditor(ScheduleTable.REGULAR, null, regularTpl)
        )

        assertNotNull(ScheduleV2UiStatePolicy.validateDaysForSave(emptyList()))
        assertNull(ScheduleV2UiStatePolicy.validateDaysForSave(listOf(1)))
    }

    @Test
    fun precheckDirectCopy_detectsOverlapIncludingDisabledTargetSlots() {
        val srcSlot = slot(1L, ScheduleMode.REGULAR, "08:30", listOf(1, 2, 4), "早间")
        val targetDisjoint = slot(2L, ScheduleMode.HOLIDAY, "08:30", listOf(6, 7), "周末")
        val noConflict = ScheduleV2UiStatePolicy.precheckDirectCopy(
            sourceTable = ScheduleTable.REGULAR,
            targetTable = ScheduleTable.HOLIDAY,
            selectedSlots = listOf(srcSlot),
            allSlots = listOf(srcSlot, targetDisjoint)
        )
        assertFalse(noConflict.hasConflicts)

        // 目标时段虽已停用，仍必须触发精确重叠星期冲突检测
        val disabledTarget = slot(3L, ScheduleMode.HOLIDAY, "08:30", listOf(2, 4, 6), "旧早间", enabled = false)
        val withConflict = ScheduleV2UiStatePolicy.precheckDirectCopy(
            sourceTable = ScheduleTable.REGULAR,
            targetTable = ScheduleTable.HOLIDAY,
            selectedSlots = listOf(srcSlot),
            allSlots = listOf(srcSlot, disabledTarget)
        )
        assertTrue(withConflict.hasConflicts)
        assertEquals(listOf(2, 4), withConflict.conflicts.single().allOverlapDays)
        assertEquals(
            "08:30 与假期课表在周二、四重叠",
            ScheduleV2UiStatePolicy.formatConflictLine(ScheduleTable.HOLIDAY, withConflict.conflicts.single())
        )
    }

    @Test
    fun formatCopyResultToast_summarizesInsertSkipAndShrink() {
        val singleClean = ScheduleBatchWriteResult(insertedSlots = 1)
        assertEquals(
            "已复制到假期课表",
            ScheduleV2UiStatePolicy.formatCopyResultToast(ScheduleTable.HOLIDAY, singleClean)
        )

        val skippedOnly = ScheduleBatchWriteResult(skippedSlots = 2)
        assertEquals(
            "已跳过 2 条冲突时段，常规课表未变动",
            ScheduleV2UiStatePolicy.formatCopyResultToast(ScheduleTable.REGULAR, skippedOnly)
        )

        val mergedWithShrink = ScheduleBatchWriteResult(
            insertedSlots = 2,
            skippedSlots = 1,
            shrunkExistingSlots = 1,
            deletedExistingSlots = 1
        )
        assertEquals(
            "已复制 2 条时段到假期课表（跳过 1 条，缩减旧时段 1 条，替换旧时段 1 条）",
            ScheduleV2UiStatePolicy.formatCopyResultToast(ScheduleTable.HOLIDAY, mergedWithShrink)
        )
    }

    @Test
    fun scheduleScreenSource_hasRemovedLegacyLongPressAndWeekdayBindingEntries() {
        val candidates = listOf(
            File("src/main/java/com/xunting/ui/ScheduleScreen.kt"),
            File("app/src/main/java/com/xunting/ui/ScheduleScreen.kt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("找不到 ScheduleScreen.kt", file)
        val src = file!!.readText()
        listOf(
            "combinedClickable",
            "onLongClick",
            "HearthModePillStrip",
            "HearthWeekdayDots",
            "unassignedWeekdayHint",
            "长假期接管",
            "ScheduleCopySlotSheet",
            "toggleWeekday",
            "BulkCopyDialogRequest"
        ).forEach { forbidden ->
            assertFalse("ScheduleScreen.kt 仍残留旧版入口：$forbidden", src.contains(forbidden))
        }
    }

    @Test
    fun scheduleScreenSource_movesPlanLibraryEntryToTopBarWithBackHandler() {
        val candidates = listOf(
            File("src/main/java/com/xunting/ui/ScheduleScreen.kt"),
            File("app/src/main/java/com/xunting/ui/ScheduleScreen.kt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("找不到 ScheduleScreen.kt", file)
        val src = file!!.readText()
        listOf(
            "\"播放计划\"",
            "ScheduleHeroSection",
            "ScheduleDualTableStrip",
            "\"计划库\"",
            "onBack =",
            "BackHandler(enabled = planSeg == 1)"
        ).forEach { expected ->
            assertTrue("ScheduleScreen.kt 缺少应保留或新增的顶栏/返回要素：$expected", src.contains(expected))
        }
        assertFalse("ScheduleScreen.kt 应已移除原分段胶囊「日程时间线」", src.contains("\"日程时间线\""))
        val dualStripStart = src.indexOf("private fun ScheduleDualTableStrip(")
        assertTrue("未找到 ScheduleDualTableStrip", dualStripStart >= 0)
        val dualStripBlock = src.substring(dualStripStart, (dualStripStart + 2000).coerceAtMost(src.length))
        assertTrue("双课表大胶囊应使用 tableFullLabel(table) 显示「常规课表 / 假期课表」", dualStripBlock.contains("tableFullLabel(table)"))
        assertFalse("双课表大胶囊不应再使用 tableShortLabel(table)", dualStripBlock.contains("tableShortLabel(table)"))
    }
}
