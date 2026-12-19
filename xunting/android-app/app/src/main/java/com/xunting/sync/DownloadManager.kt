package com.xunting.sync

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.DownloadTaskEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 下载队列入队与课表自动预缓存调度门面
 */
class DownloadManager(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val webDavClient: WebDavClient
) {
    companion object {
        const val PRIORITY_SCHEDULE = 10
        const val PRIORITY_STREAM_PROMOTE = 5
        const val PRIORITY_MANUAL = 0
    }

    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 将一批 TrackEntity 写入持久化下载队列（自动去重已缓存或已在队中的任务），并拉起单线程下载服务
     */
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
            if (track.isCached == 1 && !track.localPath.isNullOrBlank() && File(track.localPath).exists()) {
                continue
            }
            val remotePath = track.remotePath ?: continue
            val active = taskDao.findActiveByTrackId(track.id)
            if (active != null) {
                // 若课表高优先级引用了原本低优先级任务，顺手提权
                if (priority > active.priority) {
                    taskDao.update(active.copy(priority = priority))
                }
                continue
            }
            val folder = folderDao.getById(track.folderId)
            val sourceId = folder?.sourceId ?: defaultSource.id
            val relTarget = remotePath.trimStart('/')
            val localTargetPath = "$rootDir/$relTarget"

            taskDao.insert(
                DownloadTaskEntity(
                    sourceId = sourceId,
                    trackId = track.id,
                    remotePath = remotePath,
                    localTargetPath = localTargetPath,
                    expectedSize = track.fileSize,
                    downloadedBytes = 0L,
                    priority = priority,
                    status = DownloadStatus.PENDING,
                    createdAt = System.currentTimeMillis()
                )
            )
            added++
        }

        if (added > 0) {
            startDownloadService()
        }
        added
    }

    /**
     * 时间槽一键离线打包：找出该时间槽所有步骤计划引用到的未缓存网盘曲目，高优先级入队
     */
    suspend fun packScheduleOffline(slotId: Long): Int = withContext(Dispatchers.IO) {
        val trackDao = db.trackDao()
        val slotSteps = db.scheduleStepDao().getBySlot(slotId).filter { it.enabled }
        val planIds = slotSteps.map { it.planId }.toSet()
        val pendingTracks = LinkedHashMap<Long, TrackEntity>()

        db.listeningPlanDao().getAll()
            .filter { it.id in planIds }
            .forEach { plan ->
                val folder = db.folderDao().getByRelativePath(plan.sourceUri.trim('/')) ?: return@forEach
                trackDao.getByFolder(folder.id).forEach { track ->
                    if (track.isCached == 0 && !track.remotePath.isNullOrBlank()) {
                        pendingTracks[track.id] = track
                    }
                }
            }
        enqueueTracks(pendingTracks.values.toList(), priority = PRIORITY_SCHEDULE)
    }

    /** 计划内容变化后：把所有引用该计划的时间槽一起预缓存 */
    suspend fun packSlotsForPlan(planId: Long): Int = withContext(Dispatchers.IO) {
        val slotIds = db.scheduleStepDao().getAll()
            .filter { it.planId == planId && it.enabled }
            .map { it.slotId }
            .distinct()
        var total = 0
        slotIds.forEach { total += packScheduleOffline(it) }
        total
    }

    fun startDownloadService() {
        val intent = Intent(context, DownloadQueueService::class.java).apply {
            action = DownloadQueueService.ACTION_START
        }
        ContextCompat.startForegroundService(context, intent)
    }

    fun pauseAllDownloads() {
        val intent = Intent(context, DownloadQueueService::class.java).apply {
            action = DownloadQueueService.ACTION_PAUSE_ALL
        }
        ContextCompat.startForegroundService(context, intent)
    }

    suspend fun resumeAndRetryDownloads(retryFailed: Boolean) = withContext(Dispatchers.IO) {
        val dao = db.downloadTaskDao()
        dao.resumeAllPaused()
        if (retryFailed) {
            dao.retryAllFailed()
        }
        if (dao.getNextPending() != null) {
            startDownloadService()
        }
    }
}
