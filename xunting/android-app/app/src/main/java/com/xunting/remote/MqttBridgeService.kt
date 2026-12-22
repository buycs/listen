package com.xunting.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.PowerManager
import android.util.Log
import com.hivemq.client.mqtt.MqttClient
import com.hivemq.client.mqtt.datatypes.MqttQos
import com.hivemq.client.mqtt.mqtt3.Mqtt3AsyncClient
import com.hivemq.client.mqtt.mqtt3.exceptions.Mqtt3ConnAckException
import com.hivemq.client.mqtt.mqtt3.message.connect.connack.Mqtt3ConnAckReturnCode
import com.xunting.BuildConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.diagnostics.DiagnosticsSanitizer
import com.xunting.media.PlaybackHub
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI
import java.nio.charset.StandardCharsets
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicLong

enum class MqttConnPhase {
    UNCONFIGURED,
    OFFLINE_IDLE,
    CONNECTING,
    CONNECTED,
    RECONNECTING,
    AUTH_FAILED,
    ERROR
}

data class MqttBridgeState(
    val phase: MqttConnPhase = MqttConnPhase.UNCONFIGURED,
    val message: String = "等待远程控制初始化",
    val lastPushEpochSec: Long = 0L,
    val activeBrokerLabel: String = "",
    val activeNodeId: String = ""
)

/**
 * 规格书 6.2 & 6.4 EMQX Cloud Serverless MQTT 远控桥接服务：
 * - TLS 8883 加密建连 + LWT 遗嘱离线感知
 * - 拆分 Topic：online / status / schedules (Retained) + cmd / resp/{reqId}
 * - 监听 ConnectivityManager：户外无网时停止重连进入零耗电待机，网络恢复后指数退避重连并补推快照
 */
class MqttBridgeService(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prefs: XuntingPreferences,
    private val telemetryBuilder: DeviceTelemetryBuilder,
    private val commandRouter: RemoteCommandRouter
) {
    companion object {
        private const val TAG = "MqttBridgeService"
        private val BACKOFF_MS = longArrayOf(2_000L, 4_000L, 8_000L, 16_000L, 30_000L)
        private const val CONNECT_TIMEOUT_SEC = 15L
        private const val DISCONNECT_WAIT_MS = 1_500L
        private const val OFFLINE_PUBLISH_WAIT_MS = 800L
        private const val ONLINE_PUBLISH_WAIT_MS = 2_000L
        const val AUTH_FAILED_MESSAGE = "节点认证失败，请核对账密或重新配对"

        /**
         * 生成固定且唯一的设备 ClientID（不含随机后缀），确保单台设备在 EMQX 中仅保留 1 条在线连接。
         */
        internal fun buildClientId(deviceId: String): String = "xunting-dev-${deviceId.trim()}"

        /**
         * 判断异常是否属于 MQTT CONNACK 鉴权/授权失败（返回码 4 / 5 或错误文案命中）。
         * 命中后必须立即熔断停止重连，防止死循环消耗免费额度。
         */
        internal fun isAuthFailure(throwable: Throwable?): Boolean {
            var cur: Throwable? = throwable
            var depth = 0
            while (cur != null && depth < 12) {
                if (cur is Mqtt3ConnAckException) {
                    val code = cur.mqttMessage.returnCode
                    if (code == Mqtt3ConnAckReturnCode.BAD_USER_NAME_OR_PASSWORD ||
                        code == Mqtt3ConnAckReturnCode.NOT_AUTHORIZED
                    ) {
                        return true
                    }
                }
                val msg = cur.message?.lowercase().orEmpty()
                if (msg.contains("not_authorized") ||
                    msg.contains("not authorized") ||
                    msg.contains("bad_user_name_or_password") ||
                    msg.contains("bad user name or password") ||
                    msg.contains("bad username or password")
                ) {
                    return true
                }
                cur = cur.cause
                depth++
            }
            return false
        }
    }

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val connectivityManager =
        context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager

    private val _state = MutableStateFlow(MqttBridgeState())
    val state: StateFlow<MqttBridgeState> = _state.asStateFlow()

    private val clientLock = Any()
    private val connectionGen = AtomicLong(0L)

    @Volatile
    private var client: Mqtt3AsyncClient? = null

    @Volatile
    private var stopped: Boolean = false

    @Volatile
    private var hasNetwork: Boolean = false

    @Volatile
    private var currentSettings: AppSettings = AppSettings()

    @Volatile
    private var lastConfigKey: String = ""

    private val poolTracker = PoolFailoverTracker()
    private val pushScheduler = CoalescedPushScheduler(
        scope = scope,
        coalesceWindowMs = 120L,
        onFlush = { doStatus, doSchedules ->
            if (doStatus) publishStatusNow(allowOmitUnchangedQueue = true)
            if (doSchedules) publishSchedulesNow()
        }
    )

    @Volatile
    private var lastPublishedQueueHash: String? = null

    private val cmdWakeLock: PowerManager.WakeLock? by lazy {
        runCatching {
            val pm = context.getSystemService(Context.POWER_SERVICE) as? PowerManager
            pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Xunting:MqttCmdWakeLock")?.apply {
                // 显式开启引用计数，确保并发指令不会互相提前释放 WakeLock
                setReferenceCounted(true)
            }
        }.getOrNull()
    }

    private var settingsJob: Job? = null
    private var connectJob: Job? = null
    private var heartbeatJob: Job? = null
    private var networkRegistered = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            val wasOffline = !hasNetwork
            hasNetwork = true
            if (wasOffline) {
                Log.i(TAG, "网络已恢复，触发 MQTT 指数退避重连")
                scheduleConnect(resetBackoff = true)
            }
        }

        override fun onLost(network: Network) {
            hasNetwork = isNetworkCurrentlyAvailable()
            if (!hasNetwork) {
                Log.i(TAG, "户外断网，停止 MQTT 重连进入零耗电待机")
                connectJob?.cancel()
                // 已无可用网络时无需等待发送离线包，直接释放旧客户端并交由 Broker LWT 处理
                disconnectClientSilently(publishOfflineBeforeDisconnect = false)
                if (isConfigured(currentSettings)) {
                    _state.value = MqttBridgeState(MqttConnPhase.OFFLINE_IDLE, "无网络连接，零耗电待机中")
                }
            }
        }
    }

    fun start() {
        stopped = false
        hasNetwork = isNetworkCurrentlyAvailable()
        registerNetworkCallback()

        settingsJob?.cancel()
        settingsJob = scope.launch(Dispatchers.IO) {
            prefs.ensureDeviceId()
            prefs.ensureRemoteAesKey()
            prefs.settingsFlow.collectLatest { settings ->
                currentSettings = settings
                val key = "${settings.remoteEnabled}|${settings.mqttMode}|${settings.deviceId}|${settings.remoteAesKey}|${settings.mqttTlsUrl}|${settings.mqttUsername}|${settings.mqttPassword}"
                if (key != lastConfigKey) {
                    lastConfigKey = key
                    if (!settings.remoteEnabled) {
                        connectJob?.cancel()
                        disconnectClientSilently()
                        _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "远程控制已关闭")
                    } else if (!isConfigured(settings)) {
                        connectJob?.cancel()
                        disconnectClientSilently()
                        _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "尚未配置私有 EMQX 连接参数")
                    } else if (!hasNetwork) {
                        connectJob?.cancel()
                        disconnectClientSilently(publishOfflineBeforeDisconnect = false)
                        _state.value = MqttBridgeState(MqttConnPhase.OFFLINE_IDLE, "无网络连接，零耗电待机中")
                    } else {
                        // 参数变更前先彻底断开旧客户端，防止遗留僵尸连接
                        connectJob?.cancel()
                        disconnectClientSilently()
                        if (settings.mqttMode == MqttNodePool.MODE_POOL) {
                            poolTracker.resetToPrimary()
                        }
                        scheduleConnect(resetBackoff = true)
                    }
                }
            }
        }

        // 心跳与状态变化节流推送循环
        heartbeatJob?.cancel()
        heartbeatJob = scope.launch(Dispatchers.IO) {
            var lastPushMs = 0L
            var lastPlaying = false
            var lastTrackId: Long? = null
            var lastSpeed = 1.0f
            var lastVol = -1
            var lastTempPauseUntilMs: Long? = null
            var lastSleepTimerEndAtMs = 0L
            while (isActive) {
                delay(1_000L)
                val c = client
                if (c != null && c.state.isConnected) {
                    val pb = PlaybackHub.state.value
                    val now = System.currentTimeMillis()
                    val curVol = pb.audioOutput.currentVolumePercent
                    val changed = pb.playing != lastPlaying ||
                        pb.activeTrack?.id != lastTrackId ||
                        pb.speed != lastSpeed ||
                        curVol != lastVol ||
                        pb.tempPauseResumeAtMs != lastTempPauseUntilMs ||
                        pb.sleepTimerEndAtMs != lastSleepTimerEndAtMs
                    val interval = if (pb.playing) 3_000L else 30_000L
                    if (changed || now - lastPushMs >= interval) {
                        lastPlaying = pb.playing
                        lastTrackId = pb.activeTrack?.id
                        lastSpeed = pb.speed
                        lastVol = curVol
                        lastTempPauseUntilMs = pb.tempPauseResumeAtMs
                        lastSleepTimerEndAtMs = pb.sleepTimerEndAtMs
                        lastPushMs = now
                        pushScheduler.request(
                            pushStatus = true,
                            pushSchedules = false,
                            immediate = changed
                        )
                    }
                }
            }
        }
    }

    fun stop() {
        stopped = true
        pushScheduler.cancel()
        settingsJob?.cancel()
        settingsJob = null
        connectJob?.cancel()
        connectJob = null
        heartbeatJob?.cancel()
        heartbeatJob = null
        unregisterNetworkCallback()
        disconnectClientSilently()
    }

    fun reconnectManually() {
        hasNetwork = isNetworkCurrentlyAvailable()
        if (!currentSettings.remoteEnabled) {
            _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "请先开启远程控制开关")
            return
        }
        if (!isConfigured(currentSettings)) {
            _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "请先填写私有 EMQX TLS 地址与账号密码")
            return
        }
        if (!hasNetwork) {
            _state.value = MqttBridgeState(MqttConnPhase.OFFLINE_IDLE, "当前无可用网络")
            return
        }
        if (currentSettings.mqttMode == MqttNodePool.MODE_POOL) {
            poolTracker.resetToPrimary()
        }
        scheduleConnect(resetBackoff = true)
    }

    /**
     * 公共池模式下手动按顺序切换到下一个节点并立即触发重连。
     */
    fun switchToNextPoolNode(): PublicMqttNode? {
        if (!currentSettings.remoteEnabled || currentSettings.mqttMode != MqttNodePool.MODE_POOL) {
            return null
        }
        hasNetwork = isNetworkCurrentlyAvailable()
        val next = poolTracker.advanceToNextNode()
        if (!hasNetwork) {
            _state.value = MqttBridgeState(
                phase = MqttConnPhase.OFFLINE_IDLE,
                message = "当前无可用网络，待联网后将连接 ${next.label}",
                activeBrokerLabel = "${next.label} (${next.host})",
                activeNodeId = next.id
            )
            return next
        }
        scheduleConnect(resetBackoff = true)
        return next
    }

    fun notifyStateChanged(pushSchedules: Boolean) {
        pushScheduler.request(pushStatus = true, pushSchedules = pushSchedules)
    }

    private fun scheduleConnect(resetBackoff: Boolean) {
        if (stopped) return
        connectJob?.cancel()
        // 发起新一轮连接前先递增代际并清理旧客户端，避免旧客户端回调或半开连接泄漏
        disconnectClientSilently()
        connectJob = scope.launch(Dispatchers.IO) {
            var attempt = 0
            while (isActive) {
                val cfg = currentSettings
                if (!cfg.remoteEnabled) {
                    disconnectClientSilently()
                    _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "远程控制已关闭")
                    return@launch
                }
                if (!isConfigured(cfg)) {
                    _state.value = MqttBridgeState(MqttConnPhase.UNCONFIGURED, "尚未配置私有 EMQX 参数")
                    return@launch
                }
                if (!isNetworkCurrentlyAvailable()) {
                    hasNetwork = false
                    _state.value = MqttBridgeState(MqttConnPhase.OFFLINE_IDLE, "无网络连接，零耗电待机中")
                    return@launch
                }

                val isPoolMode = cfg.mqttMode == MqttNodePool.MODE_POOL
                val ep: BrokerEndpoint = if (isPoolMode) {
                    val node = poolTracker.currentNode()
                    BrokerEndpoint(
                        host = node.host,
                        port = node.tlsPort,
                        useTls = true,
                        label = "${node.label} (${node.host})",
                        useAuth = false,
                        nodeId = node.id
                    )
                } else {
                    val parsed = parseBrokerEndpoint(cfg.mqttTlsUrl)
                    if (parsed == null) {
                        _state.value = MqttBridgeState(MqttConnPhase.ERROR, "EMQX 地址格式错误：${cfg.mqttTlsUrl}")
                        return@launch
                    }
                    parsed
                }

                _state.value = MqttBridgeState(
                    phase = if (attempt == 0 && resetBackoff) MqttConnPhase.CONNECTING else MqttConnPhase.RECONNECTING,
                    message = "正在连接 ${ep.label}...",
                    activeBrokerLabel = ep.label,
                    activeNodeId = ep.nodeId
                )

                when (tryConnectOnce(cfg, ep)) {
                    ConnectAttemptResult.CONNECTED -> {
                        if (isPoolMode) poolTracker.onConnected()
                        return@launch
                    }
                    ConnectAttemptResult.AUTH_FAILED -> {
                        if (!isPoolMode) {
                            // 私有节点鉴权/授权失败立即熔断，停止自动重连，等待用户修正账密或手动重连
                            disconnectClientSilently()
                            _state.value = MqttBridgeState(
                                phase = MqttConnPhase.AUTH_FAILED,
                                message = AUTH_FAILED_MESSAGE,
                                activeBrokerLabel = ep.label
                            )
                            return@launch
                        }
                    }
                    ConnectAttemptResult.FAILED -> Unit
                }

                if (isPoolMode) {
                    // 公共节点池 Sticky 抗抖切换：先原地短退避重试（2s -> 4s -> 8s），连续失败 4 次再切下一主力节点
                    val decision = poolTracker.onFailure()
                    attempt++
                    val nextLabel = "${decision.nextNode.label} (${decision.nextNode.host})"
                    _state.value = MqttBridgeState(
                        phase = MqttConnPhase.RECONNECTING,
                        message = if (decision.switched) {
                            "当前节点不可用，切换到 $nextLabel..."
                        } else {
                            "连接 ${ep.host} 失败，${decision.delayMs / 1000}秒后重试..."
                        },
                        activeBrokerLabel = nextLabel,
                        activeNodeId = decision.nextNode.id
                    )
                    delay(decision.delayMs)
                } else {
                    val waitMs = BACKOFF_MS[attempt.coerceAtMost(BACKOFF_MS.lastIndex)]
                    attempt++
                    _state.value = MqttBridgeState(
                        phase = MqttConnPhase.RECONNECTING,
                        message = "连接失败，${waitMs / 1000}秒后重试 (第${attempt}次)",
                        activeBrokerLabel = ep.label
                    )
                    delay(waitMs)
                }
            }
        }
    }

    private enum class ConnectAttemptResult {
        CONNECTED,
        AUTH_FAILED,
        FAILED
    }

    private suspend fun tryConnectOnce(cfg: AppSettings, ep: BrokerEndpoint): ConnectAttemptResult {
        disconnectClientSilently()
        val myGen = connectionGen.incrementAndGet()
        val deviceId = cfg.deviceId.ifBlank { prefs.ensureDeviceId() }
        val clientId = buildClientId(deviceId)
        val baseTopic = "xunting/$deviceId"
        val lwtPayload = json.encodeToString(OnlinePayload(online = false, ts = 0L))

        var mqttClient: Mqtt3AsyncClient? = null
        return try {
            lateinit var builtClient: Mqtt3AsyncClient
            val builder = MqttClient.builder()
                .useMqttVersion3()
                .identifier(clientId)
                .serverHost(ep.host)
                .serverPort(ep.port)
                .addDisconnectedListener { ctx ->
                    // 仅当前活跃代际的客户端断开才处理重连；已主动替换/销毁的旧实例回调一律忽略，彻底杜绝僵尸连接风暴
                    if (stopped || myGen != connectionGen.get() || client !== builtClient) {
                        if (BuildConfig.DEBUG) {
                            Log.d(TAG, "忽略已过期的 MQTT 客户端断开事件 (gen=$myGen, current=${connectionGen.get()})")
                        }
                        return@addDisconnectedListener
                    }
                    Log.w(
                        TAG,
                        "MQTT 连接断开: ${DiagnosticsSanitizer.maskCredentialPairs(ctx.cause?.message.orEmpty())}"
                    )
                    if (isAuthFailure(ctx.cause)) {
                        connectJob?.cancel()
                        disconnectClientSilently()
                        _state.value = MqttBridgeState(MqttConnPhase.AUTH_FAILED, AUTH_FAILED_MESSAGE)
                        return@addDisconnectedListener
                    }
                    if (_state.value.phase == MqttConnPhase.AUTH_FAILED) {
                        return@addDisconnectedListener
                    }
                    if (hasNetwork && isConfigured(currentSettings)) {
                        _state.value = MqttBridgeState(MqttConnPhase.RECONNECTING, "连接断开，准备重连...")
                        scheduleConnect(resetBackoff = false)
                    }
                }

            if (ep.useTls) {
                builder.sslWithDefaultConfig()
            }

            builtClient = builder.buildAsync()
            mqttClient = builtClient

            // 建连前即登记受管引用：若期间发生参数变更、重连或销毁，disconnectClientSilently() 可精准清理此在途实例
            synchronized(clientLock) {
                if (stopped || myGen != connectionGen.get()) {
                    runCatching { builtClient.disconnect() }
                    return ConnectAttemptResult.FAILED
                }
                client = builtClient
            }

            val connectBuilder = builtClient.connectWith()
                .cleanSession(true)
                .keepAlive(45)
                .willPublish()
                .topic("$baseTopic/online")
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(true)
                .payload(lwtPayload.toByteArray(StandardCharsets.UTF_8))
                .applyWillPublish()

            if (ep.useAuth && cfg.mqttUsername.isNotBlank()) {
                connectBuilder.simpleAuth()
                    .username(cfg.mqttUsername)
                    .password(cfg.mqttPassword.toByteArray(StandardCharsets.UTF_8))
                    .applySimpleAuth()
            }

            connectBuilder.send().get(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)

            // 再次检查代际：若握手完成时已被新连接取代，立即主动断开该连接防止泄漏
            if (stopped || myGen != connectionGen.get() || client !== builtClient) {
                Log.i(TAG, "握手完成但连接代际已过期，主动释放旧连接 (gen=$myGen)")
                disconnectSpecificClient(builtClient)
                return ConnectAttemptResult.FAILED
            }

            _state.value = MqttBridgeState(
                phase = MqttConnPhase.CONNECTED,
                message = "已连接 ${ep.label}",
                activeBrokerLabel = ep.label,
                activeNodeId = ep.nodeId
            )
            if (BuildConfig.DEBUG) {
                Log.i(
                    TAG,
                    DiagnosticsSanitizer.maskCredentialPairs("MQTT 连接成功 (${ep.label}, clientId=$clientId): $baseTopic")
                )
            }

            // 订阅指令 Topic（业务通道强制 AES-256-GCM 密文信封）
            builtClient.subscribeWith()
                .topicFilter("$baseTopic/cmd")
                .qos(MqttQos.AT_LEAST_ONCE)
                .callback { publish ->
                    if (myGen != connectionGen.get() || client !== builtClient) return@callback
                    val raw = StandardCharsets.UTF_8.decode(publish.payload.orElse(null) ?: return@callback).toString()
                    handleIncomingCmd(baseTopic, raw)
                }
                .send()
                .get(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)

            // 在线遗嘱 Topic 仅存放极简非敏感明文状态；业务快照（status/schedules）强制 AES-256-GCM 加密
            // 重连成功后立即发布带最新秒级时间戳的 online:true 并等待确认，紧接着推送最新状态与排课快照
            val onlineNowJson = json.encodeToString(
                OnlinePayload(online = true, ts = System.currentTimeMillis() / 1000L)
            )
            publishRetainedAwait(builtClient, "$baseTopic/online", onlineNowJson, ONLINE_PUBLISH_WAIT_MS)
            // 首次连接成功强制发布完整队列（更新 Retained 快照并记录 queueHash）
            lastPublishedQueueHash = null
            publishStatusNow(allowOmitUnchangedQueue = false)
            publishSchedulesNow()
            ConnectAttemptResult.CONNECTED
        } catch (t: Throwable) {
            // 任何失败或协程取消都必须释放本次创建的 mqttClient，防止在途半开连接泄漏到 EMQX
            mqttClient?.let { failed ->
                synchronized(clientLock) {
                    if (client === failed) {
                        client = null
                    }
                }
                disconnectSpecificClient(failed)
            }
            if (isAuthFailure(t)) {
                Log.e(
                    TAG,
                    "MQTT 鉴权失败，已熔断停止重连: ${DiagnosticsSanitizer.maskCredentialPairs(t.message.orEmpty())}"
                )
                ConnectAttemptResult.AUTH_FAILED
            } else {
                Log.w(
                    TAG,
                    "MQTT 连接异常: ${DiagnosticsSanitizer.maskCredentialPairs(t.message.orEmpty())}"
                )
                ConnectAttemptResult.FAILED
            }
        }
    }

    private fun handleIncomingCmd(baseTopic: String, rawMessage: String) {
        scope.launch(Dispatchers.IO) {
            val wl = cmdWakeLock
            val acquired = runCatching {
                if (wl != null) {
                    wl.acquire(5_000L)
                    true
                } else {
                    false
                }
            }.getOrDefault(false)
            try {
                val aesKey = currentSettings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
                    ?: prefs.ensureRemoteAesKey()
                // 业务指令通道强制校验 AES-256-GCM 密文信封；解密失败直接丢弃并记录日志，绝不崩溃
                val plainJson = AesGcmCrypto.decryptEnvelope(rawMessage, aesKey).getOrElse { err ->
                    Log.w(
                        TAG,
                        "忽略无法解密的 MQTT 指令（密钥不匹配或非合法密文）: ${DiagnosticsSanitizer.maskCredentialPairs(err.message.orEmpty())}"
                    )
                    return@launch
                }
                val resp = commandRouter.handleRawJson(plainJson)
                if (resp.reqId.isNotBlank()) {
                    val payload = json.encodeToString(resp)
                    val encrypted = AesGcmCrypto.encryptEnvelope(payload, aesKey)
                    publishNonRetained("$baseTopic/resp/${resp.reqId}", encrypted)
                }
            } finally {
                if (acquired) {
                    runCatching {
                        if (wl?.isHeld == true) wl.release()
                    }
                }
            }
        }
    }

    private suspend fun publishStatusNow(allowOmitUnchangedQueue: Boolean = true) {
        val c = client ?: return
        if (!c.state.isConnected) return
        val deviceId = currentSettings.deviceId.ifBlank { return }
        val aesKey = currentSettings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
            ?: prefs.ensureRemoteAesKey()
        val hashHint = if (allowOmitUnchangedQueue) lastPublishedQueueHash else null
        val snapshot = telemetryBuilder.buildStatusSnapshot(omitQueueIfHashMatches = hashHint)
        val encrypted = AesGcmCrypto.encryptEnvelope(json.encodeToString(snapshot), aesKey)
        publishRetained("xunting/$deviceId/status", encrypted)
        if (!snapshot.queueUnchanged) {
            lastPublishedQueueHash = snapshot.queueHash.ifEmpty { null }
        }
        _state.value = _state.value.copy(lastPushEpochSec = snapshot.ts)
    }

    private suspend fun publishSchedulesNow() {
        val c = client ?: return
        if (!c.state.isConnected) return
        val deviceId = currentSettings.deviceId.ifBlank { return }
        val aesKey = currentSettings.remoteAesKey.takeIf { AesGcmCrypto.isValidKeyBase64(it) }
            ?: prefs.ensureRemoteAesKey()
        val snapshot = telemetryBuilder.buildScheduleState()
        val encrypted = AesGcmCrypto.encryptEnvelope(json.encodeToString(snapshot), aesKey)
        publishRetained("xunting/$deviceId/schedules", encrypted)
    }

    private fun publishRetained(topic: String, payload: String) {
        val c = client ?: return
        if (!c.state.isConnected) return
        runCatching {
            c.publishWith()
                .topic(topic)
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(true)
                .payload(payload.toByteArray(StandardCharsets.UTF_8))
                .send()
        }.onFailure {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "发布 Retained 消息失败: ${DiagnosticsSanitizer.maskCredentialPairs(topic)}")
            } else {
                Log.w(TAG, "发布 Retained 消息失败")
            }
        }
    }

    private fun publishNonRetained(topic: String, payload: String) {
        val c = client ?: return
        if (!c.state.isConnected) return
        runCatching {
            c.publishWith()
                .topic(topic)
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(false)
                .payload(payload.toByteArray(StandardCharsets.UTF_8))
                .send()
        }.onFailure {
            if (BuildConfig.DEBUG) {
                Log.w(TAG, "发布响应失败: ${DiagnosticsSanitizer.maskCredentialPairs(topic)}")
            } else {
                Log.w(TAG, "发布响应失败")
            }
        }
    }

    private fun publishRetainedAwait(
        target: Mqtt3AsyncClient,
        topic: String,
        payload: String,
        timeoutMs: Long
    ) {
        if (!target.state.isConnected) return
        runCatching {
            target.publishWith()
                .topic(topic)
                .qos(MqttQos.AT_LEAST_ONCE)
                .retain(true)
                .payload(payload.toByteArray(StandardCharsets.UTF_8))
                .send()
                .get(timeoutMs, TimeUnit.MILLISECONDS)
        }.onFailure {
            if (BuildConfig.DEBUG) {
                Log.w(
                    TAG,
                    "同步发布 Retained 消息失败(${DiagnosticsSanitizer.maskCredentialPairs(topic)}): " +
                        DiagnosticsSanitizer.maskCredentialPairs(it.message.orEmpty())
                )
            } else {
                Log.w(TAG, "同步发布 Retained 消息失败")
            }
        }
    }

    private fun disconnectClientSilently(publishOfflineBeforeDisconnect: Boolean = true) {
        // 先递增代际，使旧实例所有断开/消息回调立即失效
        connectionGen.incrementAndGet()
        val deviceId = currentSettings.deviceId.trim()
        val old = synchronized(clientLock) {
            val prev = client
            client = null
            prev
        }
        if (old != null) {
            // 主动断开或切换公共节点前，若旧连接仍存活，先尽力发布 retained online:false，
            // 避免正常 DISCONNECT 不触发 LWT 导致旧节点残留 online:true
            if (publishOfflineBeforeDisconnect && old.state.isConnected && deviceId.isNotBlank()) {
                val offlineJson = json.encodeToString(
                    OnlinePayload(online = false, ts = System.currentTimeMillis() / 1000L)
                )
                publishRetainedAwait(old, "xunting/$deviceId/online", offlineJson, OFFLINE_PUBLISH_WAIT_MS)
            }
            disconnectSpecificClient(old)
        }
    }

    private fun disconnectSpecificClient(target: Mqtt3AsyncClient) {
        runCatching {
            target.disconnect().get(DISCONNECT_WAIT_MS, TimeUnit.MILLISECONDS)
        }.onFailure {
            // 即使超时或已断开也确保触发一次非阻塞 disconnect 清理底层资源
            runCatching { target.disconnect() }
        }
    }

    private fun registerNetworkCallback() {
        if (networkRegistered) return
        networkRegistered = true
        runCatching {
            val req = NetworkRequest.Builder()
                .addCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
                .build()
            connectivityManager.registerNetworkCallback(req, networkCallback)
        }
    }

    private fun unregisterNetworkCallback() {
        if (!networkRegistered) return
        networkRegistered = false
        runCatching {
            connectivityManager.unregisterNetworkCallback(networkCallback)
        }
    }

    private fun isNetworkCurrentlyAvailable(): Boolean {
        val active = connectivityManager.activeNetwork ?: return false
        val caps = connectivityManager.getNetworkCapabilities(active) ?: return false
        return caps.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET)
    }

    private fun isConfigured(settings: AppSettings): Boolean {
        if (!settings.remoteEnabled || settings.deviceId.isBlank()) return false
        return if (settings.mqttMode == MqttNodePool.MODE_POOL) {
            true
        } else {
            settings.mqttTlsUrl.isNotBlank()
        }
    }

    private data class BrokerEndpoint(
        val host: String,
        val port: Int,
        val useTls: Boolean,
        val label: String,
        val useAuth: Boolean = true,
        val nodeId: String = ""
    )

    private fun parseBrokerEndpoint(raw: String): BrokerEndpoint? {
        val trimmed = raw.trim()
        if (trimmed.isBlank()) return null
        val normalized = if ("://" in trimmed) trimmed else "ssl://$trimmed"
        return runCatching {
            val uri = URI(normalized)
            val scheme = uri.scheme?.lowercase() ?: "ssl"
            val useTls = scheme != "tcp" && scheme != "mqtt"
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else if (useTls) 8883 else 1883
            BrokerEndpoint(host, port, useTls, "私有节点 ($host:$port)", useAuth = true)
        }.getOrNull()
    }
}
