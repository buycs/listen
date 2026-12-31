package com.xunting.domain.schedule

import com.xunting.data.db.ModeWeekdayConfigEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId

/**
 * 四模式解析、三方星期互斥写入与单链闹钟跨天扫描：
 * 优先级：暂停排课 > 长假期（开启时整周接管） > 每周循环层（上学日 / 休息日 / 自定义）。
 */
object ScheduleModeResolver {

    const val ALL_DAYS_MASK = 0b1111111

    /** 每周循环层三方互斥模式集合 */
    val WEEKLY_MODES: List<ScheduleMode> = listOf(
        ScheduleMode.SCHOOL_DAY,
        ScheduleMode.REST_DAY,
        ScheduleMode.CUSTOM
    )

    /** 固定四行默认星期配置：上学日周一~周五、休息日周六~周日、自定义不勾选、长假期全周 */
    fun defaultConfigs(): List<ModeWeekdayConfigEntity> = listOf(
        ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011111),
        ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000),
        ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 0),
        ModeWeekdayConfigEntity(ScheduleMode.LONG_HOLIDAY, ALL_DAYS_MASK)
    )

    /** 幂等补齐：只返回缺失的模式，已存在的不覆盖（旧库升级自动静默补齐 CUSTOM 空星期） */
    fun missingDefaults(existing: List<ModeWeekdayConfigEntity>): List<ModeWeekdayConfigEntity> {
        val present = existing.map { it.mode }.toSet()
        return defaultConfigs().filter { it.mode !in present }
    }

    /** 模式展示名：支持两套新课表与旧版四模式（CUSTOM 使用用户自定义名称，空白回退“自定义”） */
    fun displayName(mode: ScheduleMode, customModeName: String = "自定义"): String = when (mode) {
        ScheduleMode.REGULAR -> "常规课表"
        ScheduleMode.HOLIDAY -> "假期课表"
        ScheduleMode.SCHOOL_DAY -> "上学日"
        ScheduleMode.REST_DAY -> "休息日"
        ScheduleMode.CUSTOM -> customModeName.trim().ifBlank { "自定义" }.take(8)
        ScheduleMode.LONG_HOLIDAY -> "长假期"
    }

    /**
     * 星期互斥写入：上学日 / 休息日 / 自定义三方互斥，长假期独立。
     * 在任一每周模式中勾选某天时，自动从另外两个每周模式中移除同一天；允许某天三者均未勾选。
     * 返回更新后的完整掩码表（调用方按结果落库）。
     */
    fun applyWeekdayUpdate(
        mode: ScheduleMode,
        newMask: Int,
        current: Map<ScheduleMode, Int>
    ): Map<ScheduleMode, Int> {
        val cleanMask = newMask and ALL_DAYS_MASK
        val result = current.toMutableMap()
        result[mode] = cleanMask
        if (mode in WEEKLY_MODES) {
            WEEKLY_MODES.filter { it != mode }.forEach { other ->
                val otherMask = current[other] ?: 0
                result[other] = otherMask and cleanMask.inv() and ALL_DAYS_MASK
            }
        }
        return result
    }

    /** 周一 = bit0 … 周日 = bit6 */
    fun dayOfWeekBit(date: LocalDate): Int = 1 shl (date.dayOfWeek.value - 1)

    /** 某日生效模式：暂停 > 长假期（整周完全接管） > 上学日 > 休息日 > 自定义 > 无排课 */
    fun resolveModeForDay(
        control: ScheduleControlState,
        configs: Map<ScheduleMode, Int>,
        dayOfWeekBit: Int,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): ScheduleMode? {
        if (control.isEffectivelyPaused(nowEpochSec)) return null
        if (control.isLongHoliday) return ScheduleMode.LONG_HOLIDAY
        if (((configs[ScheduleMode.SCHOOL_DAY] ?: 0) and dayOfWeekBit) != 0) return ScheduleMode.SCHOOL_DAY
        if (((configs[ScheduleMode.REST_DAY] ?: 0) and dayOfWeekBit) != 0) return ScheduleMode.REST_DAY
        if (((configs[ScheduleMode.CUSTOM] ?: 0) and dayOfWeekBit) != 0) return ScheduleMode.CUSTOM
        return null
    }

    /**
     * 解析当前生效的课表容器（完全脱离旧周映射表）：
     * - 有效暂停中 → `null`
     * - 假期模式开关关闭 → [ScheduleTable.REGULAR]
     * - 假期模式开关开启 → [ScheduleTable.HOLIDAY]
     */
    fun resolveActiveTable(
        control: ScheduleControlState,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L
    ): ScheduleTable? {
        if (control.isEffectivelyPaused(nowEpochSec)) return null
        return control.activeScheduleTable
    }

    /**
     * 查询指定日期与指定课表下匹配的时段列表（先按 ISO 星期匹配 daysOfWeek，再按稳定排序返回）。
     */
    fun slotsForDate(
        date: LocalDate,
        table: ScheduleTable,
        allSlots: Collection<ScheduleSlotEntity>,
        includeDisabled: Boolean = false
    ): List<ScheduleSlotEntity> {
        val targetMode = table.toScheduleMode()
        val isoDay = date.dayOfWeek.value
        val matched = allSlots.filter { slot ->
            slot.mode == targetMode &&
                (includeDisabled || slot.enabled) &&
                isoDay in ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek)
        }
        return ScheduleDaysOfWeek.sortSlots(matched)
    }

    /**
     * 查询指定日期（默认今天）在当前生效课表下匹配的时段列表。
     * 暂停时返回空列表。
     */
    fun todaySlots(
        date: LocalDate,
        control: ScheduleControlState,
        allSlots: Collection<ScheduleSlotEntity>,
        nowEpochSec: Long = System.currentTimeMillis() / 1000L,
        includeDisabled: Boolean = false
    ): List<ScheduleSlotEntity> {
        val activeTable = resolveActiveTable(control, nowEpochSec) ?: return emptyList()
        return slotsForDate(date, activeTable, allSlots, includeDisabled = includeDisabled)
    }

    /**
     * v2 双课表跨天滚动查下一个闹钟（唯一权威运行时调度路径）：
     * - 无限期暂停 → `null`
     * - 定时暂停 → 搜索下界取 `max(now, pausedUntil)`（恢复时刻当天允许恰好等于恢复时间的那一场）
     * - 防重播 → 搜索下界取 `max(floor, lastFiredTriggerAt)`（严防同分钟重复唤醒）
     * - 从 `startDate = floor.toLocalDate()` 向后滚动扫描 `dayOffset in 0..7`（覆盖跨周日→周一 ISO 7→1）
     * - 仅匹配 `control.activeScheduleTable` 下 `enabled == true` 且 `date.dayOfWeek.value in slot.daysOfWeek` 的时段
     * - 同 `HH:mm` 不同星期有多条时段时精确命中各自 `slotId`
     */
    fun findNextTriggerV2(
        now: LocalDateTime,
        control: ScheduleControlState,
        allSlots: Collection<ScheduleSlotEntity>,
        zone: ZoneId = ZoneId.systemDefault()
    ): ScheduledSlotTrigger? {
        if (control.isPaused && control.pausedUntilEpochSec == null) return null

        var floor = now
        var floorIsResumeMoment = false

        control.pausedUntilEpochSec?.let { until ->
            if (control.isPaused) {
                val resumeAt = LocalDateTime.ofInstant(Instant.ofEpochSecond(until), zone)
                if (resumeAt.isAfter(floor)) {
                    floor = resumeAt
                    floorIsResumeMoment = true
                }
            }
        }
        control.lastFiredTriggerAt?.let { raw ->
            val fired = runCatching { LocalDateTime.parse(raw) }.getOrNull()
            if (fired != null && fired.isAfter(floor)) {
                floor = fired
                floorIsResumeMoment = false
            }
        }

        val activeMode = control.activeScheduleTable.toScheduleMode()
        val activeEnabledSlots = allSlots.filter { it.enabled && it.mode == activeMode }
        if (activeEnabledSlots.isEmpty()) return null

        val startDate = floor.toLocalDate()
        for (dayOffset in 0..7) {
            val date = startDate.plusDays(dayOffset.toLong())
            val isoDay = date.dayOfWeek.value
            val candidate = activeEnabledSlots
                .asSequence()
                .filter { isoDay in ScheduleDaysOfWeek.normalizeWithFallback(it.daysOfWeek) }
                .mapNotNull { slot ->
                    val normTime = ScheduleDaysOfWeek.normalizeTimeOrNull(slot.startTime) ?: return@mapNotNull null
                    val parsedTime = runCatching { LocalTime.parse(normTime) }.getOrNull() ?: return@mapNotNull null
                    slot to date.atTime(parsedTime)
                }
                .filter { (_, at) -> if (floorIsResumeMoment) !at.isBefore(floor) else at.isAfter(floor) }
                .minWithOrNull(compareBy<Pair<ScheduleSlotEntity, LocalDateTime>>({ it.second }, { it.first.id }))
            if (candidate != null) return ScheduledSlotTrigger(candidate.second, candidate.first)
        }
        return null
    }

    /**
     * 单链闹钟扫描（兼容旧签名）：
     * - 当存在双课表（REGULAR / HOLIDAY）时段或未提供旧 configs 时，直接委托给 [findNextTriggerV2]；
     * - 仅当只有旧四模式测试数据时回退旧逻辑以保持历史单测兼容。
     */
    fun findNextTrigger(
        now: LocalDateTime,
        control: ScheduleControlState,
        configs: Map<ScheduleMode, Int>,
        slotsProvider: (ScheduleMode) -> List<ScheduleSlotEntity>,
        zone: ZoneId = ZoneId.systemDefault()
    ): ScheduledSlotTrigger? {
        if (control.isPaused && control.pausedUntilEpochSec == null) return null

        val dualSlots = (slotsProvider(ScheduleMode.REGULAR) + slotsProvider(ScheduleMode.HOLIDAY))
            .filter { it.mode in ScheduleMode.DUAL_TABLES }
        if (dualSlots.isNotEmpty() || configs.isEmpty()) {
            return findNextTriggerV2(now, control, dualSlots, zone)
        }

        var floor = now
        var floorIsResumeMoment = false

        control.pausedUntilEpochSec?.let { until ->
            if (control.isPaused) {
                val resumeAt = LocalDateTime.ofInstant(Instant.ofEpochSecond(until), zone)
                if (resumeAt.isAfter(floor)) {
                    floor = resumeAt
                    floorIsResumeMoment = true
                }
            }
        }
        control.lastFiredTriggerAt?.let { raw ->
            val fired = runCatching { LocalDateTime.parse(raw) }.getOrNull()
            if (fired != null && fired.isAfter(floor)) {
                floor = fired
                floorIsResumeMoment = false
            }
        }

        val floorSec = floor.atZone(zone).toEpochSecond()
        val startDate = floor.toLocalDate()
        for (dayOffset in 0..7) {
            val date = startDate.plusDays(dayOffset.toLong())
            val mode = resolveModeForDay(control, configs, dayOfWeekBit(date), floorSec) ?: continue
            val candidate = slotsProvider(mode)
                .asSequence()
                .filter { it.enabled }
                .map { it to date.atTime(LocalTime.parse(it.startTime)) }
                // 恢复时刻当天允许“恰好等于恢复时间”的那一场；其余情况必须严格晚于起点
                .filter { (_, at) -> if (floorIsResumeMoment) !at.isBefore(floor) else at.isAfter(floor) }
                .minByOrNull { (_, at) -> at }
            if (candidate != null) return ScheduledSlotTrigger(candidate.second, candidate.first)
        }
        return null
    }
}
