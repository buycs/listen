package com.xunting.sync

import com.xunting.AppBrandConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
import java.util.Base64
import java.util.concurrent.TimeUnit

@Serializable
data class OpenListStorageItem(
    val id: Long = 0L,
    @SerialName("mount_path") val mountPath: String = "",
    val order: Int = 0,
    val driver: String = "",
    @SerialName("cache_expiration") val cacheExpiration: Int = 30,
    val status: String = "",
    val addition: String = "{}",
    val remark: String = "",
    val disabled: Boolean = false,
    @SerialName("webdav_policy") val webdavPolicy: String = "native_proxy",
    @SerialName("extract_folder") val extractFolder: String = ""
)

@Serializable
data class OpenListStorageUpsertRequest(
    val id: Long? = null,
    @SerialName("mount_path") val mountPath: String,
    val order: Int = 0,
    val driver: String,
    @SerialName("cache_expiration") val cacheExpiration: Int = 30,
    @SerialName("web_proxy") val webProxy: Boolean = false,
    @SerialName("webdav_policy") val webdavPolicy: String = "native_proxy",
    @SerialName("down_proxy_url") val downProxyUrl: String = "",
    @SerialName("order_by") val orderBy: String = "name",
    @SerialName("order_direction") val orderDirection: String = "asc",
    @SerialName("extract_folder") val extractFolder: String = "",
    @SerialName("enable_sign") val enableSign: Boolean = false,
    val remark: String = "",
    val addition: String
)

@Serializable
private data class OpenListLoginRequest(
    val username: String,
    val password: String
)

@Serializable
private data class OpenListLoginData(
    val token: String = ""
)

@Serializable
private data class OpenListStorageListData(
    val content: List<OpenListStorageItem> = emptyList(),
    val total: Int = 0
)

@Serializable
private data class OpenListInitStatusData(
    val initialized: Boolean = false
)

@Serializable
private data class OpenListInitSetupRequest(
    val username: String,
    val password: String,
    @SerialName("site_title") val siteTitle: String = ""
)

@Serializable
private data class OpenListApiResp<T>(
    val code: Int = 0,
    val message: String = "",
    val data: T? = null
)

data class StorageUpsertPlan(
    val isUpdate: Boolean,
    val endpointPath: String,
    val request: OpenListStorageUpsertRequest
)

/** OpenList 本地管理 API 错误（携带 HTTP/业务状态码，便于刷新 Token 后重试与中文提示） */
class OpenListApiException(
    val httpCode: Int,
    message: String
) : Exception(message)

/**
 * 本地 OpenList 管理 API 客户端（严格仅访问本机回环 127.0.0.1:5244）。
 * 负责自动登录获取 Token、查询现有存储以及静默挂载/更新夸克网盘与百度网盘。
 */
class OpenListLocalApiClient(
    private val baseUrl: String = OpenListProcessManager.ADMIN_URL,
    private val okHttpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(6, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(15, TimeUnit.SECONDS)
        .build()
) {
    companion object {
        const val DRIVER_QUARK = "Quark"
        const val DRIVER_BAIDU = "BaiduNetdisk"
        const val DEFAULT_QUARK_MOUNT = "/quark"
        const val DEFAULT_BAIDU_MOUNT = "/baidu"
        const val POLICY_NATIVE_PROXY = "native_proxy"

        private val JSON_MEDIA_TYPE = "application/json; charset=utf-8".toMediaType()
        private val json = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
            explicitNulls = false
        }

        /** 合并多域 CookieManager 返回的 Cookie 头，同名后者覆盖前者，去空值 */
        fun mergeCookieHeaders(vararg rawCookies: String?): String {
            val merged = LinkedHashMap<String, String>()
            rawCookies.forEach { raw ->
                raw.orEmpty().split(';').forEach { part ->
                    val cleanPart = part.trim().removePrefix("Cookie:").trim()
                    val eq = cleanPart.indexOf('=')
                    if (eq <= 0) return@forEach
                    val name = cleanPart.substring(0, eq).trim()
                    val value = cleanPart.substring(eq + 1).trim()
                    if (name.isNotEmpty() && value.isNotEmpty()) {
                        merged[name] = value
                    }
                }
            }
            return merged.entries.joinToString("; ") { "${it.key}=${it.value}" }
        }

        private fun cookieValue(cookie: String?, name: String): String? {
            val target = name.trim().lowercase()
            return mergeCookieHeaders(cookie).split(';')
                .mapNotNull { part ->
                    val eq = part.indexOf('=')
                    if (eq <= 0) null else part.substring(0, eq).trim() to part.substring(eq + 1).trim()
                }
                .firstOrNull { it.first.lowercase() == target }
                ?.second
                ?.takeIf { it.isNotBlank() }
        }

        /** 校验夸克 Cookie 是否同时包含核心登录凭证 __pus 与 __puus */
        fun isValidQuarkCookie(cookie: String?): Boolean {
            if (cookie.isNullOrBlank()) return false
            return cookieValue(cookie, "__pus") != null && cookieValue(cookie, "__puus") != null
        }

        /** 从文本/JSON/URL 片段中提取百度网盘 refresh_token */
        fun extractBaiduRefreshToken(raw: String?): String? {
            if (raw.isNullOrBlank()) return null
            val text = raw.trim()
            // 1. 优先匹配 JSON 字段 "refresh_token":"..."
            val jsonRegex = Regex(""""refresh_token"\s*:\s*"([^"\s]{16,})"""")
            jsonRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it.trim() }
            // 2. 匹配 query/hash 参数 refresh_token=...
            val queryRegex = Regex("""refresh_token=([A-Za-z0-9._\-]{16,})""")
            queryRegex.find(text)?.groupValues?.getOrNull(1)?.let { return it.trim() }
            // 3. 匹配百度标准 refresh_token 格式（常见 122.xxx.xxx...）或用户直接粘贴的纯 token
            val baiduPattern = Regex("""\b12\d\.[A-Za-z0-9_\-]{16,}(?:\.[A-Za-z0-9_\-]+)*\b""")
            baiduPattern.find(text)?.value?.let { return it.trim() }
            // 4. 用户直接粘贴的纯 refresh_token（不带 cookie/JSON 包装）
            if (!text.contains(' ') && !text.contains('\n') && !text.contains('=') &&
                text.length >= 24 && !text.startsWith("http")
            ) {
                return text
            }
            return null
        }

        private fun decodeHashBase64Flexible(hash: String): String? {
            val clean = hash.trim()
            if (clean.isEmpty()) return null
            val padded = clean + "=".repeat((4 - clean.length % 4) % 4)
            val decoders = listOf(
                runCatching { Base64.getUrlDecoder() }.getOrNull(),
                runCatching { Base64.getDecoder() }.getOrNull()
            ).filterNotNull()
            for (decoder in decoders) {
                val decoded = runCatching { String(decoder.decode(padded), Charsets.UTF_8) }.getOrNull()
                if (!decoded.isNullOrBlank() && decoded.contains('{')) return decoded
            }
            return null
        }

        /**
         * 从百度授权回调 URL 中提取 refresh_token：
         * 兼容直接 query/URL 片段以及 OpenList Token 回调页 `/#<base64(json)>` 形式。
         */
        fun extractBaiduRefreshTokenFromUrl(rawUrl: String?): String? {
            if (rawUrl.isNullOrBlank()) return null
            extractBaiduRefreshToken(rawUrl)?.let { return it }
            val fragment = rawUrl.substringAfter('#', "")
            if (fragment.isBlank()) return null
            val decoded = decodeHashBase64Flexible(fragment) ?: return null
            return extractBaiduRefreshToken(decoded)
        }

        /** 提取百度 OAuth 回调 `/#<base64(json)>` 中的错误文案（如 invalid client id 等） */
        fun extractBaiduCallbackError(rawUrlOrHash: String?): String? {
            if (rawUrlOrHash.isNullOrBlank()) return null
            val text = rawUrlOrHash.trim()
            val decoded = if (text.contains('{')) {
                text
            } else {
                val fragment = text.substringAfter('#', text)
                decodeHashBase64Flexible(fragment)
            } ?: return null
            val regex = Regex(""""message_err"\s*:\s*"((?:\\.|[^"\\])*)"""")
            val rawErr = regex.find(decoded)?.groupValues?.getOrNull(1) ?: return null
            return rawErr
                .replace("\\n", " ")
                .replace("\\\"", "\"")
                .replace("\\\\", "\\")
                .trim()
                .takeIf { it.isNotBlank() }
        }

        /** 解析 OpenList Token 工具 /baiduyun/requests 返回的官方百度授权地址 */
        fun parseBaiduOAuthAuthorizeUrl(rawJsonBody: String?): String? =
            BaiduLoginRelayPolicy.parseRequestsRedirectUrl(rawJsonBody)

        /** 从 OpenList API/HTML 响应中提取可读 message，避免把原始 JSON 直接抛给用户 */
        fun extractFriendlyApiMessage(raw: String?): String {
            val text = raw.orEmpty().trim()
            if (text.isEmpty()) return ""
            val parsed = runCatching {
                val obj = json.parseToJsonElement(text).jsonObject
                listOf("message", "text", "error_description", "error", "detail")
                    .firstNotNullOfOrNull { key ->
                        obj[key]?.jsonPrimitive?.contentOrNull?.trim()?.takeIf { it.isNotBlank() }
                    }
            }.getOrNull()
            val base = parsed ?: text.replace(Regex("<[^>]+>"), " ")
            return base.replace(Regex("\\s+"), " ").trim().take(180)
        }

        /**
         * 将 OpenList v4.2.10 管理 API 的 HTTP/业务错误归一为可操作的中文原因。
         * 覆盖：管理员 Token 过期、夸克 Cookie 失效、百度 refresh_token 失效 / 缺 ClientID、
         * 驱动不存在、本地 OpenList 服务未就绪、挂载初始化失败等。
         */
        fun formatOpenListApiError(httpCode: Int, raw: String?, action: String = "操作"): String {
            val message = extractFriendlyApiMessage(raw)
            val lower = "$message ${raw.orEmpty()}".lowercase()
            val clean = message.trim()
            return when {
                httpCode == 429 || lower.contains("too many unsuccessful") ||
                    lower.contains("too many attempts") || lower.contains("认证尝试过于频繁") -> {
                    OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE
                }
                httpCode == 401 || httpCode == 403 ||
                    lower.contains("invalid username or password") ||
                    lower.contains("token is expired") ||
                    lower.contains("invalid token") ||
                    lower.contains("unauthorized") -> {
                    "本地 OpenList 管理员登录失败或令牌已过期，请确认管理员密码后重试"
                }
                lower.contains("empty clientid or clientsecret") -> {
                    "百度网盘驱动缺少刷新参数（ClientID/ClientSecret），请更新登录凭证后重试"
                }
                lower.contains("invalid refresh token") ||
                    lower.contains("failed to refresh token") ||
                    lower.contains("empty token returned") ||
                    (lower.contains("refresh_token") && (lower.contains("invalid") || lower.contains("expired"))) -> {
                    "百度网盘 refresh_token 已失效或格式不正确，请重新登录更新凭证"
                }
                lower.contains("failed get driver new") ||
                    lower.contains("driver not found") ||
                    lower.contains("record not found") -> {
                    "OpenList 未找到对应网盘驱动，请确认内置 OpenList 版本正常"
                }
                lower.contains("driver cannot be changed") -> {
                    "OpenList 不允许修改现有挂载的驱动类型，请先解绑后再重新登录"
                }
                lower.contains("connection refused") ||
                    lower.contains("failed to connect") ||
                    lower.contains("connect timed out") ||
                    lower.contains("timeout") ||
                    lower.contains("network is unreachable") -> {
                    "本地 OpenList 服务未就绪，请等待服务启动完成或点击「重启」后重试"
                }
                (lower.contains("cookie") && (
                    lower.contains("expired") || lower.contains("invalid") ||
                        lower.contains("need login") || lower.contains("401") || lower.contains("403")
                    )) || lower.contains("need login") -> {
                    "夸克网盘 Cookie 已失效或格式不完整，请重新登录更新凭证"
                }
                lower.contains("failed init storage") -> {
                    "网盘挂载初始化失败：${clean.ifBlank { "请重新登录并检查凭证是否有效" }}"
                }
                else -> {
                    val codeText = if (httpCode > 0) "HTTP $httpCode" else "异常"
                    "${action}失败（$codeText）：${clean.ifBlank { "OpenList 服务返回异常，请稍后重试" }}"
                }
            }
        }

        /**
         * 构造夸克网盘挂载/更新计划（纯函数，便于单元测试 create vs update 去重逻辑）
         */
        fun planQuarkUpsert(
            existingStorages: List<OpenListStorageItem>,
            cookie: String,
            defaultMountPath: String = DEFAULT_QUARK_MOUNT
        ): StorageUpsertPlan {
            val cleanCookie = mergeCookieHeaders(cookie)
            val normalizedMount = normalizeMountPath(defaultMountPath)
            val existing = existingStorages.firstOrNull {
                it.driver.equals(DRIVER_QUARK, ignoreCase = true) ||
                    normalizeMountPath(it.mountPath) == normalizedMount
            }
            val additionJson = buildJsonObject {
                put("cookie", cleanCookie)
                put("root_folder_id", "0")
                // OpenList v4.2.10 Quark 驱动 order_by 合法枚举：none/file_type/file_name/updated_at
                put("order_by", "file_name")
                put("order_direction", "asc")
                put("use_transcoding_address", false)
                put("only_list_video_file", false)
            }.toString()

            val req = OpenListStorageUpsertRequest(
                id = existing?.id?.takeIf { it > 0L },
                mountPath = existing?.mountPath?.takeIf { it.isNotBlank() } ?: normalizedMount,
                order = existing?.order ?: 0,
                driver = DRIVER_QUARK,
                cacheExpiration = existing?.cacheExpiration ?: 30,
                webdavPolicy = POLICY_NATIVE_PROXY,
                remark = existing?.remark?.ifBlank { "${AppBrandConfig.APP_DISPLAY_NAME}一键挂载夸克网盘" } ?: "${AppBrandConfig.APP_DISPLAY_NAME}一键挂载夸克网盘",
                addition = additionJson
            )
            val isUpdate = existing != null && existing.id > 0L
            return StorageUpsertPlan(
                isUpdate = isUpdate,
                endpointPath = if (isUpdate) "/api/admin/storage/update" else "/api/admin/storage/create",
                request = req
            )
        }

        /**
         * 构造百度网盘挂载/更新计划（纯函数，便于单元测试 create vs update 去重逻辑）
         */
        fun planBaiduUpsert(
            existingStorages: List<OpenListStorageItem>,
            refreshToken: String,
            defaultMountPath: String = DEFAULT_BAIDU_MOUNT
        ): StorageUpsertPlan {
            val cleanToken = refreshToken.trim()
            val normalizedMount = normalizeMountPath(defaultMountPath)
            val existing = existingStorages.firstOrNull {
                it.driver.equals(DRIVER_BAIDU, ignoreCase = true) ||
                    normalizeMountPath(it.mountPath) == normalizedMount
            }
            val additionJson = buildJsonObject {
                put("refresh_token", cleanToken)
                put("root_folder_path", "/")
                put("order_by", "name")
                put("order_direction", "asc")
                put("download_api", "official")
                // OpenList v4.2.10 BaiduNetdisk Addition 字段
                put("use_online_api", true)
                put("api_url_address", "https://api.oplist.org/baiduyun/renewapi")
                put("client_id", "")
                put("client_secret", "")
                put("custom_crack_ua", "netdisk")
                put("upload_thread", "3")
            }.toString()

            val req = OpenListStorageUpsertRequest(
                id = existing?.id?.takeIf { it > 0L },
                mountPath = existing?.mountPath?.takeIf { it.isNotBlank() } ?: normalizedMount,
                order = existing?.order ?: 0,
                driver = DRIVER_BAIDU,
                cacheExpiration = existing?.cacheExpiration ?: 30,
                webdavPolicy = POLICY_NATIVE_PROXY,
                remark = existing?.remark?.ifBlank { "${AppBrandConfig.APP_DISPLAY_NAME}一键挂载百度网盘" } ?: "${AppBrandConfig.APP_DISPLAY_NAME}一键挂载百度网盘",
                addition = additionJson
            )
            val isUpdate = existing != null && existing.id > 0L
            return StorageUpsertPlan(
                isUpdate = isUpdate,
                endpointPath = if (isUpdate) "/api/admin/storage/update" else "/api/admin/storage/create",
                request = req
            )
        }

        fun serializeUpsertRequest(req: OpenListStorageUpsertRequest): String = json.encodeToString(req)

        fun normalizeMountPath(path: String): String {
            val p = path.trim()
            if (p.isBlank() || p == "/") return "/"
            return "/" + p.trim('/')
        }
    }

    init {
        val host = runCatching { URI(baseUrl).host }.getOrNull()?.lowercase().orEmpty()
        require(host == "127.0.0.1" || host == "localhost") {
            "安全限制：OpenListLocalApiClient 仅允许访问本机回环地址，拒绝 $baseUrl"
        }
    }

    private fun url(path: String): String = "${baseUrl.trimEnd('/')}$path"

    /** 查询 OpenList 是否已创建管理员（v4.2.10 全新空库需先走 /api/public/init/setup） */
    suspend fun initStatus(): Result<Boolean> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url("/api/public/init_status"))
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "查询 OpenList 初始化状态")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<OpenListInitStatusData>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "OpenList 初始化状态数据格式异常")
                }
                if (parsed.code != 200) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(code, formatOpenListApiError(code, raw, "查询 OpenList 初始化状态"))
                }
                parsed.data?.initialized ?: false
            }
        }
    }

    /** v4.2.10 全新空库首次创建管理员（默认权限 0x71FF 含 WebDAV 读取位） */
    suspend fun setupInitialAdmin(username: String, password: String): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            if (!OpenListBootstrapPolicy.hasNonEmptyCredentials(username, password)) {
                error("管理员账号或密码为空，已阻止无效初始化请求")
            }
            val body = json.encodeToString(OpenListInitSetupRequest(username.trim(), password, ""))
                .toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url(url("/api/public/init/setup"))
                .post(body)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "初始化 OpenList 管理员")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "OpenList 初始化返回数据格式异常")
                }
                if (parsed.code != 200) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(code, formatOpenListApiError(code, raw, "初始化 OpenList 管理员"))
                }
            }
        }
    }

    suspend fun login(username: String, password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            if (!OpenListBootstrapPolicy.hasNonEmptyCredentials(username, password)) {
                error("OpenList 管理员账号或密码为空，已阻止无效登录请求")
            }
            val body = json.encodeToString(OpenListLoginRequest(username.trim(), password))
                .toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder().url(url("/api/auth/login")).post(body).build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "登录本地 OpenList")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<OpenListLoginData>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "本地 OpenList 返回数据格式异常，请稍后重试")
                }
                if (parsed.code != 200 || parsed.data?.token.isNullOrBlank()) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(
                        code,
                        formatOpenListApiError(code, raw, "登录本地 OpenList")
                    )
                }
                parsed.data!!.token
            }
        }
    }

    suspend fun listStorages(token: String): Result<List<OpenListStorageItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url("/api/admin/storage/list?page=1&per_page=100"))
                .header("Authorization", token)
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "查询网盘挂载")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<OpenListStorageListData>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "查询网盘挂载失败：OpenList 返回数据格式异常")
                }
                if (parsed.code != 200) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(
                        code,
                        formatOpenListApiError(code, raw, "查询网盘挂载")
                    )
                }
                parsed.data?.content ?: emptyList()
            }
        }
    }

    suspend fun upsertQuarkStorage(
        token: String,
        cookie: String,
        mountPath: String = DEFAULT_QUARK_MOUNT
    ): Result<OpenListStorageItem> = withContext(Dispatchers.IO) {
        runCatching {
            val mergedCookie = mergeCookieHeaders(cookie)
            require(isValidQuarkCookie(mergedCookie)) {
                "未检测到完整的夸克登录 Cookie（需同时包含 __pus 与 __puus）"
            }
            val existing = listStorages(token).getOrThrow()
            val plan = planQuarkUpsert(existing, mergedCookie, mountPath)
            executeUpsert(token, plan)
            val refreshed = listStorages(token).getOrThrow()
            val targetId = plan.request.id
            val matched = if (targetId != null) {
                refreshed.firstOrNull { it.id == targetId }
            } else {
                refreshed.firstOrNull {
                    it.driver.equals(DRIVER_QUARK, ignoreCase = true) &&
                        normalizeMountPath(it.mountPath) == normalizeMountPath(plan.request.mountPath)
                }
            } ?: error("写入后在 OpenList 存储列表中未找到夸克挂载记录，请刷新后重试")
            ensureStorageReady("夸克网盘", matched)
        }
    }

    suspend fun upsertBaiduStorage(
        token: String,
        refreshToken: String,
        mountPath: String = DEFAULT_BAIDU_MOUNT
    ): Result<OpenListStorageItem> = withContext(Dispatchers.IO) {
        runCatching {
            val extracted = extractBaiduRefreshToken(refreshToken)
                ?: error("未能识别有效的百度网盘 refresh_token")
            val existing = listStorages(token).getOrThrow()
            val plan = planBaiduUpsert(existing, extracted, mountPath)
            executeUpsert(token, plan)
            val refreshed = listStorages(token).getOrThrow()
            val targetId = plan.request.id
            val matched = if (targetId != null) {
                refreshed.firstOrNull { it.id == targetId }
            } else {
                refreshed.firstOrNull {
                    it.driver.equals(DRIVER_BAIDU, ignoreCase = true) &&
                        normalizeMountPath(it.mountPath) == normalizeMountPath(plan.request.mountPath)
                }
            } ?: error("写入后在 OpenList 存储列表中未找到百度网盘挂载记录，请刷新后重试")
            ensureStorageReady("百度网盘", matched)
        }
    }

    private fun ensureStorageReady(providerLabel: String, item: OpenListStorageItem): OpenListStorageItem {
        if (item.disabled) {
            error("${providerLabel}挂载处于停用状态，请在「OpenList 与 WebDAV」中启用或解绑后重试")
        }
        val status = item.status.trim()
        if (status.isNotEmpty() && !status.equals("work", ignoreCase = true)) {
            error(formatOpenListApiError(500, status, "${providerLabel}挂载"))
        }
        return item
    }

    suspend fun deleteStorage(token: String, storageId: Long): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url("/api/admin/storage/delete?id=$storageId"))
                .header("Authorization", token)
                .post("".toRequestBody(JSON_MEDIA_TYPE))
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "解绑存储")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "解绑存储失败：OpenList 返回数据格式异常")
                }
                if (parsed.code != 200) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(
                        code,
                        formatOpenListApiError(code, raw, "解绑存储")
                    )
                }
            }
        }
    }

    /**
     * 显式刷新本机 OpenList 目录缓存：POST /api/fs/list，请求体 refresh=true。
     * 复用调用方传入的托管管理员 Token；401/Token 失效由上层串行刷新 Token 后重试一次。
     */
    suspend fun listFsDirectory(
        token: String,
        fsPath: String,
        refresh: Boolean = true
    ): Result<Unit> = withContext(Dispatchers.IO) {
        runCatching {
            val body = OpenListDirectoryRefreshPolicy
                .buildFsListRequestBody(fsPath, refresh = refresh)
                .toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder()
                .url(url(OpenListDirectoryRefreshPolicy.FS_LIST_ENDPOINT))
                .header("Authorization", token)
                .post(body)
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) {
                    throw OpenListApiException(
                        resp.code,
                        formatOpenListApiError(resp.code, raw, "刷新网盘目录")
                    )
                }
                val parsed = runCatching {
                    json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
                }.getOrElse {
                    throw OpenListApiException(resp.code, "刷新网盘目录失败：OpenList 返回数据格式异常")
                }
                if (parsed.code != 200) {
                    val code = parsed.code.takeIf { it > 0 } ?: resp.code
                    throw OpenListApiException(
                        code,
                        formatOpenListApiError(code, raw, "刷新网盘目录")
                    )
                }
            }
        }
    }

    private fun executeUpsert(token: String, plan: StorageUpsertPlan) {
        val action = if (plan.isUpdate) "更新网盘挂载" else "写入网盘挂载"
        val body = serializeUpsertRequest(plan.request).toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url(url(plan.endpointPath))
            .header("Authorization", token)
            .post(body)
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw OpenListApiException(resp.code, formatOpenListApiError(resp.code, raw, action))
            }
            val parsed = runCatching {
                json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
            }.getOrElse {
                throw OpenListApiException(resp.code, "${action}失败：OpenList 返回数据格式异常")
            }
            if (parsed.code != 200) {
                val code = parsed.code.takeIf { it > 0 } ?: resp.code
                throw OpenListApiException(code, formatOpenListApiError(code, raw, action))
            }
        }
    }
}
