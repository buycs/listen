package com.xunting.sync

import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.DownloadTaskDao
import com.xunting.data.db.DownloadTaskEntity
import com.xunting.data.scanner.MediaFilter
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.Serializable
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.Closeable
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.AtomicMoveNotSupportedException
import java.nio.file.Files
import java.nio.file.StandardCopyOption
import java.util.concurrent.ConcurrentHashMap

/** 下载源解析结果（由生产层由 CloudSourceEntity/WebDavClient 组装，便于纯 JVM 测试） */
data class DownloadSource(
    val baseUrl: String,
    val authHeader: String? = null
)

/** 单次下载响应会话；cancel() 必须立即打断底层 HTTP 请求并关闭流 */
interface DownloadSession : Closeable {
    val httpCode: Int
    val contentLength: Long
    fun inputStream(): InputStream
    fun cancel()
}

fun interface DownloadTransport {
    fun open(url: String, headers: Map<String, String>): DownloadSession
}

class OkHttpDownloadTransport(private val client: OkHttpClient) : DownloadTransport {
    override fun open(url: String, headers: Map<String, String>): DownloadSession {
        val builder = Request.Builder().url(url).get()
        headers.forEach { (k, v) -> builder.header(k, v) }
        val call = client.newCall(builder.build())
        val response = call.execute()
        return object : DownloadSession {
            override val httpCode: Int = response.code
            override val contentLength: Long = response.body?.contentLength() ?: -1L
            override fun inputStream(): InputStream = response.body?.byteStream()
                ?: error("响应体为空")
            override fun cancel() {
                runCatching { call.cancel() }
            }
            override fun close() {
                runCatching { response.close() }
            }
        }
    }
}

interface DownloadTaskStore {
    suspend fun getAll(): List<DownloadTaskEntity>
    suspend fun getById(taskId: Long): DownloadTaskEntity?
    suspend fun getNextQueued(): DownloadTaskEntity?
    suspend fun getQueuedTasks(): List<DownloadTaskEntity>
    suspend fun insert(task: DownloadTaskEntity): Long
    suspend fun update(task: DownloadTaskEntity)
    suspend fun deleteById(taskId: Long): Boolean
    suspend fun deleteFinished(): Int
    suspend fun deleteCancelled(): Int = 0
    suspend fun resetInterruptedToQueued()
    suspend fun findActiveByTrackId(trackId: Long): DownloadTaskEntity?
    suspend fun pauseAllActive(reason: String?, updatedAt: Long)
    suspend fun resumeAllPaused(updatedAt: Long)
    suspend fun retryAllFailed(updatedAt: Long)
    suspend fun updateProgressWithSpeed(
        taskId: Long,
        downloadedBytes: Long,
        expectedSize: Long,
        speedBytesPerSec: Long,
        updatedAt: Long
    )
}

class RoomDownloadTaskStore(private val dao: DownloadTaskDao) : DownloadTaskStore {
    override suspend fun getAll(): List<DownloadTaskEntity> = dao.getAll()
    override suspend fun getById(taskId: Long): DownloadTaskEntity? = dao.getById(taskId)
    override suspend fun getNextQueued(): DownloadTaskEntity? = dao.getNextPending()
    override suspend fun getQueuedTasks(): List<DownloadTaskEntity> = dao.getQueuedTasks()
    override suspend fun insert(task: DownloadTaskEntity): Long = dao.insert(task)
    override suspend fun update(task: DownloadTaskEntity) = dao.update(task)
    override suspend fun deleteById(taskId: Long): Boolean = dao.deleteById(taskId) > 0
    override suspend fun deleteFinished(): Int = dao.clearFinished()
    override suspend fun deleteCancelled(): Int = dao.deleteCancelled()
    override suspend fun resetInterruptedToQueued() = dao.resetInterruptedDownloadingToPending()
    override suspend fun findActiveByTrackId(trackId: Long): DownloadTaskEntity? =
        dao.findActiveByTrackId(trackId)
    override suspend fun pauseAllActive(reason: String?, updatedAt: Long) =
        dao.pauseAllActive(reason, updatedAt)
    override suspend fun resumeAllPaused(updatedAt: Long) = dao.resumeAllPaused(updatedAt)
    override suspend fun retryAllFailed(updatedAt: Long) = dao.retryAllFailed(updatedAt)
    override suspend fun updateProgressWithSpeed(
        taskId: Long,
        downloadedBytes: Long,
        expectedSize: Long,
        speedBytesPerSec: Long,
        updatedAt: Long
    ) = dao.updateProgressWithSpeed(taskId, downloadedBytes, expectedSize, speedBytesPerSec, updatedAt)
}

@Serializable
data class DownloadTaskDto(
    val taskId: Long,
    val id: Long = taskId,
    val title: String = "",
    val remotePath: String = "",
    val localTargetPath: String = "",
    val status: String = "",
    val completedFiles: Int = 0,
    val totalFiles: Int = 1,
    val downloadedBytes: Long = 0L,
    val totalBytes: Long = 0L,
    /** 兼容旧 Web 字段名 */
    val expectedSize: Long = totalBytes,
    val speedBytesPerSec: Long = 0L,
    val errorMessage: String? = null,
    /** 兼容旧 Web 字段名 */
    val errorMsg: String? = errorMessage,
    val updatedAt: Long = 0L,
    val createdAt: Long = 0L,
    val trackId: Long = 0L,
    val priority: Int = 0
)

@Serializable
data class DownloadTaskListDto(
    val tasks: List<DownloadTaskDto> = emptyList(),
    val activeCount: Int = 0,
    val queuedCount: Int = 0,
    val failedCount: Int = 0,
    val completedCount: Int = 0,
    val cancelledCount: Int = 0
)

/** 单条取消幂等结果：活动任务被终止并删除行；不存在/非活动态也直接成功 */
@Serializable
data class CancelDownloadTaskResult(
    val taskId: Long,
    val cancelled: Boolean,
    val alreadyGone: Boolean
)

/** 移除任务记录幂等结果：仅删除任务行，绝不删除正式本地文件 */
@Serializable
data class DeleteDownloadTaskResult(
    val taskId: Long,
    val deleted: Boolean,
    val alreadyGone: Boolean,
    val activeCancelled: Boolean = false
)

fun DownloadTaskEntity.toDto(): DownloadTaskDto = DownloadTaskDto(
    taskId = id,
    id = id,
    title = title.ifBlank { remotePath.substringAfterLast('/').ifBlank { remotePath } },
    remotePath = remotePath,
    localTargetPath = localTargetPath,
    status = status,
    completedFiles = completedFiles,
    totalFiles = totalFiles,
    downloadedBytes = downloadedBytes,
    totalBytes = expectedSize,
    expectedSize = expectedSize,
    speedBytesPerSec = speedBytesPerSec,
    errorMessage = errorMsg,
    errorMsg = errorMsg,
    updatedAt = updatedAt,
    createdAt = createdAt,
    trackId = trackId,
    priority = priority
)

/**
 * 单实例网盘缓存任务队列引擎（App ViewModel / LocalFallbackServer / RemoteCommandRouter 共用）：
 * - 原子落盘：下载到 `<原文件名>.xunting_part`，完整校验后原子重命名；
 * - 停滞看门狗：单文件连续 [stallTimeoutMs] 无字节推进立即取消请求并 FAILED，释放队列槽位；
 * - 强杀取消：cancelTask 立即 cancel 底层请求、取消协程并清理 `.xunting_part`；
 * - 管理操作：查询/汇总、取消、重试、删除单条、清空已结束。
 */
class DownloadTaskEngine(
    private val store: DownloadTaskStore,
    private val scope: CoroutineScope,
    private val rootDirProvider: suspend () -> File,
    private val sourceProvider: suspend (Long?) -> DownloadSource?,
    private val transport: DownloadTransport,
    private val onCompleted: suspend (DownloadTaskEntity, File) -> Unit = { _, _ -> },
    private val onAuthFailure: (String, Int) -> Unit = { _, _ -> },
    private val onChanged: suspend () -> Unit = {},
    val stallTimeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS,
    private val watchdogPollMs: Long = 100L,
    private val retryDelayMs: Long = 1_000L,
    private val maxRetries: Int = 3,
    private val quarkThrottleMs: Long = 1_500L
) {
    companion object {
        const val DEFAULT_STALL_TIMEOUT_MS = 30_000L
        const val TEMP_SUFFIX = ".xunting_part"

        fun tempFileFor(target: File): File = File(target.parentFile, target.name + TEMP_SUFFIX)

        /** 清理根目录下残留的下载临时文件（应用重启/初始化时调用，仅清理本引擎的 .xunting_part） */
        fun cleanupResidualTempFiles(rootDir: File) {
            if (!rootDir.exists()) return
            runCatching {
                rootDir.walkTopDown().forEach { file ->
                    if (file.isFile && file.name.endsWith(TEMP_SUFFIX)) {
                        runCatching { file.delete() }
                    }
                }
            }
        }
    }

    private val lifecycleLock = Any()
    private val dispatchMutex = Mutex()
    private var workerJob: Job? = null
    private val wakeSignal = Channel<Unit>(Channel.CONFLATED)
    private val activeJobs = ConcurrentHashMap<Long, Job>()
    private val activeSessions = ConcurrentHashMap<Long, DownloadSession>()
    private val cancelRequested = ConcurrentHashMap.newKeySet<Long>()
    private val progressMutex = Mutex()
    private var recovered = false

    fun ensureWorkerRunning() {
        synchronized(lifecycleLock) {
            wakeSignal.trySend(Unit)
            if (workerJob?.isActive == true) return
            workerJob = scope.launch(Dispatchers.IO) { runWorkerLoop() }
        }
    }

    /** App 启动时调用：清理遗留 CANCELLED 记录、恢复被中断任务并清理残留 `.xunting_part` */
    suspend fun recoverOnStartup() {
        if (recovered) return
        recovered = true
        runCatching { store.deleteCancelled() }
        runCatching { store.resetInterruptedToQueued() }
        runCatching { cleanupResidualTempFiles(rootDirProvider()) }
    }

    private suspend fun runWorkerLoop() {
        recoverOnStartup()
        while (currentCoroutineContext().isActive) {
            val next = runCatching { store.getNextQueued() }.getOrNull()
            if (next == null) {
                withTimeoutOrNull(250L) { wakeSignal.receive() }
                continue
            }
            val taskJob = scope.launch(Dispatchers.IO) { executeTask(next.id) }
            activeJobs[next.id] = taskJob
            try {
                taskJob.join()
            } finally {
                activeJobs.remove(next.id, taskJob)
                activeSessions.remove(next.id)
            }
        }
    }

    suspend fun enqueue(task: DownloadTaskEntity): Long {
        cancelRequested.remove(task.id)
        val now = System.currentTimeMillis()
        val normalized = task.copy(
            title = task.title.ifBlank { task.remotePath.substringAfterLast('/').ifBlank { task.remotePath } },
            status = DownloadStatus.QUEUED,
            completedFiles = 0,
            totalFiles = task.totalFiles.coerceAtLeast(1),
            speedBytesPerSec = 0L,
            errorMsg = null,
            updatedAt = if (task.updatedAt > 0L) task.updatedAt else now
        )
        val id = store.insert(normalized)
        notifyChanged()
        ensureWorkerRunning()
        return id
    }

    suspend fun listTasks(): List<DownloadTaskEntity> = store.getAll()

    /** 当前排队/下载中任务的规范化远端路径集合，供目录缓存预检自动跳过重复项 */
    suspend fun activeRemotePaths(): Set<String> = store.getAll()
        .asSequence()
        .filter { it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING }
        .map { WebDavXmlParser.normalizeRemotePath(it.remotePath) }
        .toSet()

    suspend fun listSummary(): DownloadTaskListDto {
        val tasks = store.getAll()
        return DownloadTaskListDto(
            tasks = tasks.map { it.toDto() },
            activeCount = tasks.count { it.status == DownloadStatus.DOWNLOADING },
            queuedCount = tasks.count { it.status == DownloadStatus.QUEUED },
            failedCount = tasks.count { it.status == DownloadStatus.FAILED },
            completedCount = tasks.count { it.status == DownloadStatus.COMPLETED },
            cancelledCount = tasks.count { it.status == DownloadStatus.CANCELLED }
        )
    }

    /**
     * 单条取消（幂等）：
     * - 活动任务：立即中断底层请求与协程、清理 `.xunting_part`，并直接从表中删除任务行；
     * - 不存在 / 非活动态 / 临时文件已提前消失：直接返回成功，不抛异常。
     */
    suspend fun cancelTask(taskId: Long): CancelDownloadTaskResult {
        var removedTask: DownloadTaskEntity? = null
        var removedLegacyCancelled = false
        dispatchMutex.withLock {
            val latest = store.getById(taskId)
            if (latest == null) return@withLock
            if (latest.status == DownloadStatus.CANCELLED) {
                cancelRequested.remove(taskId)
                runCatching { tempFileFor(File(latest.localTargetPath)).delete() }
                removedLegacyCancelled = store.deleteById(taskId)
                return@withLock
            }
            if (latest.status != DownloadStatus.QUEUED && latest.status != DownloadStatus.DOWNLOADING) {
                return@withLock
            }
            if (latest.status == DownloadStatus.DOWNLOADING) {
                cancelRequested.add(taskId)
            } else {
                cancelRequested.remove(taskId)
            }
            activeSessions.remove(taskId)?.let { session ->
                runCatching { session.cancel() }
            }
            activeJobs.remove(taskId)?.let { job ->
                runCatching { job.cancel() }
            }
            val deleted = store.deleteById(taskId)
            if (deleted || store.getById(taskId) == null) {
                removedTask = latest
            }
        }
        val task = removedTask
        if (task != null) {
            runCatching { tempFileFor(File(task.localTargetPath)).delete() }
            notifyChanged()
            return CancelDownloadTaskResult(taskId = taskId, cancelled = true, alreadyGone = false)
        }
        if (removedLegacyCancelled) notifyChanged()
        return CancelDownloadTaskResult(taskId = taskId, cancelled = false, alreadyGone = true)
    }

    suspend fun retryTask(taskId: Long): DownloadTaskEntity? {
        val task = store.getById(taskId) ?: return null
        if (task.status != DownloadStatus.FAILED && task.status != DownloadStatus.CANCELLED) return task
        cancelRequested.remove(taskId)
        runCatching { tempFileFor(File(task.localTargetPath)).delete() }
        val updated = task.copy(
            status = DownloadStatus.QUEUED,
            retryCount = 0,
            errorMsg = null,
            downloadedBytes = 0L,
            completedFiles = 0,
            speedBytesPerSec = 0L,
            updatedAt = System.currentTimeMillis()
        )
        store.update(updated)
        notifyChanged()
        ensureWorkerRunning()
        return updated
    }

    /**
     * 移除任务记录（幂等，仅操作任务表，绝不删除任何正式本地音频文件）：
     * - 目标不存在：返回 deleted=false / alreadyGone=true，仍视为成功；
     * - 活动任务：统一走取消逻辑，立即中断请求、清理临时文件并移除行；
     * - 终态记录：只清理 `.xunting_part` 与任务行，正式本地文件保持不动。
     */
    suspend fun deleteTask(taskId: Long): DeleteDownloadTaskResult {
        val task = store.getById(taskId)
        if (task == null) {
            return DeleteDownloadTaskResult(taskId = taskId, deleted = false, alreadyGone = true)
        }
        if (task.status == DownloadStatus.QUEUED || task.status == DownloadStatus.DOWNLOADING) {
            val cancelResult = cancelTask(taskId)
            return DeleteDownloadTaskResult(
                taskId = taskId,
                deleted = cancelResult.cancelled,
                alreadyGone = cancelResult.alreadyGone,
                activeCancelled = cancelResult.cancelled
            )
        }
        runCatching { tempFileFor(File(task.localTargetPath)).delete() }
        val deleted = store.deleteById(taskId)
        if (deleted) notifyChanged()
        return if (deleted) {
            DeleteDownloadTaskResult(taskId = taskId, deleted = true, alreadyGone = false)
        } else {
            DeleteDownloadTaskResult(taskId = taskId, deleted = false, alreadyGone = true)
        }
    }

    /** 清空 COMPLETED / FAILED / 历史 CANCELLED 记录；0 条也正常成功，不影响活动任务与本地正式文件 */
    suspend fun clearFinished(): Int {
        val cleared = store.deleteFinished()
        notifyChanged()
        return cleared
    }

    suspend fun pauseAll(): Int {
        val now = System.currentTimeMillis()
        activeSessions.values.forEach { runCatching { it.cancel() } }
        activeJobs.values.forEach { runCatching { it.cancel() } }
        store.pauseAllActive("用户暂停", now)
        notifyChanged()
        return store.getAll().count { it.status == DownloadStatus.CANCELLED }
    }

    /**
     * 一键终止全部 DOWNLOADING / QUEUED 任务：
     * - 立即中断底层 HTTP 请求与协程；
     * - 清理全部关联 `.xunting_part` 临时文件；
     * - 直接从 `download_tasks` 移除这些任务行，不产生 CANCELLED 僵尸记录；
     * - 保留 COMPLETED / FAILED 记录及其正式本地文件。
     */
    suspend fun cancelAllActive(): Int {
        val removedTasks = mutableListOf<DownloadTaskEntity>()
        dispatchMutex.withLock {
            val active = store.getAll().filter {
                it.status == DownloadStatus.QUEUED || it.status == DownloadStatus.DOWNLOADING
            }
            if (active.isEmpty()) return@withLock
            val ids = active.map { it.id }.toSet()
            val downloadingIds = active.filter { it.status == DownloadStatus.DOWNLOADING }.map { it.id }.toSet()
            ids.forEach { taskId ->
                if (taskId in downloadingIds) cancelRequested.add(taskId) else cancelRequested.remove(taskId)
            }
            activeSessions.forEach { (taskId, session) ->
                if (taskId in ids) runCatching { session.cancel() }
            }
            activeJobs.forEach { (taskId, job) ->
                if (taskId in ids) runCatching { job.cancel() }
            }
            active.forEach { task ->
                store.deleteById(task.id)
                removedTasks.add(task)
            }
        }
        if (removedTasks.isEmpty()) return 0
        removedTasks.forEach { task ->
            runCatching { tempFileFor(File(task.localTargetPath)).delete() }
        }
        notifyChanged()
        return removedTasks.size
    }

    suspend fun resumePaused(): Int {
        val now = System.currentTimeMillis()
        store.resumeAllPaused(now)
        notifyChanged()
        ensureWorkerRunning()
        return store.getQueuedTasks().size
    }

    suspend fun retryAllFailed(): Int {
        val now = System.currentTimeMillis()
        store.retryAllFailed(now)
        notifyChanged()
        ensureWorkerRunning()
        return store.getQueuedTasks().size
    }

    private suspend fun executeTask(taskId: Long) {
        val initial = store.getById(taskId) ?: return
        if (initial.status != DownloadStatus.QUEUED) return
        val root = rootDirProvider()
        val target = File(initial.localTargetPath)
        if (!isInsideRoot(target, root)) {
            markFailed(initial, "目标路径不在本地资源根目录内")
            return
        }
        target.parentFile?.mkdirs()
        val temp = tempFileFor(target)
        runCatching { temp.delete() }
        val startedAt = System.currentTimeMillis()
        // 与 cancelAllActive 互斥：防止“全部终止”后排队任务被工作协程重新置回 DOWNLOADING
        var current = dispatchMutex.withLock {
            val latest = store.getById(taskId) ?: return@withLock null
            if (latest.status != DownloadStatus.QUEUED) return@withLock null
            val updated = latest.copy(
                status = DownloadStatus.DOWNLOADING,
                downloadedBytes = 0L,
                errorMsg = null,
                retryCount = 0,
                completedFiles = 0,
                speedBytesPerSec = 0L,
                updatedAt = startedAt
            )
            store.update(updated)
            updated
        } ?: run {
            runCatching { temp.delete() }
            return
        }
        notifyChanged()

        val attempts = maxRetries.coerceAtLeast(1)
        var lastError: String? = null
        var lastHttpCode: Int? = null
        for (attempt in 1..attempts) {
            if (cancelRequested.contains(taskId) || !currentCoroutineContext().isActive) {
                cleanupCancelled(taskId, temp)
                return
            }
            var session: DownloadSession? = null
            var stallMonitor: Job? = null
            val stallTimedOut = java.util.concurrent.atomic.AtomicBoolean(false)
            val lastProgressNanos = java.util.concurrent.atomic.AtomicLong(System.nanoTime())
            try {
                val source = sourceProvider(current.sourceId)
                    ?: error("未找到可用的 OpenList 网盘源")
                if (WebDavXmlParser.isQuarkPath(current.remotePath)) {
                    delay(quarkThrottleMs)
                }
                val url = WebDavXmlParser.buildRequestUrl(source.baseUrl, current.remotePath)
                val headers = source.authHeader?.takeIf { it.isNotBlank() }
                    ?.let { mapOf("Authorization" to it) } ?: emptyMap()
                val opened = transport.open(url, headers)
                session = opened
                activeSessions[taskId] = opened
                if (cancelRequested.contains(taskId)) {
                    runCatching { opened.cancel() }
                    cleanupCancelled(taskId, temp)
                    return
                }
                lastProgressNanos.set(System.nanoTime())
                val timeoutNanos = stallTimeoutMs * 1_000_000L
                val sessionForWatchdog = opened
                stallMonitor = scope.launch {
                    while (currentCoroutineContext().isActive) {
                        delay(watchdogPollMs)
                        if (System.nanoTime() - lastProgressNanos.get() >= timeoutNanos) {
                            stallTimedOut.set(true)
                            runCatching { sessionForWatchdog.cancel() }
                            break
                        }
                    }
                }

                val code = opened.httpCode
                lastHttpCode = code
                if (code == 416 && temp.exists() && current.expectedSize > 0L &&
                    temp.length() >= current.expectedSize
                ) {
                    finalizeSuccess(current, temp, target, temp.length(), attempt)
                    return
                }
                if (code !in 200..299) error("HTTP $code")

                val input = opened.inputStream()
                var written = 0L
                var lastSpeedNanos = System.nanoTime()
                var lastSpeedBytes = 0L
                var lastNotifyMs = 0L
                FileOutputStream(temp, false).use { fos ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read == -1) break
                        if (stallTimedOut.get()) error("网络停滞超时")
                        if (read == 0) continue
                        lastProgressNanos.set(System.nanoTime())
                        fos.write(buffer, 0, read)
                        written += read
                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastNotifyMs >= 500L) {
                            lastNotifyMs = nowMs
                            val elapsedNanos = (System.nanoTime() - lastSpeedNanos).coerceAtLeast(1L)
                            val speed = (((written - lastSpeedBytes).coerceAtLeast(0L)) * 1_000_000_000L / elapsedNanos)
                            lastSpeedBytes = written
                            lastSpeedNanos = System.nanoTime()
                            val total = when {
                                opened.contentLength > 0L -> opened.contentLength
                                current.expectedSize > 0L -> current.expectedSize
                                else -> 0L
                            }
                            progressMutex.withLock {
                                store.updateProgressWithSpeed(current.id, written, total, speed, nowMs)
                            }
                            notifyChanged()
                        }
                    }
                    fos.flush()
                }
                stallMonitor?.cancel()
                if (stallTimedOut.get()) error("网络停滞超时")

                val expectedTotal = when {
                    opened.contentLength > 0L -> opened.contentLength
                    current.expectedSize > 0L -> current.expectedSize
                    else -> -1L
                }
                val actualSize = temp.length()
                if (expectedTotal > 0L && actualSize != expectedTotal) {
                    error("文件校验不一致：已下 $actualSize / 预期 $expectedTotal")
                }
                finalizeSuccess(current, temp, target, actualSize, attempt)
                return
            } catch (ce: CancellationException) {
                stallMonitor?.cancel()
                runCatching { session?.close() }
                activeSessions.remove(taskId, session)
                cleanupCancelled(taskId, temp)
                throw ce
            } catch (t: Throwable) {
                stallMonitor?.cancel()
                session?.let {
                    activeSessions.remove(taskId, it)
                    runCatching { it.close() }
                }
                // 失败/取消均清理临时文件，避免残缺半成品污染本地目录
                runCatching { temp.delete() }
                if (cancelRequested.contains(taskId)) {
                    cleanupCancelled(taskId, temp)
                    return
                }
                if (!currentCoroutineContext().isActive) return
                val message = if (stallTimedOut.get()) "网络停滞超时" else (t.message ?: t.javaClass.simpleName)
                lastError = message
                current = current.copy(
                    retryCount = attempt,
                    downloadedBytes = 0L,
                    errorMsg = message,
                    updatedAt = System.currentTimeMillis()
                )
                store.update(current)
                notifyChanged()
                // 停滞超时立即熔断，不重试不占队列槽位
                if (stallTimedOut.get()) break
                if (attempt < attempts) delay(retryDelayMs * attempt)
            } finally {
                stallMonitor?.cancel()
                session?.let {
                    activeSessions.remove(taskId, it)
                    runCatching { it.close() }
                }
            }
        }

        if (cancelRequested.contains(taskId)) {
            cleanupCancelled(taskId, temp)
            return
        }
        markFailed(current.copy(errorMsg = lastError ?: "下载失败"), lastError ?: "下载失败")
        val code = lastHttpCode
        if (code != null && CloudAuthErrorClassifier.isAuthHttpCode(code)) {
            runCatching { onAuthFailure(current.remotePath, code) }
        }
    }

    private suspend fun cleanupCancelled(taskId: Long, temp: File) {
        runCatching { temp.delete() }
        cancelRequested.remove(taskId)
        activeSessions.remove(taskId)?.let { runCatching { it.close() } }
    }

    private suspend fun finalizeSuccess(
        task: DownloadTaskEntity,
        temp: File,
        target: File,
        actualSize: Long,
        attempt: Int
    ) {
        var completedTask: DownloadTaskEntity? = null
        var abortedByCancel = false
        dispatchMutex.withLock {
            if (cancelRequested.contains(task.id)) {
                runCatching { temp.delete() }
                cancelRequested.remove(task.id)
                abortedByCancel = true
                return@withLock
            }
            val latest = store.getById(task.id)
            if (latest == null || latest.status == DownloadStatus.CANCELLED) {
                runCatching { temp.delete() }
                cancelRequested.remove(task.id)
                abortedByCancel = true
                return@withLock
            }
            target.parentFile?.mkdirs()
            if (target.exists()) runCatching { target.delete() }
            val moved = runCatching {
                try {
                    Files.move(
                        temp.toPath(),
                        target.toPath(),
                        StandardCopyOption.ATOMIC_MOVE,
                        StandardCopyOption.REPLACE_EXISTING
                    )
                } catch (_: AtomicMoveNotSupportedException) {
                    Files.move(temp.toPath(), target.toPath(), StandardCopyOption.REPLACE_EXISTING)
                }
                true
            }.getOrElse {
                val fallback = temp.renameTo(target)
                if (!fallback) {
                    temp.copyTo(target, overwrite = true)
                    temp.delete()
                }
                target.exists()
            }
            if (!moved || !target.exists()) {
                return@withLock
            }
            val completed = task.copy(
                status = DownloadStatus.COMPLETED,
                expectedSize = actualSize,
                downloadedBytes = actualSize,
                completedFiles = task.totalFiles.coerceAtLeast(1),
                speedBytesPerSec = 0L,
                errorMsg = null,
                retryCount = (attempt - 1).coerceAtLeast(0),
                updatedAt = System.currentTimeMillis()
            )
            store.update(completed)
            completedTask = completed
        }
        if (abortedByCancel) return
        val completed = completedTask
        if (completed == null) {
            failAndCleanup(task, temp, "原子重命名失败")
            return
        }
        runCatching { onCompleted(completed, target) }
        notifyChanged()
    }

    private suspend fun markFailed(task: DownloadTaskEntity, reason: String) {
        var updated = false
        dispatchMutex.withLock {
            val latest = store.getById(task.id) ?: return@withLock
            if (latest.status != DownloadStatus.QUEUED && latest.status != DownloadStatus.DOWNLOADING) {
                return@withLock
            }
            if (cancelRequested.contains(task.id)) return@withLock
            runCatching { tempFileFor(File(task.localTargetPath)).delete() }
            val failed = task.copy(
                status = DownloadStatus.FAILED,
                errorMsg = reason,
                speedBytesPerSec = 0L,
                downloadedBytes = 0L,
                updatedAt = System.currentTimeMillis()
            )
            store.update(failed)
            updated = true
        }
        if (updated) notifyChanged()
    }

    private suspend fun failAndCleanup(task: DownloadTaskEntity, temp: File, reason: String) {
        runCatching { temp.delete() }
        markFailed(task, reason)
    }

    private fun isInsideRoot(target: File, rootDir: File): Boolean {
        val root = runCatching { rootDir.canonicalFile }.getOrElse { rootDir.absoluteFile }
        val targetCanon = runCatching { target.canonicalFile }.getOrElse { target.absoluteFile }
        val rootPath = root.path.trimEnd(File.separatorChar)
        return targetCanon.path.startsWith(rootPath + File.separator)
    }

    private suspend fun notifyChanged() {
        runCatching { onChanged() }
    }
}
