package com.xunting.data.model

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.jsonArray
import java.util.UUID

/**
 * 多孩角色配置（仅存角色元数据，不持有任何历史账本数据）。
 * 所有多角色 UI 仅在 roles.size >= 2 时启用，0 或 1 个角色保持单孩零打扰。
 */
@Serializable
data class ChildRole(
    val id: String,
    val name: String,
    val colorHex: String = ChildRolePolicy.PRESET_COLORS.first(),
    val dailyTargetMinutes: Int = ChildRolePolicy.DEFAULT_DAILY_TARGET_MINUTES
)

/**
 * 角色校验、规范化与多选标签编解码纯函数（无 Android 依赖，便于单测）。
 */
object ChildRolePolicy {
    const val MAX_NAME_LENGTH = 8
    const val MIN_DAILY_TARGET_MINUTES = 5
    const val MAX_DAILY_TARGET_MINUTES = 600
    const val DEFAULT_DAILY_TARGET_MINUTES = 60
    const val UNASSIGNED_FILTER = "UNASSIGNED"
    const val ALL_FILTER = "ALL"

    /** 6 个低饱和度区分色：鼠尾草绿 / 雾霾蓝 / 暖陶橙 / 烟灰紫 / 干枯玫瑰 / 灰青蓝 */
    val PRESET_COLORS: List<String> = listOf(
        "#4E8A6E",
        "#5B7FA6",
        "#C2845A",
        "#8A6DA8",
        "#B86B77",
        "#6B8E9B"
    )

    private val COLOR_REGEX = Regex("^#[0-9A-Fa-f]{6}$")
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun isMultiRoleEnabled(roles: List<ChildRole>): Boolean = roles.size >= 2

    fun normalizeName(raw: String?): String = raw?.trim().orEmpty().take(MAX_NAME_LENGTH)

    fun requireValidName(raw: String?): String {
        val normalized = normalizeName(raw)
        require(normalized.isNotEmpty()) { "角色名称不能为空" }
        return normalized
    }

    fun requireValidDailyTargetMinutes(minutes: Int): Int {
        require(minutes in MIN_DAILY_TARGET_MINUTES..MAX_DAILY_TARGET_MINUTES) {
            "角色每日目标需在 $MIN_DAILY_TARGET_MINUTES～$MAX_DAILY_TARGET_MINUTES 分钟之间"
        }
        return minutes
    }

    fun sanitizeDailyTargetMinutes(minutes: Int): Int =
        if (minutes <= 0) DEFAULT_DAILY_TARGET_MINUTES
        else minutes.coerceIn(MIN_DAILY_TARGET_MINUTES, MAX_DAILY_TARGET_MINUTES)

    fun normalizeColorHex(raw: String?, fallbackIndex: Int = 0): String {
        val clean = raw?.trim()?.uppercase().orEmpty()
        if (COLOR_REGEX.matches(clean)) return clean
        val safeIndex = ((fallbackIndex % PRESET_COLORS.size) + PRESET_COLORS.size) % PRESET_COLORS.size
        return PRESET_COLORS[safeIndex]
    }

    fun nextPresetColor(existingCount: Int): String {
        val safeIndex = ((existingCount % PRESET_COLORS.size) + PRESET_COLORS.size) % PRESET_COLORS.size
        return PRESET_COLORS[safeIndex]
    }

    fun generateId(existingIds: Set<String>): String {
        var candidate: String
        do {
            candidate = "r_" + UUID.randomUUID().toString().replace("-", "").take(8)
        } while (candidate in existingIds)
        return candidate
    }

    /** 去重、去空并保持原有顺序 */
    fun normalizeRoleIds(ids: Iterable<String>?): List<String> =
        ids?.toList().orEmpty()
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .distinct()

    fun parseRoleIds(rawJson: String?): List<String> {
        if (rawJson.isNullOrBlank()) return emptyList()
        return runCatching {
            val array = json.parseToJsonElement(rawJson).jsonArray
            normalizeRoleIds(array.mapNotNull { (it as? JsonPrimitive)?.content })
        }.getOrElse { emptyList() }
    }

    fun encodeRoleIds(ids: Iterable<String>?): String {
        val normalized = normalizeRoleIds(ids)
        return if (normalized.isEmpty()) "[]" else json.encodeToString(normalized)
    }

    fun normalizeRoleIdsJson(rawJson: String?): String = encodeRoleIds(parseRoleIds(rawJson))

    /**
     * 严格校验并规范化单个角色（新建/编辑/远端 UPSERT_ROLE 使用）：
     * - 名称去首尾空白、非空、最多 8 字；
     * - id 缺失时生成稳定唯一短 ID；
     * - 颜色非法/缺失时按序号轮换预设色；
     * - dailyTargetMinutes == 0 视为未传，沿用默认目标；其余必须在 5..600。
     */
    fun normalizeRoleForSave(
        raw: ChildRole,
        existing: List<ChildRole> = emptyList(),
        defaultDailyTargetMinutes: Int = DEFAULT_DAILY_TARGET_MINUTES
    ): ChildRole {
        val name = requireValidName(raw.name)
        val existingIds = existing.map { it.id }.toSet()
        val id = raw.id.trim().ifEmpty { generateId(existingIds) }
        val color = normalizeColorHex(raw.colorHex, fallbackIndex = existing.size)
        val target = if (raw.dailyTargetMinutes == 0) {
            requireValidDailyTargetMinutes(defaultDailyTargetMinutes)
        } else {
            requireValidDailyTargetMinutes(raw.dailyTargetMinutes)
        }
        return ChildRole(id = id, name = name, colorHex = color, dailyTargetMinutes = target)
    }

    /** 整表保存：逐条校验并补齐/去重 ID */
    fun normalizeRolesForSave(
        roles: List<ChildRole>,
        defaultDailyTargetMinutes: Int = DEFAULT_DAILY_TARGET_MINUTES
    ): List<ChildRole> {
        val result = mutableListOf<ChildRole>()
        roles.forEach { raw ->
            val normalized = normalizeRoleForSave(raw, existing = result, defaultDailyTargetMinutes = defaultDailyTargetMinutes)
            val idx = result.indexOfFirst { it.id == normalized.id }
            if (idx >= 0) result[idx] = normalized else result += normalized
        }
        return result
    }

    /** 读取持久化/备份 JSON 时宽松解析：跳过非法条目，缺失字段回退默认值 */
    fun parseRolesJson(rawJson: String?): List<ChildRole> {
        if (rawJson.isNullOrBlank()) return emptyList()
        val decoded = runCatching { json.decodeFromString<List<ChildRole>>(rawJson) }.getOrNull()
            ?: return emptyList()
        val result = mutableListOf<ChildRole>()
        decoded.forEachIndexed { index, raw ->
            val name = normalizeName(raw.name)
            if (name.isEmpty()) return@forEachIndexed
            val id = raw.id.trim().ifEmpty { generateId(result.map { it.id }.toSet()) }
            if (result.any { it.id == id }) return@forEachIndexed
            val color = normalizeColorHex(raw.colorHex, fallbackIndex = index)
            val target = sanitizeDailyTargetMinutes(raw.dailyTargetMinutes)
            result += ChildRole(id = id, name = name, colorHex = color, dailyTargetMinutes = target)
        }
        return result
    }

    fun encodeRolesJson(roles: List<ChildRole>): String = json.encodeToString(roles)
}
