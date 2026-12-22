package com.xunting.sync

import android.content.Context
import android.util.Log
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.compiler.PlanTrackSelection
import com.xunting.domain.schedule.SlidingWindowCalculator
import com.xunting.media.PlaybackHub
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import kotlin.math.max

/**
 * 候选网盘缓存条目（用于纯逻辑 LRU 决策，便于单测验证）
 */
data class CachedTrackEntry(
    val trackId: Long,
    val localPath: String,
    val sizeBytes: Long,
    val lastAccessedAtMs: Long
)

@Serializable
data class CacheStatsSnapshot(
    val usedBytes: Long = 0L,
    val usedMb: Int = 0,
    val cachedFileCount: Int = 0,
    val limitMb: Int = 5120
)

@Serializable
data class CacheEvictionResult(
    val evictedFiles: Int = 0,
    val freedBytes: Long = 0L,
    val remainingUsedBytes: Long = 0L,
    val remainingUsedMb: Int = 0
)

/**
 * 落盘网盘缓存 LRU 安全清理器：
 * - 仅针对网盘缓存落盘文件（remote_path 非空且 is_cached == 1），绝不触碰纯本地曲目，绝不调用 WebDAV 删除网盘源文件；
 * - 绝对保护：正在播放的曲目、下载队列中正在下载的曲目；
 * - 淘汰顺序：优先按 lastAccessedAt 升序淘汰「非当前活跃播放计划滑窗内」的旧缓存；若全部清完仍超限，再淘汰其他非保护缓存；
 * - 删除磁盘文件后同步将 Room 中对应 track 置为 is_cached = 0, local_path = NULL，并清理不再含文件的空父目录（不删根目录与目录记录）。
 */
class CacheLruEvictor(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val clockMs: () -> Long = { System.currentTimeMillis() }
) {
    companion object {
        private const val TAG = "CacheLruEvictor"
        const val STATS_CACHE_TTL_MS = 60_000L
        val SUPPORTED_LIMIT_OPTIONS_MB = listOf(2048, 5120, 10240, 20480, 0)

        /**
         * 纯逻辑 LRU 淘汰规划：
         * @param entries 当前所有可候选的网盘缓存文件
         * @param limitBytes 容量上限（<= 0 表示无上限，仅在 minBytesToFree > 0 时按需腾空间）
         * @param minBytesToFree 额外要求的最小释放字节数（如机身剩余空间 < 2GB 紧急腾空间）
         * @param protectedTrackIds 绝对保护名单（正在播放 / 正在下载）
         * @param activeWindowTrackIds 当前活跃播放计划滑窗内曲目（尽量延后淘汰）
         */
        fun planEviction(
            entries: List<CachedTrackEntry>,
            limitBytes: Long,
            minBytesToFree: Long = 0L,
            protectedTrackIds: Set<Long> = emptySet(),
            activeWindowTrackIds: Set<Long> = emptySet()
        ): List<CachedTrackEntry> {
            val totalUsed = entries.sumOf { it.sizeBytes.coerceAtLeast(0L) }
            val overLimitBytes = if (limitBytes > 0L) max(0L, totalUsed - limitBytes) else 0L
            val targetToFree = max(overLimitBytes, minBytesToFree.coerceAtLeast(0L))
            if (targetToFree <= 0L) return emptyList()

            val evictable = entries.filter { it.trackId !in protectedTrackIds }
            val nonActive = evictable
                .filter { it.trackId !in activeWindowTrackIds }
                .sortedWith(compareBy<CachedTrackEntry> { it.lastAccessedAtMs }.thenBy { it.trackId })
            val inActive = evictable
                .filter { it.trackId in activeWindowTrackIds }
                .sortedWith(compareBy<CachedTrackEntry> { it.lastAccessedAtMs }.thenBy { it.trackId })

            val ordered = nonActive + inActive
            val selected = mutableListOf<CachedTrackEntry>()
            var freed = 0L
            for (item in ordered) {
                if (freed >= targetToFree) break
                selected += item
                freed += item.sizeBytes.coerceAtLeast(0L)
            }
            return selected
        }
    }

    private val mutex = Mutex()
    private val json = Json { ignoreUnknownKeys = true }
    private val accessIndexFile: File by lazy { File(context.filesDir, "cache_lru_access.json") }
    private var accessMapCache: MutableMap<Long, Long>? = null

    @Volatile
    private var cachedStats: CacheStatsSnapshot? = null

    @Volatile
    private var cachedStatsAtMs: Long = 0L

    @Volatile
    private var cachedStatsLimitMb: Int = -1

    /** 主动失效缓存占用统计（删除本地文件、LRU 淘汰或下载完成后调用） */
    fun invalidateStatsCache() {
        cachedStats = null
        cachedStatsAtMs = 0L
        cachedStatsLimitMb = -1
    }

    /** 记录曲目最近访问时间（下载完成、开始播放或手动点播时调用） */
    suspend fun recordTrackAccessed(trackId: Long, localPath: String? = null) = withContext(Dispatchers.IO) {
        val now = System.currentTimeMillis()
        if (!localPath.isNullOrBlank()) {
            runCatching {
                val f = File(localPath)
                if (f.isFile) f.setLastModified(now)
            }
        }
        mutex.withLock {
            val map = loadAccessMapLocked()
            map[trackId] = now
            saveAccessMapLocked(map)
        }
    }

    /** 计算当前落盘网盘缓存占用与上限（带 60 秒内存缓存，避免高频遥测反复全盘 stat） */
    suspend fun inspectStats(forceRefresh: Boolean = false): CacheStatsSnapshot = withContext(Dispatchers.IO) {
        val settings = prefs.getSettings()
        val now = clockMs()
        val existing = cachedStats
        if (!forceRefresh &&
            existing != null &&
            cachedStatsLimitMb == settings.cacheLimitMb &&
            now - cachedStatsAtMs in 0L until STATS_CACHE_TTL_MS
        ) {
            return@withContext existing
        }
        val entries = collectCachedCloudEntries()
        val usedBytes = entries.sumOf { it.sizeBytes }
        CacheStatsSnapshot(
            usedBytes = usedBytes,
            usedMb = (usedBytes / (1024L * 1024L)).toInt(),
            cachedFileCount = entries.size,
            limitMb = settings.cacheLimitMb
        ).also { snapshot ->
            cachedStats = snapshot
            cachedStatsAtMs = now
            cachedStatsLimitMb = settings.cacheLimitMb
        }
    }

    /**
     * 按当前配置的缓存上限与可选最小腾挪空间执行安全 LRU 清理
     */
    suspend fun evictIfNeeded(
        minBytesToFree: Long = 0L,
        extraProtectedTrackIds: Set<Long> = emptySet()
    ): CacheEvictionResult = withContext(Dispatchers.IO) {
        mutex.withLock {
            val settings = prefs.getSettings()
            val limitBytes = if (settings.cacheLimitMb > 0) {
                settings.cacheLimitMb.toLong() * 1024L * 1024L
            } else 0L

            val entries = collectCachedCloudEntries()
            val protectedIds = buildProtectedTrackIds(extraProtectedTrackIds)
            val activeWindowIds = collectActiveScheduleWindowTrackIds()

            val toEvict = planEviction(
                entries = entries,
                limitBytes = limitBytes,
                minBytesToFree = minBytesToFree,
                protectedTrackIds = protectedIds,
                activeWindowTrackIds = activeWindowIds
            )

            if (toEvict.isEmpty()) {
                val used = entries.sumOf { it.sizeBytes }
                return@withLock CacheEvictionResult(
                    evictedFiles = 0,
                    freedBytes = 0L,
                    remainingUsedBytes = used,
                    remainingUsedMb = (used / (1024L * 1024L)).toInt()
                )
            }

            val rootDir = File(settings.rootDirPath)
            val accessMap = loadAccessMapLocked()
            var evictedCount = 0
            var freedBytes = 0L

            for (entry in toEvict) {
                val file = File(entry.localPath)
                if (!isInsideRoot(file, rootDir)) {
                    Log.w(TAG, "跳过曲库根目录外路径: ${entry.localPath}")
                    continue
                }
                val deleted = !file.exists() || file.delete()
                if (deleted) {
                    db.trackDao().clearLocalCacheFlag(entry.trackId)
                    accessMap.remove(entry.trackId)
                    evictedCount++
                    freedBytes += entry.sizeBytes
                    pruneEmptyParents(file.parentFile, rootDir)
                }
            }
            saveAccessMapLocked(accessMap)
            invalidateStatsCache()

            val remaining = (entries.sumOf { it.sizeBytes } - freedBytes).coerceAtLeast(0L)
            Log.i(TAG, "LRU 缓存清理完成：淘汰 $evictedCount 个文件，释放 ${freedBytes / (1024 * 1024)} MB")
            CacheEvictionResult(
                evictedFiles = evictedCount,
                freedBytes = freedBytes,
                remainingUsedBytes = remaining,
                remainingUsedMb = (remaining / (1024L * 1024L)).toInt()
            )
        }
    }

    private suspend fun collectCachedCloudEntries(): List<CachedTrackEntry> {
        val accessMap = loadAccessMapLocked()
        val cached = db.trackDao().getAllCachedTracks()
        val out = mutableListOf<CachedTrackEntry>()
        for (track in cached) {
            // 仅管理网盘缓存文件，纯本地文件绝不纳入 LRU 清理
            if (track.remotePath.isNullOrBlank()) continue
            val path = track.localPath ?: continue
            val file = File(path)
            if (!file.isFile) continue
            val size = file.length().coerceAtLeast(0L)
            val lastAccess = accessMap[track.id] ?: file.lastModified()
            out += CachedTrackEntry(
                trackId = track.id,
                localPath = path,
                sizeBytes = size,
                lastAccessedAtMs = lastAccess
            )
        }
        return out
    }

    private suspend fun buildProtectedTrackIds(extra: Set<Long>): Set<Long> {
        val set = HashSet<Long>(extra)
        PlaybackHub.state.value.activeTrack?.id?.let { set += it }
        db.downloadTaskDao().getAll()
            .filter { it.status == DownloadStatus.DOWNLOADING }
            .forEach { set += it.trackId }
        return set
    }

    private suspend fun collectActiveScheduleWindowTrackIds(): Set<Long> {
        val activePlanIds = db.scheduleStepDao().getAll()
            .filter { it.enabled }
            .map { it.planId }
            .toSet()
        if (activePlanIds.isEmpty()) return emptySet()

        val protected = HashSet<Long>()
        val plans = db.listeningPlanDao().getAll().filter { it.id in activePlanIds }
        for (plan in plans) {
            if (com.xunting.data.model.LibrarySource.normalize(plan.source) != com.xunting.data.model.LibrarySource.NETDISK) continue
            val folder = db.folderDao().getBySourceAndRelativePath(
                com.xunting.data.model.LibrarySource.NETDISK,
                plan.sourceUri.trim('/')
            ) ?: continue
            val tracks = PlanTrackSelection.apply(
                plan,
                db.trackDao().getByFolderAndSource(
                    folder.id,
                    com.xunting.data.model.LibrarySource.NETDISK
                )
            )
            if (tracks.isEmpty()) continue
            if (plan.playMode == PlaybackMode.SLIDING_WINDOW) {
                val window = SlidingWindowCalculator.calculateWindow(
                    totalTracks = tracks.size,
                    windowSize = plan.windowSize,
                    stepSize = plan.stepSize,
                    cursorIndex = plan.cursorIndex
                )
                if (window != null) {
                    for (idx in window.startIndex until window.endExclusive) {
                        tracks.getOrNull(idx)?.id?.let { protected += it }
                    }
                }
            } else {
                // 其他活跃计划保护当前游标及附近几首
                val cur = plan.cursorIndex.coerceIn(0, tracks.lastIndex)
                for (i in cur until minOf(tracks.size, cur + 3)) {
                    protected += tracks[i].id
                }
            }
        }
        return protected
    }

    private fun isInsideRoot(file: File, root: File): Boolean {
        val rootPath = runCatching { root.canonicalPath }.getOrElse { root.absolutePath }.trimEnd(File.separatorChar)
        val targetPath = runCatching { file.canonicalPath }.getOrElse { file.absolutePath }
        return targetPath.startsWith(rootPath + File.separator)
    }

    private fun pruneEmptyParents(startDir: File?, rootDir: File) {
        val rootCanon = runCatching { rootDir.canonicalPath }.getOrElse { rootDir.absolutePath }.trimEnd(File.separatorChar)
        var cur = startDir
        while (cur != null) {
            val curCanon = runCatching { cur.canonicalPath }.getOrElse { cur.absolutePath }.trimEnd(File.separatorChar)
            if (curCanon == rootCanon || !curCanon.startsWith(rootCanon + File.separator)) break
            val children = cur.listFiles()
            if (children != null && children.isEmpty()) {
                if (!cur.delete()) break
                cur = cur.parentFile
            } else {
                break
            }
        }
    }

    private fun loadAccessMapLocked(): MutableMap<Long, Long> {
        accessMapCache?.let { return it }
        val parsed = runCatching {
            if (!accessIndexFile.isFile) emptyMap()
            else json.decodeFromString<Map<Long, Long>>(accessIndexFile.readText())
        }.getOrDefault(emptyMap())
        return parsed.toMutableMap().also { accessMapCache = it }
    }

    private fun saveAccessMapLocked(map: Map<Long, Long>) {
        runCatching {
            accessIndexFile.parentFile?.mkdirs()
            accessIndexFile.writeText(json.encodeToString(map))
        }
    }
}
