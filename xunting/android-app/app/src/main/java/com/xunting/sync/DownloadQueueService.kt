package com.xunting.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.net.wifi.WifiManager
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.os.PowerManager
import android.os.StatFs
import android.util.Log
import androidx.core.app.NotificationCompat
import com.xunting.MainActivity
import com.xunting.R
import com.xunting.XuntingApplication
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.DownloadTaskEntity
import com.xunting.media.PlaybackHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream

/**
 * 规格书 5.5 持久化单线程断点下载前台服务：
 * - 单线程串行执行（夸克路径每次请求额外间隔 1.5 秒）
 * - 下载期持 PARTIAL_WAKE_LOCK + WifiLock(WIFI_MODE_FULL_HIGH_PERF)
 * - 写入 .tmp + HTTP Range 断点续传 + 30 秒无数据超时重连
 * - 单文件失败 3 次标 FAILED 跳过不卡队；字节校验一致后转正置 is_cached = 1
 * - 每次开新任务前检测机身剩余空间，小于 2GB 自动熔断暂停全部下载并告警
 */
class DownloadQueueService : Service() {

    companion object {
        private const val TAG = "DownloadQueueService"
        private const val CHANNEL_ID = "xunting_download_channel"
        // 独立通知 ID，避免与常驻媒体通知(1001)及锁屏 FullScreenIntent 辅助通知(1002)冲突
        internal const val NOTIFICATION_ID = 1003
        private const val MIN_FREE_SPACE_BYTES = 2L * 1024L * 1024L * 1024L // 2GB 熔断阈值
        private const val MAX_RETRY_PER_FILE = 3
        private const val QUARK_THROTTLE_MS = 1_500L

        const val ACTION_START = "com.xunting.download.START"
        const val ACTION_PAUSE_ALL = "com.xunting.download.PAUSE_ALL"

        /**
         * 单文件 3 次重试耗尽且最后一次遇到 401/403 时的进程级轻量钩子，
         * 由应用层注册到网盘凭证监控，避免服务与 UI/Application 直接耦合
         */
        @Volatile
        var onDownloadAuthFailureExhausted: ((remotePath: String, httpCode: Int) -> Unit)? = null
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private lateinit var app: XuntingApplication
    private var workerJob: Job? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private var wifiLock: WifiManager.WifiLock? = null

    override fun onCreate() {
        super.onCreate()
        app = application as XuntingApplication
        ensureChannel()

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Xunting:DownloadWakeLock").apply {
            setReferenceCounted(false)
        }
        val wm = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val lockMode = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            WifiManager.WIFI_MODE_FULL_LOW_LATENCY
        } else {
            WifiManager.WIFI_MODE_FULL_HIGH_PERF
        }
        wifiLock = wm.createWifiLock(lockMode, "Xunting:DownloadWifiLock").apply {
            setReferenceCounted(false)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION_ID, buildNotification("正在准备离线缓存队列..."))

        if (intent?.action == ACTION_PAUSE_ALL) {
            workerJob?.cancel()
            workerJob = null
            serviceScope.launch {
                app.database.downloadTaskDao().pauseAllActive("用户手动暂停")
                app.notifyRemoteChannels(pushSchedules = false)
                releaseLocks()
                stopSelf()
            }
            return START_NOT_STICKY
        }

        ensureSingleWorkerRunning()
        return START_STICKY
    }

    override fun onDestroy() {
        workerJob?.cancel()
        releaseLocks()
        serviceScope.cancel()
        super.onDestroy()
    }

    @Synchronized
    private fun ensureSingleWorkerRunning() {
        if (workerJob?.isActive == true) return
        workerJob = serviceScope.launch {
            acquireLocks()
            val taskDao = app.database.downloadTaskDao()
            try {
                // 恢复上次被系统强杀而停留在 DOWNLOADING 的任务
                taskDao.resetInterruptedDownloadingToPending()

                while (isActive) {
                    val task = taskDao.getNextPending() ?: break

                    // 先按落盘缓存 LRU 上限自动腾挪空间（保护当前待下载与正在播放曲目）
                    app.cacheLruEvictor.evictIfNeeded(
                        extraProtectedTrackIds = setOf(task.trackId)
                    )

                    // 2GB 存储空间熔断检查：空间不足时先尝试紧急 LRU 腾空间，实在腾不出再熔断暂停
                    var freeBytes = readAvailableBytes()
                    if (freeBytes < MIN_FREE_SPACE_BYTES) {
                        val needed = (MIN_FREE_SPACE_BYTES - freeBytes) + task.expectedSize.coerceAtLeast(32L * 1024L * 1024L)
                        app.cacheLruEvictor.evictIfNeeded(
                            minBytesToFree = needed,
                            extraProtectedTrackIds = setOf(task.trackId)
                        )
                        freeBytes = readAvailableBytes()
                    }
                    if (freeBytes < MIN_FREE_SPACE_BYTES) {
                        val freeGb = String.format("%.2f", freeBytes / (1024.0 * 1024.0 * 1024.0))
                        val alert = "机身可用空间仅剩 ${freeGb}GB (< 2GB)，LRU 清理后仍不足，已自动熔断暂停下载"
                        Log.w(TAG, alert)
                        taskDao.pauseAllActive(alert)
                        PlaybackHub.updateState { it.copy(lastAlertMessage = alert) }
                        app.notifyRemoteChannels(pushSchedules = false)
                        break
                    }

                    executeSingleTask(task)
                }
            } catch (t: Throwable) {
                Log.e(TAG, "下载队列循环异常", t)
            } finally {
                releaseLocks()
                app.notifyRemoteChannels(pushSchedules = true)
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
        }
    }

    private suspend fun executeSingleTask(initialTask: DownloadTaskEntity) {
        val taskDao = app.database.downloadTaskDao()
        val source = app.database.cloudSourceDao().getById(initialTask.sourceId)
            ?: app.webDavClient.getDefaultSource()

        if (source == null) {
            taskDao.update(
                initialTask.copy(
                    status = DownloadStatus.FAILED,
                    errorMsg = "未找到可用的 OpenList 网盘源"
                )
            )
            return
        }

        val targetFile = File(initialTask.localTargetPath)
        targetFile.parentFile?.mkdirs()
        val tmpFile = File("${initialTask.localTargetPath}.tmp")
        val displayName = targetFile.name

        // 标记为 DOWNLOADING
        var currentTask = initialTask.copy(status = DownloadStatus.DOWNLOADING, errorMsg = null)
        taskDao.update(currentTask)
        updateNotification("正在缓存：$displayName")
        app.notifyRemoteChannels(pushSchedules = false)

        // 若最终目标文件已存在且大小匹配，直接转正完成
        if (targetFile.exists() && targetFile.length() > 0L &&
            (currentTask.expectedSize <= 0L || targetFile.length() == currentTask.expectedSize)
        ) {
            markTaskCompleted(currentTask, targetFile)
            return
        }

        // 单文件最多尝试 MAX_RETRY_PER_FILE 次（30 秒超时重连后走 Range 续传）
        var lastError: String? = null
        // 记录本次任务最后一次遇到的 HTTP 状态码，供 3 次重试耗尽后判断是否凭证失效
        var lastHttpStatusCode: Int? = null
        for (attempt in 1..MAX_RETRY_PER_FILE) {
            if (!serviceScope.isActive) return
            try {
                // 夸克路径每次请求前额外间隔 1.5 秒防风控
                if (WebDavXmlParser.isQuarkPath(currentTask.remotePath)) {
                    delay(QUARK_THROTTLE_MS)
                }

                val existingBytes = if (tmpFile.exists()) tmpFile.length() else 0L
                val url = WebDavXmlParser.buildRequestUrl(source.baseUrl, currentTask.remotePath)
                val reqBuilder = Request.Builder().url(url).get()
                app.webDavClient.buildAuthHeader(source)?.let {
                    reqBuilder.header("Authorization", it)
                }
                if (existingBytes > 0L) {
                    reqBuilder.header("Range", "bytes=$existingBytes-")
                }

                app.webDavClient.okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                    val code = resp.code
                    lastHttpStatusCode = code
                    if (code == 416 && tmpFile.exists() &&
                        currentTask.expectedSize > 0L &&
                        tmpFile.length() >= currentTask.expectedSize
                    ) {
                        finalizeTmpFile(currentTask, tmpFile, targetFile)
                        return
                    }
                    if (code != 200 && code != 206) {
                        error("HTTP $code ${resp.message}")
                    }

                    val appendMode = (code == 206 && existingBytes > 0L)
                    val contentLen = resp.body?.contentLength() ?: -1L
                    val expectedTotal = when {
                        appendMode && contentLen > 0L -> existingBytes + contentLen
                        !appendMode && contentLen > 0L -> contentLen
                        else -> currentTask.expectedSize
                    }

                    var written = if (appendMode) existingBytes else 0L
                    var lastNotifyMs = 0L

                    val input = resp.body?.byteStream() ?: error("响应体为空")
                    FileOutputStream(tmpFile, appendMode).use { fos ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read == -1) break
                            fos.write(buffer, 0, read)
                            written += read

                            val now = System.currentTimeMillis()
                            if (now - lastNotifyMs >= 1_200L) {
                                lastNotifyMs = now
                                taskDao.updateProgress(currentTask.id, written, expectedTotal)
                                val pct = if (expectedTotal > 0L) {
                                    ((written * 100L) / expectedTotal).toInt().coerceIn(0, 100)
                                } else 0
                                updateNotification("缓存 $displayName ($pct%)")
                                app.notifyRemoteChannels(pushSchedules = false)
                            }
                        }
                        fos.flush()
                    }

                    // 校验字节数一致后再转正
                    val actualSize = tmpFile.length()
                    if (expectedTotal > 0L && actualSize != expectedTotal) {
                        error("文件校验不一致：已下 $actualSize / 预期 $expectedTotal")
                    }

                    currentTask = currentTask.copy(
                        expectedSize = if (expectedTotal > 0L) expectedTotal else actualSize,
                        downloadedBytes = actualSize
                    )
                    finalizeTmpFile(currentTask, tmpFile, targetFile)
                    return
                }
            } catch (t: Throwable) {
                CloudAuthErrorClassifier.extractHttpStatusCode(t)?.let { lastHttpStatusCode = it }
                lastError = t.message ?: t.javaClass.simpleName
                Log.w(TAG, "下载失败 (第 $attempt/$MAX_RETRY_PER_FILE 次) $displayName: $lastError")
                currentTask = currentTask.copy(
                    retryCount = attempt,
                    downloadedBytes = if (tmpFile.exists()) tmpFile.length() else 0L,
                    errorMsg = lastError
                )
                taskDao.update(currentTask)
                if (attempt < MAX_RETRY_PER_FILE) {
                    delay(2_000L * attempt)
                }
            }
        }

        // 连续 3 次失败，标为 FAILED 并跳过继续执行后续任务，不卡死队列
        val finalHttpCode = lastHttpStatusCode
        taskDao.update(
            currentTask.copy(
                status = DownloadStatus.FAILED,
                retryCount = MAX_RETRY_PER_FILE,
                errorMsg = lastError ?: "下载失败"
            )
        )
        if (finalHttpCode != null && CloudAuthErrorClassifier.isAuthHttpCode(finalHttpCode)) {
            // 仅 401/403 重试耗尽时旁路通知，回调异常绝不影响下载队列
            runCatching {
                onDownloadAuthFailureExhausted?.invoke(currentTask.remotePath, finalHttpCode)
            }
        }
        app.notifyRemoteChannels(pushSchedules = false)
    }

    private suspend fun finalizeTmpFile(
        task: DownloadTaskEntity,
        tmpFile: File,
        targetFile: File
    ) {
        if (targetFile.exists()) targetFile.delete()
        val renamed = tmpFile.renameTo(targetFile)
        if (!renamed) {
            tmpFile.copyTo(targetFile, overwrite = true)
            tmpFile.delete()
        }
        markTaskCompleted(task, targetFile)
    }

    private suspend fun markTaskCompleted(task: DownloadTaskEntity, finalFile: File) {
        val actualSize = finalFile.length()
        app.database.downloadTaskDao().update(
            task.copy(
                status = DownloadStatus.DONE,
                expectedSize = actualSize,
                downloadedBytes = actualSize,
                errorMsg = null
            )
        )
        app.database.trackDao().markCached(task.trackId, finalFile.absolutePath, actualSize)
        app.cacheLruEvictor.recordTrackAccessed(task.trackId, finalFile.absolutePath)
        app.mediaScanner.startAsyncDurationProbing()
        app.notifyRemoteChannels(pushSchedules = true)
        Log.i(TAG, "缓存落盘完成: ${finalFile.absolutePath} ($actualSize bytes)")
    }

    private fun readAvailableBytes(): Long {
        return runCatching {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            stat.availableBytes
        }.getOrDefault(0L)
    }

    private fun acquireLocks() {
        runCatching {
            if (wakeLock?.isHeld == false) {
                wakeLock?.acquire(6 * 60 * 60 * 1000L) // 最长 6 小时通宵缓存保护
            }
            if (wifiLock?.isHeld == false) {
                wifiLock?.acquire()
            }
        }
    }

    private fun releaseLocks() {
        runCatching {
            if (wakeLock?.isHeld == true) wakeLock?.release()
            if (wifiLock?.isHeld == true) wifiLock?.release()
        }
    }

    private fun ensureChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            val channel = NotificationChannel(
                CHANNEL_ID,
                "离线缓存下载服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持通宵断点缓存 OpenList 网盘熏听音频"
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
            .setContentTitle("家庭熏听机 · 离线缓存")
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
