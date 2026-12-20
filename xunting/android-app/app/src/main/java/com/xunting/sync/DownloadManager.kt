package com.xunting.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.DownloadTaskEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.model.LibrarySource
import com.xunting.data.prefs.XuntingPreferences
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import java.io.File

/**
 * 网盘缓存任务管理器门面（单实例由 XuntingApplication 持有）：
 * 所有入队、取消、重试、查询、清理操作统一转交 [DownloadTaskEngine]，
 * 供 App ViewModel、局域网 LocalFallbackServer / RemoteCommandRouter 共用。
 */
class DownloadManager(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val webDavClient: WebDavClient,
    scope: CoroutineScope
) {
    companion object {
        const val PRIORITY_SCHEDULE = 10
        const val PRIORITY_STREAM_PROMOTE = 5
        const val PRIORITY_MANUAL = 0
    }

    val engine: DownloadTaskEngine = DownloadTaskEngine(
        store = RoomDownloadTaskStore(db.downloadTaskDao()),
        scope = scope,
        rootDirProvider = { File(prefs.getSettings().rootDirPath) },
        sourceProvider = { sourceId ->
            val source = sourceId?.let { db.cloudSourceDao().getById(it) }
                ?: webDavClient.getDefaultSource()
            source?.takeIf { OpenListBootstrapPolicy.isSourceCredentialReady(it) }?.let {
                DownloadSource(
                    baseUrl = it.baseUrl,
                    authHeader = webDavClient.buildAuthHeader(it)
                )
            }
        },
        transport = OkHttpDownloadTransport(webDavClient.okHttpClient),
        onCompleted = { task, finalFile ->
            if (task.trackId > 0L) {
                db.trackDao().markCached(task.trackId, finalFile.absolutePath, finalFile.length())
            }
        },
        onAuthFailure = { remotePath, httpCode ->
            DownloadQueueService.onDownloadAuthFailureExhausted?.invoke(remotePath, httpCode)
        },
        onChanged = {
            (context.applicationContext as? com.xunting.XuntingApplication)
                ?.notifyRemoteChannels(pushSchedules = false)
        }
    )

    suspend fun enqueueTracks(
        tracks: List<TrackEntity>,
        priority: Int = PRIORITY_MANUAL,
        sourceIdOverride: Long? = null
    ): Int = withContext(Dispatchers.IO) {
        if (tracks.isEmpty()) return@withContext 0
        val rootDir = prefs.getSettings().rootDirPath.trimEnd('/')
        val defaultSource = sourceIdOverride?.let { db.cloudSourceDao().getById(it) }
            ?: webDavClient.getDefaultSource()
            ?: return@withContext 0

        val taskDao = db.downloadTaskDao()
        val folderDao = db.folderDao()
        var added = 0

        for (track in tracks) {
            if (LibrarySource.resolve(track.source, track.remotePath) != LibrarySource.NETDISK) continue
            if (track.isCached == 1 && !track.localPath.isNullOrBlank() && File(track.localPath).exists()) {
                continue
            }
            val remotePath = track.remotePath?.takeIf { it.isNotBlank() } ?: continue
            val active = taskDao.findActiveByTrackId(track.id)
            if (active != null) {
                if (priority > active.priority) {
                    taskDao.update(active.copy(priority = priority, updatedAt = System.currentTimeMillis()))
                }
                continue
            }
            val folder = folderDao.getById(track.folderId)
            val sourceId = folder?.sourceId ?: defaultSource.id
            val relTarget = remotePath.trimStart('/')
            val localTargetPath = "$rootDir/$relTarget"
            val now = System.currentTimeMillis()
            val taskId = taskDao.insert(
                DownloadTaskEntity(
                    sourceId = sourceId,
                    trackId = track.id,
                    title = track.title.ifBlank { track.fileName.ifBlank { remotePath.substringAfterLast('/') } },
                    remotePath = remotePath,
                    localTargetPath = localTargetPath,
                    expectedSize = track.fileSize,
                    downloadedBytes = 0L,
                    priority = priority,
                    status = DownloadStatus.QUEUED,
                    completedFiles = 0,
                    totalFiles = 1,
                    speedBytesPerSec = 0L,
                    updatedAt = now,
                    createdAt = now
                )
            )
            if (taskId > 0L) added++
        }

        if (added > 0) {
            startDownloadService()
        }
        added
    }

    /**
     * 时间槽一键离线打包：仅对 NETDISK 来源计划预缓存，LOCAL 计划不触发任何网盘请求。
     */
    suspend fun packScheduleOffline(slotId: Long): Int = withContext(Dispatchers.IO) {
        val trackDao = db.trackDao()
        val slotSteps = db.scheduleStepDao().getBySlot(slotId).filter { it.enabled }
        val planIds = slotSteps.map { it.planId }.toSet()
        val pendingTracks = LinkedHashMap<Long, TrackEntity>()

        db.listeningPlanDao().getAll()
            .filter { it.id in planIds }
            .forEach { plan ->
                if (LibrarySource.normalize(plan.source) != LibrarySource.NETDISK) return@forEach
                val folder = db.folderDao().getBySourceAndRelativePath(
                    LibrarySource.NETDISK,
                    plan.sourceUri.trim('/')
                ) ?: return@forEach
                trackDao.getByFolderAndSource(folder.id, LibrarySource.NETDISK).forEach { track ->
                    if (track.isCached == 0 && !track.remotePath.isNullOrBlank()) {
                        pendingTracks[track.id] = track
                    }
                }
            }
        enqueueTracks(pendingTracks.values.toList(), priority = PRIORITY_SCHEDULE)
    }

    suspend fun packSlotsForPlan(planId: Long): Int = withContext(Dispatchers.IO) {
        val plan = db.listeningPlanDao().getById(planId) ?: return@withContext 0
        if (LibrarySource.normalize(plan.source) != LibrarySource.NETDISK) return@withContext 0
        val slotIds = db.scheduleStepDao().getAll()
            .filter { it.planId == planId && it.enabled }
            .map { it.slotId }
            .distinct()
        var total = 0
        slotIds.forEach { total += packScheduleOffline(it) }
        total
    }

    suspend fun startDownloadService() {
        engine.recoverOnStartup()
        engine.ensureWorkerRunning()
        val intent = Intent(context, DownloadQueueService::class.java).apply {
            action = DownloadQueueService.ACTION_START
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    fun pauseAllDownloads() {
        val intent = Intent(context, DownloadQueueService::class.java).apply {
            action = DownloadQueueService.ACTION_PAUSE_ALL
        }
        runCatching { ContextCompat.startForegroundService(context, intent) }
    }

    suspend fun resumeAndRetryDownloads(retryFailed: Boolean) {
        if (retryFailed) {
            engine.retryAllFailed()
        } else {
            engine.resumePaused()
        }
    }

    suspend fun listTaskSummary(): DownloadTaskListDto = engine.listSummary()

    suspend fun listTasks(): List<DownloadTaskEntity> = engine.listTasks()

    suspend fun cancelTask(taskId: Long): CancelDownloadTaskResult = engine.cancelTask(taskId)

    suspend fun retryTask(taskId: Long): DownloadTaskEntity? = engine.retryTask(taskId)

    suspend fun deleteTask(taskId: Long): DeleteDownloadTaskResult = engine.deleteTask(taskId)

    suspend fun clearFinishedTasks(): Int = engine.clearFinished()

    suspend fun clearCompletedTasks(): Int = engine.clearFinished()

    suspend fun pauseAll(): Int = engine.pauseAll()

    suspend fun retryAllFailed(): Int = engine.retryAllFailed()

    /** 一键终止全部 DOWNLOADING/QUEUED 任务并清理 `.xunting_part` */
    suspend fun cancelAllActiveDownloads(): Int = engine.cancelAllActive()

    private suspend fun cloudCachePlanner(source: com.xunting.data.db.CloudSourceEntity): CloudCachePlanner {
        val root = File(prefs.getSettings().rootDirPath)
        return CloudCachePlanner(
            listDirectory = { path -> webDavClient.listDirectory(source, path) },
            rootDir = root,
            activeQueuePaths = { engine.activeRemotePaths() },
            throttleMs = CloudCachePlanner.DEFAULT_SCAN_THROTTLE_MS
        )
    }

    /** 受控递归网盘目录缓存预检：只读扫描，不写库、不入队 */
    suspend fun previewCloudCacheDir(
        source: com.xunting.data.db.CloudSourceEntity,
        remotePath: String,
        maxDepth: Int? = null,
        maxFiles: Int? = null
    ): CloudCachePreviewDto = withContext(Dispatchers.IO) {
        cloudCachePlanner(source).scan(remotePath, maxDepth, maxFiles).preview
    }

    /**
     * 受控递归缓存入队：只对预检后仍待下载且未在队列中的文件入库并入队。
     * 待下数为 0 时区分返回“暂无音视频”或“全部文件已缓存”。
     */
    suspend fun cacheCloudDir(
        source: com.xunting.data.db.CloudSourceEntity,
        remotePath: String,
        recursive: Boolean = true,
        maxDepth: Int = CloudCachePlanner.HARD_MAX_DEPTH,
        maxFiles: Int = CloudCachePlanner.HARD_MAX_FILES
    ): CloudCacheEnqueueResultDto = withContext(Dispatchers.IO) {
        val depthLimit = if (recursive) {
            CloudCachePlanner.effectiveDepth(maxDepth)
        } else {
            1
        }
        val scan = cloudCachePlanner(source).scan(remotePath, depthLimit, maxFiles)
        val preview = scan.preview
        val base = CloudCacheEnqueueResultDto(
            totalDirs = preview.totalDirs,
            scannedMediaFiles = preview.scannedMediaFiles,
            alreadyCachedCount = preview.alreadyCachedCount,
            pendingCount = preview.pendingCount,
            pendingBytes = preview.pendingBytes,
            truncatedByLimit = preview.truncatedByLimit,
            limitReason = preview.limitReason
        )
        if (preview.scannedMediaFiles == 0) {
            return@withContext base.copy(message = "该目录及子目录下暂无音视频")
        }
        if (preview.pendingCount == 0 || scan.pendingEntries.isEmpty()) {
            return@withContext base.copy(message = "全部文件已缓存")
        }
        val tracks = scan.pendingEntries.map { entry ->
            webDavClient.syncSingleCloudFileToDb(source, entry)
        }
        val enqueued = enqueueTracks(
            tracks = tracks,
            priority = PRIORITY_MANUAL,
            sourceIdOverride = source.id
        )
        base.copy(
            enqueuedCount = enqueued,
            message = if (enqueued > 0) "" else "文件已在缓存队列中"
        )
    }
}
