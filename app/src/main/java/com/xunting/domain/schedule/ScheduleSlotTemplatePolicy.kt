package com.xunting.domain.schedule

/**
 * 空白页排课样板（纯前端静态预设，绝不自动写入数据库）。
 * 仅在用户主动点选「套用」时预填新建时段弹层，由用户确认保存后才真正落库。
 */
data class ScheduleSlotTemplate(
    val id: String,
    val name: String,
    val startTime: String,
    val endTime: String,
    val subtitle: String,
    val daysOfWeek: List<Int> = ScheduleDaysOfWeek.WEEKDAYS
) {
    val timeRangeText: String get() = "$startTime - $endTime"
    val daysBadgeText: String get() = ScheduleDaysOfWeek.formatBadge(daysOfWeek)
}

/** 排期时间线空状态展示模式 */
enum class ScheduleEmptyGuideMode {
    /** 全部模式均无排期（全新安装 / 全空态）：展示常用样板，隐藏无意义的复制入口 */
    SHOW_TEMPLATES,

    /** 当前模式为空但其他模式已有排期：保留从其他模式复制排课入口 */
    SHOW_COPY_FROM_OTHER,

    /** 当前模式已有时段：不展示空态引导 */
    NONE
}

/**
 * 排课样板与空状态分流纯策略（JVM 可单测）。
 */
object ScheduleSlotTemplatePolicy {
    /** 兼容既有空状态引导的默认样板（3 项） */
    val PRESETS: List<ScheduleSlotTemplate> = listOf(
        ScheduleSlotTemplate(
            id = "morning_ear",
            name = "早起磨耳朵",
            startTime = "07:15",
            endTime = "07:45",
            subtitle = "早餐洗漱半小时，轻快开启一天",
            daysOfWeek = ScheduleDaysOfWeek.WEEKDAYS
        ),
        ScheduleSlotTemplate(
            id = "after_school",
            name = "放学熏听",
            startTime = "17:30",
            endTime = "18:10",
            subtitle = "回家玩耍背景听，自然磨耳朵",
            daysOfWeek = ScheduleDaysOfWeek.WEEKDAYS
        ),
        ScheduleSlotTemplate(
            id = "bedtime_story",
            name = "睡前故事",
            startTime = "20:30",
            endTime = "21:00",
            subtitle = "柔和收尾，伴读入睡",
            daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
        )
    )

    /** 常规课表推荐样板：工作日 + 周末搭配 */
    val REGULAR_PRESETS: List<ScheduleSlotTemplate> = listOf(
        ScheduleSlotTemplate(
            id = "morning_ear",
            name = "早起磨耳朵",
            startTime = "07:15",
            endTime = "07:45",
            subtitle = "早餐洗漱半小时，轻快开启一天",
            daysOfWeek = ScheduleDaysOfWeek.WEEKDAYS
        ),
        ScheduleSlotTemplate(
            id = "weekend_morning",
            name = "周末上午熏听",
            startTime = "09:00",
            endTime = "09:40",
            subtitle = "周末睡到自然醒，轻松磨耳朵",
            daysOfWeek = ScheduleDaysOfWeek.WEEKEND
        ),
        ScheduleSlotTemplate(
            id = "after_school",
            name = "放学熏听",
            startTime = "17:30",
            endTime = "18:10",
            subtitle = "回家玩耍背景听，自然磨耳朵",
            daysOfWeek = ScheduleDaysOfWeek.WEEKDAYS
        ),
        ScheduleSlotTemplate(
            id = "bedtime_story",
            name = "睡前故事",
            startTime = "20:30",
            endTime = "21:00",
            subtitle = "柔和收尾，伴读入睡",
            daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
        )
    )

    /** 假期课表推荐样板：全部默认每天 */
    val HOLIDAY_PRESETS: List<ScheduleSlotTemplate> = listOf(
        ScheduleSlotTemplate(
            id = "holiday_morning",
            name = "早起磨耳朵",
            startTime = "08:30",
            endTime = "09:10",
            subtitle = "假期轻松起床，开启一天熏听",
            daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
        ),
        ScheduleSlotTemplate(
            id = "holiday_afternoon",
            name = "午后泛听",
            startTime = "15:00",
            endTime = "15:40",
            subtitle = "午休后玩耍背景听，轻松浸泡",
            daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
        ),
        ScheduleSlotTemplate(
            id = "holiday_bedtime",
            name = "睡前故事",
            startTime = "20:30",
            endTime = "21:00",
            subtitle = "柔和收尾，伴读入睡",
            daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
        )
    )

    fun presetsFor(table: ScheduleTable): List<ScheduleSlotTemplate> = when (table) {
        ScheduleTable.REGULAR -> REGULAR_PRESETS
        ScheduleTable.HOLIDAY -> HOLIDAY_PRESETS
    }

    private val TIME_REGEX = Regex("^([01]\\d|2[0-3]):[0-5]\\d$")

    fun parseMinutesOfDay(hhmm: String): Int? {
        if (!TIME_REGEX.matches(hhmm)) return null
        val parts = hhmm.split(":")
        return parts[0].toInt() * 60 + parts[1].toInt()
    }

    fun isValidTemplate(template: ScheduleSlotTemplate): Boolean {
        val start = parseMinutesOfDay(template.startTime) ?: return false
        val end = parseMinutesOfDay(template.endTime) ?: return false
        return template.name.isNotBlank() &&
            template.name.length <= 16 &&
            template.subtitle.isNotBlank() &&
            end > start &&
            ScheduleDaysOfWeek.normalizeOrNull(template.daysOfWeek) != null
    }

    fun resolveEmptyGuideMode(
        currentModeSlotCount: Int,
        totalSlotCountAcrossAllModes: Int
    ): ScheduleEmptyGuideMode = when {
        currentModeSlotCount > 0 -> ScheduleEmptyGuideMode.NONE
        totalSlotCountAcrossAllModes <= 0 -> ScheduleEmptyGuideMode.SHOW_TEMPLATES
        else -> ScheduleEmptyGuideMode.SHOW_COPY_FROM_OTHER
    }

    fun shouldShowHomeTemplateGuide(
        totalSlotCountAcrossAllModes: Int,
        schedulePaused: Boolean
    ): Boolean = totalSlotCountAcrossAllModes <= 0 && !schedulePaused
}
