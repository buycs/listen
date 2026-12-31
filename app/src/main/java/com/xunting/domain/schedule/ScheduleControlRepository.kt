package com.xunting.domain.schedule

import com.xunting.data.prefs.XuntingPreferences
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * 暂停排课（含定时自动恢复）与防早响记录的读写入口。
 * 到期标记在读取或写入时顺手清理，避免长期残留。
 */
class ScheduleControlRepository(private val prefs: XuntingPreferences) {

    /** 响应式控制状态：暂停、长假期、防早响变化会立即发射 */
    fun observe(): Flow<ScheduleControlState> = prefs.scheduleControlFlow.map { raw ->
        ScheduleControlState(
            isPaused = raw.isPaused,
            pausedUntilEpochSec = raw.pausedUntilEpochSec,
            isLongHoliday = raw.isLongHoliday,
            lastFiredTriggerAt = raw.lastFiredTriggerAt
        ).clearedIfExpired(System.currentTimeMillis() / 1000L)
    }

    suspend fun read(nowEpochSec: Long = System.currentTimeMillis() / 1000L): ScheduleControlState {
        val (isPaused, untilRaw, lastFired) = prefs.readScheduleControlRaw()
        val state = ScheduleControlState(
            isPaused = isPaused,
            pausedUntilEpochSec = untilRaw.takeIf { it > 0L },
            isLongHoliday = prefs.readLongHoliday(),
            lastFiredTriggerAt = lastFired
        )
        val cleared = state.clearedIfExpired(nowEpochSec)
        if (cleared != state) {
            prefs.writeSchedulePaused(false, null)
        }
        return cleared
    }

    /** 暂停：untilEpochSec 为空表示一直暂停，否则到点自动恢复 */
    suspend fun setPaused(isPaused: Boolean, pausedUntilEpochSec: Long? = null) {
        prefs.writeSchedulePaused(isPaused, pausedUntilEpochSec)
    }

    /** 长假期开关（独立于暂停与星期配置） */
    suspend fun setLongHoliday(enabled: Boolean, current: ScheduleControlState? = null) {
        prefs.writeLongHoliday(enabled)
    }

    /** 假期模式开关（语义别名，直接承接原长假期接管职责） */
    suspend fun setHolidayMode(enabled: Boolean) {
        setLongHoliday(enabled)
    }

    /** 时间槽被唤醒执行时记录，防止 AlarmManager 提前响导致同一场连播两遍 */
    suspend fun recordTriggerFired(triggerAt: java.time.LocalDateTime) {
        prefs.writeLastFiredTriggerAt(triggerAt.toString())
    }

    suspend fun clearLastFired() {
        prefs.writeLastFiredTriggerAt(null)
    }
}
