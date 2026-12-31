package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity

/** 单个时间槽复制结果：槽体 + 待插入步骤（步骤保留原 planId） */
data class SlotCopyPlan(
    val targetSlot: ScheduleSlotEntity,
    val steps: List<ScheduleStepEntity>
)

/**
 * 时间槽/整套模式复制的纯逻辑：
 * - 始终复用原 planId，不复制 ListeningPlan
 * - 完整保留启用状态、单场音量、步骤顺序/结束条件/倍速/精听参数
 * - 使用 data class copy() 全量继承字段，确保新增字段（含 roleIdsJson、modeParamsJson、
 *   maxDurationMin、speakerVolOverride、headsetVolOverride）不会在深拷贝时漏拷
 */
object ScheduleCopyPlanner {

    fun canOverwrite(existingTarget: ScheduleSlotEntity?, overwrite: Boolean): Boolean =
        existingTarget == null || overwrite

    fun copySlot(
        source: ScheduleSlotEntity,
        sourceSteps: List<ScheduleStepEntity>,
        targetMode: ScheduleMode,
        existingTarget: ScheduleSlotEntity? = null
    ): SlotCopyPlan {
        val targetId = existingTarget?.id ?: 0L
        val target = (existingTarget ?: ScheduleSlotEntity(
            mode = targetMode,
            startTime = source.startTime,
            daysOfWeek = source.daysOfWeek
        )).copy(
            mode = targetMode,
            startTime = source.startTime,
            label = source.label,
            enabled = source.enabled,
            speakerVolOverride = source.speakerVolOverride,
            headsetVolOverride = source.headsetVolOverride,
            daysOfWeek = source.daysOfWeek
        )
        val steps = sourceSteps
            .sortedBy { it.orderIndex }
            .mapIndexed { index, step ->
                step.copy(
                    id = 0,
                    slotId = targetId,
                    orderIndex = index
                )
            }
        return SlotCopyPlan(target, steps)
    }

    /** 整套模式复制：目标模式旧槽由调用方在事务内清空，这里只生成新槽/步骤 */
    fun copyMode(
        sourceSlots: List<ScheduleSlotEntity>,
        stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
        targetMode: ScheduleMode
    ): List<SlotCopyPlan> = ScheduleDaysOfWeek.sortSlots(sourceSlots)
        .map { slot ->
            copySlot(
                source = slot,
                sourceSteps = stepsBySlot[slot.id].orEmpty(),
                targetMode = targetMode
            )
        }
}
