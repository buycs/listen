package com.xunting.domain.schedule

import com.xunting.data.db.ModeWeekdayConfigEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity

/**
 * 统一排课迁移器输入：
 * 同时服务于 Room 15 -> 16 升级、旧版完整备份导入与旧版模块化分享包导入。
 */
data class LegacyScheduleMigrationInput(
    val slots: List<ScheduleSlotEntity>,
    val steps: List<ScheduleStepEntity>,
    val weekdayConfigs: List<ModeWeekdayConfigEntity>,
    val legacyLongHolidayEnabled: Boolean = false,
    /** 原「长假接管」目标旧模式（默认 LONG_HOLIDAY；兼容老数据接管了已绑定星期模式如 REST_DAY 的防静音兜底） */
    val legacyHolidayTargetMode: ScheduleMode = ScheduleMode.LONG_HOLIDAY
)

/**
 * 统一排课迁移器输出（schemaVersion = 2）：
 * - [slots] 仅包含 [ScheduleMode.REGULAR] 与 [ScheduleMode.HOLIDAY]，每条时段均有去重升序且非空的 `daysOfWeek`；
 * - [slotIdMap] / [stepIdMap] 映射旧 ID -> 迁移后主记录 ID，确保备份/分享中的 play_logs、快照等外键 100% 闭环；
 * - [antiMuteFallbackCopiedSlots] 记录防静音兜底复制到假期课表的时段数；
 * - [holidayCollisionMergedCount] 记录多未绑定旧模式在假期课表同 HH:mm 碰撞合并的次数。
 */
data class LegacyScheduleMigrationOutput(
    val scheduleSchemaVersion: Int = SCHEDULE_SCHEMA_VERSION_V2,
    val slots: List<ScheduleSlotEntity>,
    val steps: List<ScheduleStepEntity>,
    val holidayModeEnabled: Boolean,
    val slotIdMap: Map<Long, Long>,
    val stepIdMap: Map<Long, Long>,
    val antiMuteFallbackCopiedSlots: Int = 0,
    val holidayCollisionMergedCount: Int = 0
)

/**
 * 旧版四模式与周映射 -> 新版两套课表 + `daysOfWeek` 的**唯一**纯逻辑迁移器。
 * 严禁在 Room Migration、BackupMergePlanner 或 BackupAppendMerger 中另写第二套迁移规则。
 *
 * 迁移规则：
 * 1. 读取旧周映射（周一~周日）：
 *    - 被任一天绑定过的旧每周模式（SCHOOL_DAY / REST_DAY / CUSTOM）→ 迁入 `REGULAR`，
 *      `daysOfWeek` 为该模式绑定的星期列表（互斥清洗后天然零冲突）；
 *    - 未被任何一天绑定的旧每周模式，以及 `LONG_HOLIDAY` → 迁入 `HOLIDAY`，
 *      `daysOfWeek` 统一设为 `[1,2,3,4,5,6,7]`（每天）；
 *    - 多未绑定模式在 `HOLIDAY` 同 `HH:mm` 碰撞时，按确定性优先级 `LONG_HOLIDAY > CUSTOM > REST_DAY > SCHOOL_DAY`
 *      → `enabled`（启用优先）→ `id` 升序选出主时段，并将其他碰撞时段步骤按原顺序追加合并到主时段（不崩溃、不丢步骤）。
 * 2. 「长假接管」→「假期模式开关」状态精准迁移 + 防静音兜底：
 *    - 关闭 → `holidayModeEnabled = false`（`REGULAR` 生效）；
 *    - 开启 → `holidayModeEnabled = true`（`HOLIDAY` 生效）；
 *    - 若开启且迁入 `HOLIDAY` 的时段为空，同时原接管目标模式存在时段（例如接管了已绑定星期的 `REST_DAY`），
 *      则将该目标模式时段与步骤深拷贝一份到 `HOLIDAY`（`daysOfWeek = [1..7]`），避免升级后突然静音。
 * 3. 无损保留时段名称、音量覆盖、启用开关、步骤列表、计划关联及播放进度字段。
 */
object LegacyScheduleMigrator {

    private const val DEFAULT_SCHOOL_MASK = 0b0011111 // 周一~周五
    private const val DEFAULT_REST_MASK = 0b1100000   // 周六~周日

    private val WEEKLY_PRIORITY: List<ScheduleMode> = listOf(
        ScheduleMode.SCHOOL_DAY,
        ScheduleMode.REST_DAY,
        ScheduleMode.CUSTOM
    )

    private fun holidayCollisionPriority(mode: ScheduleMode): Int = when (mode) {
        ScheduleMode.LONG_HOLIDAY -> 0
        ScheduleMode.CUSTOM -> 1
        ScheduleMode.REST_DAY -> 2
        ScheduleMode.SCHOOL_DAY -> 3
        ScheduleMode.HOLIDAY -> 4
        ScheduleMode.REGULAR -> 5
    }

    /** 判断输入中是否包含任何需要迁移的旧版四模式时段 */
    fun hasLegacySlots(slots: Collection<ScheduleSlotEntity>): Boolean =
        slots.any { it.mode.isLegacyMode() }

    /**
     * 解析旧版每周模式互斥绑定星期：
     * - 显式给出的模式（即使 `weekdaysMask = 0`）严格尊重为原值；
     * - 缺失的每周模式按旧版默认（上学=1..5、休息=6..7、自定义=0）补齐；
     * - 按 `SCHOOL_DAY > REST_DAY > CUSTOM` 顺序执行互斥清洗，防止历史脏数据导致同一天双绑。
     */
    private fun resolveBoundDaysByLegacyMode(
        weekdayConfigs: List<ModeWeekdayConfigEntity>
    ): Map<ScheduleMode, List<Int>> {
        val rawByMode = LinkedHashMap<ScheduleMode, Int>()
        weekdayConfigs.forEach { cfg ->
            rawByMode[cfg.mode] = cfg.weekdaysMask and ScheduleModeResolver.ALL_DAYS_MASK
        }
        val effectiveMasks = mapOf(
            ScheduleMode.SCHOOL_DAY to (rawByMode[ScheduleMode.SCHOOL_DAY] ?: DEFAULT_SCHOOL_MASK),
            ScheduleMode.REST_DAY to (rawByMode[ScheduleMode.REST_DAY] ?: DEFAULT_REST_MASK),
            ScheduleMode.CUSTOM to (rawByMode[ScheduleMode.CUSTOM] ?: 0)
        )
        var claimed = 0
        val result = LinkedHashMap<ScheduleMode, List<Int>>()
        for (mode in WEEKLY_PRIORITY) {
            val exclusiveMask = (effectiveMasks[mode] ?: 0) and claimed.inv() and ScheduleModeResolver.ALL_DAYS_MASK
            claimed = claimed or exclusiveMask
            result[mode] = ScheduleDaysOfWeek.fromWeekdayMask(exclusiveMask)
        }
        return result
    }

    fun migrate(input: LegacyScheduleMigrationInput): LegacyScheduleMigrationOutput {
        val stepsBySlotId = input.steps.groupBy { it.slotId }
        val boundDaysByMode = resolveBoundDaysByLegacyMode(input.weekdayConfigs)

        // 记录已占用 ID，用于碰撞合并或防静音兜底复制时分配不冲突新 ID
        var nextSyntheticSlotId = (input.slots.maxOfOrNull { it.id } ?: 0L).coerceAtLeast(0L) + 1L
        var nextSyntheticStepId = (input.steps.maxOfOrNull { it.id } ?: 0L).coerceAtLeast(0L) + 1L

        val usedSlotIds = mutableSetOf<Long>()
        val slotIdMap = LinkedHashMap<Long, Long>()
        val stepIdMap = LinkedHashMap<Long, Long>()

        val regularSlots = mutableListOf<ScheduleSlotEntity>()
        val regularSteps = mutableListOf<ScheduleStepEntity>()

        // 暂存需要迁入 HOLIDAY 的候选条目（供多未绑定模式同 HH:mm 确定性碰撞合并）
        data class HolidayCandidate(
            val originalMode: ScheduleMode,
            val normalizedTime: String,
            val slot: ScheduleSlotEntity,
            val steps: List<ScheduleStepEntity>
        )

        val holidayCandidates = mutableListOf<HolidayCandidate>()
        val alreadyHolidaySlots = mutableListOf<ScheduleSlotEntity>()
        val alreadyHolidaySteps = mutableListOf<ScheduleStepEntity>()

        for (rawSlot in input.slots) {
            val normTime = ScheduleDaysOfWeek.normalizeTimeOrNull(rawSlot.startTime) ?: rawSlot.startTime.trim()
            val slotSteps = stepsBySlotId[rawSlot.id].orEmpty().sortedBy { it.orderIndex }

            when (rawSlot.mode) {
                ScheduleMode.REGULAR -> {
                    val assignedSlotId = if (rawSlot.id > 0L && usedSlotIds.add(rawSlot.id)) {
                        rawSlot.id
                    } else {
                        nextSyntheticSlotId++.also { usedSlotIds.add(it) }
                    }
                    slotIdMap[rawSlot.id] = assignedSlotId
                    val cleanDays = ScheduleDaysOfWeek.normalizeWithFallback(rawSlot.daysOfWeek)
                    regularSlots += rawSlot.copy(
                        id = assignedSlotId,
                        mode = ScheduleMode.REGULAR,
                        startTime = normTime,
                        daysOfWeek = cleanDays
                    )
                    slotSteps.forEachIndexed { idx, step ->
                        val stepId = if (step.id > 0L) step.id else nextSyntheticStepId++
                        stepIdMap[step.id] = stepId
                        regularSteps += step.copy(id = stepId, slotId = assignedSlotId, orderIndex = idx)
                    }
                }

                ScheduleMode.HOLIDAY -> {
                    val assignedSlotId = if (rawSlot.id > 0L && usedSlotIds.add(rawSlot.id)) {
                        rawSlot.id
                    } else {
                        nextSyntheticSlotId++.also { usedSlotIds.add(it) }
                    }
                    slotIdMap[rawSlot.id] = assignedSlotId
                    val cleanDays = ScheduleDaysOfWeek.normalizeWithFallback(rawSlot.daysOfWeek)
                    alreadyHolidaySlots += rawSlot.copy(
                        id = assignedSlotId,
                        mode = ScheduleMode.HOLIDAY,
                        startTime = normTime,
                        daysOfWeek = cleanDays
                    )
                    slotSteps.forEachIndexed { idx, step ->
                        val stepId = if (step.id > 0L) step.id else nextSyntheticStepId++
                        stepIdMap[step.id] = stepId
                        alreadyHolidaySteps += step.copy(id = stepId, slotId = assignedSlotId, orderIndex = idx)
                    }
                }

                ScheduleMode.SCHOOL_DAY,
                ScheduleMode.REST_DAY,
                ScheduleMode.CUSTOM -> {
                    val boundDays = boundDaysByMode[rawSlot.mode].orEmpty()
                    if (boundDays.isNotEmpty()) {
                        // 被周一~周日任意一天绑定过的旧模式 → 迁入 REGULAR，保留绑定星期（互斥零冲突）
                        val assignedSlotId = if (rawSlot.id > 0L && usedSlotIds.add(rawSlot.id)) {
                            rawSlot.id
                        } else {
                            nextSyntheticSlotId++.also { usedSlotIds.add(it) }
                        }
                        slotIdMap[rawSlot.id] = assignedSlotId
                        regularSlots += rawSlot.copy(
                            id = assignedSlotId,
                            mode = ScheduleMode.REGULAR,
                            startTime = normTime,
                            daysOfWeek = boundDays
                        )
                        slotSteps.forEachIndexed { idx, step ->
                            val stepId = if (step.id > 0L) step.id else nextSyntheticStepId++
                            stepIdMap[step.id] = stepId
                            regularSteps += step.copy(id = stepId, slotId = assignedSlotId, orderIndex = idx)
                        }
                    } else {
                        // 未被任何一天绑定 → 候选迁入 HOLIDAY（每天）
                        holidayCandidates += HolidayCandidate(
                            originalMode = rawSlot.mode,
                            normalizedTime = normTime,
                            slot = rawSlot.copy(startTime = normTime),
                            steps = slotSteps
                        )
                    }
                }

                ScheduleMode.LONG_HOLIDAY -> {
                    // 原长假期模式 → 候选迁入 HOLIDAY（每天）
                    holidayCandidates += HolidayCandidate(
                        originalMode = rawSlot.mode,
                        normalizedTime = normTime,
                        slot = rawSlot.copy(startTime = normTime),
                        steps = slotSteps
                    )
                }
            }
        }

        val holidaySlots = alreadyHolidaySlots.toMutableList()
        val holidaySteps = alreadyHolidaySteps.toMutableList()
        var holidayCollisionMergedCount = 0

        // 按规范化 HH:mm 分组处理 HOLIDAY 候选，确保多个未绑定旧模式碰撞时确定性合并且不丢步骤
        val groupedCandidates = holidayCandidates.groupBy { it.normalizedTime }
        for ((timeKey, group) in groupedCandidates.toSortedMap()) {
            val ordered = group.sortedWith(
                compareBy<HolidayCandidate>(
                    { holidayCollisionPriority(it.originalMode) },
                    { if (it.slot.enabled) 0 else 1 },
                    { it.slot.id }
                )
            )
            val primary = ordered.first()
            val primarySlotId = if (primary.slot.id > 0L && usedSlotIds.add(primary.slot.id)) {
                primary.slot.id
            } else {
                nextSyntheticSlotId++.also { usedSlotIds.add(it) }
            }
            val anyEnabled = ordered.any { it.slot.enabled }
            val mergedSlot = primary.slot.copy(
                id = primarySlotId,
                mode = ScheduleMode.HOLIDAY,
                startTime = timeKey,
                enabled = anyEnabled,
                daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
            )
            holidaySlots += mergedSlot

            var nextOrder = 0
            ordered.forEachIndexed { idx, candidate ->
                if (idx > 0) holidayCollisionMergedCount++
                slotIdMap[candidate.slot.id] = primarySlotId
                candidate.steps.forEach { step ->
                    val stepId = if (step.id > 0L) step.id else nextSyntheticStepId++
                    stepIdMap[step.id] = stepId
                    holidaySteps += step.copy(
                        id = stepId,
                        slotId = primarySlotId,
                        orderIndex = nextOrder++
                    )
                }
            }
        }

        // 防静音兜底：
        // 若升级前「长假接管」处于开启状态、且迁入 HOLIDAY 的时段为空，
        // 而原接管目标模式（如某已绑定星期的模式 REST_DAY）下存在时段，
        // 则复制一份目标模式时段至 HOLIDAY（daysOfWeek = [1..7]），避免升级后突然变空不响。
        var antiMuteFallbackCopiedSlots = 0
        if (input.legacyLongHolidayEnabled && holidaySlots.isEmpty()) {
            val fallbackSources = input.slots
                .filter { it.mode == input.legacyHolidayTargetMode }
                .sortedWith(compareBy({ ScheduleDaysOfWeek.normalizeTimeOrNull(it.startTime) ?: it.startTime }, { it.id }))
            if (fallbackSources.isNotEmpty()) {
                for (src in fallbackSources) {
                    val newSlotId = nextSyntheticSlotId++
                    usedSlotIds.add(newSlotId)
                    val normTime = ScheduleDaysOfWeek.normalizeTimeOrNull(src.startTime) ?: src.startTime.trim()
                    holidaySlots += src.copy(
                        id = newSlotId,
                        mode = ScheduleMode.HOLIDAY,
                        startTime = normTime,
                        daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
                    )
                    val srcSteps = stepsBySlotId[src.id].orEmpty().sortedBy { it.orderIndex }
                    srcSteps.forEachIndexed { idx, step ->
                        val newStepId = nextSyntheticStepId++
                        holidaySteps += step.copy(
                            id = newStepId,
                            slotId = newSlotId,
                            orderIndex = idx
                        )
                    }
                    antiMuteFallbackCopiedSlots++
                }
            }
        }

        // 输出稳定排序：课表顺序 REGULAR -> HOLIDAY，课表内按 HH:mm -> min(daysOfWeek) -> id
        val sortedSlots = ScheduleDaysOfWeek.sortSlots(regularSlots) +
            ScheduleDaysOfWeek.sortSlots(holidaySlots)
        val sortedSteps = (regularSteps + holidaySteps)
            .sortedWith(compareBy({ it.slotId }, { it.orderIndex }, { it.id }))

        return LegacyScheduleMigrationOutput(
            scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
            slots = sortedSlots,
            steps = sortedSteps,
            holidayModeEnabled = input.legacyLongHolidayEnabled,
            slotIdMap = slotIdMap,
            stepIdMap = stepIdMap,
            antiMuteFallbackCopiedSlots = antiMuteFallbackCopiedSlots,
            holidayCollisionMergedCount = holidayCollisionMergedCount
        )
    }
}
