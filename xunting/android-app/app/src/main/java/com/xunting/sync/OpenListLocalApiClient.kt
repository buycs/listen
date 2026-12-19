package com.xunting.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import java.net.URI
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

        /** 校验夸克 Cookie 是否包含核心登录凭证字段 */
        fun isValidQuarkCookie(cookie: String?): Boolean {
            if (cookie.isNullOrBlank()) return false
            return cookie.contains("__pus=") || cookie.contains("__puus=")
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
            if (!text.contains(' ') && !text.contains('\n') && text.length >= 24 && !text.startsWith("http")) {
                return text
            }
            return null
        }

        /**
         * 构造夸克网盘挂载/更新计划（纯函数，便于单元测试 create vs update 去重逻辑）
         */
        fun planQuarkUpsert(
            existingStorages: List<OpenListStorageItem>,
            cookie: String,
            defaultMountPath: String = DEFAULT_QUARK_MOUNT
        ): StorageUpsertPlan {
            val cleanCookie = cookie.trim()
            val normalizedMount = normalizeMountPath(defaultMountPath)
            val existing = existingStorages.firstOrNull {
                it.driver.equals(DRIVER_QUARK, ignoreCase = true) ||
                    normalizeMountPath(it.mountPath) == normalizedMount
            }
            val additionJson = buildJsonObject {
                put("cookie", cleanCookie)
                put("root_folder_id", "0")
                put("order_by", "name")
                put("order_direction", "asc")
            }.toString()

            val req = OpenListStorageUpsertRequest(
                id = existing?.id?.takeIf { it > 0L },
                mountPath = existing?.mountPath?.takeIf { it.isNotBlank() } ?: normalizedMount,
                order = existing?.order ?: 0,
                driver = DRIVER_QUARK,
                cacheExpiration = existing?.cacheExpiration ?: 30,
                webdavPolicy = POLICY_NATIVE_PROXY,
                remark = existing?.remark?.ifBlank { "熏听机一键挂载夸克网盘" } ?: "熏听机一键挂载夸克网盘",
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
                put("client_id", "")
                put("client_secret", "")
                put("crack_ua", "netdisk;P2SP;3.0.10.22")
            }.toString()

            val req = OpenListStorageUpsertRequest(
                id = existing?.id?.takeIf { it > 0L },
                mountPath = existing?.mountPath?.takeIf { it.isNotBlank() } ?: normalizedMount,
                order = existing?.order ?: 0,
                driver = DRIVER_BAIDU,
                cacheExpiration = existing?.cacheExpiration ?: 30,
                webdavPolicy = POLICY_NATIVE_PROXY,
                remark = existing?.remark?.ifBlank { "熏听机一键挂载百度网盘" } ?: "熏听机一键挂载百度网盘",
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

    suspend fun login(username: String, password: String): Result<String> = withContext(Dispatchers.IO) {
        runCatching {
            val body = json.encodeToString(OpenListLoginRequest(username.trim(), password))
                .toRequestBody(JSON_MEDIA_TYPE)
            val req = Request.Builder().url(url("/api/auth/login")).post(body).build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $raw")
                val parsed = json.decodeFromString<OpenListApiResp<OpenListLoginData>>(raw)
                if (parsed.code != 200 || parsed.data?.token.isNullOrBlank()) {
                    error(parsed.message.ifBlank { "OpenList 登录失败 (code=${parsed.code})" })
                }
                parsed.data!!.token
            }
        }
    }

    suspend fun listStorages(token: String): Result<List<OpenListStorageItem>> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(url("/api/admin/storage/list"))
                .header("Authorization", token)
                .get()
                .build()
            okHttpClient.newCall(req).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $raw")
                val parsed = json.decodeFromString<OpenListApiResp<OpenListStorageListData>>(raw)
                if (parsed.code != 200) {
                    error(parsed.message.ifBlank { "查询挂载列表失败 (code=${parsed.code})" })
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
            require(isValidQuarkCookie(cookie)) { "未检测到完整的夸克登录 Cookie（缺少 __pus/__puus）" }
            val existing = listStorages(token).getOrThrow()
            val plan = planQuarkUpsert(existing, cookie, mountPath)
            executeUpsert(token, plan)
            val refreshed = listStorages(token).getOrThrow()
            refreshed.firstOrNull { it.driver.equals(DRIVER_QUARK, ignoreCase = true) }
                ?: OpenListStorageItem(mountPath = plan.request.mountPath, driver = DRIVER_QUARK, status = "work")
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
            refreshed.firstOrNull { it.driver.equals(DRIVER_BAIDU, ignoreCase = true) }
                ?: OpenListStorageItem(mountPath = plan.request.mountPath, driver = DRIVER_BAIDU, status = "work")
        }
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
                if (!resp.isSuccessful) error("HTTP ${resp.code}: $raw")
                val parsed = json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
                if (parsed.code != 200) {
                    error(parsed.message.ifBlank { "解绑存储失败 (code=${parsed.code})" })
                }
            }
        }
    }

    private fun executeUpsert(token: String, plan: StorageUpsertPlan) {
        val body = serializeUpsertRequest(plan.request).toRequestBody(JSON_MEDIA_TYPE)
        val req = Request.Builder()
            .url(url(plan.endpointPath))
            .header("Authorization", token)
            .post(body)
            .build()
        okHttpClient.newCall(req).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) error("HTTP ${resp.code}: $raw")
            val parsed = json.decodeFromString<OpenListApiResp<JsonObject>>(raw)
            if (parsed.code != 200) {
                error(parsed.message.ifBlank { "写入网盘挂载失败 (code=${parsed.code})" })
            }
        }
    }
}
