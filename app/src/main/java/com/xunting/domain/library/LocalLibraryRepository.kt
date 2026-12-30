package com.xunting.domain.library

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.model.LibrarySource
import com.xunting.data.scanner.MediaFilter
import com.xunting.sync.WebDavXmlParser
import java.io.File

/**
 * 本地仓库统一判定口径（纯函数，便于 JVM 单测）：
 * - 仅 LOCAL 来源 + 根目录内物理存在、完整、非临时文件才可进入本地浏览/播放/统计；
 * - 绝不根据路径前缀判断来源，也不回源 OpenList。
 */
object LocalLibraryPolicy {
    fun isCompleteLocalFile(file: File?, rootDir: File): Boolean {
        if (file == null) return false
        if (!file.exists() || !file.isFile) return false
        if (MediaFilter.isTemporaryFile(file.name)) return false
        if (file.length() <= 0L) return false
        val root = runCatching { rootDir.canonicalFile }.getOrElse { rootDir.absoluteFile }
        val target = runCatching { file.canonicalFile }.getOrElse { file.absoluteFile }
        val rootPath = root.path.trimEnd(File.separatorChar)
        return target.path.startsWith(rootPath + File.separator)
    }

    fun isPlayableLocalTrack(track: TrackEntity, rootDir: File): Boolean {
        if (track.isCorrupted != 0) return false
        if (LibrarySource.resolve(track.source, track.remotePath) != LibrarySource.LOCAL) return false
        val localPath = track.localPath?.takeIf { it.isNotBlank() } ?: return false
        return isCompleteLocalFile(File(localPath), rootDir)
    }

    fun isPlayableNetdiskTrack(track: TrackEntity): Boolean {
        if (track.isCorrupted != 0) return false
        return LibrarySource.resolve(track.source, track.remotePath) == LibrarySource.NETDISK &&
            !track.remotePath.isNullOrBlank()
    }

    fun filterLocalTracks(tracks: List<TrackEntity>, rootDir: File): List<TrackEntity> =
        tracks.filter { isPlayableLocalTrack(it, rootDir) }

    fun filterNetdiskTracks(tracks: List<TrackEntity>): List<TrackEntity> =
        tracks.filter { isPlayableNetdiskTrack(it) }
}

/** 网盘“已缓存”只读状态判定：以本机物理完整镜像文件为准，删除后立即失效 */
object NetdiskCachePolicy {
    fun resolveLocalTarget(rootDir: File, remotePath: String): File? {
        val normalized = WebDavXmlParser.normalizeRemotePath(remotePath).trim('/')
        if (normalized.isEmpty()) return null
        val segments = normalized.split('/')
        if (segments.any { it.isEmpty() || it == "." || it == ".." }) return null
        val root = runCatching { rootDir.canonicalFile }.getOrElse { rootDir.absoluteFile }
        val target = runCatching { File(root, normalized).canonicalFile }.getOrElse { return null }
        val rootPath = root.path.trimEnd(File.separatorChar)
        if (!target.path.startsWith(rootPath + File.separator)) return null
        return target
    }

    fun isLocallyCached(rootDir: File, remotePath: String, track: TrackEntity? = null): Boolean {
        val explicitPath = track?.localPath?.takeIf { it.isNotBlank() }
        val file = if (explicitPath != null) {
            val f = File(explicitPath)
            val root = runCatching { rootDir.canonicalFile }.getOrElse { rootDir.absoluteFile }
            val target = runCatching { f.canonicalFile }.getOrElse { f.absoluteFile }
            val rootPath = root.path.trimEnd(File.separatorChar)
            if (target.path.startsWith(rootPath + File.separator)) f else null
        } else {
            resolveLocalTarget(rootDir, remotePath)
        }
        return LocalLibraryPolicy.isCompleteLocalFile(file, rootDir)
    }
}

data class LocalDirectoryListing(
    val parent: FolderEntity?,
    val folders: List<FolderEntity>,
    val tracks: List<TrackEntity>
)

interface LocalLibraryDataSource {
    suspend fun getAllFolders(): List<FolderEntity>
    suspend fun getAllTracks(): List<TrackEntity>
    suspend fun getTrackById(trackId: Long): TrackEntity?
    suspend fun getFolderById(folderId: Long): FolderEntity?
}

class RoomLocalLibraryDataSource(private val db: XuntingDatabase) : LocalLibraryDataSource {
    override suspend fun getAllFolders(): List<FolderEntity> = db.folderDao().getAllFolders()
    override suspend fun getAllTracks(): List<TrackEntity> = db.trackDao().getAllTracks()
    override suspend fun getTrackById(trackId: Long): TrackEntity? = db.trackDao().getById(trackId)
    override suspend fun getFolderById(folderId: Long): FolderEntity? = db.folderDao().getById(folderId)
}

/**
 * LOCAL 仓库唯一查询入口：浏览/统计/播放全部强制仅 LOCAL 来源 + 物理完整本地文件。
 * 构造上不持有任何 OpenList/WebDAV 客户端，从架构上杜绝本地请求触发网盘回源。
 */
class LocalLibraryRepository(
    private val dataSource: LocalLibraryDataSource,
    private val rootDirProvider: suspend () -> File
) {
    suspend fun listDirectory(parentId: Long?): LocalDirectoryListing {
        val root = rootDirProvider()
        val allFolders = dataSource.getAllFolders()
        val localFolders = allFolders.filter {
            LibrarySource.normalize(it.source) == LibrarySource.LOCAL
        }
        val playableTracks = dataSource.getAllTracks()
            .filter { it.folderId in localFolders.map { f -> f.id }.toSet() }
            .filter { LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
        val folderIdsWithLocalTracks = playableTracks.map { it.folderId }.toSet()
        val visibleIds = visibleLocalFolderIds(localFolders, folderIdsWithLocalTracks)
        val parent = parentId?.let { id -> localFolders.firstOrNull { it.id == id } }
        val children = localFolders.filter { it.parentId == parentId && it.id in visibleIds }
        val tracks = playableTracks.filter { it.folderId == parentId }
        return LocalDirectoryListing(parent = parent, folders = children, tracks = tracks)
    }

    suspend fun playableTracksForFolder(folderId: Long): List<TrackEntity> {
        val root = rootDirProvider()
        val folder = dataSource.getFolderById(folderId) ?: return emptyList()
        if (LibrarySource.normalize(folder.source) != LibrarySource.LOCAL) return emptyList()
        return dataSource.getAllTracks()
            .filter { it.folderId == folderId }
            .filter { LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
    }

    suspend fun playableTrack(trackId: Long): TrackEntity? {
        val track = dataSource.getTrackById(trackId) ?: return null
        return if (LocalLibraryPolicy.isPlayableLocalTrack(track, rootDirProvider())) track else null
    }
}
