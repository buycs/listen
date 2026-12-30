package com.xunting.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * 上报给远端的当前声音输出通道类型（独立于内部播放控制用的 AudioOutputType，避免破坏现有播控逻辑）
 */
enum class ReportedAudioOutputType(val label: String) {
    BLUETOOTH_SPEAKER("蓝牙音箱"),
    BLUETOOTH_HEADPHONES("蓝牙耳机"),
    WIRED_HEADSET("有线耳机"),
    PHONE_SPEAKER("手机外放")
}

data class ReportedAudioOutputState(
    val type: ReportedAudioOutputType = ReportedAudioOutputType.PHONE_SPEAKER,
    val label: String = type.label,
    val deviceName: String = ""
)

/** 蓝牙音频设备判定输入（纯数据） */
data class BluetoothAudioDeviceInput(
    val macAddress: String = "",
    val deviceClass: Int = 0,
    val name: String = ""
)

/**
 * 当前声音输出通道判定纯策略：
 * 1) 活跃蓝牙 A2DP/蓝牙音频设备优先（复用 BluetoothPlaybackPolicy.resolveCategory 的分类与手动 MAC 覆盖规则）；
 * 2) 否则活跃有线耳机（有线耳麦/耳机/USB 耳机）；
 * 3) 否则本机扬声器外放。
 */
object AudioOutputChannelPolicy {

    fun resolve(
        bluetoothDevice: BluetoothAudioDeviceInput?,
        wiredHeadsetActive: Boolean,
        manualOverrides: Map<String, String> = emptyMap()
    ): ReportedAudioOutputState {
        if (bluetoothDevice != null) {
            val category = BluetoothPlaybackPolicy.resolveCategory(
                macAddress = bluetoothDevice.macAddress,
                deviceClass = bluetoothDevice.deviceClass,
                name = bluetoothDevice.name,
                manualOverrides = manualOverrides,
                isWiredHeadset = false
            )
            val type = when (category) {
                BluetoothDeviceCategory.SPEAKER -> ReportedAudioOutputType.BLUETOOTH_SPEAKER
                BluetoothDeviceCategory.HEADPHONES -> ReportedAudioOutputType.BLUETOOTH_HEADPHONES
            }
            return ReportedAudioOutputState(
                type = type,
                label = type.label,
                deviceName = bluetoothDevice.name.trim()
            )
        }
        if (wiredHeadsetActive) {
            return ReportedAudioOutputState(
                type = ReportedAudioOutputType.WIRED_HEADSET,
                label = ReportedAudioOutputType.WIRED_HEADSET.label,
                deviceName = ""
            )
        }
        return ReportedAudioOutputState(
            type = ReportedAudioOutputType.PHONE_SPEAKER,
            label = ReportedAudioOutputType.PHONE_SPEAKER.label,
            deviceName = ""
        )
    }
}

/**
 * 当前声音输出通道共享状态中心：播放服务实时发布，遥测构建器只读上报。
 */
object AudioOutputChannelHub {
    private val _state = MutableStateFlow(ReportedAudioOutputState())
    val state: StateFlow<ReportedAudioOutputState> = _state.asStateFlow()

    /** 仅当 (type, label, deviceName) 真正变化时更新并返回 true */
    fun updateIfChanged(next: ReportedAudioOutputState): Boolean {
        val current = _state.value
        if (current.type == next.type &&
            current.label == next.label &&
            current.deviceName == next.deviceName
        ) {
            return false
        }
        _state.value = next
        return true
    }
}
