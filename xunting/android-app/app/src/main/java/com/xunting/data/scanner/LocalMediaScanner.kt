package com.xunting.data.scanner

import android.media.MediaMetadataRetriever
import android.util.Log
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

data class ScanProgress(
    val scanning: Boolean = false,
    val foldersFound: Int = 0,
    val tracksFound: Int = 0,
    val durationProbing: Boolean = false,
    val lastError: String? = null
)

/**
 * 本地目录扫描与后台单协程低优先级时长探测引擎
 */
class LocalMediaScanner(
    private val db: XuntingDatabase,
    private val appScope: CoroutineScope
) {
    companion object {
        private const val TAG = "LocalMediaScanner"
    }

    private val _progress = MutableStateFlow(ScanProgress())
    val progress: StateFlow<ScanProgress> = _progress.asStateFlow()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val probeDispatcher = Dispatchers.IO.limitedParallelism(1)
    private var probeJob: Job? = null

    /**
     * 扫描本地根目录（默认 /sdcard/Xunting）并更新 Room 中的目录树与曲目列表
     */
    suspend fun scanRoot(rootPath: String): ScanProgress = withContext(Dispatchers.IO) {
        val rootDir = File(rootPath)
        if (!rootDir.exists()) {
            rootDir.mkdirs()
        }
        if (!rootDir.exists() || !rootDir.isDirectory) {
            val err = ScanProgress(scanning = false, lastError = "目录无法访问：$rootPath")
            _progress.value = err
            return@withContext err
        }

        _progress.value = ScanProgress(scanning = true)
        var folderCount = 0
        var trackCount = 0
        val visitedFolderIds = mutableSetOf<Long>()

        try {
            val folderDao = db.folderDao()
            val trackDao = db.trackDao()

            suspend fun traverse(dir: File, parentId: Long?, relativePrefix: String): Boolean {
                val children = dir.listFiles() ?: return false
                val subDirs = children
                    .filter { it.isDirectory && !MediaFilter.isIgnoredDirectory(it.name) }
                    .sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }

                val audioFiles = children
                    .filter {
                        it.isFile &&
                            !MediaFilter.isTemporaryFile(it.name) &&
                            MediaFilter.isValidAudioFile(it.name, it.length())
                    }
                    .sortedWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }

                // 如果不是根目录且既没有合法音频也没有含音频的子目录，先预检
                if (parentId == null && relativePrefix.isEmpty()) {
                    // 根目录本身作为虚拟根，其直接子音频放入“未分类”或直接扫描其子目录
                    if (audioFiles.isNotEmpty()) {
                        val rootAlbumPath = "_根目录"
                        val existing = folderDao.getBySourceAndRelativePath(
                            com.xunting.data.model.LibrarySource.LOCAL,
                            rootAlbumPath
                        )
                        val folderId = if (existing != null) {
                            if (existing.isAlbum != 1) {
                                folderDao.update(existing.copy(isAlbum = 1))
                            }
                            existing.id
                        } else {
                            folderDao.insert(
                                FolderEntity(
                                    parentId = null,
                                    name = "根目录音频",
                                    relativePath = rootAlbumPath,
                                    isAlbum = 1,
                                    source = com.xunting.data.model.LibrarySource.LOCAL
                                )
                            )
                        }
                        visitedFolderIds.add(folderId)
                        folderCount++
                        trackCount += upsertTracksForFolder(folderId, audioFiles)
                    }
                    for (sub in subDirs) {
                        traverse(sub, null, sub.name)
                    }
                    return true
                }

                // 递归统计当前目录是否包含音频（自身或后代）
                val existingFolder = folderDao.getBySourceAndRelativePath(
                    com.xunting.data.model.LibrarySource.LOCAL,
                    relativePrefix
                )
                val isAlbumFlag = if (audioFiles.isNotEmpty()) 1 else 0
                val folderId = if (existingFolder != null) {
                    if (existingFolder.parentId != parentId ||
                        existingFolder.name != dir.name ||
                        existingFolder.isAlbum != isAlbumFlag
                    ) {
                        folderDao.update(
                            existingFolder.copy(
                                parentId = parentId,
                                name = dir.name,
                                isAlbum = isAlbumFlag
                            )
                        )
                    }
                    existingFolder.id
                } else {
                    folderDao.insert(
                        FolderEntity(
                            parentId = parentId,
                            name = dir.name,
                            relativePath = relativePrefix,
                            isAlbum = isAlbumFlag,
                            source = com.xunting.data.model.LibrarySource.LOCAL
                        )
                    )
                }

                var hasAnyContent = audioFiles.isNotEmpty()
                if (audioFiles.isNotEmpty()) {
                    trackCount += upsertTracksForFolder(folderId, audioFiles)
                } else {
                    // 清空该目录下已消失的纯本地曲目
                    trackDao.deleteMissingLocalTracks(folderId, listOf(-1L))
                }

                for (sub in subDirs) {
                    val subRel = "$relativePrefix/${sub.name}"
                    if (traverse(sub, folderId, subRel)) {
                        hasAnyContent = true
                    }
                }

                val keepCreatedEmptyLocalDir = existingFolder != null &&
                    com.xunting.data.model.LibrarySource.normalize(existingFolder.source) ==
                    com.xunting.data.model.LibrarySource.LOCAL &&
                    existingFolder.remotePath == null &&
                    existingFolder.sourceId == null &&
                    dir.exists()
                if (hasAnyContent) {
                    visitedFolderIds.add(folderId)
                    folderCount++
                    _progress.value = ScanProgress(
                        scanning = true,
                        foldersFound = folderCount,
                        tracksFound = trackCount
                    )
                } else if (keepCreatedEmptyLocalDir) {
                    // 通过 Web「新建目录」创建且物理仍存在的纯本地空目录保留在目录树中，避免刷新后消失
                    visitedFolderIds.add(folderId)
                } else if (existingFolder == null || existingFolder.remotePath == null) {
                    // 非新建的纯本地空目录不留在目录树中，保持界面清爽
                    folderDao.deleteById(folderId)
                }
                return hasAnyContent
            }

            traverse(rootDir, null, "")

            // 清理磁盘上已彻底删除的纯本地目录（仅 LOCAL 来源）
            val allFolders = folderDao.getAllFolders()
            for (folder in allFolders) {
                if (folder.source == com.xunting.data.model.LibrarySource.LOCAL &&
                    folder.sourceId == null && folder.remotePath == null && folder.id !in visitedFolderIds
                ) {
                    trackDao.deleteMissingLocalTracks(folder.id, listOf(-1L))
                    folderDao.deleteById(folder.id)
                }
            }

            val done = ScanProgress(
                scanning = false,
                foldersFound = folderCount,
                tracksFound = trackCount,
                durationProbing = true
            )
            _progress.value = done

            // 启动后台单协程低优先级异步时长探测
            startAsyncDurationProbing()
            done
        } catch (t: Throwable) {
            Log.e(TAG, "扫描目录失败", t)
            val err = ScanProgress(
                scanning = false,
                foldersFound = folderCount,
                tracksFound = trackCount,
                lastError = t.message ?: "扫描异常"
            )
            _progress.value = err
            err
        }
    }

    /**
     * 局域网新建目录后轻量写入目录树（纯 LOCAL 来源，不触发全量扫描）。
     * 仅写入数据库；物理目录由调用方在安全校验后创建。
     */
    suspend fun ensureLocalDirectoryIndexed(rootPath: String, relativeDirPath: String): Boolean =
        withContext(Dispatchers.IO) {
            val root = File(rootPath)
            if (!root.exists()) runCatching { root.mkdirs() }
            val rootCanon = runCatching { root.canonicalFile }.getOrElse { return@withContext false }
            val clean = relativeDirPath.trim().trim('/')
            if (clean.isEmpty()) return@withContext false
            val segments = clean.split('/').filter { it.isNotBlank() }
            if (segments.isEmpty() || segments.any { it == "." || it == ".." }) return@withContext false
            val target = runCatching {
                File(rootCanon, segments.joinToString(File.separator)).canonicalFile
            }.getOrNull() ?: return@withContext false
            val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separator
            if (!target.path.startsWith(rootPrefix) || !target.exists() || !target.isDirectory) {
                return@withContext false
            }
            runCatching {
                ensureFolderHierarchy(db.folderDao(), segments, markLastAsAlbum = false)
                true
            }.getOrElse {
                Log.e(TAG, "新建目录增量入库失败", it)
                false
            }
        }

    /**
     * 局域网单文件上传落盘后的轻量增量入库：
     * - 仅处理目标文件所在目录链与当前文件，不扫描整个曲库；
     * - 复用 LOCAL 来源、音频白名单与虚拟根专辑（_根目录）规则。
     */
    suspend fun indexUploadedLocalFile(rootPath: String, uploadedFile: File): Boolean =
        withContext(Dispatchers.IO) {
            val root = File(rootPath)
            if (!root.exists()) runCatching { root.mkdirs() }
            val rootCanon = runCatching { root.canonicalFile }.getOrElse { return@withContext false }
            val fileCanon = runCatching { uploadedFile.canonicalFile }.getOrElse { return@withContext false }
            val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separator
            if (!fileCanon.path.startsWith(rootPrefix)) return@withContext false
            if (!fileCanon.exists() || !fileCanon.isFile) return@withContext false
            if (!MediaFilter.isValidAudioFile(fileCanon.name, fileCanon.length())) return@withContext false
            val relative = runCatching {
                fileCanon.relativeTo(rootCanon).path.replace(File.separatorChar, '/')
            }.getOrNull()?.takeIf { it.isNotBlank() } ?: return@withContext false
            val parentRelative = relative.substringBeforeLast('/', "")
            try {
                val folderDao = db.folderDao()
                val trackDao = db.trackDao()
                val folderId: Long
                if (parentRelative.isBlank()) {
                    val rootAlbumPath = "_根目录"
                    val existing = folderDao.getBySourceAndRelativePath(
                        com.xunting.data.model.LibrarySource.LOCAL,
                        rootAlbumPath
                    )
                    folderId = if (existing != null) {
                        if (existing.isAlbum != 1) {
                            folderDao.update(existing.copy(isAlbum = 1))
                        }
                        existing.id
                    } else {
                        folderDao.insert(
                            FolderEntity(
                                parentId = null,
                                name = "根目录音频",
                                relativePath = rootAlbumPath,
                                isAlbum = 1,
                                source = com.xunting.data.model.LibrarySource.LOCAL
                            )
                        )
                    }
                } else {
                    val segments = parentRelative.split('/').filter { it.isNotBlank() }
                    if (segments.isEmpty() || segments.any { it == "." || it == ".." }) {
                        return@withContext false
                    }
                    folderId = ensureFolderHierarchy(folderDao, segments, markLastAsAlbum = true)
                }

                val existingTracks = trackDao.getByFolderAndSource(
                    folderId,
                    com.xunting.data.model.LibrarySource.LOCAL
                )
                val absPath = fileCanon.absolutePath
                val size = fileCanon.length()
                val ext = MediaFilter.extractExtension(fileCanon.name)
                val title = MediaFilter.titleWithoutExtension(fileCanon.name)
                val old = existingTracks.firstOrNull { it.localPath == absPath }
                    ?: existingTracks.firstOrNull { it.fileName == fileCanon.name }
                if (old != null) {
                    val sizeChanged = old.fileSize != size
                    trackDao.update(
                        old.copy(
                            folderId = folderId,
                            title = title,
                            fileName = fileCanon.name,
                            source = com.xunting.data.model.LibrarySource.LOCAL,
                            localPath = absPath,
                            remotePath = null,
                            isCached = 1,
                            fileSize = size,
                            sortOrder = existingTracks.indexOf(old).coerceAtLeast(0),
                            format = ext,
                            durationMs = if (sizeChanged) 0L else old.durationMs,
                            isCorrupted = if (sizeChanged) 0 else old.isCorrupted
                        )
                    )
                } else {
                    trackDao.insert(
                        TrackEntity(
                            folderId = folderId,
                            title = title,
                            fileName = fileCanon.name,
                            source = com.xunting.data.model.LibrarySource.LOCAL,
                            localPath = absPath,
                            remotePath = null,
                            isCached = 1,
                            fileSize = size,
                            sortOrder = existingTracks.size,
                            durationMs = 0L,
                            format = ext
                        )
                    )
                }
                startAsyncDurationProbing()
                true
            } catch (t: Throwable) {
                Log.e(TAG, "上传文件增量入库失败", t)
                false
            }
        }

    private suspend fun ensureFolderHierarchy(
        folderDao: com.xunting.data.db.FolderDao,
        segments: List<String>,
        markLastAsAlbum: Boolean
    ): Long {
        var parentId: Long? = null
        var acc = ""
        var lastId = 0L
        segments.forEachIndexed { index, segment ->
            acc = if (acc.isEmpty()) segment else "$acc/$segment"
            val existing = folderDao.getBySourceAndRelativePath(
                com.xunting.data.model.LibrarySource.LOCAL,
                acc
            )
            val isLast = index == segments.lastIndex
            val desiredAlbum = if (isLast && markLastAsAlbum) 1 else (existing?.isAlbum ?: 0)
            lastId = if (existing != null) {
                if (existing.parentId != parentId ||
                    existing.name != segment ||
                    existing.isAlbum != desiredAlbum ||
                    existing.source != com.xunting.data.model.LibrarySource.LOCAL
                ) {
                    folderDao.update(
                        existing.copy(
                            parentId = parentId,
                            name = segment,
                            relativePath = acc,
                            isAlbum = desiredAlbum,
                            source = com.xunting.data.model.LibrarySource.LOCAL
                        )
                    )
                }
                existing.id
            } else {
                folderDao.insert(
                    FolderEntity(
                        parentId = parentId,
                        name = segment,
                        relativePath = acc,
                        isAlbum = desiredAlbum,
                        source = com.xunting.data.model.LibrarySource.LOCAL
                    )
                )
            }
            parentId = lastId
        }
        return lastId
    }

    private suspend fun upsertTracksForFolder(folderId: Long, files: List<File>): Int {
        val trackDao = db.trackDao()
        val existingTracks = trackDao.getByFolderAndSource(
            folderId,
            com.xunting.data.model.LibrarySource.LOCAL
        )
        val existingByPath = existingTracks.associateBy { it.localPath }
        val existingByName = existingTracks.associateBy { it.fileName }
        val keepIds = mutableListOf<Long>()

        files.forEachIndexed { index, file ->
            val absPath = file.absolutePath
            val size = file.length()
            val ext = MediaFilter.extractExtension(file.name)
            val title = MediaFilter.titleWithoutExtension(file.name)
            val old = existingByPath[absPath] ?: existingByName[file.name]

            if (old != null) {
                val sizeChanged = old.fileSize != size
                val updated = old.copy(
                    folderId = folderId,
                    title = title,
                    fileName = file.name,
                    source = com.xunting.data.model.LibrarySource.LOCAL,
                    localPath = absPath,
                    remotePath = null,
                    isCached = 1,
                    fileSize = size,
                    sortOrder = index,
                    format = ext,
                    durationMs = if (sizeChanged) 0L else old.durationMs,
                    isCorrupted = if (sizeChanged) 0 else old.isCorrupted
                )
                trackDao.update(updated)
                keepIds.add(old.id)
            } else {
                val newId = trackDao.insert(
                    TrackEntity(
                        folderId = folderId,
                        title = title,
                        fileName = file.name,
                        source = com.xunting.data.model.LibrarySource.LOCAL,
                        localPath = absPath,
                        remotePath = null,
                        isCached = 1,
                        fileSize = size,
                        sortOrder = index,
                        durationMs = 0L,
                        format = ext
                    )
                )
                keepIds.add(newId)
            }
        }

        if (keepIds.isNotEmpty()) {
            trackDao.deleteMissingLocalTracks(folderId, keepIds)
        }
        return files.size
    }

    /**
     * 后台单协程低优先级探测 duration_ms == 0 的已缓存本地音频，避免大曲库扫描卡顿
     */
    fun startAsyncDurationProbing() {
        probeJob?.cancel()
        probeJob = appScope.launch(probeDispatcher) {
            try {
                android.os.Process.setThreadPriority(android.os.Process.THREAD_PRIORITY_BACKGROUND)
            } catch (_: Throwable) {
            }
            val trackDao = db.trackDao()
            val pending = trackDao.getTracksNeedingDurationProbe()
            if (pending.isEmpty()) {
                _progress.value = _progress.value.copy(durationProbing = false)
                return@launch
            }
            _progress.value = _progress.value.copy(durationProbing = true)
            val retriever = MediaMetadataRetriever()
            try {
                for (track in pending) {
                    if (!isActive) break
                    val path = track.localPath ?: continue
                    val file = File(path)
                    if (!file.exists()) continue
                    val durationMs = runCatching {
                        retriever.setDataSource(path)
                        retriever.extractMetadata(MediaMetadataRetriever.METADATA_KEY_DURATION)
                            ?.toLongOrNull() ?: 0L
                    }.getOrDefault(0L)
                    if (durationMs > 0L) {
                        trackDao.updateDuration(track.id, durationMs)
                    }
                }
            } finally {
                runCatching { retriever.release() }
                _progress.value = _progress.value.copy(durationProbing = false)
            }
        }
    }
}
