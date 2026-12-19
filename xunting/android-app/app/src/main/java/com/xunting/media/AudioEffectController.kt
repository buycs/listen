package com.xunting.media

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioTrack
import android.media.audiofx.DynamicsProcessing
import android.os.Build
import android.util.Log
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlin.math.ceil
import kotlin.math.roundToInt

/**
 * 规格书 5.4 音频后处理与安全控制器：
 * 1. DynamicsProcessing 响度均衡（Limiter + 软压缩 + 1kHz-3kHz 人声轻抬）
 * 2. 外放 / 蓝牙音箱 / 蓝牙耳机 / 有线耳机识别与音量防炸耳钳制
 * 3. ACTION_AUDIO_BECOMING_NOISY 与蓝牙断开瞬间暂停回调
 * 4. 蓝牙音箱防自动关机保活（每 8 分钟发送 1 秒极低电平无声帧，接耳机自动禁用）
 */
class AudioEffectController(
    private val context: Context,
    private val scope: CoroutineScope,
    private val onOutputDisconnected: () -> Unit = {},
    private val activeBluetoothDeviceProvider: () -> TrackedBluetoothDevice? = { null }
) {
    companion object {
        private const val TAG = "AudioEffectController"
        private const val KEEP_ALIVE_INTERVAL_MS = 8 * 60 * 1000L // 8 分钟
        private const val DUMMY_BT_ADDRESS = "02:00:00:00:00:00"

        /**
         * 供 AudioEffectController 与 JVM 单测共用的蓝牙输出判定入口：
         * 统一经由 BluetoothPlaybackPolicy（含 MAC 手动覆盖表）得出 AudioOutputType 与默认展示名。
         */
        internal fun resolveBluetoothOutput(
            audioDeviceType: Int,
            deviceAddress: String?,
            productName: String?,
            activeTrackedDevice: TrackedBluetoothDevice?,
            manualOverrides: Map<String, String>
        ): Pair<AudioOutputType, String> {
            val cleanAddr = BluetoothPlaybackPolicy.normalizeMac(deviceAddress)
                .takeIf { it.isNotEmpty() && it != DUMMY_BT_ADDRESS }
            val matchedTracked = activeTrackedDevice?.takeIf { tracked ->
                val trackedMac = BluetoothPlaybackPolicy.normalizeMac(tracked.macAddress)
                when {
                    cleanAddr != null && trackedMac.isNotEmpty() -> trackedMac == cleanAddr
                    !productName.isNullOrBlank() && tracked.name.isNotBlank() ->
                        tracked.name.equals(productName, ignoreCase = true)
                    else -> true
                }
            }
            val resolvedMac = cleanAddr ?: matchedTracked?.macAddress
            val resolvedClass = matchedTracked?.deviceClass ?: 0
            val resolvedName = productName?.takeIf { it.isNotBlank() } ?: matchedTracked?.name?.takeIf { it.isNotBlank() }
            val outputType = BluetoothPlaybackPolicy.resolveBluetoothAudioOutputType(
                audioDeviceType = audioDeviceType,
                macAddress = resolvedMac,
                deviceClass = resolvedClass,
                deviceName = resolvedName,
                manualOverrides = manualOverrides
            )
            val displayName = resolvedName ?: if (outputType == AudioOutputType.BT_SPEAKER) "蓝牙音箱" else "蓝牙耳机"
            return outputType to displayName
        }
    }

    private val audioManager = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
    private var dynamicsProcessing: DynamicsProcessing? = null
    private var boundAudioSessionId: Int = AudioManager.AUDIO_SESSION_ID_GENERATE
    private var loudnessNormEnabled: Boolean = true
    private var headsetMaxVolPercent: Int = 45
    private var btSpeakerKeepAliveEnabled: Boolean = false
    private var speakerBoostLevel: AudioBoostLevel = AudioBoostLevel.OFF
    @Volatile
    private var btDeviceCategoryOverrides: Map<String, String> = emptyMap()
    private var isPlayingNow: Boolean = false
    private var keepAliveJob: Job? = null
    // 外放扩音由统一管线管理，保证同一 audioSessionId 上只存在一套 DSP / LoudnessEnhancer
    private val boostManager = AudioBoostManager()
    private var lastDetectedRoute: AudioBoostRoute = AudioBoostRoute.PHONE_SPEAKER
    private var lastResolution: AudioBoostResolution = AudioBoostPolicy.resolve(
        selectedLevel = AudioBoostLevel.OFF,
        route = AudioBoostRoute.PHONE_SPEAKER,
        loudnessNormEnabled = true
    )
    private var appliedAudioSessionId: Int = 0
    private var appliedResolution: AudioBoostResolution? = null

    /**
     * 精准 1% 混合音量控制（硬件上取整档位 + 播放器精细软件增益）：
     * - 通过 App/远端/课表设音量时，系统硬件取 ceil 档位，ExoPlayer 用 softwareVolumeGain 拉回精确百分比；
     * - 若用户按实体音量键改变硬件档位，或切换音频输出设备，则自动清除软件微调并回落到真实硬件百分比。
     */
    @Volatile
    private var exactVolumePercent: Int? = null
    @Volatile
    private var lastAppliedHwIndex: Int = -1
    @Volatile
    private var lastOutputType: AudioOutputType? = null
    @Volatile
    private var softwareVolumeGain: Float = 1.0f

    val currentSoftwareGain: Float
        get() = softwareVolumeGain

    private val _outputState = MutableStateFlow(detectCurrentOutput())
    val outputState: StateFlow<AudioOutputState> = _outputState.asStateFlow()

    // 仅监听实体音量键变化；蓝牙与 BECOMING_NOISY/AudioDeviceCallback 统一收口至 XuntingPlaybackService 单一路径，避免重复注册
    private val volumeChangeReceiver = object : BroadcastReceiver() {
        override fun onReceive(ctx: Context?, intent: Intent?) {
            if (intent?.action == "android.media.VOLUME_CHANGED_ACTION") {
                refreshOutputState()
            }
        }
    }

    private var registered = false

    fun register() {
        if (registered) return
        registered = true
        val filter = IntentFilter("android.media.VOLUME_CHANGED_ACTION")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            context.registerReceiver(volumeChangeReceiver, filter, Context.RECEIVER_EXPORTED)
        } else {
            context.registerReceiver(volumeChangeReceiver, filter)
        }
        refreshOutputState()
        startKeepAliveLoop()
    }

    fun release() {
        if (registered) {
            runCatching { context.unregisterReceiver(volumeChangeReceiver) }
            registered = false
        }
        keepAliveJob?.cancel()
        keepAliveJob = null
        releaseDynamicsProcessing()
        boostManager.release()
        appliedAudioSessionId = 0
        appliedResolution = null
    }

    /** 由 XuntingPlaybackService 的唯一路由监听器在更新活跃设备快照后调用，保证分类与音量钳制零竞态同步 */
    fun onAudioRouteChanged(enforceHeadsetCap: Boolean = false) {
        refreshOutputState()
        if (enforceHeadsetCap) {
            enforceHeadsetVolumeCapIfNeeded()
        }
    }

    fun updateSettings(
        headsetMaxVolPercent: Int,
        loudnessNormEnabled: Boolean,
        btSpeakerKeepAliveEnabled: Boolean,
        speakerBoostLevel: AudioBoostLevel = AudioBoostLevel.OFF,
        btDeviceCategoryOverrides: Map<String, String> = this.btDeviceCategoryOverrides
    ) {
        this.headsetMaxVolPercent = headsetMaxVolPercent.coerceIn(10, 85)
        this.loudnessNormEnabled = loudnessNormEnabled
        this.btSpeakerKeepAliveEnabled = btSpeakerKeepAliveEnabled
        this.speakerBoostLevel = speakerBoostLevel
        this.btDeviceCategoryOverrides = btDeviceCategoryOverrides
        // 实时生效：路由/档位/响度均衡/蓝牙手动分类覆盖任一变化都会重建唯一特效管线并重算护耳钳制
        refreshOutputState()
        enforceHeadsetVolumeCapIfNeeded()
    }

    fun setPlayingState(playing: Boolean) {
        isPlayingNow = playing
    }

    private fun isValidAudioSession(audioSessionId: Int): Boolean =
        audioSessionId > 0 && audioSessionId != AudioManager.AUDIO_SESSION_ID_GENERATE

    /**
     * 绑定 Media3 的 audioSessionId 并配置统一音频后处理管线（外放扩音优先，否则响度均衡）
     */
    fun bindAudioSession(audioSessionId: Int) {
        if (!isValidAudioSession(audioSessionId)) return
        val latest = detectCurrentOutput()
        _outputState.value = latest
        if (boundAudioSessionId == audioSessionId &&
            appliedAudioSessionId == audioSessionId &&
            appliedResolution == lastResolution &&
            isPipelineReadyFor(lastResolution)
        ) {
            return
        }
        boundAudioSessionId = audioSessionId
        applyAudioPipeline()
        val refreshed = detectCurrentOutput()
        _outputState.value = refreshed
    }

    private fun isPipelineReadyFor(resolution: AudioBoostResolution): Boolean = when {
        resolution.boostActive -> boostManager.isEffectCreated
        resolution.loudnessNormEnabled && Build.VERSION.SDK_INT >= Build.VERSION_CODES.P ->
            dynamicsProcessing != null
        else -> true
    }

    /**
     * 统一后处理管线协调：
     * - 外放扩音激活（本机扬声器 + 档位 != OFF）：释放响度均衡实例，由 AudioBoostManager 接管唯一 DSP；
     * - 外放扩音 OFF 或被外设旁路：释放扩音特效，原有响度均衡按原逻辑继续工作。
     */
    private fun applyAudioPipeline() {
        val sessionId = boundAudioSessionId
        releaseDynamicsProcessing()
        boostManager.release()
        if (!isValidAudioSession(sessionId)) {
            appliedAudioSessionId = 0
            appliedResolution = null
            return
        }
        val resolution = lastResolution
        appliedAudioSessionId = sessionId
        appliedResolution = resolution
        when {
            resolution.boostActive -> boostManager.applyBoost(sessionId, resolution)
            resolution.loudnessNormEnabled -> applyLoudnessNormalization(sessionId)
            else -> Unit
        }
    }

    private fun applyLoudnessNormalization(audioSessionId: Int) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P) return
        if (audioSessionId == AudioManager.AUDIO_SESSION_ID_GENERATE || audioSessionId == 0) return

        releaseDynamicsProcessing()
        if (!loudnessNormEnabled) return

        runCatching {
            // 配置 3 频段 MBC 软压缩 + 3 频段 EQ（1kHz-3kHz 人声轻抬）+ 输出 Limiter 防爆音
            val config = DynamicsProcessing.Config.Builder(
                DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
                2,
                true, 3,   // preEq: 3 段
                true, 3,   // mbc: 3 段多频带压缩归一化
                false, 0,  // postEq 关闭
                true       // limiter 开启
            ).build()

            val dp = DynamicsProcessing(0, audioSessionId, config)

            // 1kHz - 3kHz 人声频段轻抬 +2.5dB，提升儿童熏听语音清晰度
            val eqBandLow = DynamicsProcessing.EqBand(true, 300f, 0f)
            val eqBandVoice = DynamicsProcessing.EqBand(true, 2800f, 2.5f)
            val eqBandHigh = DynamicsProcessing.EqBand(true, 12000f, 0.5f)
            dp.setPreEqBandAllChannelsTo(0, eqBandLow)
            dp.setPreEqBandAllChannelsTo(1, eqBandVoice)
            dp.setPreEqBandAllChannelsTo(2, eqBandHigh)

            // 软压缩多频带归一化：把轻声音源柔和拉起，响亮音源温和压平
            val mbcCutoffs = floatArrayOf(300f, 3000f, 16000f)
            mbcCutoffs.forEachIndexed { idx, cutoff ->
                val band = DynamicsProcessing.MbcBand(
                    true,
                    cutoff,
                    15f,   // attackTime ms
                    120f,  // releaseTime ms
                    2.5f,  // ratio 2.5:1 柔和压缩
                    -22f,  // threshold dB
                    6f,    // kneeWidth dB
                    -55f,  // noiseGateThreshold dB
                    1.0f,  // expanderRatio
                    3.0f,  // preGain dB
                    1.0f   // postGain dB
                )
                dp.setMbcBandAllChannelsTo(idx, band)
            }

            // 输出限幅器：严防跨网盘音源突然爆音
            val limiter = DynamicsProcessing.Limiter(
                true,
                true,
                0,
                2f,    // attackTime ms
                60f,   // releaseTime ms
                10f,   // ratio
                -2.0f, // threshold -2 dB
                0f     // postGain
            )
            dp.setLimiterAllChannelsTo(limiter)
            dp.enabled = true
            dynamicsProcessing = dp
            Log.i(TAG, "DynamicsProcessing 响度均衡已启用 (session=$audioSessionId)")
        }.onFailure { e ->
            Log.w(TAG, "启用 DynamicsProcessing 失败，已安全降级", e)
        }
    }

    private fun releaseDynamicsProcessing() {
        runCatching { dynamicsProcessing?.release() }
        dynamicsProcessing = null
    }

    /**
     * 精准设置播放音量（百分比 0-100，支持 1% 级无偏差控制）：
     * - 硬件媒体音量取 ceil(target * maxIdx / 100) 档位；
     * - 播放器软件增益按 target / hwPercent 精确衰减，使实际声压与显示值严格一致；
     * - 耳机模式下强制钳制在安全上限以内。
     */
    fun setVolumePercent(requestedPercent: Int, scheduleHeadsetCap: Int? = null): Int {
        val current = detectCurrentOutput()
        val effectiveCap = minOf(
            headsetMaxVolPercent,
            scheduleHeadsetCap ?: headsetMaxVolPercent
        )
        val clampedPercent = if (isHeadsetType(current.outputType)) {
            requestedPercent.coerceIn(0, effectiveCap)
        } else {
            requestedPercent.coerceIn(0, 100)
        }

        val maxIdx = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val hwIdx: Int
        val gain: Float
        if (clampedPercent <= 0) {
            hwIdx = 0
            gain = 0f
        } else {
            hwIdx = ceil((clampedPercent / 100.0) * maxIdx).toInt().coerceIn(1, maxIdx)
            val hwPercent = (hwIdx * 100.0) / maxIdx
            gain = (clampedPercent / hwPercent).toFloat().coerceIn(0f, 1f)
        }

        exactVolumePercent = clampedPercent
        lastAppliedHwIndex = hwIdx
        lastOutputType = current.outputType
        softwareVolumeGain = gain

        audioManager.setStreamVolume(AudioManager.STREAM_MUSIC, hwIdx, 0)
        return refreshOutputState().currentVolumePercent
    }

    /**
     * 检测若当前是蓝牙/有线耳机，则强制将系统音量钳制在安全上限以内
     */
    fun enforceHeadsetVolumeCapIfNeeded(scheduleHeadsetCap: Int? = null): Boolean {
        val state = detectCurrentOutput()
        if (!isHeadsetType(state.outputType)) return false
        val cap = minOf(headsetMaxVolPercent, scheduleHeadsetCap ?: headsetMaxVolPercent)
        if (state.currentVolumePercent > cap) {
            setVolumePercent(cap, scheduleHeadsetCap)
            Log.i(TAG, "蓝牙/有线耳机防炸耳触发：音量已钳制至 $cap%")
            return true
        }
        return false
    }

    fun isCurrentlyHeadset(): Boolean = isHeadsetType(_outputState.value.outputType)

    private fun isHeadsetType(type: AudioOutputType): Boolean =
        type == AudioOutputType.BT_HEADSET || type == AudioOutputType.WIRED_HEADSET

    fun refreshOutputState(): AudioOutputState {
        val updated = detectCurrentOutput()
        _outputState.value = updated
        // 路由变化（如外设接入/断开）时立即旁路或恢复扩音，并切回/切出响度均衡
        if (isValidAudioSession(boundAudioSessionId) &&
            (appliedAudioSessionId != boundAudioSessionId || appliedResolution != lastResolution)
        ) {
            applyAudioPipeline()
            val refreshed = detectCurrentOutput()
            _outputState.value = refreshed
            return refreshed
        }
        return updated
    }

    @Suppress("InlinedApi")
    private fun detectCurrentOutput(): AudioOutputState {
        val devices = audioManager.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
        var detectedType = AudioOutputType.SPEAKER
        var deviceName = "手机外放"
        var usbAudioConnected = false
        var hasExternalDevice = false

        for (dev in devices) {
            if (AudioBoostPolicy.isUsbAudioDeviceType(dev.type)) usbAudioConnected = true
            if (AudioBoostPolicy.isExternalDeviceType(dev.type)) hasExternalDevice = true
        }

        for (dev in devices) {
            val prodName = dev.productName?.toString()?.takeIf { it.isNotBlank() }
            when (dev.type) {
                AudioDeviceInfo.TYPE_WIRED_HEADSET,
                AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
                AudioDeviceInfo.TYPE_USB_HEADSET,
                AudioDeviceInfo.TYPE_USB_DEVICE,
                AudioDeviceInfo.TYPE_USB_ACCESSORY -> {
                    detectedType = AudioOutputType.WIRED_HEADSET
                    deviceName = prodName ?: if (AudioBoostPolicy.isUsbAudioDeviceType(dev.type)) {
                        "USB 音频"
                    } else {
                        "有线耳机"
                    }
                    break
                }
                AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
                AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
                AudioDeviceInfo.TYPE_BLE_HEADSET,
                AudioDeviceInfo.TYPE_BLE_SPEAKER,
                AudioDeviceInfo.TYPE_BLE_BROADCAST -> {
                    val devAddr = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
                        runCatching { dev.address }.getOrNull()
                    } else {
                        null
                    }
                    val (resolvedType, resolvedName) = resolveBluetoothOutput(
                        audioDeviceType = dev.type,
                        deviceAddress = devAddr,
                        productName = prodName,
                        activeTrackedDevice = activeBluetoothDeviceProvider(),
                        manualOverrides = btDeviceCategoryOverrides
                    )
                    detectedType = resolvedType
                    deviceName = resolvedName
                    break
                }
            }
        }

        val maxVol = audioManager.getStreamMaxVolume(AudioManager.STREAM_MUSIC).coerceAtLeast(1)
        val curVol = audioManager.getStreamVolume(AudioManager.STREAM_MUSIC)

        // 若输出设备切换，或外部实体音量键改变了硬件档位，则清除软件微调并回落到真实硬件百分比
        val prevType = lastOutputType
        if (prevType != null && prevType != detectedType) {
            exactVolumePercent = null
            lastAppliedHwIndex = curVol
            softwareVolumeGain = 1.0f
        }
        lastOutputType = detectedType

        val exact = exactVolumePercent
        val volPercent = if (exact != null && curVol == lastAppliedHwIndex) {
            exact
        } else {
            if (exact != null && curVol != lastAppliedHwIndex) {
                exactVolumePercent = null
                lastAppliedHwIndex = curVol
                softwareVolumeGain = 1.0f
            }
            ((curVol * 100.0) / maxVol).roundToInt().coerceIn(0, 100)
        }

        val route = when {
            usbAudioConnected -> AudioBoostRoute.USB_AUDIO
            hasExternalDevice && detectedType == AudioOutputType.SPEAKER -> AudioBoostRoute.OTHER_EXTERNAL
            else -> AudioBoostPolicy.resolveRoute(detectedType)
        }
        val resolution = AudioBoostPolicy.resolve(
            selectedLevel = speakerBoostLevel,
            route = route,
            loudnessNormEnabled = loudnessNormEnabled
        )
        lastDetectedRoute = route
        lastResolution = resolution

        return AudioOutputState(
            outputType = detectedType,
            deviceName = deviceName,
            currentVolumePercent = volPercent,
            loudnessNormActive = dynamicsProcessing?.enabled == true || boostManager.isEffectActive,
            speakerBoostLevel = speakerBoostLevel,
            speakerBoostEffectiveLevel = resolution.effectiveLevel,
            speakerBoostBypassedByExternalDevice = resolution.bypassedByExternalDevice
        )
    }

    /**
     * 蓝牙音箱防休眠保活定时协程：
     * 已连接蓝牙音箱 + 开启开关 + 当前未在播放时，每 8 分钟发送 1 秒极低电平无声音频帧。
     */
    private fun startKeepAliveLoop() {
        keepAliveJob?.cancel()
        keepAliveJob = scope.launch(Dispatchers.IO) {
            while (isActive) {
                delay(KEEP_ALIVE_INTERVAL_MS)
                val out = detectCurrentOutput()
                if (btSpeakerKeepAliveEnabled &&
                    !isPlayingNow &&
                    out.outputType == AudioOutputType.BT_SPEAKER
                ) {
                    emitNearSilentPulse()
                }
            }
        }
    }

    private fun emitNearSilentPulse() {
        runCatching {
            val sampleRate = 8000
            val samples = ShortArray(sampleRate) // 1 秒单声道 16-bit PCM
            // 极低电平（幅值 1，约 -90dBFS），人耳不可闻但足以让音箱保持活跃不断电
            for (i in samples.indices) {
                samples[i] = if (i % 2 == 0) 1 else -1
            }
            val minBuf = AudioTrack.getMinBufferSize(
                sampleRate,
                AudioFormat.CHANNEL_OUT_MONO,
                AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(samples.size * 2)

            val track = AudioTrack.Builder()
                .setAudioAttributes(
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_MEDIA)
                        .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                        .build()
                )
                .setAudioFormat(
                    AudioFormat.Builder()
                        .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                        .setSampleRate(sampleRate)
                        .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                        .build()
                )
                .setBufferSizeInBytes(minBuf)
                .setTransferMode(AudioTrack.MODE_STATIC)
                .build()

            track.write(samples, 0, samples.size)
            track.play()
            Thread.sleep(1050L)
            track.stop()
            track.release()
            Log.d(TAG, "已发送蓝牙音箱防休眠 1 秒保活脉冲")
        }.onFailure { e ->
            Log.w(TAG, "蓝牙音箱保活脉冲发送失败", e)
        }
    }
}
