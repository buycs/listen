package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode

/** 复制策略：覆盖目标模式全部旧槽 / 保留目标旧槽并按冲突策略合入 */
enum class CopyStrategy {
    OVERWRITE,
    MERGE
}

/** MERGE 模式下遇到同一开始时间（HH:mm）冲突时的处理策略 */
enum class ConflictPolicy {
    /** 跳过冲突源槽，保留目标原槽与步骤不动 */
    SKIP,
    /** 删除目标冲突槽及其步骤，写入源槽深拷贝并生成全新主键 */
    REPLACE,
    /** 保留目标槽元数据，将源槽全部步骤深拷贝并按 sortOrder 追加到目标步骤末尾 */
    APPEND_STEPS
}

/**
 * 高级模式/时间槽复制入参。
 * - slotIds = null：复制 sourceMode 下全部时间槽；
 * - slotIds 非空：仅复制属于 sourceMode 且命中 id 的时间槽，无效/跨模式 ID 自动忽略。
 */
data class CopySlotsRequest(
    val sourceMode: ScheduleMode,
    val targetMode: ScheduleMode,
    val slotIds: List<Long>? = null,
    val strategy: CopyStrategy = CopyStrategy.OVERWRITE,
    val conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP
)

/**
 * 高级复制结构化结果（供 ViewModel Toast 与远程响应使用）。
 * 计数关系：copiedSlots + skippedSlots + replacedSlots + appendedSlots = 参与处理的源槽数量。
 */
data class CopyResult(
    val copiedSlots: Int = 0,
    val skippedSlots: Int = 0,
    val replacedSlots: Int = 0,
    val appendedSlots: Int = 0,
    val copiedSteps: Int = 0,
    /** 受影响的 target 时间槽 ID（新建 / 替换后的新 ID，以及追加步骤的目标槽 ID；不含被跳过槽） */
    val targetSlotIds: List<Long> = emptyList(),
    /** MERGE + REPLACE 下目标课表被精准扣减（保留剩余星期）的旧时段数 */
    val shrunkSlots: Int = 0,
    /** 目标课表被完全覆盖（剩余星期为空）而删除的旧时段数 */
    val deletedSlots: Int = 0,
    /** 结构化冲突明细（包含每条精确 overlapDays） */
    val conflicts: List<SlotConflictDetail> = emptyList()
)
