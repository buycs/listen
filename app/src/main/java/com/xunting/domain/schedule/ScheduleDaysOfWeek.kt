package com.xunting.domain.schedule

import androidx.room.TypeConverter
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import kotlinx.serialization.Serializable

/** 排课结构/协议版本号：旧版四模式与周映射（无 daysOfWeek） */
const val SCHEDULE_SCHEMA_VERSION_LEGACY: Int = 1

/** 排课结构/协议版本号：两套课表（REGULAR / HOLIDAY）+ 时段级 daysOfWeek */
const val SCHEDULE_SCHEMA_VERSION_V2: Int = 2

/**
 * 新版两套课表容器枚举：
 * - REGULAR：常规课表（由每条时段的 daysOfWeek 控制生效星期）
 * - HOLIDAY：假期课表（假期模式开关开启时整体接管生效）
 */
@Serializable
enum class ScheduleTable {
    REGULAR,
    HOLIDAY;

    fun toScheduleMode(): ScheduleMode = when (this) {
        REGULAR -> ScheduleMode.REGULAR
        HOLIDAY -> ScheduleMode.HOLIDAY
    }

    fun displayName(): String = when (this) {
        REGULAR -> "常规课表"
        HOLIDAY -> "假期课表"
    }
}

/**
 * 两套课表 + 时段级 ISO 星期（1=周一 ... 7=周日）规范化、格式化与排序统一工具类。
 * 供 Room 转换、迁移器、精准冲突内核、备份分享及双端（Android / Web）复用。
 */
object ScheduleDaysOfWeek {
    /** 全周（每天）：1..7 */
    val ALL_DAYS: List<Int> = listOf(1, 2, 3, 4, 5, 6, 7)

    /** 工作日：周一~周五 */
    val WEEKDAYS: List<Int> = listOf(1, 2, 3, 4, 5)

    /** 周末：周六~周日 */
    val WEEKEND: List<Int> = listOf(6, 7)

    /** 数据库默认全周逗号串 */
    const val ALL_CSV: String = "1,2,3,4,5,6,7"

    private val TIME_LOOSE_REGEX = Regex("^(\\d{1,2}):(\\d{2})$")

    /**
     * 严格规范化星期集合：校验全部位于 1..7、去重升序且非空。
     * 用于新建/编辑保存与内核校验；空集合或越界值直接抛 [IllegalArgumentException]。
     */
    fun normalizeStrict(raw: Collection<Int>): List<Int> {
        if (raw.isEmpty()) {
            throw IllegalArgumentException("至少选择一天星期")
        }
        val distinct = sortedSetOf<Int>()
        for (day in raw) {
            if (day !in 1..7) {
                throw IllegalArgumentException("星期取值非法：$day（有效范围为 1..7）")
            }
            distinct.add(day)
        }
        return distinct.toList()
    }

    /** 宽容校验：仅当全部元素位于 1..7 且非空时返回去重升序列表，否则返回 null */
    fun normalizeOrNull(raw: Collection<Int>): List<Int>? {
        if (raw.isEmpty()) return null
        val distinct = sortedSetOf<Int>()
        for (day in raw) {
            if (day !in 1..7) return null
            distinct.add(day)
        }
        return distinct.toList()
    }

    /** 读库/脏数据兜底规范化：保留合法的 1..7 去重升序；若结果为空则回退 [fallback] */
    fun normalizeWithFallback(
        raw: Collection<Int>,
        fallback: List<Int> = ALL_DAYS
    ): List<Int> {
        val valid = raw.filter { it in 1..7 }.distinct().sorted()
        return if (valid.isNotEmpty()) valid else fallback
    }

    /** 解析数据库存储串（兼容 `"1,2,3,4,5"` 与 `"[1,2,3,4,5]"`）；空或异常兜底 [ALL_DAYS] */
    fun parseStorageString(raw: String?): List<Int> {
        val cleaned = raw?.trim().orEmpty()
        if (cleaned.isEmpty()) return ALL_DAYS
        val inner = cleaned.removePrefix("[").removeSuffix("]").trim()
        if (inner.isEmpty()) return ALL_DAYS
        val parsed = inner.split(',', ';', ' ')
            .mapNotNull { token -> token.trim().toIntOrNull() }
        return normalizeWithFallback(parsed, fallback = ALL_DAYS)
    }

    /** 严格序列化为去重升序逗号串（用于写入与校验） */
    fun toStorageString(days: Collection<Int>): String =
        normalizeStrict(days).joinToString(",")

    /** 将旧版 7 位星期掩码（bit0=周一..bit6=周日）转为 ISO 星期列表（1..7） */
    fun fromWeekdayMask(mask: Int): List<Int> =
        (1..7).filter { day -> (mask and (1 shl (day - 1))) != 0 }

    /** 将 ISO 星期列表（1..7）转为 7 位星期掩码（bit0=周一..bit6=周日） */
    fun toWeekdayMask(days: Collection<Int>): Int {
        var mask = 0
        days.forEach { day ->
            if (day in 1..7) {
                mask = mask or (1 shl (day - 1))
            }
        }
        return mask
    }

    /**
     * 新建时段默认星期：
     * - 常规课表：空集合（不预选，强制用户手动勾选）
     * - 假期课表：全选 `[1,2,3,4,5,6,7]`
     */
    fun defaultDaysForNewSlot(table: ScheduleTable): List<Int> = when (table) {
        ScheduleTable.REGULAR -> emptyList()
        ScheduleTable.HOLIDAY -> ALL_DAYS
    }

    fun defaultDaysForNewSlot(mode: ScheduleMode): List<Int> = when (mode) {
        ScheduleMode.HOLIDAY, ScheduleMode.LONG_HOLIDAY -> ALL_DAYS
        else -> emptyList()
    }

    private fun shortChar(day: Int): String = when (day) {
        1 -> "一"
        2 -> "二"
        3 -> "三"
        4 -> "四"
        5 -> "五"
        6 -> "六"
        7 -> "日"
        else -> "?"
    }

    /**
     * 星期徽章文案格式化：
     * - `[1..7]` → `每天`
     * - `[1..5]` → `工作日`
     * - `[6,7]` → `周末`
     * - 单日 `[3]` → `仅周三`
     * - 其他组合 `[1,3,5]` → `周一、三、五`
     */
    fun formatBadge(days: Collection<Int>): String {
        val normalized = days.filter { it in 1..7 }.distinct().sorted()
        return when {
            normalized.isEmpty() -> ""
            normalized == ALL_DAYS -> "每天"
            normalized == WEEKDAYS -> "工作日"
            normalized == WEEKEND -> "周末"
            normalized.size == 1 -> "仅周${shortChar(normalized[0])}"
            else -> "周" + normalized.joinToString("、") { shortChar(it) }
        }
    }

    /** 规范化时间字符串为 `HH:mm`（兼容 `7:05` → `07:05`），非法返回 null */
    fun normalizeTimeOrNull(raw: String): String? {
        val match = TIME_LOOSE_REGEX.matchEntire(raw.trim()) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return "%02d:%02d".format(hour, minute)
    }

    /** 严格规范化时间字符串，非法抛 [IllegalArgumentException] */
    fun normalizeTimeStrict(raw: String): String =
        normalizeTimeOrNull(raw)
            ?: throw IllegalArgumentException("时间格式应为 HH:mm，例如 16:25")

    /**
     * 稳定排序比较器：
     * 规范化 `HH:mm` 升序 → `min(daysOfWeek)` 升序 → `id` 升序。
     */
    val SLOT_COMPARATOR: Comparator<ScheduleSlotEntity> = Comparator { a, b ->
        val timeA = normalizeTimeOrNull(a.startTime) ?: a.startTime.trim()
        val timeB = normalizeTimeOrNull(b.startTime) ?: b.startTime.trim()
        val byTime = timeA.compareTo(timeB)
        if (byTime != 0) return@Comparator byTime
        val minDayA = a.daysOfWeek.filter { it in 1..7 }.minOrNull() ?: 8
        val minDayB = b.daysOfWeek.filter { it in 1..7 }.minOrNull() ?: 8
        val byDay = minDayA.compareTo(minDayB)
        if (byDay != 0) return@Comparator byDay
        a.id.compareTo(b.id)
    }

    /** 按统一稳定规则排序时段列表 */
    fun sortSlots(slots: Collection<ScheduleSlotEntity>): List<ScheduleSlotEntity> =
        slots.sortedWith(SLOT_COMPARATOR)
}

/**
 * Room TypeConverter：时段 `days_of_week` 列（逗号串 `TEXT`）与 `List<Int>` 双向转换。
 * - 读库时对空串/异常值兜底为 `[1..7]`，避免损坏旧数据导致崩溃；
 * - 写库时规范化去重升序，若为空集合兜底 `ALL_CSV`（业务保存校验已在 Kernel 层严格拦截空集合）。
 */
class ScheduleDaysOfWeekConverters {
    @TypeConverter
    fun fromDaysList(days: List<Int>?): String {
        val normalized = days?.let { ScheduleDaysOfWeek.normalizeWithFallback(it, ScheduleDaysOfWeek.ALL_DAYS) }
            ?: ScheduleDaysOfWeek.ALL_DAYS
        return normalized.joinToString(",")
    }

    @TypeConverter
    fun toDaysList(raw: String?): List<Int> =
        ScheduleDaysOfWeek.parseStorageString(raw)
}
