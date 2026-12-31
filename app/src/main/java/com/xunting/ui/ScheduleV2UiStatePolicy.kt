package com.xunting.ui

import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.domain.schedule.ScheduleBatchWriteResult
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleMutationKernel
import com.xunting.domain.schedule.ScheduleSlotTemplate
import com.xunting.domain.schedule.ScheduleTable
import com.xunting.domain.schedule.SlotConflictDetail

/**
 * 排课页 v2 视图状态：
 * - [viewingTable] 仅代表当前正在查看/编辑的课表 Tab，绝不等于实际生效课表；
 * - [selectedDay] 为 `null` 表示「全部」，`1..7` 表示对应 ISO 星期（周一=1..周日=7）。
 */
data class ScheduleV2ViewState(
    val viewingTable: ScheduleTable,
    val selectedDay: Int?
)

/** 排课页 v2 双空态判定 */
enum class ScheduleV2EmptyState {
    NONE,
    /** 整套课表没有任何时段：展示快捷模板与对方课表导入引导 */
    WHOLE_TABLE_EMPTY,
    /** 整套课表非空，但当前筛选的星期没有命中任何时段 */
    DAY_FILTER_EMPTY
}

/** 单条/批量直达复制预检结果 */
data class DirectCopyPrecheckResult(
    val sourceTable: ScheduleTable,
    val targetTable: ScheduleTable,
    val sourceSlotIds: List<Long>,
    val conflicts: List<SlotConflictDetail>
) {
    val hasConflicts: Boolean get() = conflicts.isNotEmpty()
}

/**
 * 排课重构阶段三 UI 纯逻辑策略（零 Android 依赖，供 Compose UI 与 JVM 单测共用）。
 */
object ScheduleV2UiStatePolicy {

    /** 进入排课页默认落位：当前生效课表 + 今天对应 ISO 星期 */
    fun initialViewState(isHolidayMode: Boolean, todayIsoDay: Int): ScheduleV2ViewState {
        val activeTable = if (isHolidayMode) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
        val safeDay = todayIsoDay.coerceIn(1, 7)
        return ScheduleV2ViewState(viewingTable = activeTable, selectedDay = safeDay)
    }

    /** 点击双 Tab：纯切查看/编辑视图，保留当前星期筛选，绝不修改假期模式开关 */
    fun onSelectTab(current: ScheduleV2ViewState, target: ScheduleTable): ScheduleV2ViewState =
        current.copy(viewingTable = target)

    /** 拨动顶部「假期模式」开关：同步将查看 Tab 切到新激活的课表，保留当前星期筛选 */
    fun onHolidayModeToggled(
        current: ScheduleV2ViewState,
        newHolidayMode: Boolean
    ): ScheduleV2ViewState = current.copy(
        viewingTable = if (newHolidayMode) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
    )

    /** 切换星期筛选胶囊（null 表示「全部」） */
    fun onSelectDayFilter(current: ScheduleV2ViewState, day: Int?): ScheduleV2ViewState =
        current.copy(selectedDay = day?.takeIf { it in 1..7 })

    fun oppositeTable(table: ScheduleTable): ScheduleTable = when (table) {
        ScheduleTable.REGULAR -> ScheduleTable.HOLIDAY
        ScheduleTable.HOLIDAY -> ScheduleTable.REGULAR
    }

    fun tableShortLabel(table: ScheduleTable): String = when (table) {
        ScheduleTable.REGULAR -> "常规"
        ScheduleTable.HOLIDAY -> "假期"
    }

    fun tableFullLabel(table: ScheduleTable): String = when (table) {
        ScheduleTable.REGULAR -> "常规课表"
        ScheduleTable.HOLIDAY -> "假期课表"
    }

    fun weekdayShortName(day: Int): String = when (day) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "日"
        else -> "?"
    }

    fun weekdayFullName(day: Int): String = "周${weekdayShortName(day)}"

    /** 按课表与星期筛选时段，统一使用 [ScheduleDaysOfWeek.sortSlots] 稳定排序 */
    fun filterTableSlots(
        table: ScheduleTable,
        selectedDay: Int?,
        allSlots: Collection<ScheduleSlotEntity>
    ): List<ScheduleSlotEntity> {
        val targetMode = table.toScheduleMode()
        val matched = allSlots.filter { slot ->
            slot.mode == targetMode && (selectedDay == null || selectedDay in ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek))
        }
        return ScheduleDaysOfWeek.sortSlots(matched)
    }

    /** 区分「整套课表为空」与「仅当前筛选星期无排课」 */
    fun resolveEmptyState(tableSlotCount: Int, filteredSlotCount: Int): ScheduleV2EmptyState = when {
        tableSlotCount <= 0 -> ScheduleV2EmptyState.WHOLE_TABLE_EMPTY
        filteredSlotCount <= 0 -> ScheduleV2EmptyState.DAY_FILTER_EMPTY
        else -> ScheduleV2EmptyState.NONE
    }

    /** 添加/编辑时段弹窗的默认星期：编辑回填现有 / 样板回填样板 / 普通新建常规空、假期全选 */
    fun defaultDaysForEditor(
        table: ScheduleTable,
        initial: ScheduleSlotEntity?,
        template: ScheduleSlotTemplate?
    ): List<Int> = when {
        initial != null -> ScheduleDaysOfWeek.normalizeWithFallback(initial.daysOfWeek)
        template != null -> ScheduleDaysOfWeek.normalizeWithFallback(template.daysOfWeek, ScheduleDaysOfWeek.ALL_DAYS)
        else -> ScheduleDaysOfWeek.defaultDaysForNewSlot(table)
    }

    /** 保存前校验星期非空，非法返回友好中文提示，合法返回 null */
    fun validateDaysForSave(days: Collection<Int>): String? =
        if (ScheduleDaysOfWeek.normalizeOrNull(days) == null) "请至少选择一天" else null

    /** 单条时段冲突提示文案（与远控协议 v2 保持一致） */
    fun formatSlotConflictMessage(conflict: SlotConflictDetail): String =
        "${conflict.normalizedStartTime} 在${ScheduleDaysOfWeek.formatBadge(conflict.allOverlapDays)}已有排课"

    /**
     * 直达复制冲突预检（复用唯一内核 [ScheduleMutationKernel.findConflicts]，包含已停用目标时段）。
     */
    fun precheckDirectCopy(
        sourceTable: ScheduleTable,
        targetTable: ScheduleTable,
        selectedSlots: List<ScheduleSlotEntity>,
        allSlots: List<ScheduleSlotEntity>
    ): DirectCopyPrecheckResult {
        val targetMode = targetTable.toScheduleMode()
        val targetExisting = allSlots.filter { it.mode == targetMode }
        val sortedSelected = ScheduleDaysOfWeek.sortSlots(selectedSlots)
        val conflicts = sortedSelected.mapNotNull { slot ->
            ScheduleMutationKernel.findConflicts(
                targetMode = targetMode,
                startTime = slot.startTime,
                daysOfWeek = ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek),
                existingSlots = targetExisting,
                sourceSlotId = slot.id,
                sourceLabel = slot.label
            )
        }
        return DirectCopyPrecheckResult(
            sourceTable = sourceTable,
            targetTable = targetTable,
            sourceSlotIds = sortedSelected.map { it.id },
            conflicts = conflicts
        )
    }

    /** 冲突确认框单行明细文案 */
    fun formatConflictLine(targetTable: ScheduleTable, conflict: SlotConflictDetail): String =
        "${conflict.normalizedStartTime} 与${tableFullLabel(targetTable)}在${ScheduleDaysOfWeek.formatBadge(conflict.allOverlapDays)}重叠"

    /** 批量/单条复制执行结果 Toast 文案 */
    fun formatCopyResultToast(
        targetTable: ScheduleTable,
        result: ScheduleBatchWriteResult
    ): String {
        val targetName = tableFullLabel(targetTable)
        val written = result.insertedSlots + result.replacedSourceSlots
        if (written == 0 && result.skippedSlots > 0) {
            return "已跳过 ${result.skippedSlots} 条冲突时段，${targetName}未变动"
        }
        if (written == 0) {
            return "没有可复制的时段"
        }
        val parts = mutableListOf<String>()
        if (result.skippedSlots > 0) parts += "跳过 ${result.skippedSlots} 条"
        if (result.shrunkExistingSlots > 0) parts += "缩减旧时段 ${result.shrunkExistingSlots} 条"
        if (result.deletedExistingSlots > 0) parts += "替换旧时段 ${result.deletedExistingSlots} 条"
        val base = if (written == 1 && parts.isEmpty()) {
            "已复制到$targetName"
        } else {
            "已复制 $written 条时段到$targetName"
        }
        return if (parts.isEmpty()) base else "$base（${parts.joinToString("，")}）"
    }
}
