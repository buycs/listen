package com.xunting.remote

import android.Manifest
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.os.Environment
import android.util.Log
import androidx.core.content.ContextCompat
import com.xunting.AppBrandConfig
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.media.PlaybackHub
import io.ktor.http.ContentType
import io.ktor.http.HttpHeaders
import io.ktor.http.HttpStatusCode
import io.ktor.server.application.call
import io.ktor.server.cio.CIO
import io.ktor.server.engine.ApplicationEngine
import io.ktor.server.engine.embeddedServer
import io.ktor.server.request.receiveChannel
import io.ktor.server.request.receiveText
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
import io.ktor.server.routing.options
import io.ktor.server.routing.post
import io.ktor.server.routing.routing
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.net.URI

data class LocalWebState(
    val running: Boolean = false,
    val url: String = "",
    val error: String? = null
)

@Serializable
internal data class LocalServerInfoDto(
    val mode: String = "LOCAL_FALLBACK",
    val deviceId: String,
    val pinRequired: Boolean,
    val lanUrl: String = "",
    val publicWebUrl: String = "",
    val remoteUrl: String = "",
    val mqttMode: String = MqttNodePool.MODE_POOL,
    val pairingRevision: String = ""
)

@Serializable
internal data class LocalPairingRequestDto(
    val pin: String = ""
)

@Serializable
internal data class LocalPairingResponseDto(
    val ok: Boolean,
    val pairingUrl: String = "",
    val remoteUrl: String = "",
    val lanUrl: String = "",
    val pairingRevision: String = "",
    val error: String? = null
)

@Serializable
internal data class LocalMkdirRequestDto(
    val parentDir: String = "",
    val name: String = ""
)

@Serializable
internal data class LocalMkdirResponseDto(
    val ok: Boolean,
    val path: String = "",
    val alreadyExists: Boolean = false,
    val error: String? = null
)

@Serializable
internal data class LocalUploadResponseDto(
    val ok: Boolean,
    val status: String = "",
    val path: String = "",
    val fileName: String = "",
    val size: Long = 0L,
    val message: String? = null,
    val error: String? = null
)

@Serializable
internal data class LocalApiErrorDto(
    val ok: Boolean = false,
    val error: String
)

private data class SseMessage(val event: String, val data: String)

/**
 * 规格书 6.4 可开关/可隐藏的 Ktor CIO 局域网直连服务（默认端口 8080）：
 * - 直接从 assets/web/ 提供与 Cloudflare Pages 完全一致的静态 PWA 资源（全离线零 CDN 依赖）
 * - POST /api/cmd 与 MQTT 共用同一套 RemoteCommandRouter JSON 协议
 * - GET /api/events 通过 SSE 实时推送 online / status / schedules 事件
 */
class LocalFallbackServer(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prefs: XuntingPreferences,
    private val telemetryBuilder: DeviceTelemetryBuilder,
    private val commandRouter: RemoteCommandRouter,
    private val onLocalFileIndexed: suspend (rootDir: File, file: File) -> Unit = { _, _ -> },
    private val onLocalDirectoryIndexed: suspend (rootDir: File, relativeDirPath: String) -> Unit = { _, _ -> }
) {
    companion object {
        private const val TAG = "LocalFallbackServer"
        const val DEFAULT_PORT = 8080

        private val protocolJson = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        private fun originOf(rawUrl: String?): String? {
            val clean = rawUrl?.trim().orEmpty()
            if (clean.isEmpty()) return null
            return runCatching {
                val uri = URI(clean)
                val scheme = uri.scheme?.lowercase().orEmpty()
                val host = uri.host?.lowercase().orEmpty()
                if (scheme.isEmpty() || host.isEmpty()) return null
                val port = if (uri.port > 0) ":${uri.port}" else ""
                "$scheme://$host$port"
            }.getOrNull()
        }

        /**
         * 跨域白名单：允许新默认公网页、历史默认公网页（兼容升级过渡）以及用户自定义公网页 Origin
         * 访问局域网探活/切换接口；其他未知 Origin 一律不下发 CORS 头。
         */
        internal fun resolveAllowedCorsOrigin(
            requestOrigin: String?,
            configuredPublicWebUrl: String?,
            brandDefault: String = AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL
        ): String? {
            val origin = requestOrigin?.trim()?.trimEnd('/')?.lowercase().orEmpty()
            if (origin.isEmpty()) return null
            val allowed = listOf(
                brandDefault,
                AppBrandConfig.LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL,
                configuredPublicWebUrl
            ).mapNotNull { originOf(it) }.toSet()
            return if (allowed.contains(origin)) origin else null
        }

        /**
         * 解析对外使用的遥控页地址（与 App 配对码、状态推送共用同一口径）：
         * - 优先使用用户在设置页手动填写的公网地址；
         * - 未填写时使用内置默认公网地址；
         * - 仅当内置默认也为空（开发期未配置）时才回退当前局域网地址。
         */
        private fun resolveRemoteBaseUrl(
            settings: com.xunting.data.prefs.AppSettings,
            lanUrl: String
        ): String = com.xunting.data.prefs.XuntingPreferences.resolveEffectivePublicWebUrl(
            configured = settings.publicWebBaseUrl,
            lanUrl = lanUrl
        )

        /**
         * 构造零敏感字段的 /api/info 响应对象：
         * 严格剥离 pairingUrl、aesKey、pin、私有 EMQX 账密/WSS，仅暴露非敏感基础标识、地址与模式/变更指纹。
         */
        internal fun buildSafeInfo(
            settings: com.xunting.data.prefs.AppSettings,
            deviceId: String,
            lanUrl: String
        ): LocalServerInfoDto {
            val remoteUrl = resolveRemoteBaseUrl(settings, lanUrl)
            val mode = if (settings.mqttMode == MqttNodePool.MODE_PRIVATE) {
                MqttNodePool.MODE_PRIVATE
            } else {
                MqttNodePool.MODE_POOL
            }
            return LocalServerInfoDto(
                deviceId = deviceId,
                pinRequired = settings.pin.isNotBlank(),
                lanUrl = lanUrl,
                publicWebUrl = remoteUrl,
                remoteUrl = remoteUrl,
                mqttMode = mode,
                pairingRevision = com.xunting.data.prefs.XuntingPreferences.computePairingRevision(settings)
            )
        }

        /**
         * 校验 PIN 并返回携带 HTTP 状态码的配对响应结果（供 POST /api/pairing 与 JVM 单测共用）：
         * - 传入 [rateLimiter] 时自动执行连续失败限频冷却（触发后返回 429）。
         */
        internal fun resolvePairingOutcome(
            rawBody: String,
            settings: com.xunting.data.prefs.AppSettings,
            deviceId: String,
            aesKey: String,
            lanUrl: String,
            rateLimiter: PinRateLimiter? = null
        ): Pair<HttpStatusCode, LocalPairingResponseDto> {
            val req = runCatching {
                protocolJson.decodeFromString<LocalPairingRequestDto>(rawBody)
            }.getOrNull()
            val expectedPin = settings.pin.trim()
            val inputPin = req?.pin?.trim().orEmpty()
            if (rateLimiter != null) {
                when (val verdict = rateLimiter.verifyPin(expectedPin, inputPin, allowBlankExpected = false)) {
                    is PinVerifyResult.RateLimited -> {
                        return HttpStatusCode.TooManyRequests to LocalPairingResponseDto(
                            ok = false,
                            error = PinRateLimiter.lockedMessage(verdict.remainingSec)
                        )
                    }
                    is PinVerifyResult.Invalid -> {
                        return HttpStatusCode.Unauthorized to LocalPairingResponseDto(
                            ok = false,
                            error = "PIN_INVALID"
                        )
                    }
                    PinVerifyResult.Allowed -> Unit
                }
            } else if (expectedPin.isEmpty() || inputPin.isEmpty() || inputPin != expectedPin) {
                return HttpStatusCode.Unauthorized to LocalPairingResponseDto(ok = false, error = "PIN_INVALID")
            }
            val mode = if (settings.mqttMode == MqttNodePool.MODE_PRIVATE) {
                MqttNodePool.MODE_PRIVATE
            } else {
                MqttNodePool.MODE_POOL
            }
            val revision = com.xunting.data.prefs.XuntingPreferences.computePairingRevision(settings)
            val privateBroker = if (mode == MqttNodePool.MODE_PRIVATE) {
                com.xunting.data.prefs.XuntingPreferences.validatePrivatePairing(settings)
                    ?: return HttpStatusCode.OK to LocalPairingResponseDto(
                        ok = false,
                        pairingRevision = revision,
                        error = "私有模式未配置有效 WSS 地址"
                    )
            } else null
            val remoteUrl = resolveRemoteBaseUrl(settings, lanUrl)
            val pairingPayload = PairingQrPayloadV2(
                v = 2,
                m = mode,
                d = deviceId,
                k = aesKey,
                lan = lanUrl.ifBlank { null },
                pub = remoteUrl.ifBlank { null },
                b = privateBroker,
                pin = expectedPin
            )
            val pairingUrl = PairingLinkCodec.encodeToUrl(pairingPayload, remoteUrl)
            return HttpStatusCode.OK to LocalPairingResponseDto(
                ok = true,
                pairingUrl = pairingUrl,
                remoteUrl = remoteUrl,
                lanUrl = lanUrl,
                pairingRevision = revision
            )
        }

        /**
         * 校验 PIN 后签发完整配对链接（兼容既有调用方与 JVM 单测）。
         */
        internal fun resolvePairingResponse(
            rawBody: String,
            settings: com.xunting.data.prefs.AppSettings,
            deviceId: String,
            aesKey: String,
            lanUrl: String
        ): Pair<Boolean, LocalPairingResponseDto> {
            val (status, resp) = resolvePairingOutcome(
                rawBody = rawBody,
                settings = settings,
                deviceId = deviceId,
                aesKey = aesKey,
                lanUrl = lanUrl,
                rateLimiter = null
            )
            return (status == HttpStatusCode.OK) to resp
        }
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val _state = MutableStateFlow(LocalWebState())
    val state: StateFlow<LocalWebState> = _state.asStateFlow()

    private val localFileStore = LocalLanFileStore(
        rootDirProvider = { File(prefs.getSettings().rootDirPath) },
        storageAccessProvider = { hasLocalStorageAccess() },
        onDirectoryCreated = onLocalDirectoryIndexed,
        onFileIndexed = onLocalFileIndexed
    )

    private fun hasLocalStorageAccess(): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
    }

    private suspend fun applyLocalCorsHeaders(call: io.ktor.server.application.ApplicationCall) {
        val origin = call.request.headers[HttpHeaders.Origin]
        val configured = prefs.getSettings().publicWebBaseUrl
        val allowed = resolveAllowedCorsOrigin(origin, configured) ?: return
        call.response.header("Access-Control-Allow-Origin", allowed)
        call.response.header("Vary", "Origin")
        call.response.header("Access-Control-Allow-Methods", "GET, POST, OPTIONS")
        call.response.header("Access-Control-Allow-Headers", "Content-Type, X-Xunting-Pin")
        call.response.header("Access-Control-Max-Age", "600")
    }

    private val pinRateLimiter = PinRateLimiter()

    private suspend fun authorizeLocalWriteApi(call: io.ktor.server.application.ApplicationCall): Boolean {
        val settingsPin = prefs.getSettings().pin
        val providedPin = call.request.headers["X-Xunting-Pin"]
            ?: call.request.queryParameters["pin"]
        return when (val verdict = pinRateLimiter.verifyPin(settingsPin, providedPin, allowBlankExpected = true)) {
            PinVerifyResult.Allowed -> true
            is PinVerifyResult.RateLimited -> {
                call.respondText(
                    json.encodeToString(LocalApiErrorDto(error = PinRateLimiter.lockedMessage(verdict.remainingSec))),
                    ContentType.Application.Json,
                    HttpStatusCode.TooManyRequests
                )
                false
            }
            is PinVerifyResult.Invalid -> {
                call.respondText(
                    json.encodeToString(LocalApiErrorDto(error = "PIN_INVALID")),
                    ContentType.Application.Json,
                    HttpStatusCode.Unauthorized
                )
                false
            }
        }
    }

    private suspend fun respondLocalApiError(
        call: io.ktor.server.application.ApplicationCall,
        httpStatus: Int,
        message: String
    ) {
        call.respondText(
            json.encodeToString(LocalApiErrorDto(error = message)),
            ContentType.Application.Json,
            HttpStatusCode.fromValue(httpStatus)
        )
    }

    private val sseEvents = MutableSharedFlow<SseMessage>(extraBufferCapacity = 32)
    private val pushScheduler = CoalescedPushScheduler(
        scope = scope,
        coalesceWindowMs = 120L,
        onFlush = { doStatus, doSchedules ->
            if (!_state.value.running) return@CoalescedPushScheduler
            if (doStatus) {
                val statusJson = json.encodeToString(telemetryBuilder.buildStatusSnapshot())
                sseEvents.tryEmit(SseMessage("status", statusJson))
            }
            if (doSchedules) {
                val schJson = json.encodeToString(telemetryBuilder.buildScheduleState())
                sseEvents.tryEmit(SseMessage("schedules", schJson))
            }
        }
    )
    private var serverEngine: ApplicationEngine? = null
    private var broadcastJob: Job? = null

    fun observePreferenceAndManageLifecycle() {
        scope.launch(Dispatchers.IO) {
            prefs.settingsFlow.collectLatest { settings ->
                if (settings.localWebEnabled) {
                    startIfNeeded()
                } else {
                    stopIfRunning()
                }
            }
        }
    }

    fun notifyStateChanged(pushSchedules: Boolean) {
        if (!_state.value.running) return
        pushScheduler.request(pushStatus = true, pushSchedules = pushSchedules)
    }

    @Synchronized
    private fun startIfNeeded() {
        if (serverEngine != null) {
            refreshDisplayedUrl()
            return
        }
        try {
            val engine = embeddedServer(CIO, port = DEFAULT_PORT, host = "0.0.0.0") {
                routing {
                    // 非敏感基础信息接口：严禁返回 pairingUrl、AES 密钥、PIN 或私有 Broker 账密
                    get("/api/info") {
                        applyLocalCorsHeaders(call)
                        val rawSettings = prefs.getSettings()
                        val deviceId = rawSettings.deviceId.ifBlank { prefs.ensureDeviceId() }
                        val aesKey = rawSettings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
                            ?: prefs.ensureRemoteAesKey()
                        val settings = rawSettings.copy(deviceId = deviceId, remoteAesKey = aesKey)
                        val lanUrl = _state.value.url.ifBlank {
                            telemetryBuilder.getLocalWifiIpv4()?.let { "http://$it:$DEFAULT_PORT" }.orEmpty()
                        }
                        val payload = json.encodeToString(
                            buildSafeInfo(settings = settings, deviceId = deviceId, lanUrl = lanUrl)
                        )
                        call.respondText(payload, ContentType.Application.Json)
                    }

                    // 受 PIN 鉴权保护的配对信息获取接口：供局域网切回外出模式免二次扫码
                    post("/api/pairing") {
                        applyLocalCorsHeaders(call)
                        val raw = call.receiveText()
                        val rawSettings = prefs.getSettings()
                        val deviceId = rawSettings.deviceId.ifBlank { prefs.ensureDeviceId() }
                        val aesKey = rawSettings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
                            ?: prefs.ensureRemoteAesKey()
                        val settings = rawSettings.copy(deviceId = deviceId, remoteAesKey = aesKey)
                        val lanUrl = _state.value.url.ifBlank {
                            telemetryBuilder.getLocalWifiIpv4()?.let { "http://$it:$DEFAULT_PORT" }.orEmpty()
                        }
                        val (httpStatus, resp) = resolvePairingOutcome(
                            rawBody = raw,
                            settings = settings,
                            deviceId = deviceId,
                            aesKey = aesKey,
                            lanUrl = lanUrl,
                            rateLimiter = pinRateLimiter
                        )
                        call.respondText(
                            json.encodeToString(resp),
                            ContentType.Application.Json,
                            httpStatus
                        )
                    }

                    // 分角色账本统计查询（可选 roleId=ALL/具体角色 ID/UNASSIGNED）
                    get("/api/stats") {
                        applyLocalCorsHeaders(call)
                        val roleId = call.request.queryParameters["roleId"]
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        runCatching { commandRouter.computeStatsForApi(roleId) }
                            .onSuccess { stats ->
                                call.respondText(json.encodeToString(stats), ContentType.Application.Json)
                            }
                            .onFailure { err ->
                                call.respondText(
                                    json.encodeToString(mapOf("error" to (err.message ?: "统计查询失败"))),
                                    ContentType.Application.Json,
                                    HttpStatusCode.BadRequest
                                )
                            }
                    }

                    // 单日账本流水（date=YYYY-MM-DD，可选 roleId 筛选）
                    get("/api/day-logs") {
                        applyLocalCorsHeaders(call)
                        val dateStr = call.request.queryParameters["date"]
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                            ?: java.time.LocalDate.now().toString()
                        val roleId = call.request.queryParameters["roleId"]
                            ?.trim()
                            ?.takeIf { it.isNotEmpty() }
                        runCatching { commandRouter.computeDayLogsForApi(dateStr, roleId) }
                            .onSuccess { records ->
                                call.respondText(json.encodeToString(records), ContentType.Application.Json)
                            }
                            .onFailure { err ->
                                call.respondText(
                                    json.encodeToString(mapOf("error" to (err.message ?: "账本查询失败"))),
                                    ContentType.Application.Json,
                                    HttpStatusCode.BadRequest
                                )
                            }
                    }

                    post("/api/cmd") {
                        applyLocalCorsHeaders(call)
                        val raw = call.receiveText()
                        val resp = commandRouter.handleRawJson(raw)
                        call.respondText(
                            json.encodeToString(resp),
                            ContentType.Application.Json
                        )
                    }

                    get("/api/events") {
                        applyLocalCorsHeaders(call)
                        call.response.header(HttpHeaders.CacheControl, "no-cache")
                        call.response.header(HttpHeaders.Connection, "keep-alive")
                        call.respondTextWriter(contentType = ContentType.Text.EventStream) {
                            // 首次连入立刻下发 online / status / schedules 快照
                            val onlineJson = json.encodeToString(OnlinePayload(online = true))
                            val statusJson = json.encodeToString(telemetryBuilder.buildStatusSnapshot())
                            val schedulesJson = json.encodeToString(telemetryBuilder.buildScheduleState())

                            write("event: online\ndata: $onlineJson\n\n")
                            write("event: status\ndata: $statusJson\n\n")
                            write("event: schedules\ndata: $schedulesJson\n\n")
                            flush()

                            sseEvents.collect { msg ->
                                write("event: ${msg.event}\ndata: ${msg.data}\n\n")
                                flush()
                            }
                        }
                    }

                    // 局域网新建本地目录（仅局域网 HTTP 暴露，不加入 MQTT 指令）
                    post("/api/local/mkdir") {
                        applyLocalCorsHeaders(call)
                        if (!authorizeLocalWriteApi(call)) return@post
                        val raw = call.receiveText()
                        val req = runCatching {
                            json.decodeFromString<LocalMkdirRequestDto>(raw)
                        }.getOrElse {
                            respondLocalApiError(call, 400, "请求格式错误：${it.message ?: "JSON 解析失败"}")
                            return@post
                        }
                        try {
                            val result = localFileStore.createDirectory(req.parentDir, req.name)
                            call.respondText(
                                json.encodeToString(
                                    LocalMkdirResponseDto(
                                        ok = true,
                                        path = result.relativePath,
                                        alreadyExists = result.alreadyExists
                                    )
                                ),
                                ContentType.Application.Json
                            )
                            notifyStateChanged(pushSchedules = false)
                        } catch (e: LocalLanApiException) {
                            respondLocalApiError(call, e.httpStatus, e.message ?: "创建目录失败")
                        } catch (t: Throwable) {
                            Log.w(TAG, "局域网新建目录失败", t)
                            respondLocalApiError(call, 500, "创建目录失败：${t.message ?: "未知错误"}")
                        }
                    }

                    // 局域网流式上传本地音频（原始 octet-stream，不整包缓存内存）
                    post("/api/local/upload") {
                        applyLocalCorsHeaders(call)
                        if (!authorizeLocalWriteApi(call)) return@post
                        val params = call.request.queryParameters
                        val fileSizeRaw = params["fileSize"]?.trim().orEmpty()
                        var fileSizeParam: Long? = null
                        if (fileSizeRaw.isNotEmpty()) {
                            fileSizeParam = fileSizeRaw.toLongOrNull()
                            if (fileSizeParam == null) {
                                respondLocalApiError(call, 400, "fileSize 参数非法")
                                return@post
                            }
                        }
                        val contentLength = call.request.headers[HttpHeaders.ContentLength]
                            ?.trim()
                            ?.toLongOrNull()
                        val declaredSize = fileSizeParam ?: contentLength
                        val channel = call.receiveChannel()
                        try {
                            val result = localFileStore.saveUpload(
                                dirRaw = params["dir"],
                                relativePathRaw = params["relativePath"],
                                filenameRaw = params["filename"],
                                conflictPolicyRaw = params["conflictPolicy"],
                                declaredFileSize = declaredSize,
                                readChunk = { buffer ->
                                    channel.readAvailable(buffer, 0, buffer.size)
                                }
                            )
                            call.respondText(
                                json.encodeToString(
                                    LocalUploadResponseDto(
                                        ok = true,
                                        status = result.status,
                                        path = result.relativePath,
                                        fileName = result.fileName,
                                        size = result.size,
                                        message = result.message
                                    )
                                ),
                                ContentType.Application.Json
                            )
                            if (result.status != "skipped") {
                                notifyStateChanged(pushSchedules = false)
                            }
                        } catch (e: LocalLanApiException) {
                            respondLocalApiError(call, e.httpStatus, e.message ?: "上传失败")
                        } catch (t: Throwable) {
                            Log.w(TAG, "局域网流式上传失败", t)
                            respondLocalApiError(call, 500, "上传失败：${t.message ?: "未知错误"}")
                        }
                    }

                    // 预检请求：仅对白名单 Origin 下发 CORS 头
                    options("/api/{path...}") {
                        applyLocalCorsHeaders(call)
                        call.respondText("", status = HttpStatusCode.NoContent)
                    }

                    get("/") {
                        serveWebAsset(call, "index.html")
                    }

                    get("/{path...}") {
                        val relPath = call.parameters.getAll("path")?.joinToString("/") ?: "index.html"
                        serveWebAsset(call, relPath.ifBlank { "index.html" })
                    }
                }
            }
            engine.start(wait = false)
            serverEngine = engine
            refreshDisplayedUrl()
            startPeriodicSsePush()
            Log.i(TAG, "局域网直连 Ktor CIO 服务已启动: ${_state.value.url}")
        } catch (t: Throwable) {
            Log.e(TAG, "启动局域网直连服务失败", t)
            _state.value = LocalWebState(running = false, error = t.message ?: "端口占用")
        }
    }

    @Synchronized
    private fun stopIfRunning() {
        pushScheduler.cancel()
        broadcastJob?.cancel()
        broadcastJob = null
        val engine = serverEngine
        serverEngine = null
        if (engine != null) {
            runCatching { engine.stop(300, 1000) }
            Log.i(TAG, "局域网直连 Ktor CIO 服务已关闭")
        }
        _state.value = LocalWebState(running = false)
    }

    private fun startPeriodicSsePush() {
        broadcastJob?.cancel()
        broadcastJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                val interval = if (PlaybackHub.state.value.playing) 1_500L else 10_000L
                delay(interval)
                if (_state.value.running) {
                    val statusJson = json.encodeToString(telemetryBuilder.buildStatusSnapshot())
                    sseEvents.tryEmit(SseMessage("status", statusJson))
                }
            }
        }
    }

    /** 网络环境变化或应用回到前台时，按最新真实局域网 IP 刷新展示地址。 */
    fun refreshLanUrl() {
        if (serverEngine != null) {
            refreshDisplayedUrl()
        }
    }

    private fun refreshDisplayedUrl() {
        val ip = telemetryBuilder.getLocalWifiIpv4()
        val url = if (!ip.isNullOrBlank()) "http://$ip:$DEFAULT_PORT" else ""
        _state.value = LocalWebState(running = true, url = url)
    }

    private suspend fun serveWebAsset(call: io.ktor.server.application.ApplicationCall, rawPath: String) {
        val clean = rawPath.trimStart('/')
        if (clean.contains("..")) {
            call.respondText("Forbidden", status = HttpStatusCode.Forbidden)
            return
        }
        val bytes = runCatching {
            context.assets.open("web/$clean").use { it.readBytes() }
        }.getOrNull()

        if (bytes == null) {
            call.respondText("Not Found: $clean", status = HttpStatusCode.NotFound)
            return
        }

        val ext = clean.substringAfterLast('.', "").lowercase()
        val contentType = when (ext) {
            "html" -> ContentType.Text.Html
            "js" -> ContentType.Application.JavaScript
            "css" -> ContentType.Text.CSS
            "json" -> ContentType.Application.Json
            "svg" -> ContentType.Image.SVG
            "png" -> ContentType.Image.PNG
            "ico" -> ContentType("image", "x-icon")
            else -> ContentType.Application.OctetStream
        }
        // 非 vendor 业务资源禁用浏览器强缓存，避免升级 APK 后手机端沿用旧版 JS/CSS
        if (!clean.startsWith("js/vendor/")) {
            call.response.header(HttpHeaders.CacheControl, "no-cache, no-store, must-revalidate")
            call.response.header(HttpHeaders.Pragma, "no-cache")
        }
        call.respondBytes(bytes, contentType)
    }
}
