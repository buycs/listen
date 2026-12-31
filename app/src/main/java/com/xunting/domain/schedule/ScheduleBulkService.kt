package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity

/**
 * 排课批量事务的数据访问抽象：
 * 生产环境由 Room 适配器实现并包裹在 [androidx.room.withTransaction] 中，
 * 纯 JVM 单测可用内存实现覆盖全部事务内算法分支。
 */
internal interface ScheduleBulkStore {
    suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity>
    suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity>
    suspend fun insertSlot(slot: ScheduleSlotEntity): Long
    suspend fun updateSlot(slot: ScheduleSlotEntity)
    suspend fun insertSteps(steps: List<ScheduleStepEntity>)
    suspend fun deleteStepsBySlot(slotId: Long)
    suspend fun deleteSlot(slotId: Long)
}

/**
 * 高级复制、批量删除与清空模式的事务内核心逻辑。
 * - `OVERWRITE`、`MERGE + SKIP`、`MERGE + REPLACE` 全部统一委派给唯一精准扣减内核 [ScheduleMutationKernel]；
 * - 仅 `APPEND_STEPS` 作为旧版过渡兼容分支保留。
 */
internal class ScheduleBulkService(private val store: ScheduleBulkStore) {

    private val mutationStore = object : ScheduleMutationStore {
        override suspend fun getSlotsByMode(mode: ScheduleMode) = store.getSlotsByMode(mode)
        override suspend fun getStepsBySlot(slotId: Long) = store.getStepsBySlot(slotId)
        override suspend fun insertSlot(slot: ScheduleSlotEntity): Long = store.insertSlot(slot)
        override suspend fun updateSlot(slot: ScheduleSlotEntity) = store.updateSlot(slot)
        override suspend fun deleteSlot(slotId: Long) = store.deleteSlot(slotId)
        override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> {
            if (steps.isNotEmpty()) store.insertSteps(steps)
            return List(steps.size) { 0L }
        }
        override suspend fun deleteStepsBySlot(slotId: Long) = store.deleteStepsBySlot(slotId)
    }

    suspend fun copySlots(request: CopySlotsRequest): CopyResult {
        require(request.sourceMode != request.targetMode) { "源模式与目标模式不能相同" }

        val sourceSlots = store.getSlotsByMode(request.sourceMode)
        val selectedSourceSlots = ScheduleDaysOfWeek.sortSlots(
            if (request.slotIds == null) {
                sourceSlots
            } else {
                val wanted = request.slotIds.toSet()
                sourceSlots.filter { it.id in wanted }
            }
        )

        require(selectedSourceSlots.isNotEmpty()) { "没有可复制的时间槽" }

        val bundles = selectedSourceSlots.map { slot ->
            IncomingSlotBundle(
                slot = slot,
                steps = store.getStepsBySlot(slot.id).sortedBy { it.orderIndex }
            )
        }

        if (request.strategy == CopyStrategy.MERGE && request.conflictPolicy == ConflictPolicy.APPEND_STEPS) {
            return copyWithAppendStepsLegacy(selectedSourceSlots, bundles, request.targetMode)
        }

        val kernelStrategy = when (request.strategy) {
            CopyStrategy.OVERWRITE -> ScheduleWriteStrategy.OVERWRITE_TARGET
            CopyStrategy.MERGE -> ScheduleWriteStrategy.MERGE
        }
        val kernelPolicy = when (request.conflictPolicy) {
            ConflictPolicy.REPLACE -> ScheduleMergeConflictPolicy.REPLACE
            else -> ScheduleMergeConflictPolicy.SKIP
        }
        val result = ScheduleMutationKernel.writeSlots(
            store = mutationStore,
            targetMode = request.targetMode,
            incomingBundles = bundles,
            strategy = kernelStrategy,
            conflictPolicy = kernelPolicy
        )
        return CopyResult(
            copiedSlots = result.insertedSlots,
            skippedSlots = result.skippedSlots,
            replacedSlots = result.replacedSourceSlots,
            copiedSteps = result.insertedSteps,
            targetSlotIds = result.targetSlotIds,
            shrunkSlots = result.shrunkExistingSlots,
            deletedSlots = result.deletedExistingSlots,
            conflicts = result.conflicts
        )
    }

    /** 过渡兼容：旧版 APPEND_STEPS（追加步骤到目标同时间槽末尾） */
    private suspend fun copyWithAppendStepsLegacy(
        sourceSlots: List<ScheduleSlotEntity>,
        bundles: List<IncomingSlotBundle>,
        targetMode: ScheduleMode
    ): CopyResult {
        val targetSlotsByTime = store.getSlotsByMode(targetMode)
            .associateBy { normalizeSlotTimeKey(it.startTime) }
            .toMutableMap()

        var copiedSlots = 0
        var appendedSlots = 0
        var copiedSteps = 0
        val targetSlotIds = mutableListOf<Long>()

        sourceSlots.forEachIndexed { idx, source ->
            val key = normalizeSlotTimeKey(source.startTime)
            val existing = targetSlotsByTime[key]
            val sourceSteps = bundles[idx].steps
            if (existing == null) {
                val plan = ScheduleCopyPlanner.copySlot(source, sourceSteps, targetMode)
                val newSlotId = store.insertSlot(plan.targetSlot.copy(id = 0L))
                val newSteps = plan.steps.map { it.copy(slotId = newSlotId) }
                if (newSteps.isNotEmpty()) store.insertSteps(newSteps)
                copiedSlots++
                copiedSteps += newSteps.size
                targetSlotIds += newSlotId
                targetSlotsByTime[key] = source.copy(id = newSlotId, mode = targetMode)
            } else {
                val existingSteps = store.getStepsBySlot(existing.id).sortedBy { it.orderIndex }
                val nextOrder = (existingSteps.maxOfOrNull { it.orderIndex } ?: -1) + 1
                val appendedSteps = sourceSteps.mapIndexed { index, step ->
                    step.copy(
                        id = 0L,
                        slotId = existing.id,
                        orderIndex = nextOrder + index
                    )
                }
                if (appendedSteps.isNotEmpty()) store.insertSteps(appendedSteps)
                appendedSlots++
                copiedSteps += appendedSteps.size
                targetSlotIds += existing.id
            }
        }

        return CopyResult(
            copiedSlots = copiedSlots,
            appendedSlots = appendedSlots,
            copiedSteps = copiedSteps,
            targetSlotIds = targetSlotIds
        )
    }

    suspend fun deleteSlots(mode: ScheduleMode, slotIds: List<Long>): Int {
        require(slotIds.isNotEmpty()) { "缺少 slotIds" }
        val wanted = slotIds.toSet()
        val matched = store.getSlotsByMode(mode).filter { it.id in wanted }
        matched.forEach { slot ->
            store.deleteStepsBySlot(slot.id)
            store.deleteSlot(slot.id)
        }
        return matched.size
    }

    suspend fun clearMode(mode: ScheduleMode): Int {
        val slots = store.getSlotsByMode(mode)
        slots.forEach { slot ->
            store.deleteStepsBySlot(slot.id)
            store.deleteSlot(slot.id)
        }
        return slots.size
    }
}

/**
 * 时间槽同时段比较键：容错首尾空白与单位数小时（如 "8:05" 与 "08:05" 视为同一时段），
 * 其余非标准格式退化为 trim 后字符串比较。
 */
internal fun normalizeSlotTimeKey(raw: String): String =
    ScheduleDaysOfWeek.normalizeTimeOrNull(raw) ?: raw.trim()
