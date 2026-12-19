package com.xunting.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.xunting.domain.scheduler.SlotScheduler
import com.xunting.domain.scheduler.WakeupDiagnosticsLogger
import com.xunting.domain.scheduler.WakeupStage
import com.xunting.domain.scheduler.WakeupWakeLockRelay

/**
 * 锁屏通知栏、桌面小组件与临时暂停 AlarmManager 统一广播转发器。
 * 收到定时唤醒广播时在入口第一行立即获取 30 秒 WakeLock 接力锁，防止服务启动出声前 CPU 再次休眠。
 */
class PlaybackControlReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_PLAY_PAUSE = "com.xunting.action.PLAY_PAUSE"
        const val ACTION_PREV = "com.xunting.action.PREV"
        const val ACTION_NEXT = "com.xunting.action.NEXT"
        const val ACTION_TEMP_PAUSE_5 = "com.xunting.action.TEMP_PAUSE_5"
        const val ACTION_TEMP_PAUSE_10 = "com.xunting.action.TEMP_PAUSE_10"
        const val ACTION_TEMP_PAUSE_RESUME = "com.xunting.action.TEMP_PAUSE_RESUME"
        const val EXTRA_TEMP_PAUSE_TOKEN = "extra_temp_pause_token"
        const val EXTRA_ALLOW_TOGGLE_OFF = "extra_allow_toggle_off"
    }

    override fun onReceive(context: Context, intent: Intent?) {
        val action = intent?.action ?: return
        val isTempPauseWakeup = action == ACTION_TEMP_PAUSE_RESUME
        if (isTempPauseWakeup) {
            // 第一行立即持锁：确保临时暂停到期唤醒后直到播放器恢复出声前 CPU 不休眠
            WakeupWakeLockRelay.acquireFromReceiver(context, "temp_pause_resume_receiver")
        }
        val token = intent.getLongExtra(EXTRA_TEMP_PAUSE_TOKEN, 0L)
        val targetAtMs = intent.getLongExtra(SlotScheduler.EXTRA_TARGET_AT_MS, 0L)
        val traceId = intent.getStringExtra(SlotScheduler.EXTRA_TRACE_ID)
            ?.takeIf { it.isNotBlank() }
            ?: if (isTempPauseWakeup) {
                WakeupDiagnosticsLogger.buildTempPauseTraceId(token, targetAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
            } else {
                ""
            }
        if (isTempPauseWakeup) {
            WakeupDiagnosticsLogger.record(
                context = context,
                traceId = traceId,
                stage = WakeupStage.RECEIVER_FIRED,
                targetAtMs = targetAtMs,
                detail = "tempPauseToken=$token"
            )
        }
        val serviceIntent = Intent(context, XuntingPlaybackService::class.java).apply {
            this.action = action
            if (intent.hasExtra(EXTRA_TEMP_PAUSE_TOKEN)) {
                putExtra(EXTRA_TEMP_PAUSE_TOKEN, token)
            }
            if (intent.hasExtra(EXTRA_ALLOW_TOGGLE_OFF)) {
                putExtra(EXTRA_ALLOW_TOGGLE_OFF, intent.getBooleanExtra(EXTRA_ALLOW_TOGGLE_OFF, false))
            }
            if (traceId.isNotBlank()) {
                putExtra(SlotScheduler.EXTRA_TRACE_ID, traceId)
            }
            if (targetAtMs > 0L) {
                putExtra(SlotScheduler.EXTRA_TARGET_AT_MS, targetAtMs)
            }
        }
        runCatching {
            ContextCompat.startForegroundService(context, serviceIntent)
        }.onFailure {
            if (isTempPauseWakeup) {
                WakeupWakeLockRelay.release("temp_pause_start_service_failed")
            }
        }
    }
}
