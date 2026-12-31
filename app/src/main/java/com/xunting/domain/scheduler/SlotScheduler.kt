package com.xunting.domain.scheduler

import android.app.AlarmManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.os.Build
import android.util.Log
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.schedule.ListeningPlanRepository
import com.xunting.domain.schedule.ScheduleControlRepository
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.domain.schedule.ScheduledSlotTrigger
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 三模式单链闹钟调度器（SPEC 2.1）：
 * 全系统仅一个固定 RequestCode，每次配置变更/触发/开机都重算下一场时间槽。
 * 暂停排课支持「一直暂停」与「暂停到指定时刻自动恢复」。
 */
class SlotScheduler(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val clock: () -> LocalDateTime = { LocalDateTime.now() }
) {
    companion object {
        private const val TAG = "SlotScheduler"
        const val ALARM_REQUEST_CODE = 9002
        private const val SHOW_INTENT_REQUEST_CODE = 9003
        const val ACTION_TRIGGER_SLOT = "com.xunting.action.TRIGGER_SLOT"
        const val EXTRA_SLOT_ID = "extra_slot_id"
        const val EXTRA_TRIGGER_AT = "extra_trigger_at"
        const val EXTRA_TRACE_ID = "extra_wakeup_trace_id"
        const val EXTRA_TARGET_AT_MS = "extra_wakeup_target_at_ms"

        /**
         * 统一使用 AlarmManager.setAlarmClock 注册真实墙钟唤醒点：
         * - 穿透 Android Doze 与国产 ROM 息屏冻结；
         * - 检查 canScheduleExactAlarms()，无权时日志告警并安全回落 setAndAllowWhileIdle。
         * @return true 表示已通过 setAlarmClock 注册，false 表示因缺权或异常回落到非精准闹钟
         */
        fun scheduleAlarmClock(
            context: Context,
            alarmManager: AlarmManager,
            triggerAtMillis: Long,
            pendingIntent: PendingIntent,
            showRequestCode: Int = SHOW_INTENT_REQUEST_CODE
        ): Boolean {
            val canExact = Build.VERSION.SDK_INT < Build.VERSION_CODES.S || alarmManager.canScheduleExactAlarms()
            if (!canExact) {
                Log.w(TAG, "尚未授予精准闹钟权限(canScheduleExactAlarms=false)，回落 setAndAllowWhileIdle")
                runCatching {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
                return false
            }
            val showIntent = PendingIntent.getActivity(
                context,
                showRequestCode,
                Intent(context, com.xunting.MainActivity::class.java).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                },
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
            return runCatching {
                alarmManager.setAlarmClock(
                    AlarmManager.AlarmClockInfo(triggerAtMillis, showIntent),
                    pendingIntent
                )
                true
            }.getOrElse { t ->
                Log.e(TAG, "注册 setAlarmClock 失败，回落 setAndAllowWhileIdle", t)
                runCatching {
                    alarmManager.setAndAllowWhileIdle(AlarmManager.RTC_WAKEUP, triggerAtMillis, pendingIntent)
                }
                false
            }
        }
        /**
         * 计算闹钟触发后的下一场搜索下界：
         * 取 max(now, triggerAt + 1s)，避免延迟唤醒（如 08:00 闹钟在 08:20 才触发）时命中中间已过期的 08:10 时间槽导致立刻误补播。
         */
        internal fun computeNextSearchFloor(
            triggerAt: LocalDateTime,
            now: LocalDateTime
        ): LocalDateTime {
            val afterTrigger = triggerAt.plusSeconds(1)
            return if (now.isAfter(afterTrigger)) now else afterTrigger
        }
    }

    private val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
    private val plans = ListeningPlanRepository(db)
    private val control = ScheduleControlRepository(prefs)
    private val scheduleLock = ScheduleSerializationLock()

    private val _nextTrigger = MutableStateFlow<ScheduledSlotTrigger?>(null)
    val nextTrigger: StateFlow<ScheduledSlotTrigger?> = _nextTrigger.asStateFlow()

    suspend fun scheduleNext(now: LocalDateTime = clock()): ScheduledSlotTrigger? = scheduleLock.withLock {
        val controlState = control.read(now.atZone(ZoneId.systemDefault()).toEpochSecond())
        val activeTable = controlState.activeScheduleTable
        val activeMode = activeTable.toScheduleMode()

        // 仅查询当前生效课表下 enabled 且至少有一条 enabled 步骤的时段（彻底脱离旧周映射表）
        val slotDao = db.scheduleSlotDao()
        val stepDao = db.scheduleStepDao()
        val eligibleSlots = slotDao.getByMode(activeMode)
            .filter { it.enabled }
            .filter { s -> stepDao.getBySlot(s.id).any { it.enabled } }

        val next = ScheduleModeResolver.findNextTriggerV2(
            now = now,
            control = controlState,
            allSlots = eligibleSlots
        )
        _nextTrigger.value = next

        if (next == null) {
            cancelAlarm()
            runCatching { com.xunting.widget.PlaybackAppWidgetProvider.requestUpdate(context) }
            Log.i(TAG, "当前生效课表(${activeTable.name})无待触发时段，已取消单链闹钟")
            return@withLock null
        }

        val triggerAtMillis = next.triggerAt.atZone(ZoneId.systemDefault()).toInstant().toEpochMilli()
        val traceId = WakeupDiagnosticsLogger.buildSlotTraceId(next.slot.id, triggerAtMillis)
        val pendingIntent = buildPendingIntent(next.slot.id, next.triggerAt, traceId, triggerAtMillis)
        val usedAlarmClock = scheduleAlarmClock(
            context = context,
            alarmManager = alarmManager,
            triggerAtMillis = triggerAtMillis,
            pendingIntent = pendingIntent
        )
        WakeupDiagnosticsLogger.record(
            context = context,
            traceId = traceId,
            stage = WakeupStage.ALARM_SCHEDULED,
            targetAtMs = triggerAtMillis,
            detail = "table=${activeTable.name} slot=${next.slot.id} startTime=${next.slot.startTime} days=${next.slot.daysOfWeek.joinToString(",")} mode=${if (usedAlarmClock) "setAlarmClock" else "fallback_inexact"}"
        )
        runCatching { com.xunting.widget.PlaybackAppWidgetProvider.requestUpdate(context) }
        Log.i(TAG, "已注册下一场时间槽: table=${activeTable.name} slot=${next.slot.id} ${next.slot.startTime}, at=${next.triggerAt}, alarmClock=$usedAlarmClock")
        next
    }

    /** 闹钟已触发：记录防早响时间并按 max(now, triggerAt+1s) 接力排下一场，防延迟唤醒误补播 */
    suspend fun onTriggerFired(triggerAt: LocalDateTime) {
        control.recordTriggerFired(triggerAt)
        scheduleNext(computeNextSearchFloor(triggerAt = triggerAt, now = clock()))
    }

    fun cancelAlarm() {
        val pi = PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            Intent(context, AlarmReceiver::class.java).apply { action = ACTION_TRIGGER_SLOT },
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        alarmManager.cancel(pi)
    }

    private fun buildPendingIntent(
        slotId: Long,
        triggerAt: LocalDateTime,
        traceId: String,
        targetAtMs: Long
    ): PendingIntent {
        val intent = Intent(context, AlarmReceiver::class.java).apply {
            action = ACTION_TRIGGER_SLOT
            putExtra(EXTRA_SLOT_ID, slotId)
            putExtra(EXTRA_TRIGGER_AT, triggerAt.toString())
            putExtra(EXTRA_TRACE_ID, traceId)
            putExtra(EXTRA_TARGET_AT_MS, targetAtMs)
        }
        return PendingIntent.getBroadcast(
            context,
            ALARM_REQUEST_CODE,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }
}

/** 定时重排单链互斥锁：保证多协程并发触发 scheduleNext 时严格串行，防止旧查询结果后写覆写新闹钟 */
internal class ScheduleSerializationLock {
    private val mutex = Mutex()

    suspend fun <T> withLock(block: suspend () -> T): T = mutex.withLock { block() }
}
