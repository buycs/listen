package com.xunting.remote

import android.content.Context
import android.util.Log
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
import io.ktor.server.request.receiveText
import io.ktor.server.response.cacheControl
import io.ktor.server.response.header
import io.ktor.server.response.respondBytes
import io.ktor.server.response.respondText
import io.ktor.server.response.respondTextWriter
import io.ktor.server.routing.get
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
    val remoteUrl: String = ""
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
    val error: String? = null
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
    private val commandRouter: RemoteCommandRouter
) {
    companion object {
        private const val TAG = "LocalFallbackServer"
        const val DEFAULT_PORT = 8080

        private val protocolJson = Json {
            encodeDefaults = true
            ignoreUnknownKeys = true
        }

        /**
         * 解析对外使用的遥控页地址：
         * - 优先使用已配置的公网地址；
         * - 未配置公网地址时回退当前局域网地址；
         * - 两者均未就绪时返回空串，绝不拼出无效示例域名。
         */
        private fun resolveRemoteBaseUrl(
            settings: com.xunting.data.prefs.AppSettings,
            lanUrl: String
        ): String {
            val configured = settings.publicWebBaseUrl.trim().trimEnd('/')
            val brandDefault = AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL.trim().trimEnd('/')
            val publicUrl = configured.ifBlank { brandDefault }
            if (publicUrl.isNotBlank()) return publicUrl
            return lanUrl.trim().trimEnd('/')
        }

        /**
         * 构造零敏感字段的 /api/info 响应对象：
         * 严格剥离 pairingUrl、aesKey、pin、私有 EMQX 账密，仅暴露非敏感基础标识与地址。
         */
        internal fun buildSafeInfo(
            settings: com.xunting.data.prefs.AppSettings,
            deviceId: String,
            lanUrl: String
        ): LocalServerInfoDto {
            val remoteUrl = resolveRemoteBaseUrl(settings, lanUrl)
            return LocalServerInfoDto(
                deviceId = deviceId,
                pinRequired = settings.pin.isNotBlank(),
                lanUrl = lanUrl,
                publicWebUrl = remoteUrl,
                remoteUrl = remoteUrl
            )
        }

        /**
         * 校验 PIN 后签发完整配对链接（供 POST /api/pairing 路由与 JVM 单测共用）：
         * - PIN 缺失或不匹配时拒绝签发，返回 Pair(false, LocalPairingResponseDto(ok=false, error="PIN_INVALID"))；
         * - 校验通过时返回包含 #cfg= 的完整 pairingUrl。
         */
        internal fun resolvePairingResponse(
            rawBody: String,
            settings: com.xunting.data.prefs.AppSettings,
            deviceId: String,
            aesKey: String,
            lanUrl: String
        ): Pair<Boolean, LocalPairingResponseDto> {
            val req = runCatching {
                protocolJson.decodeFromString<LocalPairingRequestDto>(rawBody)
            }.getOrNull()
            val expectedPin = settings.pin.trim()
            val inputPin = req?.pin?.trim().orEmpty()
            if (expectedPin.isEmpty() || inputPin.isEmpty() || inputPin != expectedPin) {
                return false to LocalPairingResponseDto(ok = false, error = "PIN_INVALID")
            }
            val privateBroker = if (settings.mqttMode == MqttNodePool.MODE_PRIVATE) {
                PairingLinkCodec.parsePrivateBrokerFromWss(
                    settings.mqttWssUrl,
                    settings.mqttUsername,
                    settings.mqttPassword
                )
            } else null
            val remoteUrl = resolveRemoteBaseUrl(settings, lanUrl)
            val pairingPayload = PairingQrPayloadV2(
                v = 2,
                m = settings.mqttMode,
                d = deviceId,
                k = aesKey,
                lan = lanUrl.ifBlank { null },
                pub = remoteUrl.ifBlank { null },
                b = privateBroker,
                pin = expectedPin
            )
            val pairingUrl = PairingLinkCodec.encodeToUrl(pairingPayload, remoteUrl)
            return true to LocalPairingResponseDto(
                ok = true,
                pairingUrl = pairingUrl,
                remoteUrl = remoteUrl,
                lanUrl = lanUrl
            )
        }
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val _state = MutableStateFlow(LocalWebState())
    val state: StateFlow<LocalWebState> = _state.asStateFlow()

    private val sseEvents = MutableSharedFlow<SseMessage>(extraBufferCapacity = 32)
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
        scope.launch(Dispatchers.IO) {
            val statusJson = json.encodeToString(telemetryBuilder.buildStatusSnapshot())
            sseEvents.tryEmit(SseMessage("status", statusJson))
            if (pushSchedules) {
                val schJson = json.encodeToString(telemetryBuilder.buildScheduleState())
                sseEvents.tryEmit(SseMessage("schedules", schJson))
            }
        }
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
                        val settings = prefs.getSettings()
                        val deviceId = settings.deviceId.ifBlank { prefs.ensureDeviceId() }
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
                        val raw = call.receiveText()
                        val settings = prefs.getSettings()
                        val deviceId = settings.deviceId.ifBlank { prefs.ensureDeviceId() }
                        val aesKey = settings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
                            ?: prefs.ensureRemoteAesKey()
                        val lanUrl = _state.value.url.ifBlank {
                            telemetryBuilder.getLocalWifiIpv4()?.let { "http://$it:$DEFAULT_PORT" }.orEmpty()
                        }
                        val (authorized, resp) = resolvePairingResponse(
                            rawBody = raw,
                            settings = settings,
                            deviceId = deviceId,
                            aesKey = aesKey,
                            lanUrl = lanUrl
                        )
                        call.respondText(
                            json.encodeToString(resp),
                            ContentType.Application.Json,
                            if (authorized) HttpStatusCode.OK else HttpStatusCode.Unauthorized
                        )
                    }

                    // 分角色账本统计查询（可选 roleId=ALL/具体角色 ID/UNASSIGNED）
                    get("/api/stats") {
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
                        val raw = call.receiveText()
                        val resp = commandRouter.handleRawJson(raw)
                        call.respondText(
                            json.encodeToString(resp),
                            ContentType.Application.Json
                        )
                    }

                    get("/api/events") {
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

    private fun refreshDisplayedUrl() {
        val ip = telemetryBuilder.getLocalWifiIpv4() ?: "127.0.0.1"
        _state.value = LocalWebState(running = true, url = "http://$ip:$DEFAULT_PORT")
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
