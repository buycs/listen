package com.xunting.domain.scheduler

import android.content.Context
import android.os.PowerManager
import android.util.Log

/**
 * 「广播接收 → 前台服务启动 → ExoPlayer 真正出声」全链路 WakeLock 无缝接力器：
 * - 广播入口第一行立即获取带 30 秒超时保护的 PARTIAL_WAKE_LOCK，绝不在 onReceive 返回前提前释放；
 * - XuntingPlaybackService 接管 Intent 后立即续期，直至 ExoPlayer 进入 STATE_READY 且 isPlaying == true（或异常/超时）后安全释放。
 */
object WakeupWakeLockRelay {
    private const val TAG = "WakeupWakeLockRelay"
    const val WAKELOCK_TAG = "xunting:AlarmWakeLock"
    const val TIMEOUT_MS = 30_000L

    private val lock = Any()

    @Volatile
    private var relayWakeLock: PowerManager.WakeLock? = null

    /** 在 AlarmReceiver / PlaybackControlReceiver.onReceive() 入口第一行调用 */
    fun acquireFromReceiver(context: Context, reason: String) {
        acquireInternal(context, reason, "receiver")
    }

    /** 在 XuntingPlaybackService.onStartCommand() 接管唤醒意图时续期接力 */
    fun handoffToService(context: Context, reason: String) {
        acquireInternal(context, reason, "service")
    }

    /** ExoPlayer 已进入 STATE_READY 且 isPlaying == true，或发生异常/空队列/服务销毁时释放 */
    fun release(reason: String) {
        synchronized(lock) {
            val wl = relayWakeLock ?: return
            if (wl.isHeld) {
                runCatching { wl.release() }
                    .onSuccess { Log.i(TAG, "已释放唤醒接力锁 ($reason)") }
                    .onFailure { Log.w(TAG, "释放唤醒接力锁异常 ($reason): ${it.message}") }
            }
        }
    }

    private fun acquireInternal(context: Context, reason: String, owner: String) {
        synchronized(lock) {
            runCatching {
                val wl = relayWakeLock ?: run {
                    val pm = context.applicationContext.getSystemService(Context.POWER_SERVICE) as PowerManager
                    pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, WAKELOCK_TAG).apply {
                        setReferenceCounted(false)
                    }.also { relayWakeLock = it }
                }
                wl.acquire(TIMEOUT_MS)
                Log.i(TAG, "已获取/续期唤醒接力锁 [$owner] ($reason, timeout=${TIMEOUT_MS}ms)")
            }.onFailure {
                Log.e(TAG, "获取唤醒接力锁失败 [$owner] ($reason): ${it.message}")
            }
        }
    }
}
