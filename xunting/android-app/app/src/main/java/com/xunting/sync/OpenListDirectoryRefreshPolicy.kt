package com.xunting.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import java.net.URLDecoder

@Serializable
private data class OpenListFsListRequest(
    val path: String,
    val password: String = "",
    val page: Int = 1,
    @SerialName("per_page") val perPage: Int = 0,
    val refresh: Boolean = true
)

/**
 * 网盘手动刷新穿透 OpenList 30 分钟目录缓存的纯策略与工具（JVM 可单测）。
 *
 * 注意：仅对显式 forceRefresh=true 生效，绝不全局关闭 OpenList 缓存；
 * 日常进子目录、返回上一级、切 Tab 均保持 forceRefresh=false，继续命中 OpenList 缓存。
 */
object OpenListDirectoryRefreshPolicy {
    const val FS_LIST_ENDPOINT = "/api/fs/list"
    const val DEBOUNCE_WINDOW_MS = 2_000L

    private val json = Json {
        encodeDefaults = true
        explicitNulls = false
    }

    /**
     * 将 WebDAV 目录路径规范化为 OpenList FS 路径：
     * - 正确解码 URL 编码（保留字面 + 号）；
     * - 剥离前导 /dav 前缀（大小写不敏感）；
     * - 根目录统一映射为 "/"。
     */
    fun toOpenListFsPath(remotePath: String?): String {
        val raw = remotePath?.trim().orEmpty()
        if (raw.isEmpty() || raw == "/") return "/"
        val decoded = runCatching {
            URLDecoder.decode(raw.replace("+", "%2B"), "UTF-8")
        }.getOrDefault(raw)
        val normalized = WebDavXmlParser.normalizeRemotePath(decoded)
        val segments = normalized.trim('/').split('/').filter { it.isNotBlank() }
        val fsSegments = if (segments.firstOrNull()?.equals("dav", ignoreCase = true) == true) {
            segments.drop(1)
        } else {
            segments
        }
        return if (fsSegments.isEmpty()) "/" else "/" + fsSegments.joinToString("/")
    }

    /** 仅当显式 forceRefresh 且当前源为本机托管 OpenList 时才执行缓存穿透 */
    fun shouldBypassCache(forceRefresh: Boolean, sourceBaseUrl: String?): Boolean =
        forceRefresh && OpenListBootstrapPolicy.isLocalOpenListUrl(sourceBaseUrl)

    /** 远控 LIST_CLOUD_DIR 可选字段 forceRefresh（缺省 false，保持向后兼容） */
    fun parseForceRefresh(payload: JsonObject?): Boolean =
        (payload?.get("forceRefresh") as? JsonPrimitive)?.booleanOrNull ?: false

    /** 构造本机 POST /api/fs/list 请求体，显式 refresh=true 穿透目录缓存 */
    fun buildFsListRequestBody(fsPath: String, refresh: Boolean = true): String =
        json.encodeToString(OpenListFsListRequest(path = toOpenListFsPath(fsPath), refresh = refresh))

    /** 判断异常是否为管理员 Token 失效（401/403 或令牌过期提示），用于仅重试一次 Token */
    fun isTokenInvalidError(err: Throwable?): Boolean {
        if (err == null) return false
        if (err is OpenListApiException && (err.httpCode == 401 || err.httpCode == 403)) return true
        val msg = err.message.orEmpty().lowercase()
        return msg.contains("token is expired") ||
            msg.contains("invalid token") ||
            msg.contains("unauthorized") ||
            msg.contains("令牌已过期")
    }

    /**
     * 在 WebDAV 目录读取前按需触发缓存穿透：
     * - forceRefresh=false 或外部非 OpenList WebDAV 直接返回 null，不触发任何请求；
     * - 本机 OpenList 穿透失败/抛异常时吞掉异常并回调日志，交由原 WebDAV 刷新逻辑平滑降级。
     */
    suspend fun runBypassIfNeeded(
        forceRefresh: Boolean,
        sourceBaseUrl: String?,
        remotePath: String,
        onBypass: suspend (String) -> Result<Unit>,
        onFailure: (Throwable) -> Unit = {}
    ): Result<Unit>? {
        if (!shouldBypassCache(forceRefresh, sourceBaseUrl)) return null
        val result = try {
            onBypass(remotePath)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
        result.exceptionOrNull()?.let(onFailure)
        return result
    }
}

/**
 * 本机 OpenList 目录缓存穿透协调器：
 * - 复用托管管理员 Token，不因每次刷新重复调用 /api/auth/login；
 * - 仅在 401/Token 失效时串行刷新一次 Token 并重试一次；
 * - 同一路径 2 秒防抖 + 单飞去重，避免手快连点触发网盘限流；
 * - 服务未就绪、Token 缺失或请求失败时返回 failure，由调用方记录日志并降级原 WebDAV 刷新。
 */
class OpenListDirectoryCacheBypass(
    private val isServiceReady: () -> Boolean,
    private val cachedTokenProvider: suspend () -> String?,
    private val tokenRefresher: suspend (failedToken: String) -> Result<String>,
    private val refreshCall: suspend (token: String, fsPath: String) -> Result<Unit>,
    private val nowMs: () -> Long = { System.currentTimeMillis() },
    private val debounceMs: Long = OpenListDirectoryRefreshPolicy.DEBOUNCE_WINDOW_MS,
    private val onLog: (String) -> Unit = {}
) {
    private val stateMutex = Mutex()
    private val lastAttemptAt = HashMap<String, Long>()
    private val inFlight = HashMap<String, CompletableDeferred<Result<Unit>>>()

    suspend fun refresh(sourceBaseUrl: String?, remotePath: String): Result<Unit> {
        if (!OpenListBootstrapPolicy.isLocalOpenListUrl(sourceBaseUrl)) {
            return Result.success(Unit)
        }
        val fsPath = OpenListDirectoryRefreshPolicy.toOpenListFsPath(remotePath)
        val ready = runCatching { isServiceReady() }.getOrDefault(false)
        if (!ready) {
            onLog("skip /api/fs/list refresh=true path=$fsPath: local OpenList not ready")
            return Result.failure(IllegalStateException("本地 OpenList 服务未就绪"))
        }
        val now = nowMs()
        var owner: CompletableDeferred<Result<Unit>>? = null
        var joined: CompletableDeferred<Result<Unit>>? = null
        stateMutex.withLock {
            val existing = inFlight[fsPath]
            if (existing != null) {
                joined = existing
                return@withLock
            }
            val last = lastAttemptAt[fsPath]
            if (last != null && now >= last && now - last < debounceMs) {
                onLog("debounced /api/fs/list refresh=true path=$fsPath")
                return@withLock
            }
            val deferred = CompletableDeferred<Result<Unit>>()
            inFlight[fsPath] = deferred
            lastAttemptAt[fsPath] = now
            owner = deferred
        }
        joined?.let { return it.await() }
        val deferred = owner ?: return Result.success(Unit)

        var result: Result<Unit> = Result.success(Unit)
        try {
            result = executeRefresh(fsPath)
        } catch (c: CancellationException) {
            result = Result.failure(c)
            throw c
        } catch (t: Throwable) {
            result = Result.failure(t)
        } finally {
            stateMutex.withLock {
                inFlight.remove(fsPath)
                if (lastAttemptAt.size > 32) {
                    val cutoff = nowMs() - debounceMs
                    val it = lastAttemptAt.entries.iterator()
                    while (it.hasNext()) {
                        if (it.next().value < cutoff) it.remove()
                    }
                }
            }
            if (!deferred.isCompleted) deferred.complete(result)
        }
        return result
    }

    private suspend fun executeRefresh(fsPath: String): Result<Unit> {
        val token = cachedTokenProvider()?.takeIf { it.isNotBlank() }
            ?: return Result.failure(IllegalStateException("缺少已缓存的 OpenList 管理员 Token"))
        val first = try {
            refreshCall(token, fsPath)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
        if (first.isSuccess) {
            onLog("POST /api/fs/list refresh=true ok path=$fsPath")
            return first
        }
        val err = first.exceptionOrNull()
        if (!OpenListDirectoryRefreshPolicy.isTokenInvalidError(err)) {
            onLog("POST /api/fs/list refresh=true failed path=$fsPath: ${err?.message ?: "unknown"}")
            return first
        }
        onLog("POST /api/fs/list refresh=true token invalid, refreshing once path=$fsPath")
        val refreshedToken = try {
            tokenRefresher(token).getOrNull()
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            null
        }?.takeIf { it.isNotBlank() } ?: return first
        val retry = try {
            refreshCall(refreshedToken, fsPath)
        } catch (c: CancellationException) {
            throw c
        } catch (t: Throwable) {
            Result.failure(t)
        }
        if (retry.isSuccess) {
            onLog("POST /api/fs/list refresh=true ok after token retry path=$fsPath")
        } else {
            onLog("POST /api/fs/list refresh=true retry failed path=$fsPath: ${retry.exceptionOrNull()?.message ?: "unknown"}")
        }
        return retry
    }
}
