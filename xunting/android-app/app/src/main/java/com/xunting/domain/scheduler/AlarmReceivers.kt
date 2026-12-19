package com.xunting.domain.scheduler

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import androidx.core.content.ContextCompat
import com.xunting.XuntingApplication
import com.xunting.media.XuntingPlaybackService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import java.time.LocalDateTime

/**
 * 时间槽闹钟接收器：
 * 入口第一行立即获取 30 秒超时保护的 PARTIAL_WAKE_LOCK（交由 XuntingPlaybackService 接力至真正出声再释放），
 * 记录 RECEIVER_FIRED 打点 -> 拉起前台播放服务执行时间槽 -> 记录防早响时间并接力下一场。
 */
class AlarmReceiver : BroadcastReceiver() {

    companion object {
        private const val TAG = "AlarmReceiver"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        // 第一行立即持锁：防止 onReceive 返回后、前台服务完成准备并出声前 CPU 再次休眠
        WakeupWakeLockRelay.acquireFromReceiver(context, "alarm_slot_receiver")
        if (intent?.action != SlotScheduler.ACTION_TRIGGER_SLOT) {
            WakeupWakeLockRelay.release("ignored_action")
            return
        }
        val slotId = intent.getLongExtra(SlotScheduler.EXTRA_SLOT_ID, -1L)
        if (slotId <= 0L) {
            WakeupWakeLockRelay.release("invalid_slot_id")
            return
        }

        val targetAtMs = intent.getLongExtra(SlotScheduler.EXTRA_TARGET_AT_MS, 0L)
        val traceId = intent.getStringExtra(SlotScheduler.EXTRA_TRACE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: WakeupDiagnosticsLogger.buildSlotTraceId(slotId, targetAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())

        WakeupDiagnosticsLogger.record(
            context = context,
            traceId = traceId,
            stage = WakeupStage.RECEIVER_FIRED,
            targetAtMs = targetAtMs,
            detail = "slot=$slotId"
        )
        Log.i(TAG, "收到时间槽闹钟触发: slotId=$slotId traceId=$traceId")

        val pendingResult = goAsync()
        var serviceStarted = false
        try {
            val serviceIntent = Intent(context, XuntingPlaybackService::class.java).apply {
                action = XuntingPlaybackService.ACTION_START_SLOT
                putExtra(SlotScheduler.EXTRA_SLOT_ID, slotId)
                putExtra(SlotScheduler.EXTRA_TRACE_ID, traceId)
                putExtra(SlotScheduler.EXTRA_TARGET_AT_MS, targetAtMs)
            }
            ContextCompat.startForegroundService(context, serviceIntent)
            serviceStarted = true
        } catch (t: Throwable) {
            Log.e(TAG, "拉起前台播放服务失败", t)
            WakeupWakeLockRelay.release("start_service_failed")
        }

        val triggerAt = intent.getStringExtra(SlotScheduler.EXTRA_TRIGGER_AT)
            ?.let { runCatching { LocalDateTime.parse(it) }.getOrNull() }
            ?: LocalDateTime.now()

        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? XuntingApplication
                app?.slotScheduler?.onTriggerFired(triggerAt)
            } catch (t: Throwable) {
                Log.e(TAG, "时间槽接力排下一场失败", t)
            } finally {
                // 严禁在此提前释放接力锁：已交由 XuntingPlaybackService 持有至真正出声（30s 超时硬兜底）
                if (!serviceStarted) {
                    WakeupWakeLockRelay.release("service_not_started")
                }
                pendingResult.finish()
            }
        }
    }
}

/**
 * 开机、时间/时区修改与覆盖升级后自动重排时间槽闹钟
 */
class BootReceiver : BroadcastReceiver() {
    companion object {
        private const val TAG = "BootReceiver"

        // 严格白名单：与 AndroidManifest 中 BootReceiver 声明的 action 一一对应，另放行精准闹钟授权变更
        private val ALLOWED_ACTIONS = setOf(
            Intent.ACTION_BOOT_COMPLETED,
            Intent.ACTION_LOCKED_BOOT_COMPLETED,
            Intent.ACTION_TIME_CHANGED,
            Intent.ACTION_TIMEZONE_CHANGED,
            Intent.ACTION_MY_PACKAGE_REPLACED,
            AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED
        )
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val incomingAction = intent?.action
        if (incomingAction == null || incomingAction !in ALLOWED_ACTIONS) {
            Log.w(TAG, "忽略未授权的系统广播 action=$incomingAction")
            return
        }
        Log.i(TAG, "收到系统事件 $incomingAction，重新计算时间槽闹钟并拉起守护服务")
        runCatching {
            val daemonIntent = Intent(context, XuntingPlaybackService::class.java).apply {
                action = XuntingPlaybackService.ACTION_START_DAEMON
            }
            ContextCompat.startForegroundService(context, daemonIntent)
        }
        val pendingResult = goAsync()
        CoroutineScope(Dispatchers.IO).launch {
            try {
                val app = context.applicationContext as? XuntingApplication
                app?.slotScheduler?.scheduleNext()
            } catch (t: Throwable) {
                Log.e(TAG, "系统事件重排闹钟失败", t)
            } finally {
                pendingResult.finish()
            }
        }
    }
}
