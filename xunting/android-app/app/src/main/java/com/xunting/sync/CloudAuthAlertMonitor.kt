package com.xunting.sync

import androidx.media3.datasource.HttpDataSource
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 网盘凭证失效告警项（用于设置页/首页提示用户重新登录网盘）
 */
data class CloudAuthAlertItem(
    val providerKey: String,   // "quark" | "baidu" | 规范化 mountPath
    val providerLabel: String, // "夸克网盘" | "百度网盘" | mountPath
    val mountPath: String,     // "/quark" | "/baidu" | ...
    val reason: String         // 精简原因，截断 <= 48 字符
)

/**
 * 统一错误分类器：从播放/下载/WEBDAV 异常与 OpenList 存储状态中精准识别 "凭证失效"，
 * 严防断网、超时、临时 403 签名过期等瞬时故障误报。
 */
object CloudAuthErrorClassifier {

    /** 鉴权失效 HTTP 状态码（401/403） */
    fun isAuthHttpCode(code: Int?): Boolean = code == 401 || code == 403

    /**
     * 从异常链（最多 12 层，防循环）提取 HTTP 状态码：
     * 1. media3 HttpDataSource.InvalidResponseCodeException.responseCode
     * 2. 消息文本中的 "HTTP xxx"
     */
    fun extractHttpStatusCode(throwable: Throwable?): Int? {
        var current = throwable
        val visited = HashSet<Throwable>()
        var depth = 0
        val regex = Regex("HTTP\\s+(\\d{3})")
        while (current != null && depth < 12) {
            if (!visited.add(current)) break
            if (current is HttpDataSource.InvalidResponseCodeException) {
                return current.responseCode
            }
            val msg = current.message
            if (!msg.isNullOrBlank()) {
                val match = regex.find(msg)
                if (match != null) {
                    match.groupValues.getOrNull(1)?.toIntOrNull()?.let { return it }
                }
            }
            current = current.cause
            depth++
        }
        return null
    }

    /** 将 OpenList 存储项规范化为稳定的 providerKey（quark / baidu / mountPath） */
    fun providerKeyForStorage(item: OpenListStorageItem): String {
        val driver = item.driver.trim()
        val mount = item.mountPath.trim()
        if (driver.equals(OpenListLocalApiClient.DRIVER_QUARK, ignoreCase = true) ||
            mount.startsWith("/quark", ignoreCase = true)
        ) {
            return "quark"
        }
        if (driver.equals(OpenListLocalApiClient.DRIVER_BAIDU, ignoreCase = true) ||
            mount.startsWith("/baidu", ignoreCase = true)
        ) {
            return "baidu"
        }
        return mount.ifBlank { driver.lowercase() }
    }

    /** providerKey 对应的展示名称 */
    fun providerLabelForKey(providerKey: String, fallbackMountPath: String = ""): String {
        return when (providerKey.trim().lowercase()) {
            "quark" -> "夸克网盘"
            "baidu" -> "百度网盘"
            else -> fallbackMountPath.trim().ifBlank { providerKey }
        }
    }

    /** 纯瞬时网络故障关键词：命中且不含任何鉴权词时绝不视为凭证失效 */
    private val TRANSIENT_NETWORK_KEYWORDS = listOf(
        "timeout",
        "timed out",
        "connection refused",
        "no such host",
        "network is unreachable",
        "temporary failure",
        "eof",
        "context canceled",
        "reset by peer",
        "broken pipe",
        "i/o timeout"
    )

    /** 凭证/鉴权失效关键词（OpenList 存储 status 文案） */
    private val AUTH_FAILURE_KEYWORDS = listOf(
        "401",
        "403",
        "cookie",
        "token",
        "auth",
        "unauthorized",
        "forbidden",
        "expired",
        "invalid",
        "login",
        "relogin",
        "sign",
        "失效",
        "过期",
        "未登录",
        "认证",
        "授权",
        "refresh_token",
        "access_token",
        "need login"
    )

    /**
     * 判断 OpenList 存储状态是否属于凭证失效：
     * - 已停用 / 空白 / work 均为正常
     * - 纯瞬时网络错误返回 false（防断网误报）
     * - 命中鉴权失效关键词才返回 true，其余保守返回 false
     */
    fun isStorageCredentialFailure(item: OpenListStorageItem): Boolean {
        if (item.disabled) return false
        val rawStatus = item.status.trim()
        if (rawStatus.isBlank() || rawStatus.equals("work", ignoreCase = true)) return false
        val lower = rawStatus.lowercase()
        val authHit = AUTH_FAILURE_KEYWORDS.any { lower.contains(it) }
        val transientHit = TRANSIENT_NETWORK_KEYWORDS.any { lower.contains(it) }
        if (!authHit && transientHit) return false
        return authHit
    }

    /** 清理换行与多余空白，并截断至 maxLen 字符 */
    fun summarizeReason(raw: String, maxLen: Int = 48): String {
        val cleaned = raw.replace(Regex("\\s+"), " ").trim()
        if (maxLen <= 0) return ""
        return if (cleaned.length <= maxLen) cleaned else cleaned.take(maxLen)
    }
}

/**
 * 网盘凭证失效监控状态机：
 * - 播放单次直链 403 仅记录瞬时提示，绝不直接告警
 * - 下载/同步 401/403 重试耗尽后被动核验 OpenList 真实存储状态（带 5 分钟冷却 + Mutex 防并发）
 * - 应用定时低频主动巡检（带 30 分钟冷却），重新登录/状态恢复后自动清零告警
 */
class CloudAuthAlertMonitor(
    private val scope: CoroutineScope,
    private val isOpenListReady: () -> Boolean,
    private val inspectStorages: suspend () -> Result<List<OpenListStorageItem>>,
    private val onAlertsChanged: (List<CloudAuthAlertItem>) -> Unit = {},
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val passiveCooldownMs: Long = DEFAULT_PASSIVE_COOLDOWN_MS,
    private val activeCooldownMs: Long = DEFAULT_ACTIVE_COOLDOWN_MS
) {
    companion object {
        const val DEFAULT_PASSIVE_COOLDOWN_MS = 5 * 60 * 1000L
        const val DEFAULT_ACTIVE_COOLDOWN_MS = 30 * 60 * 1000L
    }

    private val _alerts = MutableStateFlow<List<CloudAuthAlertItem>>(emptyList())
    val alerts: StateFlow<List<CloudAuthAlertItem>> = _alerts.asStateFlow()

    private val probeMutex = Mutex()

    @Volatile
    private var lastPassiveProbeAtMs: Long = -1L

    @Volatile
    private var lastActiveProbeAtMs: Long = -1L

    @Volatile
    private var lastTransientHintAtMs: Long = -1L

    @Volatile
    private var lastTransientHintReason: String = ""

    /**
     * 记录瞬时直链 401/403 提示（例如播放器直链签名过期）。
     * 仅记录最近一次时间戳与原因，绝不置位告警、绝不触发探测。
     */
    fun recordTransientStreamAuthHint(sourcePath: String?, httpCode: Int) {
        if (!CloudAuthErrorClassifier.isAuthHttpCode(httpCode)) return
        lastTransientHintAtMs = clockMs()
        val pathPart = sourcePath?.trim().orEmpty()
        lastTransientHintReason = CloudAuthErrorClassifier.summarizeReason(
            if (pathPart.isEmpty()) "HTTP $httpCode" else "HTTP $httpCode $pathPart"
        )
    }

    /** 下载/同步 401/403 重试耗尽后的非阻塞旁路入口 */
    fun onAuthFailureExhausted(sourcePath: String?, reason: String) {
        scope.launch {
            runCatching { verifyOnAuthFailureExhausted(sourcePath, reason) }
        }
    }

    /**
     * 被动核验：OpenList 就绪且不在 5 分钟冷却期内时探测真实存储状态；
     * 仅当探测成功返回存储列表时核对并更新告警，探测失败不凭空置位。
     */
    suspend fun verifyOnAuthFailureExhausted(sourcePath: String?, reason: String): Boolean {
        if (!isOpenListReady()) return false
        val now = clockMs()
        if (lastPassiveProbeAtMs >= 0L && now - lastPassiveProbeAtMs < passiveCooldownMs) {
            return false
        }
        return probeMutex.withLock {
            val lockedNow = clockMs()
            if (lastPassiveProbeAtMs >= 0L && lockedNow - lastPassiveProbeAtMs < passiveCooldownMs) {
                return@withLock false
            }
            lastPassiveProbeAtMs = lockedNow
            val result = runCatching { inspectStorages() }.getOrElse { Result.failure(it) }
            val storages = result.getOrNull() ?: return@withLock false
            applyStorageSnapshot(storages)
            true
        }
    }

    /** 低频主动巡检非阻塞入口 */
    fun triggerActiveInspectAsync(hasCloudSources: Boolean) {
        if (!hasCloudSources) return
        scope.launch {
            runCatching { maybeActiveInspect(hasCloudSources) }
        }
    }

    /**
     * 低频主动巡检：无网盘源或 OpenList 未就绪直接跳过；
     * 30 分钟冷却期内不重复探测，Mutex 防并发。
     */
    suspend fun maybeActiveInspect(hasCloudSources: Boolean): Boolean {
        if (!hasCloudSources || !isOpenListReady()) return false
        val now = clockMs()
        if (lastActiveProbeAtMs >= 0L && now - lastActiveProbeAtMs < activeCooldownMs) {
            return false
        }
        return probeMutex.withLock {
            val lockedNow = clockMs()
            if (lastActiveProbeAtMs >= 0L && lockedNow - lastActiveProbeAtMs < activeCooldownMs) {
                return@withLock false
            }
            lastActiveProbeAtMs = lockedNow
            val result = runCatching { inspectStorages() }.getOrElse { Result.failure(it) }
            val storages = result.getOrNull() ?: return@withLock false
            applyStorageSnapshot(storages)
            true
        }
    }

    /**
     * 根据 OpenList 存储快照刷新告警：按 providerKey 去重，
     * 稳定排序（夸克在前、百度其次、其余按 mountPath），仅变化时更新并回调。
     */
    @Synchronized
    fun applyStorageSnapshot(storages: List<OpenListStorageItem>) {
        val deduped = LinkedHashMap<String, CloudAuthAlertItem>()
        for (item in storages) {
            if (!CloudAuthErrorClassifier.isStorageCredentialFailure(item)) continue
            val key = CloudAuthErrorClassifier.providerKeyForStorage(item)
            val normalizedKey = key.lowercase()
            if (deduped.containsKey(normalizedKey)) continue
            val mountPath = item.mountPath.trim()
            deduped[normalizedKey] = CloudAuthAlertItem(
                providerKey = key,
                providerLabel = CloudAuthErrorClassifier.providerLabelForKey(key, mountPath),
                mountPath = mountPath,
                reason = CloudAuthErrorClassifier.summarizeReason(item.status)
            )
        }
        val sorted = deduped.values.sortedWith(
            compareBy<CloudAuthAlertItem>(
                { providerRank(it.providerKey) },
                { it.mountPath },
                { it.providerKey }
            )
        )
        if (sorted != _alerts.value) {
            _alerts.value = sorted
            onAlertsChanged(sorted)
        }
    }

    /** 用户重新登录/连接恢复后，立即清除指定 provider 的告警 */
    @Synchronized
    fun clearProviderAlert(providerKey: String) {
        val target = providerKey.trim().lowercase()
        if (target.isEmpty()) return
        val current = _alerts.value
        val remaining = current.filterNot { it.providerKey.lowercase() == target }
        if (remaining.size != current.size) {
            _alerts.value = remaining
            onAlertsChanged(remaining)
        }
    }

    private fun providerRank(providerKey: String): Int {
        return when (providerKey.trim().lowercase()) {
            "quark" -> 0
            "baidu" -> 1
            else -> 2
        }
    }
}
