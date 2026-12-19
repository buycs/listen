package com.xunting.media

import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.media.audiofx.DynamicsProcessing
import android.media.audiofx.LoudnessEnhancer
import android.os.Build
import android.util.Log

/**
 * 本机外放「户外扩音 / 软件增益」档位：
 * - OFF：关闭，0 dB（0 mB）
 * - MILD：轻度补偿，+4 dB（400 mB）
 * - OUTDOOR：户外主力档，+8 dB（800 mB）
 * - MAX：强力档，+12 dB（1200 mB，配合强压限防破音）
 */
enum class AudioBoostLevel(
    val label: String,
    val gainDb: Float,
    val gainMb: Int
) {
    OFF("关", 0f, 0),
    MILD("轻度", 4f, 400),
    OUTDOOR("户外", 8f, 800),
    MAX("强力", 12f, 1200);

    companion object {
        /** 规范化偏好字符串：去首尾空白、枚举名大小写不敏感匹配，空值或非法值兜底回退 OFF */
        fun fromStored(raw: String?): AudioBoostLevel {
            val cleaned = raw?.trim().orEmpty()
            if (cleaned.isEmpty()) return OFF
            return entries.firstOrNull { it.name.equals(cleaned, ignoreCase = true) } ?: OFF
        }
    }
}

/**
 * 外放扩音生效路由：仅 PHONE_SPEAKER 本机扬声器外放允许扩音，其余一律视为外设自动旁路。
 */
enum class AudioBoostRoute {
    PHONE_SPEAKER,
    BLUETOOTH_SPEAKER,
    BLUETOOTH_HEADSET,
    WIRED_HEADSET,
    USB_AUDIO,
    OTHER_EXTERNAL;

    val isExternal: Boolean
        get() = this != PHONE_SPEAKER
}

data class AudioBoostPreEqBand(
    val cutoffHz: Float,
    val gainDb: Float
)

/**
 * 一次外放扩音 + 响度均衡协调后的完整 DSP 决策（纯数据，可单测）。
 */
data class AudioBoostResolution(
    val selectedLevel: AudioBoostLevel,
    val effectiveLevel: AudioBoostLevel,
    val bypassedByExternalDevice: Boolean,
    val boostActive: Boolean,
    val loudnessNormEnabled: Boolean,
    val mergeLoudnessNorm: Boolean,
    val inputGainDb: Float,
    val limiterEnabled: Boolean,
    val limiterThresholdDb: Float,
    val limiterRatio: Float,
    val limiterAttackMs: Float,
    val limiterReleaseMs: Float,
    val limiterPostGainDb: Float,
    val preEqBands: List<AudioBoostPreEqBand>,
    val mbcPreGainDb: Float,
    val mbcPostGainDb: Float,
    val loudnessEnhancerGainMb: Int
)

/**
 * 外放扩音纯策略：
 * 1. 仅本机扬声器路由生效；蓝牙 / 有线 / USB / 其它外设一律旁路（不修改用户档位记忆）；
 * 2. 防破音优先：Limiter 阈値 -1 dB、10:1、快启 1ms、释放 60ms，按档位设置 inputGain；
 * 3. OUTDOOR / MAX 启用 Pre-EQ：<180Hz 衰减 -5 dB 减少单扬声器发闷震颤，2.8kHz 人声提亮 +2.5 dB；
 * 4. 与响度均衡共存时合并到同一套 DSP：不叠加两份 Pre-EQ / 增益，限制 inputGain 峰值并保留轻微 postGain 余量。
 */
object AudioBoostPolicy {
    const val LIMITER_THRESHOLD_DB = -1.0f
    const val LIMITER_RATIO = 10f
    const val LIMITER_ATTACK_MS = 1f
    const val LIMITER_RELEASE_MS = 60f

    /** 与响度均衡同时开启时，总 inputGain 峰值上限（防止叠爆削波） */
    const val MERGED_INPUT_GAIN_CAP_DB = 9.0f
    /** 与响度均衡合并时限幅器输出轻微回退，给瞬态峰值留余量 */
    const val MERGED_LIMITER_POST_GAIN_DB = -0.5f
    /** 合并时 MBC 预增益归零，避免与扩音 inputGain 双倍叠加 */
    const val MBC_PRE_GAIN_DB = 0f
    const val MBC_POST_GAIN_DB = 0f

    const val LOW_BAND_CUTOFF_HZ = 180f
    const val LOW_BAND_GAIN_DB = -5.0f
    const val VOICE_BAND_CUTOFF_HZ = 2800f
    const val VOICE_BAND_GAIN_DB = 2.5f
    const val HIGH_BAND_CUTOFF_HZ = 12000f
    const val HIGH_BAND_GAIN_DB = 0.5f

    private val BOOST_PRE_EQ_BANDS = listOf(
        AudioBoostPreEqBand(LOW_BAND_CUTOFF_HZ, LOW_BAND_GAIN_DB),
        AudioBoostPreEqBand(VOICE_BAND_CUTOFF_HZ, VOICE_BAND_GAIN_DB),
        AudioBoostPreEqBand(HIGH_BAND_CUTOFF_HZ, HIGH_BAND_GAIN_DB)
    )

    fun resolveRoute(
        outputType: AudioOutputType,
        usbAudioConnected: Boolean = false
    ): AudioBoostRoute {
        if (usbAudioConnected) return AudioBoostRoute.USB_AUDIO
        return when (outputType) {
            AudioOutputType.SPEAKER -> AudioBoostRoute.PHONE_SPEAKER
            AudioOutputType.BT_SPEAKER -> AudioBoostRoute.BLUETOOTH_SPEAKER
            AudioOutputType.BT_HEADSET -> AudioBoostRoute.BLUETOOTH_HEADSET
            AudioOutputType.WIRED_HEADSET -> AudioBoostRoute.WIRED_HEADSET
        }
    }

    fun resolve(
        selectedLevel: AudioBoostLevel,
        route: AudioBoostRoute,
        loudnessNormEnabled: Boolean
    ): AudioBoostResolution {
        val external = route.isExternal
        val bypassed = external && selectedLevel != AudioBoostLevel.OFF
        val effective = if (external) AudioBoostLevel.OFF else selectedLevel
        val boostActive = effective != AudioBoostLevel.OFF
        val merged = boostActive && loudnessNormEnabled
        val inputGain = when {
            !boostActive -> 0f
            merged -> minOf(effective.gainDb, MERGED_INPUT_GAIN_CAP_DB)
            else -> effective.gainDb
        }
        val preEq = when (effective) {
            AudioBoostLevel.OUTDOOR, AudioBoostLevel.MAX -> BOOST_PRE_EQ_BANDS
            else -> emptyList()
        }
        return AudioBoostResolution(
            selectedLevel = selectedLevel,
            effectiveLevel = effective,
            bypassedByExternalDevice = bypassed,
            boostActive = boostActive,
            loudnessNormEnabled = loudnessNormEnabled,
            mergeLoudnessNorm = merged,
            inputGainDb = inputGain,
            limiterEnabled = boostActive,
            limiterThresholdDb = LIMITER_THRESHOLD_DB,
            limiterRatio = LIMITER_RATIO,
            limiterAttackMs = LIMITER_ATTACK_MS,
            limiterReleaseMs = LIMITER_RELEASE_MS,
            limiterPostGainDb = if (merged) MERGED_LIMITER_POST_GAIN_DB else 0f,
            preEqBands = preEq,
            mbcPreGainDb = MBC_PRE_GAIN_DB,
            mbcPostGainDb = MBC_POST_GAIN_DB,
            loudnessEnhancerGainMb = if (boostActive) effective.gainMb else 0
        )
    }

    @Suppress("InlinedApi")
    fun isUsbAudioDeviceType(deviceType: Int): Boolean =
        deviceType == AudioDeviceInfo.TYPE_USB_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_USB_DEVICE ||
            deviceType == AudioDeviceInfo.TYPE_USB_ACCESSORY

    @Suppress("InlinedApi")
    fun isBluetoothAudioDeviceType(deviceType: Int): Boolean =
        deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP ||
            deviceType == AudioDeviceInfo.TYPE_BLUETOOTH_SCO ||
            deviceType == AudioDeviceInfo.TYPE_BLE_HEADSET ||
            deviceType == AudioDeviceInfo.TYPE_BLE_SPEAKER ||
            deviceType == AudioDeviceInfo.TYPE_BLE_BROADCAST

    /** 任何有线 / USB / 蓝牙 / BLE / 线路 / HDMI 输出均视为外设，触发扩音自动旁路 */
    @Suppress("InlinedApi")
    fun isExternalDeviceType(deviceType: Int): Boolean {
        if (isUsbAudioDeviceType(deviceType)) return true
        if (isBluetoothAudioDeviceType(deviceType)) return true
        return when (deviceType) {
            AudioDeviceInfo.TYPE_WIRED_HEADSET,
            AudioDeviceInfo.TYPE_WIRED_HEADPHONES,
            AudioDeviceInfo.TYPE_LINE_ANALOG,
            AudioDeviceInfo.TYPE_LINE_DIGITAL,
            AudioDeviceInfo.TYPE_HDMI,
            AudioDeviceInfo.TYPE_HDMI_ARC,
            AudioDeviceInfo.TYPE_HDMI_EARC,
            AudioDeviceInfo.TYPE_AUX_LINE,
            AudioDeviceInfo.TYPE_DOCK -> true
            else -> false
        }
    }
}

/**
 * 外放扩音特效生命周期管理器：
 * - API 28+ 优先使用单套 DynamicsProcessing（Limiter + Pre-EQ + 可选 MBC 合并 + inputGain）；
 * - API < 28、ROM 不支持或任何调用异常时静默降级为 LoudnessEnhancer（0 / 400 / 800 / 1200 mB）；
 * - 所有特效初始化 / 参数设置 / 释放 / 绑定全部 runCatching 包裹，零崩溃降级。
 * 注意：由 AudioEffectController 统一协调调用，保证同一 audioSessionId 上只存在一套 DSP 实例。
 */
class AudioBoostManager {
    companion object {
        private const val TAG = "AudioBoostManager"
        private const val CHANNEL_COUNT = 2
        private const val MBC_BAND_COUNT = 3
        private val MBC_CUTOFFS = floatArrayOf(300f, 3000f, 16000f)
    }

    private var dynamicsProcessing: DynamicsProcessing? = null
    private var loudnessEnhancer: LoudnessEnhancer? = null

    val isEffectCreated: Boolean
        get() = dynamicsProcessing != null || loudnessEnhancer != null

    val isEffectActive: Boolean
        get() = dynamicsProcessing?.enabled == true || loudnessEnhancer?.enabled == true

    /**
     * 绑定到指定 audioSessionId 并应用扩音决策。
     * @return true 表示成功启用 DynamicsProcessing；false 表示已降级 LoudnessEnhancer 或静默失败。
     */
    fun applyBoost(audioSessionId: Int, resolution: AudioBoostResolution): Boolean {
        release()
        if (!resolution.boostActive) return false
        if (audioSessionId <= 0 || audioSessionId == AudioManager.AUDIO_SESSION_ID_GENERATE) return false

        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val ok = runCatching { applyDynamicsProcessing(audioSessionId, resolution) }
                .onFailure { e ->
                    Log.w(TAG, "DynamicsProcessing 外放扩音初始化失败，自动降级 LoudnessEnhancer", e)
                    releaseDynamicsProcessing()
                }
                .getOrDefault(false)
            if (ok) return true
        }
        applyLoudnessEnhancerFallback(audioSessionId, resolution)
        return false
    }

    private fun applyDynamicsProcessing(
        audioSessionId: Int,
        resolution: AudioBoostResolution
    ): Boolean {
        val eqBands = resolution.preEqBands
        val usePreEq = eqBands.isNotEmpty()
        val useMbc = resolution.mergeLoudnessNorm
        val config = DynamicsProcessing.Config.Builder(
            DynamicsProcessing.VARIANT_FAVOR_FREQUENCY_RESOLUTION,
            CHANNEL_COUNT,
            usePreEq, eqBands.size,
            useMbc, if (useMbc) MBC_BAND_COUNT else 0,
            false, 0,
            true
        ).build()

        val dp = DynamicsProcessing(0, audioSessionId, config)
        dynamicsProcessing = dp
        dp.setInputGainAllChannelsTo(resolution.inputGainDb)

        eqBands.forEachIndexed { idx, band ->
            dp.setPreEqBandAllChannelsTo(
                idx,
                DynamicsProcessing.EqBand(true, band.cutoffHz, band.gainDb)
            )
        }

        if (useMbc) {
            // 与响度均衡合并：保留多频带软压缩，但 preGain/postGain 归零，避免与扩音增益双倍叠加
            MBC_CUTOFFS.forEachIndexed { idx, cutoff ->
                dp.setMbcBandAllChannelsTo(
                    idx,
                    DynamicsProcessing.MbcBand(
                        true,
                        cutoff,
                        15f,
                        120f,
                        2.5f,
                        -22f,
                        6f,
                        -55f,
                        1.0f,
                        resolution.mbcPreGainDb,
                        resolution.mbcPostGainDb
                    )
                )
            }
        }

        dp.setLimiterAllChannelsTo(
            DynamicsProcessing.Limiter(
                true,
                true,
                0,
                resolution.limiterAttackMs,
                resolution.limiterReleaseMs,
                resolution.limiterRatio,
                resolution.limiterThresholdDb,
                resolution.limiterPostGainDb
            )
        )
        dp.enabled = true
        Log.i(
            TAG,
            "DynamicsProcessing 外放扩音已启用: level=${resolution.effectiveLevel} " +
                "inputGain=${resolution.inputGainDb}dB merged=${resolution.mergeLoudnessNorm}"
        )
        return true
    }

    private fun applyLoudnessEnhancerFallback(
        audioSessionId: Int,
        resolution: AudioBoostResolution
    ) {
        releaseDynamicsProcessing()
        val gainMb = resolution.loudnessEnhancerGainMb
        if (gainMb <= 0) return
        runCatching {
            val le = LoudnessEnhancer(audioSessionId)
            loudnessEnhancer = le
            le.setTargetGain(gainMb)
            le.enabled = true
            Log.i(TAG, "LoudnessEnhancer 兜底已启用: gain=${gainMb}mB")
        }.onFailure { e ->
            Log.w(TAG, "LoudnessEnhancer 兜底失败，静默降级", e)
            releaseLoudnessEnhancer()
        }
    }

    fun release() {
        releaseDynamicsProcessing()
        releaseLoudnessEnhancer()
    }

    private fun releaseDynamicsProcessing() {
        runCatching { dynamicsProcessing?.enabled = false }
        runCatching { dynamicsProcessing?.release() }
        dynamicsProcessing = null
    }

    private fun releaseLoudnessEnhancer() {
        // OFF / 外设旁路：先关闭并将增益归 0，再释放，确保不残留任何扩音
        runCatching { loudnessEnhancer?.enabled = false }
        runCatching { loudnessEnhancer?.setTargetGain(0) }
        runCatching { loudnessEnhancer?.release() }
        loudnessEnhancer = null
    }
}
