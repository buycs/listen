package com.xunting.media

import android.bluetooth.BluetoothClass
import android.media.AudioDeviceInfo
import kotlinx.serialization.Serializable
import java.time.LocalTime

/**
 * 蓝牙/外接音频设备业务分类（仅用于播放/暂停状态流转决策）
 */
enum class BluetoothDeviceCategory {
    SPEAKER,
    HEADPHONES
}

/** 音频设备断开时的播放状态流转决策 */
enum class DisconnectPlaybackDecision {
    PAUSE_AND_PERSIST,
    KEEP_PLAYING,
    KEEP_PAUSED
}

/** 蓝牙设备连接时的播放状态流转决策 */
enum class ConnectPlaybackDecision {
    SEAMLESS_CONTINUE_IF_PLAYING,
    NO_CHANGE
}

/** 手动测试连接居家蓝牙音箱的结果（附带简洁正式的中文提示） */
enum class HomeSpeakerConnectResult(val userMessage: String) {
    ALREADY_CONNECTED("音箱已连接"),
    CONNECT_REQUESTED("已发起连接，请稍候"),
    NO_SPEAKER_CONFIGURED("尚未指定居家蓝牙音箱"),
    BLUETOOTH_DISABLED("蓝牙未开启，请先开启蓝牙"),
    MISSING_PERMISSION("需要蓝牙权限才能连接音箱"),
    DEVICE_NOT_BONDED("该音箱尚未与手机配对，请先在系统蓝牙设置中完成配对"),
    SYSTEM_RESTRICTED("系统暂时限制了自动连接，请手动在蓝牙设置中连接"),
    PROXY_UNAVAILABLE("蓝牙服务暂未就绪，请稍后重试")
}

/**
 * 内存与本地持久化的蓝牙音频设备元数据：
 * 在设备连接/活跃期持续缓存，确保断开瞬间仍可精准查到刚断开设备的 MAC、名称与设备类型。
 */
@Serializable
data class TrackedBluetoothDevice(
    val macAddress: String,
    val name: String,
    val deviceClass: Int = 0,
    val lastSeenAtMs: Long = 0L
)

/**
 * 蓝牙音箱与蓝牙耳机连接/断开差异化播放状态控制纯策略（便于 JUnit 单元测试完整覆盖）
 */
object BluetoothPlaybackPolicy {

    /** 音箱默认识别关键词（不区分大小写，全项目唯一真相源） */
    private val SPEAKER_KEYWORDS = listOf(
        "音箱",
        "音响",
        "speaker",
        "小爱",
        "xiaoai",
        "sound",
        "home",
        "jbl",
        "marshall",
        "bose",
        "天猫精灵",
        "小度"
    )

    /** 深夜防打扰起始时刻（23:00） */
    private val QUIET_START = LocalTime.of(23, 0)

    /** 深夜防打扰结束时刻（06:30） */
    private val QUIET_END = LocalTime.of(6, 30)

    fun normalizeMac(macAddress: String?): String =
        macAddress?.trim()?.uppercase().orEmpty()

    /**
     * 默认设备类型推断：
     * - deviceClass 为 AUDIO_VIDEO_LOUDSPEAKER / AUDIO_VIDEO_HIFI_AUDIO，或名称含音箱关键词 -> SPEAKER；
     * - 其余蓝牙设备（耳机、耳麦、未知类型）一律默认 -> HEADPHONES。
     */
    fun inferDefaultCategory(deviceClass: Int, name: String?): BluetoothDeviceCategory {
        if (deviceClass == BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER ||
            deviceClass == BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO
        ) {
            return BluetoothDeviceCategory.SPEAKER
        }
        val lowerName = name?.trim()?.lowercase().orEmpty()
        if (lowerName.isNotEmpty() && SPEAKER_KEYWORDS.any { lowerName.contains(it) }) {
            return BluetoothDeviceCategory.SPEAKER
        }
        return BluetoothDeviceCategory.HEADPHONES
    }

    /**
     * 综合解析设备最终分类：
     * 1. 有线耳机一律归类为 HEADPHONES；
     * 2. 按 MAC 地址持久化的用户手动标记优先级最高；
     * 3. 否则走默认设备类 + 名称关键词推断。
     */
    fun resolveCategory(
        macAddress: String?,
        deviceClass: Int,
        name: String?,
        manualOverrides: Map<String, String>,
        isWiredHeadset: Boolean = false
    ): BluetoothDeviceCategory {
        if (isWiredHeadset) return BluetoothDeviceCategory.HEADPHONES
        val key = normalizeMac(macAddress)
        if (key.isNotEmpty()) {
            when (manualOverrides[key]?.trim()?.uppercase()) {
                BluetoothDeviceCategory.SPEAKER.name -> return BluetoothDeviceCategory.SPEAKER
                BluetoothDeviceCategory.HEADPHONES.name -> return BluetoothDeviceCategory.HEADPHONES
            }
        }
        return inferDefaultCategory(deviceClass, name)
    }

    /**
     * 统一蓝牙音频输出类型解析（供 AudioEffectController 复用单一真相源）：
     * 1. 用户按 MAC 地址设置的手动覆盖优先级最高，无论名称或设备类如何均以手动标记为准；
     * 2. 未命中手动覆盖时，优先采信 BLE 明确音频类型（TYPE_BLE_SPEAKER / TYPE_BLE_HEADSET）；
     * 3. 其余按 BluetoothClass.Device 与统一音箱关键词推断，未知设备一律归为 BT_HEADSET 优先护耳。
     */
    @Suppress("InlinedApi")
    fun resolveBluetoothAudioOutputType(
        audioDeviceType: Int,
        macAddress: String?,
        deviceClass: Int,
        deviceName: String?,
        manualOverrides: Map<String, String>
    ): AudioOutputType {
        val key = normalizeMac(macAddress)
        if (key.isNotEmpty()) {
            when (manualOverrides[key]?.trim()?.uppercase()) {
                BluetoothDeviceCategory.SPEAKER.name -> return AudioOutputType.BT_SPEAKER
                BluetoothDeviceCategory.HEADPHONES.name -> return AudioOutputType.BT_HEADSET
            }
        }
        return when (audioDeviceType) {
            AudioDeviceInfo.TYPE_BLE_SPEAKER -> AudioOutputType.BT_SPEAKER
            AudioDeviceInfo.TYPE_BLE_HEADSET -> AudioOutputType.BT_HEADSET
            else -> when (inferDefaultCategory(deviceClass, deviceName)) {
                BluetoothDeviceCategory.SPEAKER -> AudioOutputType.BT_SPEAKER
                BluetoothDeviceCategory.HEADPHONES -> AudioOutputType.BT_HEADSET
            }
        }
    }

    /** 判断给定时刻是否处于深夜防打扰时段（23:00 ~ 06:30） */
    fun isQuietHours(localTime: LocalTime): Boolean {
        return !localTime.isBefore(QUIET_START) || localTime.isBefore(QUIET_END)
    }

    /**
     * 断开事件播控决策（按设备维度精确判定）：
     * 1. 有线耳机一律立即暂停并落盘；
     * 2. 已指定居家蓝牙音箱时，仅该指定音箱断开且开启「断开时继续播放」才按原播放态续播/保持暂停，
     *    其余蓝牙设备（耳机、其他音箱、未知设备）断开一律立即暂停并落盘；
     * 3. 尚未指定居家蓝牙音箱时保持安全兜底：仅蓝牙音箱且开启开关才允许继续，耳机/未知设备必暂停。
     */
    fun decideOnDisconnect(
        disconnectedMac: String?,
        disconnectedCategory: BluetoothDeviceCategory,
        isWiredHeadset: Boolean,
        homeBtSpeakerMac: String,
        continueOnSpeakerDisconnect: Boolean,
        wasPlaying: Boolean
    ): DisconnectPlaybackDecision {
        if (isWiredHeadset) {
            return DisconnectPlaybackDecision.PAUSE_AND_PERSIST
        }
        val normalizedHomeMac = normalizeMac(homeBtSpeakerMac)
        if (normalizedHomeMac.isNotEmpty()) {
            val matchesHomeSpeaker = normalizeMac(disconnectedMac) == normalizedHomeMac
            if (!matchesHomeSpeaker || !continueOnSpeakerDisconnect) {
                return DisconnectPlaybackDecision.PAUSE_AND_PERSIST
            }
            return if (wasPlaying) {
                DisconnectPlaybackDecision.KEEP_PLAYING
            } else {
                DisconnectPlaybackDecision.KEEP_PAUSED
            }
        }
        if (disconnectedCategory == BluetoothDeviceCategory.SPEAKER && continueOnSpeakerDisconnect) {
            return if (wasPlaying) {
                DisconnectPlaybackDecision.KEEP_PLAYING
            } else {
                DisconnectPlaybackDecision.KEEP_PAUSED
            }
        }
        return DisconnectPlaybackDecision.PAUSE_AND_PERSIST
    }

    /**
     * 连接事件播控决策：
     * 仅当连上蓝牙音箱且连前正在播放时保持/无缝切出；
     * 原本处于暂停（手动暂停或临时暂停）或空待机状态时绝不主动开播。
     */
    fun decideOnConnect(
        connectedCategory: BluetoothDeviceCategory,
        wasPlaying: Boolean
    ): ConnectPlaybackDecision {
        return if (connectedCategory == BluetoothDeviceCategory.SPEAKER && wasPlaying) {
            ConnectPlaybackDecision.SEAMLESS_CONTINUE_IF_PLAYING
        } else {
            ConnectPlaybackDecision.NO_CHANGE
        }
    }
}

/**
 * 按设备维度去重的断开事件防抖器：
 * 同一设备 key 在窗口期内重复回调返回 false；不同设备 key 互不误吞，各自独立生效。
 */
class BluetoothDisconnectDeduplicator(private val windowMs: Long = 1_500L) {

    companion object {
        const val KEY_WIRED = "WIRED"
        const val KEY_UNKNOWN = "UNKNOWN"

        fun buildDeviceKey(
            macAddress: String?,
            isWiredHeadset: Boolean,
            fallbackName: String? = null
        ): String {
            if (isWiredHeadset) return KEY_WIRED
            val normalizedMac = BluetoothPlaybackPolicy.normalizeMac(macAddress)
            if (normalizedMac.isNotEmpty()) return normalizedMac
            val cleanName = fallbackName?.trim()?.uppercase().orEmpty()
            if (cleanName.isNotEmpty()) return "NAME:$cleanName"
            return KEY_UNKNOWN
        }
    }

    private val lastHandledElapsedByKey = mutableMapOf<String, Long>()

    /** 返回 true 表示本次事件应处理；返回 false 表示窗口内同设备重复事件应忽略 */
    fun shouldHandle(deviceKey: String, nowElapsedMs: Long): Boolean {
        val key = deviceKey.trim().uppercase().ifEmpty { KEY_UNKNOWN }
        val last = lastHandledElapsedByKey[key]
        if (last != null && nowElapsedMs >= last && nowElapsedMs - last < windowMs) {
            return false
        }
        lastHandledElapsedByKey[key] = nowElapsedMs
        return true
    }

    fun reset() {
        lastHandledElapsedByKey.clear()
    }
}
