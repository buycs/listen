package com.xunting.media

import android.bluetooth.BluetoothClass
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 当前声音输出通道判定纯策略测试
 */
class AudioOutputChannelPolicyTest {

    @Test
    fun `manual MAC override as SPEAKER overrides unknown device default`() {
        val state = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "AA:BB:CC:DD:EE:01",
                deviceClass = 0,
                name = "Mystery Box"
            ),
            wiredHeadsetActive = false,
            manualOverrides = mapOf("AA:BB:CC:DD:EE:01" to BluetoothDeviceCategory.SPEAKER.name)
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_SPEAKER, state.type)
        assertEquals("蓝牙音箱", state.label)
        assertEquals("Mystery Box", state.deviceName)
    }

    @Test
    fun `manual MAC override as HEADPHONES overrides XiaoAi speaker name inference`() {
        val state = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "11:22:33:44:55:66",
                deviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                name = "小爱音箱"
            ),
            wiredHeadsetActive = false,
            manualOverrides = mapOf("11:22:33:44:55:66" to BluetoothDeviceCategory.HEADPHONES.name)
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_HEADPHONES, state.type)
        assertEquals("蓝牙耳机", state.label)
        assertEquals("小爱音箱", state.deviceName)
    }

    @Test
    fun `loudspeaker device class or speaker keyword resolves BLUETOOTH_SPEAKER`() {
        val byClass = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "AA:BB:CC:DD:EE:02",
                deviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
                name = "Device-A"
            ),
            wiredHeadsetActive = false
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_SPEAKER, byClass.type)
        assertEquals("蓝牙音箱", byClass.label)
        assertEquals("Device-A", byClass.deviceName)

        val byKeyword = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "AA:BB:CC:DD:EE:03",
                deviceClass = 0,
                name = "小爱音箱 Pro"
            ),
            wiredHeadsetActive = false
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_SPEAKER, byKeyword.type)
        assertEquals("蓝牙音箱", byKeyword.label)
        assertEquals("小爱音箱 Pro", byKeyword.deviceName)
    }

    @Test
    fun `bluetooth headphones and unknown bluetooth default to BLUETOOTH_HEADPHONES`() {
        val headphones = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "AA:BB:CC:DD:EE:04",
                deviceClass = BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
                name = "AirPods Pro"
            ),
            wiredHeadsetActive = false
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_HEADPHONES, headphones.type)
        assertEquals("蓝牙耳机", headphones.label)
        assertEquals("AirPods Pro", headphones.deviceName)

        val unknown = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = BluetoothAudioDeviceInput(
                macAddress = "AA:BB:CC:DD:EE:05",
                deviceClass = 0,
                name = "My BT Device"
            ),
            wiredHeadsetActive = false
        )
        assertEquals(ReportedAudioOutputType.BLUETOOTH_HEADPHONES, unknown.type)
        assertEquals("蓝牙耳机", unknown.label)
        assertEquals("My BT Device", unknown.deviceName)
    }

    @Test
    fun `wired headset resolves WIRED_HEADSET with empty device name`() {
        val state = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = null,
            wiredHeadsetActive = true
        )
        assertEquals(ReportedAudioOutputType.WIRED_HEADSET, state.type)
        assertEquals("有线耳机", state.label)
        assertEquals("", state.deviceName)
    }

    @Test
    fun `phone speaker resolves PHONE_SPEAKER`() {
        val state = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = null,
            wiredHeadsetActive = false
        )
        assertEquals(ReportedAudioOutputType.PHONE_SPEAKER, state.type)
        assertEquals("手机外放", state.label)
        assertEquals("", state.deviceName)
    }
}
