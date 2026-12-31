package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity

/**
 * 排课精准冲突与扣减内核的数据访问抽象：
 * 生产环境由 Room DAO 适配器在 `withTransaction` 内实现；JVM 单测可直接注入内存实现。
 */
interface ScheduleMutationStore {
    suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity>
    suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity>
    suspend fun insertSlot(slot: ScheduleSlotEntity): Long
    suspend fun updateSlot(slot: ScheduleSlotEntity)
    suspend fun deleteSlot(slotId: Long)
    suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long>
    suspend fun deleteStepsBySlot(slotId: Long)
}

/** 批量写入策略 */
enum class ScheduleWriteStrategy {
    /** 覆盖目标课表：清空目标课表全部旧时段与步骤，原样写入所选源时段 */
    OVERWRITE_TARGET,

    /** 合并写入目标课表：无冲突直接写入，有冲突按 [ScheduleMergeConflictPolicy] 处理 */
    MERGE
}

/** 合并写入时的冲突处理策略 */
enum class ScheduleMergeConflictPolicy {
    /** 跳过冲突源时段并记录明细 */
    SKIP,

    /** 精准扣减目标冲突时段的重叠星期（剩余非空则保留缩减后的旧时段，剩余为空则删除），随后原样写入新源时段 */
    REPLACE
}

/** 单条目标撞车明细（包含精确重叠星期） */
data class SlotDayOverlap(
    val targetSlotId: Long,
    val targetLabel: String,
    val targetEnabled: Boolean,
    val targetDays: List<Int>,
    val overlapDays: List<Int>
)

/** 一条源时段/编辑时段与目标课表的结构化冲突报告 */
data class SlotConflictDetail(
    val sourceSlotId: Long,
    val sourceLabel: String,
    val normalizedStartTime: String,
    val sourceDays: List<Int>,
    val overlaps: List<SlotDayOverlap>
) {
    /** 全部重叠星期（去重升序） */
    val allOverlapDays: List<Int>
        get() = overlaps.flatMap { it.overlapDays }.distinct().sorted()
}

/** 单条时段新增/编辑冲突异常（携带精确冲突明细，供 UI/远控直接提示撞了哪几天） */
class ScheduleSlotConflictException(
    val conflict: SlotConflictDetail
) : IllegalStateException(
    "与 ${conflict.normalizedStartTime} 已有时段冲突（重叠：${ScheduleDaysOfWeek.formatBadge(conflict.allOverlapDays)}）"
)

/** 待写入的源时段 + 步骤包 */
data class IncomingSlotBundle(
    val slot: ScheduleSlotEntity,
    val steps: List<ScheduleStepEntity> = emptyList()
)

/** 批量写入结果 */
data class ScheduleBatchWriteResult(
    val insertedSlots: Int = 0,
    val skippedSlots: Int = 0,
    /** MERGE + REPLACE 时因存在星期重叠而被精准扣减并成功写入新源时段的源时段数 */
    val replacedSourceSlots: Int = 0,
    /** 目标课表中被精准扣减（保留剩余星期）的旧时段数 */
    val shrunkExistingSlots: Int = 0,
    /** 目标课表中被完全覆盖（剩余星期为空）而删除的旧时段数 */
    val deletedExistingSlots: Int = 0,
    val insertedSteps: Int = 0,
    /** 新写入的目标时段 ID 列表（不含跳过项） */
    val targetSlotIds: List<Long> = emptyList(),
    /** 源 slotId -> 新写入目标 slotId 映射 */
    val slotIdMap: Map<Long, Long> = emptyMap(),
    /** 源 stepId -> 新写入目标 stepId 映射 */
    val stepIdMap: Map<Long, Long> = emptyMap(),
    /** 冲突明细（SKIP 下记录被跳过项；REPLACE 下记录触发扣减的明细） */
    val conflicts: List<SlotConflictDetail> = emptyList()
)

/**
 * 排课唯一精准冲突、复制、单条编辑与导入扣减内核（纯 Kotlin，事务内调用）。
 * 所有路径（排课内复制、跨表导入、完整备份恢复、模块化分享恢复/追加）均统一复用本内核：
 * 1. 源时段 `daysOfWeek` 始终原封不动保留（仅去重升序规范化），绝不自动改写成「每天」；
 * 2. 冲突判定严格为：同一目标课表 + 规范化 `HH:mm` 相同 + `daysOfWeek` 交集非空（**包含已停用时段**）；
 * 3. 单条新增/编辑遇冲突直接抛 [ScheduleSlotConflictException]，绝不自动扣减其他时段；
 * 4. `MERGE + REPLACE` 对每条撞车旧时段执行集合差集扣减 `remaining = existing - incoming`；
 * 5. 全部步骤深拷贝时生成新主键并连续重排 `orderIndex`，完整保留所有业务字段。
 */
object ScheduleMutationKernel {

    /**
     * 精准检测单条时段与已有列表的冲突（包含已停用时段）。
     * 无交集返回 `null`（允许同 `HH:mm` 星期互斥共存）。
     */
    fun findConflicts(
        targetMode: ScheduleMode,
        startTime: String,
        daysOfWeek: Collection<Int>,
        existingSlots: List<ScheduleSlotEntity>,
        excludeSlotId: Long? = null,
        sourceSlotId: Long = 0L,
        sourceLabel: String = ""
    ): SlotConflictDetail? {
        val normTime = ScheduleDaysOfWeek.normalizeTimeStrict(startTime)
        val normDays = ScheduleDaysOfWeek.normalizeStrict(daysOfWeek)
        val normDaySet = normDays.toSet()

        val overlaps = existingSlots
            .asSequence()
            .filter { it.mode == targetMode }
            .filter { excludeSlotId == null || it.id != excludeSlotId }
            .filter { (ScheduleDaysOfWeek.normalizeTimeOrNull(it.startTime) ?: it.startTime.trim()) == normTime }
            .mapNotNull { existing ->
                val existingDays = ScheduleDaysOfWeek.normalizeWithFallback(existing.daysOfWeek)
                val overlap = existingDays.filter { it in normDaySet }
                if (overlap.isEmpty()) {
                    null
                } else {
                    SlotDayOverlap(
                        targetSlotId = existing.id,
                        targetLabel = existing.label,
                        targetEnabled = existing.enabled,
                        targetDays = existingDays,
                        overlapDays = overlap
                    )
                }
            }
            .sortedWith(compareBy({ it.targetDays.minOrNull() ?: 8 }, { it.targetSlotId }))
            .toList()

        if (overlaps.isEmpty()) return null
        return SlotConflictDetail(
            sourceSlotId = sourceSlotId,
            sourceLabel = sourceLabel,
            normalizedStartTime = normTime,
            sourceDays = normDays,
            overlaps = overlaps
        )
    }

    /**
     * 单条时段新增或编辑（严格校验 `daysOfWeek` 非空；撞车直接抛 [ScheduleSlotConflictException]，不自动扣减）。
     */
    suspend fun upsertSlot(
        store: ScheduleMutationStore,
        slotId: Long,
        targetMode: ScheduleMode,
        startTime: String,
        daysOfWeek: Collection<Int>,
        label: String,
        enabled: Boolean = true,
        speakerVolOverride: Int? = null,
        headsetVolOverride: Int? = null
    ): Long {
        val normTime = ScheduleDaysOfWeek.normalizeTimeStrict(startTime)
        val normDays = ScheduleDaysOfWeek.normalizeStrict(daysOfWeek)
        val existingSlots = store.getSlotsByMode(targetMode)
        val conflict = findConflicts(
            targetMode = targetMode,
            startTime = normTime,
            daysOfWeek = normDays,
            existingSlots = existingSlots,
            excludeSlotId = slotId.takeIf { it > 0L },
            sourceSlotId = slotId,
            sourceLabel = label.trim()
        )
        if (conflict != null) {
            throw ScheduleSlotConflictException(conflict)
        }
        val entity = ScheduleSlotEntity(
            id = if (slotId > 0L) slotId else 0L,
            mode = targetMode,
            startTime = normTime,
            label = label.trim(),
            enabled = enabled,
            speakerVolOverride = speakerVolOverride?.coerceIn(0, 100),
            headsetVolOverride = headsetVolOverride?.coerceIn(0, 100),
            daysOfWeek = normDays
        )
        return if (slotId > 0L) {
            store.updateSlot(entity)
            slotId
        } else {
            store.insertSlot(entity)
        }
    }

    /**
     * 批量写入核心入口（调用方负责在单一 Room 事务中执行）：
     * - [ScheduleWriteStrategy.OVERWRITE_TARGET]：清空目标课表全部时段与步骤，原样写入全部源时段；
     * - [ScheduleWriteStrategy.MERGE] + [ScheduleMergeConflictPolicy.SKIP]：跳过有重叠的源时段并记录明细；
     * - [ScheduleWriteStrategy.MERGE] + [ScheduleMergeConflictPolicy.REPLACE]：对撞车旧时段逐条做星期差集扣减
     *   （剩余非空保留并缩减 `daysOfWeek`，剩余为空删除），随后原样写入新源时段。
     */
    suspend fun writeSlots(
        store: ScheduleMutationStore,
        targetMode: ScheduleMode,
        incomingBundles: List<IncomingSlotBundle>,
        strategy: ScheduleWriteStrategy,
        conflictPolicy: ScheduleMergeConflictPolicy = ScheduleMergeConflictPolicy.SKIP
    ): ScheduleBatchWriteResult {
        // 预先校验并规范化全部源时段（原样保留 daysOfWeek，严格拒绝空集合或非法时间）
        val normalizedIncoming = incomingBundles
            .map { bundle ->
                val normTime = ScheduleDaysOfWeek.normalizeTimeStrict(bundle.slot.startTime)
                val normDays = ScheduleDaysOfWeek.normalizeStrict(bundle.slot.daysOfWeek)
                bundle.copy(
                    slot = bundle.slot.copy(
                        startTime = normTime,
                        daysOfWeek = normDays
                    ),
                    steps = bundle.steps.sortedBy { it.orderIndex }
                )
            }
            .sortedWith { a, b -> ScheduleDaysOfWeek.SLOT_COMPARATOR.compare(a.slot, b.slot) }

        if (strategy == ScheduleWriteStrategy.OVERWRITE_TARGET) {
            // 校验批内自身无同时间星期重叠，避免写入脏数据
            val seen = mutableListOf<ScheduleSlotEntity>()
            for (bundle in normalizedIncoming) {
                val innerConflict = findConflicts(
                    targetMode = targetMode,
                    startTime = bundle.slot.startTime,
                    daysOfWeek = bundle.slot.daysOfWeek,
                    existingSlots = seen,
                    sourceSlotId = bundle.slot.id,
                    sourceLabel = bundle.slot.label
                )
                if (innerConflict != null) {
                    throw ScheduleSlotConflictException(innerConflict)
                }
                seen += bundle.slot.copy(mode = targetMode)
            }

            val existing = store.getSlotsByMode(targetMode)
            for (old in existing) {
                store.deleteStepsBySlot(old.id)
                store.deleteSlot(old.id)
            }

            var insertedSlots = 0
            var insertedSteps = 0
            val targetSlotIds = mutableListOf<Long>()
            val slotIdMap = LinkedHashMap<Long, Long>()
            val stepIdMap = LinkedHashMap<Long, Long>()

            for (bundle in normalizedIncoming) {
                val inserted = insertBundle(store, targetMode, bundle)
                insertedSlots++
                insertedSteps += inserted.stepIds.size
                targetSlotIds += inserted.newSlotId
                if (bundle.slot.id > 0L) slotIdMap[bundle.slot.id] = inserted.newSlotId
                bundle.steps.forEachIndexed { idx, oldStep ->
                    if (oldStep.id > 0L) stepIdMap[oldStep.id] = inserted.stepIds[idx]
                }
            }

            return ScheduleBatchWriteResult(
                insertedSlots = insertedSlots,
                deletedExistingSlots = existing.size,
                insertedSteps = insertedSteps,
                targetSlotIds = targetSlotIds,
                slotIdMap = slotIdMap,
                stepIdMap = stepIdMap
            )
        }

        // MERGE 模式
        val currentTargetSlots = store.getSlotsByMode(targetMode).toMutableList()
        var insertedSlots = 0
        var skippedSlots = 0
        var replacedSourceSlots = 0
        var shrunkExistingSlots = 0
        var deletedExistingSlots = 0
        var insertedSteps = 0
        val targetSlotIds = mutableListOf<Long>()
        val slotIdMap = LinkedHashMap<Long, Long>()
        val stepIdMap = LinkedHashMap<Long, Long>()
        val conflicts = mutableListOf<SlotConflictDetail>()

        for (bundle in normalizedIncoming) {
            val conflict = findConflicts(
                targetMode = targetMode,
                startTime = bundle.slot.startTime,
                daysOfWeek = bundle.slot.daysOfWeek,
                existingSlots = currentTargetSlots,
                sourceSlotId = bundle.slot.id,
                sourceLabel = bundle.slot.label
            )

            if (conflict == null) {
                val inserted = insertBundle(store, targetMode, bundle)
                currentTargetSlots += inserted.slotEntity
                insertedSlots++
                insertedSteps += inserted.stepIds.size
                targetSlotIds += inserted.newSlotId
                if (bundle.slot.id > 0L) slotIdMap[bundle.slot.id] = inserted.newSlotId
                bundle.steps.forEachIndexed { idx, oldStep ->
                    if (oldStep.id > 0L) stepIdMap[oldStep.id] = inserted.stepIds[idx]
                }
                continue
            }

            conflicts += conflict
            when (conflictPolicy) {
                ScheduleMergeConflictPolicy.SKIP -> {
                    skippedSlots++
                }

                ScheduleMergeConflictPolicy.REPLACE -> {
                    val incomingDaySet = bundle.slot.daysOfWeek.toSet()
                    val overlappingIds = conflict.overlaps.map { it.targetSlotId }.toSet()
                    val targetsById = currentTargetSlots.associateBy { it.id }

                    for (targetId in overlappingIds) {
                        val existing = targetsById[targetId] ?: continue
                        val existingDays = ScheduleDaysOfWeek.normalizeWithFallback(existing.daysOfWeek)
                        val remainingDays = existingDays.filterNot { it in incomingDaySet }
                        if (remainingDays.isNotEmpty()) {
                            val shrunk = existing.copy(daysOfWeek = remainingDays)
                            store.updateSlot(shrunk)
                            val idx = currentTargetSlots.indexOfFirst { it.id == existing.id }
                            if (idx >= 0) currentTargetSlots[idx] = shrunk
                            shrunkExistingSlots++
                        } else {
                            store.deleteStepsBySlot(existing.id)
                            store.deleteSlot(existing.id)
                            currentTargetSlots.removeAll { it.id == existing.id }
                            deletedExistingSlots++
                        }
                    }

                    val inserted = insertBundle(store, targetMode, bundle)
                    currentTargetSlots += inserted.slotEntity
                    replacedSourceSlots++
                    insertedSteps += inserted.stepIds.size
                    targetSlotIds += inserted.newSlotId
                    if (bundle.slot.id > 0L) slotIdMap[bundle.slot.id] = inserted.newSlotId
                    bundle.steps.forEachIndexed { idx, oldStep ->
                        if (oldStep.id > 0L) stepIdMap[oldStep.id] = inserted.stepIds[idx]
                    }
                }
            }
        }

        return ScheduleBatchWriteResult(
            insertedSlots = insertedSlots,
            skippedSlots = skippedSlots,
            replacedSourceSlots = replacedSourceSlots,
            shrunkExistingSlots = shrunkExistingSlots,
            deletedExistingSlots = deletedExistingSlots,
            insertedSteps = insertedSteps,
            targetSlotIds = targetSlotIds,
            slotIdMap = slotIdMap,
            stepIdMap = stepIdMap,
            conflicts = conflicts
        )
    }

    private data class InsertedBundle(
        val newSlotId: Long,
        val slotEntity: ScheduleSlotEntity,
        val stepIds: List<Long>
    )

    private suspend fun insertBundle(
        store: ScheduleMutationStore,
        targetMode: ScheduleMode,
        bundle: IncomingSlotBundle
    ): InsertedBundle {
        val toInsert = bundle.slot.copy(
            id = 0L,
            mode = targetMode,
            startTime = bundle.slot.startTime,
            daysOfWeek = bundle.slot.daysOfWeek
        )
        val newSlotId = store.insertSlot(toInsert)
        val newSteps = bundle.steps.mapIndexed { index, step ->
            step.copy(
                id = 0L,
                slotId = newSlotId,
                orderIndex = index
            )
        }
        val insertedStepIds = if (newSteps.isNotEmpty()) store.insertSteps(newSteps) else emptyList()
        return InsertedBundle(
            newSlotId = newSlotId,
            slotEntity = toInsert.copy(id = newSlotId),
            stepIds = insertedStepIds
        )
    }
}
