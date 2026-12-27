package com.xunting.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import com.xunting.AppBrandConfig
import com.xunting.MainActivity
import com.xunting.R
import com.xunting.XuntingApplication
import com.xunting.data.db.DownloadStatus
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * 兼容旧入口的轻量前台保活壳：
 * 真正的下载状态机、原子落盘、停滞看门狗与取消/重试统一由单实例 [DownloadTaskEngine] 管理。
 * 本服务只负责在任务队列活跃期间维持前台通知，队列空闲后自动退出。
 */
class DownloadQueueService : Service() {

    companion object {
        private const val TAG = "DownloadQueueService"
        private const val CHANNEL_ID = "xunting_download_channel"
        internal const val NOTIFICATION_ID = 1003

        const val ACTION_START = "com.xunting.download.START"
        const val ACTION_PAUSE_ALL = "com.xunting.download.PAUSE_ALL"

        @Volatile
        var onDownloadAuthFailureExhausted: ((remotePath: String, httpCode: Int) -> Unit)? = null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: XuntingApplication
    private var monitorJob: Job? = null

    override fun onCreate() {
        super.onCreate()
        app = application as XuntingApplication
        ensureChannel()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification("网盘缓存任务队列运行中..."))

        if (intent?.action == ACTION_PAUSE_ALL) {
            serviceScope.launch {
                runCatching { app.downloadManager.pauseAll() }
                stopSelf()
            }
            return START_NOT_STICKY
        }

        app.downloadManager.engine.ensureWorkerRunning()
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            app.database.downloadTaskDao().observeAll().collectLatest { tasks ->
                val active = tasks.firstOrNull { it.status == DownloadStatus.DOWNLOADING }
                val queued = tasks.count { it.status == DownloadStatus.QUEUED }
                if (active == null && queued == 0) {
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelf()
                    return@collectLatest
                }
                val text = if (active != null) {
                    val title = active.title.ifBlank { active.remotePath.substringAfterLast('/') }
                    val pct = if (active.expectedSize > 0L) {
                        ((active.downloadedBytes * 100L) / active.expectedSize).coerceIn(0L, 100L)
                    } else 0L
                    "正在缓存：$title ($pct%) · 等待 $queued 项"
                } else {
                    "缓存队列等待中 · $queued 项"
                }
                updateNotification(text)
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        monitorJob?.cancel()
        serviceScope.cancel()
        super.onDestroy()
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "离线缓存下载服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持 OpenList 网盘离线缓存任务队列运行"
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)
        }
    }

    private fun buildNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_launcher)
            .setContentTitle("${AppBrandConfig.APP_DISPLAY_NAME} · 离线缓存")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .setSilent(true)
            .build()
    }

    private fun updateNotification(text: String) {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        nm.notify(NOTIFICATION_ID, buildNotification(text))
    }
}
