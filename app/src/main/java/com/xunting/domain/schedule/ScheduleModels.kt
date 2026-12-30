package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleSlotEntity
import java.time.LocalDateTime

/**
 * 全局调度控制（合并原「外出免打扰」与「暂停排课」）。
 * - isPaused = false：正常运行
 * - isPaused = true 且 pausedUntilEpochSec = null：无限期暂停
 * - isPaused = true 且 pausedUntilEpochSec != null：暂停至指定时刻自动恢复
 */
data class ScheduleControlState(
    val isPaused: Boolean = false,
    val pausedUntilEpochSec: Long? = null,
    val isLongHoliday: Boolean = false,
    val lastFiredTriggerAt: String? = null
) {
    /** 实时生效的暂停状态：到期即视为未暂停 */
    fun isEffectivelyPaused(nowEpochSec: Long): Boolean =
        isPaused && (pausedUntilEpochSec == null || nowEpochSec < pausedUntilEpochSec)

    /** 到期的暂停标记顺手清理，避免长期残留 */
    fun clearedIfExpired(nowEpochSec: Long): ScheduleControlState =
        if (isPaused && pausedUntilEpochSec != null && nowEpochSec >= pausedUntilEpochSec) {
            copy(isPaused = false, pausedUntilEpochSec = null)
        } else {
            this
        }
}

/** 单链闹钟命中的时间槽 */
data class ScheduledSlotTrigger(
    val triggerAt: LocalDateTime,
    val slot: ScheduleSlotEntity
)

/** 复制时间槽时的落点：目标模式已有同一分钟则合并，否则新建 */
sealed class SlotCopyTarget {
    data class Existing(val slotId: Long) : SlotCopyTarget()
    object NewSlot : SlotCopyTarget()
}
