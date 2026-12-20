package com.xunting.sync

import com.xunting.data.db.CloudSourceEntity
import java.net.URI
import java.util.UUID

data class OpenListCredentialCandidate(
    val username: String,
    val password: String
)

data class OpenListBootstrapPlan(
    val candidates: List<OpenListCredentialCandidate>,
    val canAutoProvisionAdminPassword: Boolean,
    val shouldSeedDefaultSource: Boolean,
    val localSourceId: Long?
)

data class OpenListSourceBinding(
    val existingId: Long?,
    val source: CloudSourceEntity,
    val isNew: Boolean
)

/**
 * 本机 OpenList 零配置初始化纯策略（JVM 可单测）：
 * - 全新安装（OpenList 数据目录首次为空 / 初始化未完成标记）允许自动生成并 `admin set` 托管密码；
 * - 已有 OpenList 配置/数据时优先复用已有 WebDAV 凭据与托管口令，绝不覆盖用户已配好的密码和挂载；
 * - 自动确保本地数据库绑定默认 `http://127.0.0.1:5244/dav` 网盘源及管理员凭据，且不覆盖已有本地源 baseUrl/name/id。
 */
object OpenListBootstrapPolicy {
    const val DEFAULT_LOCAL_WEBDAV_URL = "http://127.0.0.1:5244/dav"
    const val DEFAULT_ADMIN_USERNAME = "admin"
    const val DEFAULT_SOURCE_NAME = "本机 OpenList"
    const val ADMIN_SET_MAX_ATTEMPTS = 2
    const val ADMIN_SET_SETTLE_DELAY_MS = 500L
    const val ADMIN_SET_RETRY_DELAY_MS = 400L
    const val LOGIN_RETRY_ATTEMPTS = 3
    const val LOGIN_RETRY_DELAY_MS = 350L
    const val RATE_LIMIT_MESSAGE = "OpenList 认证尝试过于频繁已触发限流（HTTP 429），请点击上方「一键重启」恢复"

    enum class ProvisioningStep {
        WAIT_SERVER_READY,
        INIT_SETUP_OR_ADMIN_SET,
        RESTART_PROCESS,
        VERIFY_LOGIN,
        VERIFY_WEBDAV,
        PERSIST_LOCAL_SOURCE
    }

    /** 全新空目录首次初始化必须严格串行的步骤顺序（纯策略，便于单测断言） */
    fun freshProvisioningSequence(): List<ProvisioningStep> = listOf(
        ProvisioningStep.WAIT_SERVER_READY,
        ProvisioningStep.INIT_SETUP_OR_ADMIN_SET,
        ProvisioningStep.RESTART_PROCESS,
        ProvisioningStep.VERIFY_LOGIN,
        ProvisioningStep.VERIFY_WEBDAV,
        ProvisioningStep.PERSIST_LOCAL_SOURCE
    )

    fun hasNonEmptyCredentials(username: String?, password: String?): Boolean =
        !username.isNullOrBlank() && !password.isNullOrBlank()

    /** 本机 OpenList 源只有在账号密码完整时才允许发 HTTP 请求，避免空凭据撞认证限流 */
    fun isSourceCredentialReady(source: CloudSourceEntity?): Boolean {
        if (source == null) return false
        if (!isLocalOpenListUrl(source.baseUrl)) return true
        return hasNonEmptyCredentials(source.username, source.password)
    }

    fun isRateLimitError(err: Throwable?): Boolean {
        if (err == null) return false
        if (err is OpenListApiException && err.httpCode == 429) return true
        val msg = err.message.orEmpty()
        return msg.contains("HTTP 429") ||
            msg.contains("Too many unsuccessful", ignoreCase = true) ||
            msg.contains("认证尝试过于频繁")
    }

    /** WebDAV PROPFIND Depth:0 探活成功状态（OpenList 返回 207 Multi-Status，空认证/错密码返回 401） */
    fun isWebDavProbeAccepted(httpCode: Int): Boolean = httpCode in 200..299

    /**
     * 校验 OpenList CLI `admin set` 真实成功：
     * 空库执行时退出码仍为 0 且 stdout 仅含 INFO 日志，真正的成功输出是
     * "admin user has been updated:"，因此必须同时校验该标记与无 failed 错误。
     */
    fun isAdminSetOutputSuccessful(exitCode: Int, output: String): Boolean =
        exitCode == 0 &&
            output.contains("admin user has been updated", ignoreCase = true) &&
            !output.contains("failed", ignoreCase = true)

    fun generateManagedPassword(): String =
        "xt_" + UUID.randomUUID().toString().replace("-", "").take(12)

    fun normalizeAdminUsername(raw: String?): String =
        raw?.trim()?.takeIf { it.isNotBlank() } ?: DEFAULT_ADMIN_USERNAME

    fun isLocalOpenListUrl(baseUrl: String?): Boolean {
        val raw = baseUrl?.trim().orEmpty()
        if (raw.isEmpty()) return false
        val uri = runCatching { URI(raw) }.getOrNull() ?: return false
        val host = (uri.host ?: "").lowercase()
        val port = uri.port
        return (host == "127.0.0.1" || host == "localhost") && (port == 5244 || port == -1)
    }

    /** 找当前绑定的本机 OpenList 源；旧数据若 baseUrl 为空也按待补全本地源处理，避免覆盖外部源 */
    fun findLocalSource(existingSources: List<CloudSourceEntity>): CloudSourceEntity? =
        existingSources.firstOrNull { source ->
            val url = source.baseUrl.trim()
            url.isBlank() || isLocalOpenListUrl(url)
        }

    fun buildPlan(
        existingSources: List<CloudSourceEntity>,
        storedAdminPassword: String?,
        bootstrapPending: Boolean,
        freshOpenListDataDir: Boolean
    ): OpenListBootstrapPlan {
        val local = findLocalSource(existingSources)
        val candidates = LinkedHashSet<OpenListCredentialCandidate>()
        val localPassword = local?.password?.trim().orEmpty()
        if (localPassword.isNotEmpty()) {
            candidates.add(
                OpenListCredentialCandidate(
                    username = normalizeAdminUsername(local?.username),
                    password = localPassword
                )
            )
        }
        val storedPassword = storedAdminPassword?.trim().orEmpty()
        if (storedPassword.isNotEmpty()) {
            candidates.add(
                OpenListCredentialCandidate(
                    username = DEFAULT_ADMIN_USERNAME,
                    password = storedPassword
                )
            )
        }
        return OpenListBootstrapPlan(
            candidates = candidates.toList(),
            canAutoProvisionAdminPassword = bootstrapPending || freshOpenListDataDir,
            shouldSeedDefaultSource = existingSources.isEmpty(),
            localSourceId = local?.id?.takeIf { it > 0L }
        )
    }

    /** 已有托管密码保持不变；仅空白时生成新密码，避免覆盖旧用户已配置凭据 */
    fun resolveManagedAdminPassword(existingPassword: String?, generate: () -> String): String {
        val existing = existingPassword?.trim().orEmpty()
        if (existing.isNotEmpty()) return existing
        return generate().trim()
    }

    fun planLocalSourceBinding(
        existingSources: List<CloudSourceEntity>,
        username: String,
        password: String
    ): OpenListSourceBinding {
        val existing = findLocalSource(existingSources)
        val cleanUsername = normalizeAdminUsername(username)
        if (existing != null) {
            val cleanBaseUrl = existing.baseUrl.trim().ifBlank { DEFAULT_LOCAL_WEBDAV_URL }
            return OpenListSourceBinding(
                existingId = existing.id.takeIf { it > 0L },
                source = existing.copy(
                    type = existing.type.trim().ifBlank { "WEBDAV" },
                    name = existing.name.trim().ifBlank { DEFAULT_SOURCE_NAME },
                    baseUrl = cleanBaseUrl,
                    username = cleanUsername,
                    password = password,
                    enabled = 1
                ),
                isNew = false
            )
        }
        return OpenListSourceBinding(
            existingId = null,
            source = CloudSourceEntity(
                type = "WEBDAV",
                name = DEFAULT_SOURCE_NAME,
                baseUrl = DEFAULT_LOCAL_WEBDAV_URL,
                username = cleanUsername,
                password = password,
                enabled = 1
            ),
            isNew = true
        )
    }
}
