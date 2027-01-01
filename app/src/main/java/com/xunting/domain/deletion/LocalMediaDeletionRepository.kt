package com.xunting.domain.deletion

import androidx.room.withTransaction
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.model.LibrarySource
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
    val affectedScheduleNames: List<String> = emptyList(),
    /** 引用了待删路径或其子路径的排课步骤数量（含计划名/时间槽信息由 names 给出） */
    val affectedScheduleStepCount: Int = affectedScheduleNames.size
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
 * 提供两套等价入口：
 * - 曲目/目录 ID 入口（历史 App/Web 兼容）；
 * - 相对/绝对路径入口（统一覆盖本地可见任意文件/空目录/非空目录递归删除）。
 *
 * 安全边界：目标必须严格位于曲库根目录内部且不能是根目录本身；任何 `..` 路径穿越直接拒绝。
 * 删除后同步清理下载任务、LOCAL 曲目记录，并把对应 NETDISK 缓存的 is_cached/local_path 立即清零。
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
        val impact = findScheduleImpact(
            target = file?.takeIf { deletable },
            root = root,
            affectedTracks = listOf(track)
        )
        LocalDeletePreview(
            trackCount = 1,
            folderCount = 0,
            cachedTrackCount = if (deletable && track.remotePath != null) 1 else 0,
            pureLocalTrackCount = if (track.remotePath == null) 1 else 0,
            cloudOnlyTrackCount = if (track.localPath.isNullOrBlank() && track.remotePath != null) 1 else 0,
            fileCount = if (deletable) 1 else 0,
            freedBytes = if (deletable) file!!.length() else 0L,
            affectedScheduleNames = impact.second,
            affectedScheduleStepCount = impact.first
        )
    }

    suspend fun previewFolder(folderId: Long): LocalDeletePreview? = withContext(Dispatchers.IO) {
        val folder = db.folderDao().getById(folderId) ?: return@withContext null
        val root = libraryRoot()
        val physical = resolveSafeLocalTarget(folder.relativePath, root)
        if (physical != null && physical.exists()) {
            // 本地可见目录：按物理目录全量统计（含未入库文件/子目录），递归删除非空目录
            val preview = previewResolvedPath(physical, root)
            return@withContext preview.copy(folderCount = preview.folderCount.coerceAtLeast(1))
        }

        val folderIds = collectSubtreeFolderIds(folderId)
        val tracks = loadTracksInFolders(folderIds)
        val files = tracks.mapNotNull { it.localPath?.let(::File) }
            .filter { it.isFile && isInsideLibraryRoot(it, root) }
            .distinctBy { runCatching { it.canonicalPath }.getOrDefault(it.absolutePath) }
        val impact = findScheduleImpact(
            target = physical?.takeIf { it.exists() },
            root = root,
            affectedTracks = tracks,
            extraFolderPaths = folderIds.mapNotNull { id -> db.folderDao().getById(id)?.relativePath }
        )
        LocalDeletePreview(
            trackCount = tracks.size,
            folderCount = folderIds.size,
            cachedTrackCount = tracks.count { it.remotePath != null && !it.localPath.isNullOrBlank() },
            pureLocalTrackCount = tracks.count { it.remotePath == null },
            cloudOnlyTrackCount = tracks.count { it.remotePath != null && it.localPath.isNullOrBlank() },
            fileCount = files.size,
            freedBytes = files.sumOf { it.length() },
            affectedScheduleNames = impact.second,
            affectedScheduleStepCount = impact.first
        )
    }

    /**
     * 路径级影响检查：支持相对曲库根目录路径或根目录内绝对路径；
     * 包含路径穿越、根目录本身、不存在目标均返回 null。
     */
    suspend fun previewPath(rawPath: String): LocalDeletePreview? = withContext(Dispatchers.IO) {
        val root = libraryRoot()
        val target = resolveSafeLocalTarget(rawPath, root) ?: return@withContext null
        if (!target.exists()) return@withContext null
        previewResolvedPath(target, root)
    }

    private suspend fun previewResolvedPath(target: File, root: File): LocalDeletePreview {
        val isDir = target.isDirectory
        val stats = LocalDeletionPolicy.collectTreeStats(target)
        val tracks = db.trackDao().getAllTracks().filter { track ->
            track.localPath?.let { path ->
                LocalDeletionPolicy.isSameOrUnder(File(path), target, isDir)
            } == true
        }
        val impact = findScheduleImpact(target = target, root = root, affectedTracks = tracks)
        return LocalDeletePreview(
            trackCount = tracks.size,
            folderCount = stats.folderCount,
            cachedTrackCount = tracks.count { !it.remotePath.isNullOrBlank() },
            pureLocalTrackCount = tracks.count {
                it.remotePath.isNullOrBlank() &&
                    LibrarySource.normalize(it.source) == LibrarySource.LOCAL
            },
            cloudOnlyTrackCount = 0,
            fileCount = stats.fileCount,
            freedBytes = stats.totalBytes,
            affectedScheduleNames = impact.second,
            affectedScheduleStepCount = impact.first
        )
    }

    suspend fun deleteTrack(trackId: Long): LocalDeleteResult = withContext(Dispatchers.IO) {
        val track = db.trackDao().getById(trackId)
            ?: return@withContext failedResult("音频不存在或已被删除")
        val impact = findScheduleImpact(
            target = track.localPath?.let(::File)?.takeIf { it.exists() },
            root = libraryRoot(),
            affectedTracks = listOf(track)
        )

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
                    errors += "路径不在本地资源根目录内，已跳过：$localPath"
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
                    db.trackDao().clearLocalCacheFlag(track.id)
                    clearedCaches = 1
                } else {
                    db.trackDao().deleteById(track.id)
                    removedTracks = 1
                    // 物理文件可能同时是网盘镜像缓存：同步清除关联 NETDISK 曲目的缓存标记
                    val deletedPath = track.localPath?.takeIf { it.isNotBlank() }
                    if (deletedPath != null) {
                        val canonicalDeleted = runCatching { File(deletedPath).canonicalPath }.getOrDefault(deletedPath)
                        db.trackDao().getAllTracks()
                            .filter { other ->
                                other.id != track.id &&
                                    !other.remotePath.isNullOrBlank() &&
                                    other.localPath?.let { otherLocal ->
                                        runCatching { File(otherLocal).canonicalPath }.getOrDefault(otherLocal) == canonicalDeleted
                                    } == true
                            }
                            .forEach { other ->
                                db.trackDao().clearLocalCacheFlag(other.id)
                                clearedCaches++
                            }
                    }
                }
            }
        }

        LocalDeleteResult(
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            removedTrackRecords = removedTracks,
            clearedCacheRecords = clearedCaches,
            removedFolderRecords = 0,
            affectedScheduleNames = impact.second,
            errors = errors
        )
    }

    suspend fun deleteFolder(folderId: Long): LocalDeleteResult = withContext(Dispatchers.IO) {
        val folder = db.folderDao().getById(folderId)
            ?: return@withContext failedResult("目录不存在或已被删除")
        val root = libraryRoot()
        val physical = resolveSafeLocalTarget(folder.relativePath, root)
        if (physical != null && physical.exists()) {
            return@withContext deleteResolvedPath(physical, root, folder.relativePath)
        }
        // 无物理目录的历史元数据清理（保留网盘目录本身，只清理本地记录）
        val folderIds = collectSubtreeFolderIds(folderId)
        val tracks = loadTracksInFolders(folderIds)
        val impact = findScheduleImpact(
            target = null,
            root = root,
            affectedTracks = tracks,
            extraFolderPaths = folderIds.mapNotNull { id -> db.folderDao().getById(id)?.relativePath }
        )
        stopPlaybackIfAffected(tracks.map { it.id }.toSet())

        val errors = mutableListOf<String>()
        var deletedFiles = 0
        var freedBytes = 0L
        val mutableTracks = mutableListOf<TrackEntity>()
        for (track in tracks) {
            val localPath = track.localPath
            if (localPath.isNullOrBlank()) {
                mutableTracks += track
                continue
            }
            val file = File(localPath)
            if (!file.exists()) {
                mutableTracks += track
                continue
            }
            if (!isInsideLibraryRoot(file, root)) {
                errors += "路径不在本地资源根目录内，已跳过：$localPath"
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
        db.withTransaction {
            if (mutableTracks.isNotEmpty()) {
                db.downloadTaskDao().deleteByTrackIds(mutableTracks.map { it.id })
            }
            for (track in mutableTracks) {
                if (track.remotePath != null) {
                    db.trackDao().clearLocalCacheFlag(track.id)
                    if (!track.localPath.isNullOrBlank()) clearedCaches++
                } else {
                    db.trackDao().deleteById(track.id)
                    removedTracks++
                }
            }
            val liveFolders = db.folderDao().getAllFolders()
            val depthById = liveFolders.associate { it.id to it.relativePath.count { ch -> ch == '/' } }
            val ordered = liveFolders.filter { it.id in folderIds }
                .sortedByDescending { depthById[it.id] ?: 0 }
            for (f in ordered) {
                val empty = db.trackDao().countByFolder(f.id) == 0 &&
                    db.folderDao().countChildren(f.id) == 0
                if (empty && f.remotePath == null && f.sourceId == null) {
                    db.folderDao().deleteById(f.id)
                    removedFolders++
                }
            }
        }

        LocalDeleteResult(
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            removedTrackRecords = removedTracks,
            clearedCacheRecords = clearedCaches,
            removedFolderRecords = removedFolders,
            affectedScheduleNames = impact.second,
            errors = errors
        )
    }

    /** 路径级安全删除：文件、空目录、非空目录均支持（非空目录递归删除） */
    suspend fun deletePath(rawPath: String): LocalDeleteResult = withContext(Dispatchers.IO) {
        val root = libraryRoot()
        val target = resolveSafeLocalTarget(rawPath, root)
            ?: return@withContext failedResult("路径无效、包含路径穿越或位于本地资源根目录之外")
        if (!target.exists()) return@withContext failedResult("目标不存在：$rawPath")
        deleteResolvedPath(target, root, rawPath)
    }

    private suspend fun deleteResolvedPath(target: File, root: File, rawPath: String): LocalDeleteResult {
        val isDir = target.isDirectory
        val allTracks = db.trackDao().getAllTracks()
        val affectedTracks = allTracks.filter { track ->
            track.localPath?.let { path ->
                LocalDeletionPolicy.isSameOrUnder(File(path), target, isDir)
            } == true
        }
        val impact = findScheduleImpact(target = target, root = root, affectedTracks = affectedTracks)
        stopPlaybackIfAffected(affectedTracks.map { it.id }.toSet())

        val treeDelete = LocalDeletionPolicy.deleteTree(target)
        val deletedFiles = treeDelete.deletedFiles
        val freedBytes = treeDelete.freedBytes
        val errors = treeDelete.errors.toMutableList()
        val targetRel = relativeToRoot(target, root)
        var removedTracks = 0
        var clearedCaches = 0
        var removedFolders = 0
        db.withTransaction {
            val affectedTrackIds = affectedTracks.map { it.id }
            if (affectedTrackIds.isNotEmpty()) {
                db.downloadTaskDao().deleteByTrackIds(affectedTrackIds)
            }
            // 清理直接指向待删物理路径但未出现在曲目表中的孤儿下载任务
            db.downloadTaskDao().getAll()
                .filter { task ->
                    File(task.localTargetPath).let { LocalDeletionPolicy.isSameOrUnder(it, target, isDir) }
                }
                .forEach { task -> db.downloadTaskDao().deleteById(task.id) }

            for (track in affectedTracks) {
                if (!track.remotePath.isNullOrBlank()) {
                    // 网盘缓存：曲目记录保留，立即清除本地缓存标记
                    db.trackDao().clearLocalCacheFlag(track.id)
                    clearedCaches++
                } else {
                    db.trackDao().deleteById(track.id)
                    removedTracks++
                }
            }

            // 仅移除 LOCAL 来源目录记录（网盘目录元数据必须保留）
            if (isDir && targetRel.isNotEmpty()) {
                val localFolders = db.folderDao().getAllFolders().filter {
                    LibrarySource.normalize(it.source) == LibrarySource.LOCAL
                }
                for (folder in localFolders) {
                    val rel = folder.relativePath.trim('/')
                    if (rel == targetRel || rel.startsWith("$targetRel/")) {
                        db.folderDao().deleteById(folder.id)
                        removedFolders++
                    }
                }
            }
        }

        return LocalDeleteResult(
            deletedFiles = deletedFiles,
            freedBytes = freedBytes,
            removedTrackRecords = removedTracks,
            clearedCacheRecords = clearedCaches,
            removedFolderRecords = removedFolders,
            affectedScheduleNames = impact.second,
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
        return folderIds.toList().chunked(400).flatMap { chunk ->
            db.trackDao().getByFolderIds(chunk)
        }
    }

    /**
     * 统计引用待删路径（或其子路径 / 路径内曲目）的排课步骤数量与可读名称。
     * 返回 Pair(步骤数量, 形如「16:25 放学串播」的名称列表)。
     */
    private suspend fun findScheduleImpact(
        target: File?,
        root: File,
        affectedTracks: List<TrackEntity>,
        extraFolderPaths: List<String> = emptyList()
    ): Pair<Int, List<String>> {
        val targetRel = target?.let { relativeToRoot(it, root) }.orEmpty().trim('/')
        val isTargetDir = target?.isDirectory == true
        val targetPaths = LinkedHashSet<String>()
        if (targetRel.isNotEmpty()) targetPaths += targetRel
        extraFolderPaths.forEach { path -> path.trim('/').takeIf { it.isNotEmpty() }?.let { targetPaths += it } }
        affectedTracks.mapNotNull { it.localPath }.forEach { path ->
            val rel = relativeToRoot(File(path), root).trim('/')
            if (isTargetDir && rel.isNotEmpty()) targetPaths += rel
        }
        val fileParent = if (target != null && !isTargetDir && targetRel.contains('/')) {
            targetRel.substringBeforeLast('/')
        } else null
        if (fileParent == null && target != null && !isTargetDir && targetRel.isNotEmpty()) {
            // 根目录直属文件：父目录为空，不影响目录计划，仅按 trackId 匹配
        }
        return LocalDeletionPolicy.computeScheduleImpact(
            plans = db.listeningPlanDao().getAll(),
            steps = db.scheduleStepDao().getAll(),
            slots = db.scheduleSlotDao().getAll(),
            affectedTrackIds = affectedTracks.map { it.id }.toSet(),
            targetPaths = targetPaths,
            targetFileParentPath = fileParent
        )
    }

    private suspend fun libraryRoot(): File = File(prefs.getSettings().rootDirPath)

    /**
     * 严格解析路径：拒绝空白、`..` 路径穿越、根目录本身及根目录外部路径。
     * 支持相对根目录路径与根目录内绝对路径。
     */
    private fun resolveSafeLocalTarget(rawPath: String, root: File): File? =
        LocalDeletionPolicy.resolveSafeTarget(rawPath, root)

    private fun relativeToRoot(target: File, root: File): String {
        val rootCanon = runCatching { root.canonicalFile }.getOrElse { root.absoluteFile }
        val targetCanon = runCatching { target.canonicalFile }.getOrElse { target.absoluteFile }
        return runCatching { targetCanon.relativeTo(rootCanon).invariantSeparatorsPath }
            .getOrElse { "" }
            .trim('/')
    }

    private fun isSameOrUnder(candidate: File, target: File, targetIsDir: Boolean): Boolean {
        val cand = runCatching { candidate.canonicalPath }.getOrElse { candidate.absolutePath }
        val tgt = runCatching { target.canonicalPath }.getOrElse { target.absolutePath }
        if (cand == tgt) return true
        return targetIsDir && cand.startsWith(tgt + File.separator)
    }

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
