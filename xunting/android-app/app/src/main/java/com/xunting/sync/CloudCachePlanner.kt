package com.xunting.sync

import com.xunting.data.model.LibrarySource
import com.xunting.data.scanner.MediaFilter
import com.xunting.domain.library.NetdiskCachePolicy
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.serialization.Serializable
import java.io.File

/**
 * 受控递归网盘缓存预检结果（App ViewModel / 局域网 /api/cmd / MQTT 共用）。
 * 字段与架构约定保持一致，不暴露待下载文件路径以外的本地敏感信息。
 */
@Serializable
data class CloudCachePreviewDto(
    val totalDirs: Int = 0,
    val scannedMediaFiles: Int = 0,
    val alreadyCachedCount: Int = 0,
    val pendingCount: Int = 0,
    val pendingBytes: Long = 0L,
    val hasSubdirectories: Boolean = false,
    val truncatedByLimit: Boolean = false,
    val limitReason: String = "",
    val freeStorageBytes: Long = 0L,
    val insufficientSpace: Boolean = false,
    val needsConfirm: Boolean = false
)

/** 受控递归缓存入队结果（包含零待下载时的明确原因文案） */
@Serializable
data class CloudCacheEnqueueResultDto(
    val totalDirs: Int = 0,
    val scannedMediaFiles: Int = 0,
    val alreadyCachedCount: Int = 0,
    val pendingCount: Int = 0,
    val pendingBytes: Long = 0L,
    val enqueuedCount: Int = 0,
    val truncatedByLimit: Boolean = false,
    val limitReason: String = "",
    val message: String = ""
)

data class CloudCacheScanResult(
    val preview: CloudCachePreviewDto,
    val pendingEntries: List<WebDavEntry>
)

/**
 * 受控递归目录扫描器：
 * - 当前目录算第 1 层，最多向下展开 2 层子目录（硬上限 maxDepth = 3）；
 * - 单次最多收集前 200 个音视频文件（硬上限 maxFiles = 200），发现第 201 个即截断；
 * - 子目录按队列串行列举并轻节流，避免并发过高触发百度/夸克限流；
 * - 每个网络请求前后及节流延迟均可响应协程取消；
 * - 物理已完整缓存或已在下载队列（DOWNLOADING/QUEUED）中的文件自动跳过。
 */
class CloudCachePlanner(
    private val listDirectory: suspend (String) -> List<WebDavEntry>,
    private val rootDir: File,
    private val activeQueuePaths: suspend () -> Set<String> = { emptySet() },
    private val freeSpaceBytesProvider: () -> Long = { resolveFreeStorageBytes(rootDir) },
    private val throttleMs: Long = DEFAULT_SCAN_THROTTLE_MS
) {
    companion object {
        const val HARD_MAX_DEPTH = 3
        const val HARD_MAX_FILES = 200
        const val CONFIRM_PENDING_FILES = 30
        const val CONFIRM_PENDING_BYTES = 300L * 1024L * 1024L
        const val RESERVED_FREE_BYTES = 500L * 1024L * 1024L
        const val DEFAULT_SCAN_THROTTLE_MS = 120L

        fun effectiveDepth(requested: Int?): Int =
            (requested ?: HARD_MAX_DEPTH).coerceIn(1, HARD_MAX_DEPTH)

        fun effectiveMaxFiles(requested: Int?): Int =
            (requested ?: HARD_MAX_FILES).coerceIn(1, HARD_MAX_FILES)

        fun resolveFreeStorageBytes(rootDir: File): Long {
            var current: File? = rootDir.absoluteFile
            while (current != null && !current.exists()) current = current.parentFile
            return current?.usableSpace?.coerceAtLeast(0L) ?: 0L
        }
    }

    private data class DirTask(val path: String, val layer: Int)

    suspend fun scan(
        remotePath: String,
        maxDepth: Int? = HARD_MAX_DEPTH,
        maxFiles: Int? = HARD_MAX_FILES
    ): CloudCacheScanResult {
        val rootPath = WebDavXmlParser.normalizeRemotePath(remotePath)
        val depthLimit = effectiveDepth(maxDepth)
        val fileLimit = effectiveMaxFiles(maxFiles)
        val activePaths = activeQueuePaths().mapTo(HashSet()) { WebDavXmlParser.normalizeRemotePath(it) }

        val queue = ArrayDeque<DirTask>()
        val queuedDirs = HashSet<String>()
        queue.add(DirTask(rootPath, 1))
        queuedDirs.add(rootPath)

        val pendingEntries = mutableListOf<WebDavEntry>()
        val visitedFiles = HashSet<String>()
        val reasons = LinkedHashSet<String>()

        var totalDirs = 0
        var scannedMediaFiles = 0
        var skippedCount = 0
        var pendingBytes = 0L
        var hasSubdirectories = false
        var truncatedByLimit = false
        var stopScan = false
        var listedAny = false

        while (queue.isNotEmpty() && !stopScan) {
            val dir = queue.removeFirst()
            val ctx = currentCoroutineContext()
            ctx.ensureActive()
            if (listedAny && throttleMs > 0L) {
                delay(throttleMs)
                ctx.ensureActive()
            }
            val entries = listDirectory(dir.path)
            ctx.ensureActive()
            listedAny = true
            totalDirs++

            val subDirs = entries.asSequence()
                .filter { it.isDirectory }
                .map { WebDavXmlParser.normalizeRemotePath(it.remotePath) }
                .distinct()
                .sortedBy { it.lowercase() }
                .toList()
            if (subDirs.isNotEmpty()) {
                hasSubdirectories = true
                if (dir.layer < depthLimit) {
                    subDirs.forEach { subPath ->
                        if (queuedDirs.add(subPath)) {
                            queue.add(DirTask(subPath, dir.layer + 1))
                        }
                    }
                } else {
                    // 本层已到允许展开的最深层，仍存在子目录说明更深内容被截断
                    truncatedByLimit = true
                    reasons.add("max_depth")
                }
            }

            val files = entries.filter { !it.isDirectory && isSupportedMediaEntry(it) }
            for (file in files) {
                ctx.ensureActive()
                val key = WebDavXmlParser.normalizeRemotePath(file.remotePath)
                if (!visitedFiles.add(key)) continue
                if (scannedMediaFiles >= fileLimit) {
                    truncatedByLimit = true
                    reasons.add("max_files")
                    stopScan = true
                    break
                }
                scannedMediaFiles++
                val cached = NetdiskCachePolicy.isLocallyCached(rootDir, key)
                if (cached || key in activePaths) {
                    // alreadyCachedCount 汇总自动跳过的文件：物理已缓存 + 队列中重复项
                    skippedCount++
                } else {
                    pendingEntries.add(
                        file.copy(
                            remotePath = key,
                            source = LibrarySource.NETDISK
                        )
                    )
                    pendingBytes += file.fileSize.coerceAtLeast(0L)
                }
            }
        }

        val freeStorageBytes = freeSpaceBytesProvider().coerceAtLeast(0L)
        val insufficientSpace = freeStorageBytes < pendingBytes + RESERVED_FREE_BYTES
        val limitReason = reasons.joinToString(",")
        val needsConfirm = hasSubdirectories ||
            pendingEntries.size > CONFIRM_PENDING_FILES ||
            pendingBytes > CONFIRM_PENDING_BYTES ||
            truncatedByLimit ||
            insufficientSpace

        val preview = CloudCachePreviewDto(
            totalDirs = totalDirs,
            scannedMediaFiles = scannedMediaFiles,
            alreadyCachedCount = skippedCount,
            pendingCount = pendingEntries.size,
            pendingBytes = pendingBytes,
            hasSubdirectories = hasSubdirectories,
            truncatedByLimit = truncatedByLimit,
            limitReason = limitReason,
            freeStorageBytes = freeStorageBytes,
            insufficientSpace = insufficientSpace,
            needsConfirm = needsConfirm
        )
        return CloudCacheScanResult(preview = preview, pendingEntries = pendingEntries)
    }

    private fun isSupportedMediaEntry(entry: WebDavEntry): Boolean {
        val name = entry.name.ifBlank { entry.remotePath.substringAfterLast('/') }
        if (name.isBlank() || MediaFilter.isTemporaryFile(name)) return false
        return MediaFilter.extractExtension(name) in MediaFilter.SUPPORTED_EXTENSIONS
    }
}
