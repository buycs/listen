package com.xunting.domain.deletion

import androidx.room.withTransaction
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.io.File

/**
 * 本地文件安全删除预览：供本地 UI 与远端网页在二次确认前展示风险信息。
 */
@Serializable
data class LocalDeletePreview(
    val trackCount: Int,
    val folderCount: Int,
    /** 已下载到本地、只清缓存标记的网盘曲目 */
    val cachedTrackCount: Int,
    /** 纯本地曲目（会连同曲目记录一起删除） */
    val pureLocalTrackCount: Int,
    /** 只有网盘路径、本地没有文件的曲目：无需删除任何东西 */
    val cloudOnlyTrackCount: Int = 0,
    val fileCount: Int,
    val freedBytes: Long,
    val affectedScheduleNames: List<String>
)

/**
 * 本地文件安全删除结果。
 */
@Serializable
data class LocalDeleteResult(
    val deletedFiles: Int,
    val freedBytes: Long,
    val removedTrackRecords: Int,
    val clearedCacheRecords: Int,
    val removedFolderRecords: Int,
    val affectedScheduleNames: List<String>,
    val errors: List<String>
) {
    val success: Boolean get() = errors.isEmpty()
}

/**
 * 本地音频安全删除仓库：仅删除本机本地磁盘文件，绝不触碰 WebDAV 网盘源文件。
 *
 * 规则：
 * - 网盘缓存曲目（remote_path 非空）只清除本地缓存标记，保留曲目记录与播放遍数；
 * - 纯本地曲目（remote_path 为空）同步删除曲目记录；
 * - 文件夹按子目录递归处理，空目录且无远端关联时清理 folder 记录；
 * - 删除前检查已启用课表引用，并把受影响的课表名返回给调用方做风险提示。
 */
class LocalMediaDeletionRepository(
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val stopPlaybackIfAffected: suspend (Set<Long>) -> Unit = {}
) {
    private val json = Json { ignoreUnknownKeys = true }

    suspend fun previewTrack(trackId: Long): LocalDeletePreview? = withContext(Dispatchers.IO) {
        val track = db.trackDao().getById(trackId) ?: return@withContext null
        val root = libraryRoot()
        val file = track.localPath?.let { File(it) }
        val deletable = file != null && file.isFile && isInsideLibraryRoot(file, root)
        LocalDeletePreview(
            trackCount = 1,
            folderCount = 0,
            cachedTrackCount = if (deletable && track.remotePath != null) 1 else 0,
            pureLocalTrackCount = if (track.remotePath == null) 1 else 0,
            cloudOnlyTrackCount = if (track.localPath.isNullOrBlank() && track.remotePath != null) 1 else 0,
            fileCount = if (deletable) 1 else 0,
            freedBytes = if (deletable) file!!.length() else 0L,
            affectedScheduleNames = findAffectedScheduleNames(
                tracks = listOf(track),
                folderIds = setOf(track.folderId)
            )
        )
    }

    suspend fun previewFolder(folderId: Long): LocalDeletePreview? = withContext(Dispatchers.IO) {
        db.folderDao().getById(folderId) ?: return@withContext null
        val folderIds = collectSubtreeFolderIds(folderId)
        val tracks = loadTracksInFolders(folderIds)
        val root = libraryRoot()
        val files = tracks.mapNotNull { it.localPath?.let(::File) }
            .filter { it.isFile && isInsideLibraryRoot(it, root) }
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        LocalDeletePreview(
            trackCount = tracks.size,
            folderCount = folderIds.size,
            // 只有真正落盘的曲目才算「网盘缓存」；只有网盘路径、本地没文件的条目无需删除
            cachedTrackCount = tracks.count { it.remotePath != null && !it.localPath.isNullOrBlank() },
            pureLocalTrackCount = tracks.count { it.remotePath == null },
            cloudOnlyTrackCount = tracks.count { it.remotePath != null && it.localPath.isNullOrBlank() },
            fileCount = files.size,
            freedBytes = files.sumOf { it.length() },
            affectedScheduleNames = findAffectedScheduleNames(tracks, folderIds)
        )
    }

    suspend fun deleteTrack(trackId: Long): LocalDeleteResult = withContext(Dispatchers.IO) {
        val track = db.trackDao().getById(trackId)
            ?: return@withContext failedResult("曲目不存在或已被删除")
        val affected = findAffectedScheduleNames(listOf(track), setOf(track.folderId))

        // 正在播放该曲目时先暂停，避免播放器继续读取已删除的文件
        stopPlaybackIfAffected(setOf(track.id))
        val root = libraryRoot()

        val errors = mutableListOf<String>()
        var deletedFiles = 0
        var freedBytes = 0L
        var canMutateDatabase = true

        val localPath = track.localPath
        if (!localPath.isNullOrBlank()) {
            val file = File(localPath)
            if (file.exists()) {
                if (!isInsideLibraryRoot(file, root)) {
                    errors += "路径不在本地曲库根目录内，已跳过：$localPath"
                    canMutateDatabase = false
                } else {
                    val size = file.length()
                    if (file.delete()) {
                        deletedFiles = 1
                        freedBytes = size
                    } else {
                        errors += "无法删除文件：$localPath"
                        canMutateDatabase = false
                    }
                }
            }
        }

        var removedTracks = 0
        var clearedCaches = 0
        if (canMutateDatabase) {
            db.withTransaction {
                db.downloadTaskDao().deleteByTrackIds(listOf(track.id))
                if (track.remotePath != null) {
                    // 网盘缓存：保留记录与 play_count，仅清除本地落盘标记
                    db.trackDao().clearLocalCacheFlag(track.id)
                    clearedCaches = 1
                } else {
                    // 纯本地曲目：连同曲目记录一并删除
                    db.trackDao().deleteById(track.id)
                    removedTracks = 1
                }
            }
        }

        LocalDeleteResult(
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            removedTrackRecords = removedTracks,
            clearedCacheRecords = clearedCaches,
            removedFolderRecords = 0,
            affectedScheduleNames = affected,
            errors = errors
        )
    }

    suspend fun deleteFolder(folderId: Long): LocalDeleteResult = withContext(Dispatchers.IO) {
        db.folderDao().getById(folderId)
            ?: return@withContext failedResult("目录不存在或已被删除")
        val folderIds = collectSubtreeFolderIds(folderId)
        val tracks = loadTracksInFolders(folderIds)
        val affected = findAffectedScheduleNames(tracks, folderIds)

        // 正在播放的曲目位于待删除目录内时先暂停
        stopPlaybackIfAffected(tracks.map { it.id }.toSet())
        val root = libraryRoot()

        val errors = mutableListOf<String>()
        var deletedFiles = 0
        var freedBytes = 0L
        val mutableTracks = mutableListOf<TrackEntity>()

        for (track in tracks) {
            val localPath = track.localPath
            if (localPath.isNullOrBlank()) {
                // 没有本地文件（纯本地残留记录或未缓存网盘曲目）可直接进入数据库清理
                mutableTracks += track
                continue
            }
            val file = File(localPath)
            if (!file.exists()) {
                mutableTracks += track
                continue
            }
            if (!isInsideLibraryRoot(file, root)) {
                errors += "路径不在本地曲库根目录内，已跳过：$localPath"
                continue
            }
            val size = file.length()
            if (file.delete()) {
                deletedFiles++
                freedBytes += size
                mutableTracks += track
            } else {
                errors += "无法删除文件：$localPath"
            }
        }

        var removedTracks = 0
        var clearedCaches = 0
        var removedFolders = 0
        val removedFolderEntities = mutableListOf<com.xunting.data.db.FolderEntity>()

        db.withTransaction {
            if (mutableTracks.isNotEmpty()) {
                db.downloadTaskDao().deleteByTrackIds(mutableTracks.map { it.id })
            }
            for (track in mutableTracks) {
                if (track.remotePath != null) {
                    db.trackDao().clearLocalCacheFlag(track.id)
                    // 只有确实落过盘的才计入「清除缓存」，纯网盘条目本来就没什么可清
                    if (!track.localPath.isNullOrBlank()) clearedCaches++
                } else {
                    db.trackDao().deleteById(track.id)
                    removedTracks++
                }
            }

            // 自底向上清理空目录记录：无曲目、无子目录且无远端关联
            val liveFolders = db.folderDao().getAllFolders()
            val depthById = liveFolders.associate { it.id to it.relativePath.count { ch -> ch == '/' } }
            val ordered = liveFolders.filter { it.id in folderIds }
                .sortedByDescending { depthById[it.id] ?: 0 }
            for (folder in ordered) {
                val empty = db.trackDao().countByFolder(folder.id) == 0 &&
                    db.folderDao().countChildren(folder.id) == 0
                if (empty && folder.remotePath == null && folder.sourceId == null) {
                    db.folderDao().deleteById(folder.id)
                    removedFolderEntities += folder
                    removedFolders++
                }
            }
        }

        // 数据库记录清理完成后，仅删除确实为空的物理目录（自底向上）
        removedFolderEntities
            .sortedByDescending { it.relativePath.count { ch -> ch == '/' } }
            .forEach { folder ->
                val dir = File(root, folder.relativePath)
                if (dir.isDirectory && isInsideLibraryRoot(dir, root)) {
                    val children = dir.listFiles()
                    if (children != null && children.isEmpty()) {
                        dir.delete()
                    }
                }
            }

        LocalDeleteResult(
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            removedTrackRecords = removedTracks,
            clearedCacheRecords = clearedCaches,
            removedFolderRecords = removedFolders,
            affectedScheduleNames = affected,
            errors = errors
        )
    }

    private suspend fun collectSubtreeFolderIds(rootId: Long): Set<Long> {
        val all = db.folderDao().getAllFolders()
        val childrenByParent = all.groupBy { it.parentId }
        val result = LinkedHashSet<Long>()
        val queue = ArrayDeque<Long>()
        queue.add(rootId)
        while (queue.isNotEmpty()) {
            val id = queue.removeFirst()
            if (result.add(id)) {
                childrenByParent[id]?.forEach { queue.add(it.id) }
            }
        }
        return result
    }

    private suspend fun loadTracksInFolders(folderIds: Set<Long>): List<TrackEntity> {
        if (folderIds.isEmpty()) return emptyList()
        // SQLite 单条语句参数上限有限，分批查询更稳妥
        return folderIds.toList().chunked(400).flatMap { chunk ->
            db.trackDao().getByFolderIds(chunk)
        }
    }

    /**
     * 找出引用了目标目录的已启用时间槽（新调度模型：步骤 → 计划 → 目录）。
     * 返回形如「16:25 放学串播」的可读名称。
     */
    private suspend fun findAffectedScheduleNames(
        tracks: List<TrackEntity>,
        folderIds: Set<Long>
    ): List<String> {
        if (tracks.isEmpty() && folderIds.isEmpty()) return emptyList()
        val folders = db.folderDao().getAllFolders().filter { it.id in folderIds }
        if (folders.isEmpty()) return emptyList()
        val affectedPaths = folders.map { it.relativePath }.toSet()

        val plans = db.listeningPlanDao().getAll()
            .filter { it.sourceUri.trim('/') in affectedPaths }
            .map { it.id }
            .toSet()
        if (plans.isEmpty()) return emptyList()

        val steps = db.scheduleStepDao().getAll().filter { it.planId in plans }
        if (steps.isEmpty()) return emptyList()
        val slotIds = steps.map { it.slotId }.toSet()
        return db.scheduleSlotDao().getAll()
            .filter { it.id in slotIds && it.enabled }
            .sortedBy { it.startTime }
            .map { slot -> "${slot.startTime} ${slot.label.ifBlank { "串播" }}".trim() }
            .distinct()
    }


    private suspend fun libraryRoot(): File = File(prefs.getSettings().rootDirPath)

    /** 只允许删除曲库根目录内的文件/子目录，防止误删外部路径或根目录本身 */
    private fun isInsideLibraryRoot(file: File, root: File): Boolean {
        val rootPath = runCatching { root.canonicalPath }
            .getOrElse { root.absolutePath }
            .trimEnd(File.separatorChar)
        val targetPath = runCatching { file.canonicalPath }
            .getOrElse { file.absolutePath }
        return targetPath.startsWith(rootPath + File.separator)
    }

    private fun failedResult(message: String) = LocalDeleteResult(
        deletedFiles = 0,
        freedBytes = 0L,
        removedTrackRecords = 0,
        clearedCacheRecords = 0,
        removedFolderRecords = 0,
        affectedScheduleNames = emptyList(),
        errors = listOf(message)
    )
}
