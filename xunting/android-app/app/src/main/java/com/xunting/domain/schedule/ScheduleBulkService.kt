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
    suspend fun insertSteps(steps: List<ScheduleStepEntity>)
    suspend fun deleteStepsBySlot(slotId: Long)
    suspend fun deleteSlot(slotId: Long)
}

/**
 * 高级复制、批量删除与清空模式的事务内核心逻辑。
 * 不自行开启事务；调用方（ListeningPlanRepository）负责在单次 Room 事务中执行，
 * 任何校验异常都会让整批写入回滚。
 */
internal class ScheduleBulkService(private val store: ScheduleBulkStore) {

    suspend fun copySlots(request: CopySlotsRequest): CopyResult {
        require(request.sourceMode != request.targetMode) { "源模式与目标模式不能相同" }

        val sourceSlots = store.getSlotsByMode(request.sourceMode)
        val selectedSourceSlots = if (request.slotIds == null) {
            sourceSlots
        } else {
            val wanted = request.slotIds.toSet()
            sourceSlots.filter { it.id in wanted }
        }.sortedBy { it.startTime }

        require(selectedSourceSlots.isNotEmpty()) { "没有可复制的时间槽" }

        val sourceStepsBySlot = selectedSourceSlots.associate { slot ->
            slot.id to store.getStepsBySlot(slot.id).sortedBy { it.orderIndex }
        }

        return when (request.strategy) {
            CopyStrategy.OVERWRITE -> copyWithOverwrite(selectedSourceSlots, sourceStepsBySlot, request.targetMode)
            CopyStrategy.MERGE -> copyWithMerge(
                sourceSlots = selectedSourceSlots,
                sourceStepsBySlot = sourceStepsBySlot,
                targetMode = request.targetMode,
                conflictPolicy = request.conflictPolicy
            )
        }
    }

    private suspend fun copyWithOverwrite(
        sourceSlots: List<ScheduleSlotEntity>,
        sourceStepsBySlot: Map<Long, List<ScheduleStepEntity>>,
        targetMode: ScheduleMode
    ): CopyResult {
        val targetSlots = store.getSlotsByMode(targetMode)
        targetSlots.forEach { slot ->
            store.deleteStepsBySlot(slot.id)
            store.deleteSlot(slot.id)
        }
        var copiedSteps = 0
        val targetSlotIds = mutableListOf<Long>()
        sourceSlots.forEach { source ->
            val copied = insertCopiedSlot(
                source = source,
                sourceSteps = sourceStepsBySlot[source.id].orEmpty(),
                targetMode = targetMode
            )
            copiedSteps += copied.steps
            targetSlotIds += copied.slotId
        }
        return CopyResult(
            copiedSlots = sourceSlots.size,
            copiedSteps = copiedSteps,
            targetSlotIds = targetSlotIds
        )
    }

    private suspend fun copyWithMerge(
        sourceSlots: List<ScheduleSlotEntity>,
        sourceStepsBySlot: Map<Long, List<ScheduleStepEntity>>,
        targetMode: ScheduleMode,
        conflictPolicy: ConflictPolicy
    ): CopyResult {
        val targetSlotsByTime = store.getSlotsByMode(targetMode)
            .associateBy { normalizeSlotTimeKey(it.startTime) }
            .toMutableMap()

        var copiedSlots = 0
        var skippedSlots = 0
        var replacedSlots = 0
        var appendedSlots = 0
        var copiedSteps = 0
        val targetSlotIds = mutableListOf<Long>()

        sourceSlots.forEach { source ->
            val key = normalizeSlotTimeKey(source.startTime)
            val existing = targetSlotsByTime[key]
            val sourceSteps = sourceStepsBySlot[source.id].orEmpty()
            if (existing == null) {
                val copied = insertCopiedSlot(source, sourceSteps, targetMode)
                copiedSlots++
                copiedSteps += copied.steps
                targetSlotIds += copied.slotId
                targetSlotsByTime[key] = source.copy(id = copied.slotId, mode = targetMode)
                return@forEach
            }
            when (conflictPolicy) {
                ConflictPolicy.SKIP -> {
                    skippedSlots++
                }

                ConflictPolicy.REPLACE -> {
                    store.deleteStepsBySlot(existing.id)
                    store.deleteSlot(existing.id)
                    val copied = insertCopiedSlot(source, sourceSteps, targetMode)
                    replacedSlots++
                    copiedSteps += copied.steps
                    targetSlotIds += copied.slotId
                    targetSlotsByTime[key] = source.copy(id = copied.slotId, mode = targetMode)
                }

                ConflictPolicy.APPEND_STEPS -> {
                    val existingSteps = store.getStepsBySlot(existing.id).sortedBy { it.orderIndex }
                    val nextOrder = (existingSteps.maxOfOrNull { it.orderIndex } ?: -1) + 1
                    val appendedSteps = sourceSteps.mapIndexed { index, step ->
                        step.copy(
                            id = 0L,
                            slotId = existing.id,
                            orderIndex = nextOrder + index
                        )
                    }
                    if (appendedSteps.isNotEmpty()) {
                        store.insertSteps(appendedSteps)
                    }
                    appendedSlots++
                    copiedSteps += appendedSteps.size
                    targetSlotIds += existing.id
                }
            }
        }

        return CopyResult(
            copiedSlots = copiedSlots,
            skippedSlots = skippedSlots,
            replacedSlots = replacedSlots,
            appendedSlots = appendedSlots,
            copiedSteps = copiedSteps,
            targetSlotIds = targetSlotIds
        )
    }

    private suspend fun insertCopiedSlot(
        source: ScheduleSlotEntity,
        sourceSteps: List<ScheduleStepEntity>,
        targetMode: ScheduleMode
    ): CopiedSlot {
        // 复用现有 ScheduleCopyPlanner.copySlot：全量 copy() 继承全部字段（含音量/roleIdsJson/modeParamsJson 等）
        val plan = ScheduleCopyPlanner.copySlot(
            source = source,
            sourceSteps = sourceSteps,
            targetMode = targetMode
        )
        val newSlotId = store.insertSlot(plan.targetSlot.copy(id = 0L))
        val newSteps = plan.steps.map { it.copy(slotId = newSlotId) }
        if (newSteps.isNotEmpty()) {
            store.insertSteps(newSteps)
        }
        return CopiedSlot(slotId = newSlotId, steps = newSteps.size)
    }

    private data class CopiedSlot(val slotId: Long, val steps: Int)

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
internal fun normalizeSlotTimeKey(raw: String): String {
    val trimmed = raw.trim()
    val match = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(trimmed) ?: return trimmed
    val hour = match.groupValues[1].toIntOrNull() ?: return trimmed
    val minute = match.groupValues[2].toIntOrNull() ?: return trimmed
    if (hour !in 0..23 || minute !in 0..59) return trimmed
    return "%02d:%02d".format(hour, minute)
}
