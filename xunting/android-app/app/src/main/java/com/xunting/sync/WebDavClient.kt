package com.xunting.sync

import com.xunting.data.db.CloudSourceEntity
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.scanner.MediaFilter
import com.xunting.data.scanner.NaturalOrderComparator
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import okhttp3.Credentials
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.w3c.dom.Element
import org.xml.sax.InputSource
import java.io.StringReader
import java.net.URI
import java.net.URLDecoder
import java.net.URLEncoder
import java.util.concurrent.TimeUnit
import javax.xml.parsers.DocumentBuilderFactory

@Serializable
data class WebDavEntry(
    val name: String,
    val remotePath: String, // 规范化后的相对路径，以 "/" 开头，如 "/网盘/英语/分级读物_C"
    val isDirectory: Boolean,
    val fileSize: Long = 0L,
    val format: String = "",
    val source: String = com.xunting.data.model.LibrarySource.NETDISK,
    val isCached: Boolean = false,
    val trackId: Long? = null
)

/**
 * 纯 JVM / Android 通用 WebDAV PROPFIND XML 解析器与路径工具（便于单元测试）
 */
object WebDavXmlParser {

    /**
     * 判断网盘路径是否属于夸克网盘（触发 1.5 秒请求节流防风控）
     */
    fun isQuarkPath(remotePath: String): Boolean {
        val lower = remotePath.lowercase()
        return lower.contains("quark") || remotePath.contains("夸克")
    }

    /**
     * 将网盘源 baseUrl 与相对路径拼接为标准百分号编码 URL（保留斜杠，安全编码中文与空格）
     */
    fun buildRequestUrl(baseUrl: String, remotePath: String): String {
        val cleanBase = baseUrl.trim().trimEnd('/')
        val cleanRel = remotePath.trim().trimStart('/')
        if (cleanRel.isEmpty()) return "$cleanBase/"
        val encodedSegments = cleanRel
            .split('/')
            .filter { it.isNotEmpty() }
            .joinToString("/") { seg ->
                URLEncoder.encode(seg, "UTF-8").replace("+", "%20")
            }
        return "$cleanBase/$encodedSegments"
    }

    /**
     * 解析 WebDAV PROPFIND (Depth: 1) 返回的 multistatus XML：
     * 自动剔除当前目录自身节点，过滤垃圾目录/非白名单音频，按 NaturalOrderComparator 自然排序。
     */
    fun parsePropfindResponse(
        xmlBody: String,
        baseUrl: String,
        requestedRemotePath: String
    ): List<WebDavEntry> {
        if (xmlBody.isBlank()) return emptyList()

        val basePathPrefix = runCatching {
            URI(baseUrl.trim()).path?.trimEnd('/') ?: ""
        }.getOrDefault("")

        val normalizedReqPath = normalizeRemotePath(requestedRemotePath)

        val dbf = DocumentBuilderFactory.newInstance().apply {
            isNamespaceAware = true
        }
        val doc = dbf.newDocumentBuilder().parse(InputSource(StringReader(xmlBody)))
        val responses = doc.getElementsByTagNameNS("*", "response")

        val dirs = mutableListOf<WebDavEntry>()
        val files = mutableListOf<WebDavEntry>()

        for (i in 0 until responses.length) {
            val respEl = responses.item(i) as? Element ?: continue
            val rawHref = firstChildTextNS(respEl, "href") ?: continue
            val decodedHrefPath = extractDecodedPath(rawHref)

            // 剥离 baseUrl 中的挂载前缀（如 "/dav"）
            val stripped = if (basePathPrefix.isNotEmpty() && decodedHrefPath.startsWith(basePathPrefix)) {
                decodedHrefPath.removePrefix(basePathPrefix)
            } else {
                decodedHrefPath
            }
            val entryRemotePath = normalizeRemotePath(stripped)

            // 跳过当前请求的目录自身
            if (entryRemotePath == normalizedReqPath) continue

            val isDir = respEl.getElementsByTagNameNS("*", "collection").length > 0 || rawHref.endsWith("/")
            val displayName = firstChildTextNS(respEl, "displayname")?.takeIf { it.isNotBlank() }
                ?: entryRemotePath.substringAfterLast('/')
            if (displayName.isBlank()) continue
            val contentLength = firstChildTextNS(respEl, "getcontentlength")?.toLongOrNull() ?: 0L

            if (isDir) {
                if (MediaFilter.isIgnoredDirectory(displayName)) continue
                dirs.add(
                    WebDavEntry(
                        name = displayName,
                        remotePath = entryRemotePath,
                        isDirectory = true,
                        fileSize = 0L
                    )
                )
            } else {
                // 当 OpenList 未返回 contentLength (0) 时先放行扩展名，否则按 >=10KB 过滤
                val sizeCheck = if (contentLength == 0L) MediaFilter.MIN_AUDIO_SIZE_BYTES else contentLength
                if (!MediaFilter.isValidAudioFile(displayName, sizeCheck)) continue
                files.add(
                    WebDavEntry(
                        name = displayName,
                        remotePath = entryRemotePath,
                        isDirectory = false,
                        fileSize = contentLength,
                        format = MediaFilter.extractExtension(displayName)
                    )
                )
            }
        }

        dirs.sortWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }
        files.sortWith { a, b -> NaturalOrderComparator.compare(a.name, b.name) }
        return dirs + files
    }

    fun normalizeRemotePath(raw: String): String {
        val trimmed = raw.trim().replace('\\', '/')
        if (trimmed.isEmpty() || trimmed == "/") return "/"
        val cleaned = "/" + trimmed.trim('/')
        return cleaned.replace(Regex("/+"), "/")
    }

    private fun extractDecodedPath(rawHref: String): String {
        val pathOnly = runCatching {
            if (rawHref.startsWith("http://") || rawHref.startsWith("https://")) {
                URI(rawHref).rawPath ?: rawHref
            } else {
                rawHref.substringBefore('?')
            }
        }.getOrDefault(rawHref)
        return runCatching {
            URLDecoder.decode(pathOnly.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(pathOnly)
    }

    private fun firstChildTextNS(parent: Element, localName: String): String? {
        val list = parent.getElementsByTagNameNS("*", localName)
        if (list.length == 0) return null
        return list.item(0)?.textContent?.trim()
    }
}

/**
 * 对接本机 OpenList WebDAV（Native Proxy）的客户端与目录同步器
 */
class WebDavClient(
    private val db: XuntingDatabase,
    private val rootDirProvider: suspend () -> String = { "" }
) {
    companion object {
        private val logger = java.util.logging.Logger.getLogger(WebDavClient::class.java.name)

        private const val PROPFIND_XML =
            """<?xml version="1.0" encoding="utf-8"?><D:propfind xmlns:D="DAV:"><D:prop><D:displayname/><D:getcontentlength/><D:resourcetype/></D:prop></D:propfind>"""
    }

    val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .writeTimeout(30, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()

    /**
     * listDirectory 收到 401/403 时的旁路回调（由应用层接入凭证失效监控，不改变既有抛错行为）
     */
    @Volatile
    var onAuthHttpError: ((remotePath: String, httpCode: Int) -> Unit)? = null

    /**
     * 显式 forceRefresh 且源为本机托管 OpenList 时的缓存穿透钩子：
     * 由应用层接入 OpenListBootstrapManager；失败只记录日志并继续走原 WebDAV 刷新，绝不阻塞。
     */
    @Volatile
    var onForceRefreshLocalOpenList: (suspend (CloudSourceEntity, String) -> Result<Unit>)? = null

    /**
     * 查询本机 OpenList 当前挂载数量（仅在根目录返回 HTTP 500 时调用），用于区分「未挂载空态」与真实错误。
     */
    @Volatile
    var onQueryLocalStorageCount: (suspend (CloudSourceEntity) -> Int?)? = null

    fun buildAuthHeader(source: CloudSourceEntity): String? {
        val u = source.username?.trim().orEmpty()
        val p = source.password.orEmpty()
        return if (u.isNotEmpty() || p.isNotEmpty()) Credentials.basic(u, p) else null
    }

    suspend fun getDefaultSource(): CloudSourceEntity? = withContext(Dispatchers.IO) {
        val sources = db.cloudSourceDao().getAll()
        sources.firstOrNull { it.enabled == 1 && OpenListBootstrapPolicy.isSourceCredentialReady(it) }
            ?: sources.firstOrNull { OpenListBootstrapPolicy.isSourceCredentialReady(it) }
    }

    /**
     * 用 WebDAV PROPFIND Depth:0 验证基本认证与端点就绪（不依赖已挂载任何网盘目录）：
     * - 正确管理员凭据返回 207 Multi-Status（2xx）；
     * - 错密码/空凭据返回 401；429 为认证限流；
     * - 注意不能用 OPTIONS，OpenList 对未认证 OPTIONS 同样返回 200，无法校验凭据；
     * - 也不能用 Depth:1，空库尚无挂载时列目录会返回 500 storage not found。
     */
    suspend fun verifyAccess(source: CloudSourceEntity): Result<Int> = withContext(Dispatchers.IO) {
        runCatching {
            if (!OpenListBootstrapPolicy.isSourceCredentialReady(source)) {
                error("本机 OpenList 尚未完成凭据初始化，已阻止空凭据 WebDAV 请求")
            }
            val url = source.baseUrl.trim().trimEnd('/') + "/"
            val reqBuilder = Request.Builder()
                .url(url)
                .method("PROPFIND", null)
                .header("Depth", "0")
            buildAuthHeader(source)?.let { reqBuilder.header("Authorization", it) }
            okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
                if (!OpenListBootstrapPolicy.isWebDavProbeAccepted(resp.code)) {
                    val message = when {
                        OpenListBootstrapPolicy.isRateLimitError(OpenListApiException(resp.code, "")) ->
                            OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE
                        resp.code == 401 || resp.code == 403 ->
                            "OpenList WebDAV 认证失败 (HTTP ${resp.code})，请确认管理员密码已同步到本机 WebDAV 源"
                        else ->
                            "OpenList WebDAV 访问失败 (HTTP ${resp.code})，请确认 OpenList 已启动且账号/路径正确"
                    }
                    throw IllegalStateException(message)
                }
                resp.code
            }
        }
    }

    /**
     * 列出网盘指定目录，并关联查询哪些曲目已在本地缓存
     */
    suspend fun listDirectory(
        source: CloudSourceEntity,
        remotePath: String = "/",
        forceRefresh: Boolean = false
    ): List<WebDavEntry> = withContext(Dispatchers.IO) {
        if (!OpenListBootstrapPolicy.isSourceCredentialReady(source)) {
            error("本机 OpenList 尚未完成凭据初始化，已阻止空凭据 WebDAV 请求")
        }
        OpenListDirectoryRefreshPolicy.runBypassIfNeeded(
            forceRefresh = forceRefresh,
            sourceBaseUrl = source.baseUrl,
            remotePath = remotePath,
            onBypass = { path ->
                val hook = onForceRefreshLocalOpenList
                if (hook == null) {
                    Result.failure(IllegalStateException("未接入本机 OpenList 缓存穿透处理器"))
                } else {
                    hook(source, path)
                }
            },
            onFailure = { err ->
                logger.warning("OpenList cache bypass failed, fallback to WebDAV: ${err.message ?: err::class.java.simpleName}")
            }
        )
        val url = WebDavXmlParser.buildRequestUrl(source.baseUrl, remotePath)
        val reqBuilder = Request.Builder()
            .url(url)
            .method("PROPFIND", PROPFIND_XML.toRequestBody("application/xml; charset=utf-8".toMediaType()))
            .header("Depth", "1")
        buildAuthHeader(source)?.let { reqBuilder.header("Authorization", it) }

        okHttpClient.newCall(reqBuilder.build()).execute().use { resp ->
            if (resp.code !in 200..299) {
                val errBody = runCatching { resp.body?.string() }.getOrNull()
                if (resp.code == 500 && OpenListEmptyStoragePolicy.isRootPath(remotePath)) {
                    val confirmedCount = if (OpenListBootstrapPolicy.isLocalOpenListUrl(source.baseUrl)) {
                        runCatching { onQueryLocalStorageCount?.invoke(source) }.getOrNull()
                    } else {
                        null
                    }
                    if (OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                            httpCode = resp.code,
                            remotePath = remotePath,
                            responseBody = errBody,
                            confirmedMountCount = confirmedCount
                        )
                    ) {
                        return@withContext emptyList()
                    }
                }
                // 401/403 先旁路通知监控，回调异常绝不影响原有抛错逻辑
                if (CloudAuthErrorClassifier.isAuthHttpCode(resp.code)) {
                    runCatching { onAuthHttpError?.invoke(remotePath, resp.code) }
                }
                if (resp.code == 429) {
                    error(OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE)
                }
                error("OpenList WebDAV 访问失败 (HTTP ${resp.code})，请确认 OpenList 已启动且账号/路径正确")
            }
            val xml = resp.body?.string().orEmpty()
            val parsed = WebDavXmlParser.parsePropfindResponse(xml, source.baseUrl, remotePath)

            // 关联本地数据库缓存状态（只读查询，以本地完整镜像文件为准，绝不污染 LOCAL 仓库）
            val trackDao = db.trackDao()
            val rootDir = java.io.File(rootDirProvider())
            parsed.map { entry ->
                if (entry.isDirectory) {
                    entry.copy(source = com.xunting.data.model.LibrarySource.NETDISK)
                } else {
                    val existing = trackDao.getBySourceAndRemotePath(
                        com.xunting.data.model.LibrarySource.NETDISK,
                        entry.remotePath
                    )
                    entry.copy(
                        source = com.xunting.data.model.LibrarySource.NETDISK,
                        isCached = com.xunting.domain.library.NetdiskCachePolicy.isLocallyCached(
                            rootDir = rootDir,
                            remotePath = entry.remotePath,
                            track = existing
                        ),
                        trackId = existing?.id
                    )
                }
            }
        }
    }

    /**
     * 将网盘单个音频或整个目录的元数据同步入库（folders + tracks），返回对应的 TrackEntity 列表
     */
    suspend fun syncCloudFolderToDb(
        source: CloudSourceEntity,
        remoteDirPath: String,
        recursive: Boolean = false,
        maxDepth: Int = 3
    ): List<TrackEntity> = withContext(Dispatchers.IO) {
        val result = mutableListOf<TrackEntity>()
        syncRecursive(source, WebDavXmlParser.normalizeRemotePath(remoteDirPath), recursive, maxDepth, 0, result)
        result
    }

    private suspend fun syncRecursive(
        source: CloudSourceEntity,
        remoteDirPath: String,
        recursive: Boolean,
        maxDepth: Int,
        depth: Int,
        acc: MutableList<TrackEntity>
    ) {
        val entries = listDirectory(source, remoteDirPath)
        val files = entries.filter { !it.isDirectory }
        val subDirs = entries.filter { it.isDirectory }

        if (files.isNotEmpty()) {
            val folder = ensureFolderChainInDb(source, remoteDirPath, isAlbum = true)
            val trackDao = db.trackDao()
            files.forEachIndexed { idx, file ->
                val track = upsertCloudTrack(folder.id, file, idx, trackDao)
                acc.add(track)
            }
        } else if (remoteDirPath != "/") {
            ensureFolderChainInDb(source, remoteDirPath, isAlbum = false)
        }

        if (recursive && depth < maxDepth) {
            for (sub in subDirs) {
                syncRecursive(source, sub.remotePath, true, maxDepth, depth + 1, acc)
            }
        }
    }

    /**
     * 新建计划专用：同步网盘目录并解析到唯一可播专辑。
     * - 选中目录本身有音频：用它
     * - 选中目录下只有一个专辑：用那个专辑
     * - 包含多个专辑：抛错提示用户进入具体专辑
     */
    suspend fun syncPlanFolder(
        source: CloudSourceEntity,
        remoteDirPath: String
    ): FolderEntity? = withContext(Dispatchers.IO) {
        val tracks = syncCloudFolderToDb(source, remoteDirPath, recursive = true)
        if (tracks.isEmpty()) return@withContext null
        val folderIds = tracks.map { it.folderId }.distinct()
        val selectedRel = remoteDirPath.trim('/')
        val selected = folderIds.firstOrNull { id ->
            db.folderDao().getById(id)?.relativePath == selectedRel
        }
        val targetId = selected ?: folderIds.singleOrNull()
            ?: throw IllegalStateException("该目录包含多个专辑，请进入具体专辑后再选择")
        db.folderDao().getById(targetId)
    }

    /**
     * 将单个网盘音频文件同步入库（若所在目录不存在则自动补齐父目录链）
     */
    suspend fun syncSingleCloudFileToDb(
        source: CloudSourceEntity,
        entry: WebDavEntry
    ): TrackEntity = withContext(Dispatchers.IO) {
        val parentPath = entry.remotePath.substringBeforeLast('/', "").ifBlank { "/" }
        val folder = ensureFolderChainInDb(source, parentPath, isAlbum = true)
        val trackDao = db.trackDao()
        val existingCount = trackDao.countByFolder(folder.id)
        upsertCloudTrack(folder.id, entry, existingCount, trackDao)
    }

    private suspend fun ensureFolderChainInDb(
        source: CloudSourceEntity,
        remoteDirPath: String,
        isAlbum: Boolean
    ): FolderEntity {
        val folderDao = db.folderDao()
        val segments = remoteDirPath.trim('/').split('/').filter { it.isNotBlank() }
        if (segments.isEmpty()) {
            val rootRel = "_网盘根目录"
            val existing = folderDao.getBySourceAndRelativePath(
                com.xunting.data.model.LibrarySource.NETDISK,
                rootRel
            )
            if (existing != null) return existing
            val id = folderDao.insert(
                FolderEntity(
                    parentId = null,
                    name = "网盘根目录",
                    relativePath = rootRel,
                    isAlbum = if (isAlbum) 1 else 0,
                    source = com.xunting.data.model.LibrarySource.NETDISK,
                    sourceId = source.id,
                    remotePath = "/"
                )
            )
            return folderDao.getById(id)!!
        }

        var parentId: Long? = null
        var accRel = ""
        var currentFolder: FolderEntity? = null
        segments.forEachIndexed { idx, seg ->
            accRel = if (accRel.isEmpty()) seg else "$accRel/$seg"
            val isLast = idx == segments.lastIndex
            val existing = folderDao.getBySourceAndRelativePath(
                com.xunting.data.model.LibrarySource.NETDISK,
                accRel
            )
            if (existing != null) {
                val shouldBeAlbum = existing.isAlbum == 1 || (isLast && isAlbum)
                val updated = existing.copy(
                    parentId = parentId ?: existing.parentId,
                    isAlbum = if (shouldBeAlbum) 1 else 0,
                    source = com.xunting.data.model.LibrarySource.NETDISK,
                    sourceId = existing.sourceId ?: source.id,
                    remotePath = existing.remotePath ?: "/$accRel"
                )
                if (updated != existing) folderDao.update(updated)
                parentId = updated.id
                currentFolder = updated
            } else {
                val id = folderDao.insert(
                    FolderEntity(
                        parentId = parentId,
                        name = seg,
                        relativePath = accRel,
                        isAlbum = if (isLast && isAlbum) 1 else 0,
                        source = com.xunting.data.model.LibrarySource.NETDISK,
                        sourceId = source.id,
                        remotePath = "/$accRel"
                    )
                )
                parentId = id
                currentFolder = folderDao.getById(id)!!
            }
        }
        return currentFolder!!
    }

    private suspend fun upsertCloudTrack(
        folderId: Long,
        entry: WebDavEntry,
        sortOrder: Int,
        trackDao: com.xunting.data.db.TrackDao
    ): TrackEntity {
        val existing = trackDao.getBySourceAndRemotePath(
            com.xunting.data.model.LibrarySource.NETDISK,
            entry.remotePath
        )
        val title = MediaFilter.titleWithoutExtension(entry.name)
        val ext = entry.format.ifBlank { MediaFilter.extractExtension(entry.name) }
        return if (existing != null) {
            val updated = existing.copy(
                folderId = folderId,
                title = title,
                fileName = entry.name,
                source = com.xunting.data.model.LibrarySource.NETDISK,
                remotePath = entry.remotePath,
                fileSize = if (entry.fileSize > 0L) entry.fileSize else existing.fileSize,
                sortOrder = sortOrder,
                format = ext
            )
            trackDao.update(updated)
            updated
        } else {
            val newId = trackDao.insert(
                TrackEntity(
                    folderId = folderId,
                    title = title,
                    fileName = entry.name,
                    source = com.xunting.data.model.LibrarySource.NETDISK,
                    localPath = null,
                    remotePath = entry.remotePath,
                    isCached = 0,
                    fileSize = entry.fileSize,
                    sortOrder = sortOrder,
                    durationMs = 0L,
                    format = ext
                )
            )
            trackDao.getById(newId)!!
        }
    }
}
