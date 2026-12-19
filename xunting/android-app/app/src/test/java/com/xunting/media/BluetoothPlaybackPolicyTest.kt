package com.xunting.media

import android.bluetooth.BluetoothClass
import android.media.AudioDeviceInfo
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalTime

class BluetoothPlaybackPolicyTest {

    private val homeMac = "AA:BB:CC:DD:EE:FF"

    @Test
    fun `bluetooth headphones and unknown devices default to HEADPHONES and pause on disconnect`() {
        val catHeadphones = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = "AA:BB:CC:DD:EE:01",
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_HEADPHONES,
            name = "AirPods Pro",
            manualOverrides = emptyMap()
        )
        val catHandsfree = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = "AA:BB:CC:DD:EE:02",
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_HANDSFREE,
            name = "Sony WF-1000XM5",
            manualOverrides = emptyMap()
        )
        val catUnknown = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = "AA:BB:CC:DD:EE:03",
            deviceClass = 0,
            name = "My BT Device",
            manualOverrides = emptyMap()
        )

        assertEquals(BluetoothDeviceCategory.HEADPHONES, catHeadphones)
        assertEquals(BluetoothDeviceCategory.HEADPHONES, catHandsfree)
        assertEquals(BluetoothDeviceCategory.HEADPHONES, catUnknown)

        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "AA:BB:CC:DD:EE:01",
                disconnectedCategory = catHeadphones,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "AA:BB:CC:DD:EE:03",
                disconnectedCategory = catUnknown,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `wired headset always resolves to HEADPHONES and pauses on disconnect`() {
        val category = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = "AA:BB:CC:DD:EE:01",
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            name = "小爱音箱",
            manualOverrides = mapOf("AA:BB:CC:DD:EE:01" to BluetoothDeviceCategory.SPEAKER.name),
            isWiredHeadset = true
        )
        assertEquals(BluetoothDeviceCategory.HEADPHONES, category)
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = null,
                disconnectedCategory = category,
                isWiredHeadset = true,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `bluetooth speaker inferred from deviceClass or keywords`() {
        val byLoudspeakerClass = BluetoothPlaybackPolicy.inferDefaultCategory(
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            name = "Device-A"
        )
        val byHifiClass = BluetoothPlaybackPolicy.inferDefaultCategory(
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_HIFI_AUDIO,
            name = "Device-B"
        )
        val byKeywords = listOf(
            "客厅音箱",
            "JBL Speaker",
            "小爱同学 Pro",
            "Huawei Sound X",
            "Google Home Mini"
        ).map { BluetoothPlaybackPolicy.inferDefaultCategory(deviceClass = 0, name = it) }

        assertEquals(BluetoothDeviceCategory.SPEAKER, byLoudspeakerClass)
        assertEquals(BluetoothDeviceCategory.SPEAKER, byHifiClass)
        byKeywords.forEach { assertEquals(BluetoothDeviceCategory.SPEAKER, it) }
    }

    @Test
    fun `1 specified speaker disconnect while playing keeps playing`() {
        val decision = BluetoothPlaybackPolicy.decideOnDisconnect(
            disconnectedMac = " aa:bb:cc:dd:ee:ff ",
            disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
            isWiredHeadset = false,
            homeBtSpeakerMac = homeMac,
            continueOnSpeakerDisconnect = true,
            wasPlaying = true
        )
        assertEquals(DisconnectPlaybackDecision.KEEP_PLAYING, decision)
    }

    @Test
    fun `2 specified speaker disconnect while paused stays paused`() {
        val decision = BluetoothPlaybackPolicy.decideOnDisconnect(
            disconnectedMac = homeMac,
            disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
            isWiredHeadset = false,
            homeBtSpeakerMac = homeMac,
            continueOnSpeakerDisconnect = true,
            wasPlaying = false
        )
        assertEquals(DisconnectPlaybackDecision.KEEP_PAUSED, decision)
    }

    @Test
    fun `3 non specified headphones other speaker and wired headset pause and persist when playing`() {
        // 非指定蓝牙耳机
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:01",
                disconnectedCategory = BluetoothDeviceCategory.HEADPHONES,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
        // 非指定蓝牙音箱
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:02",
                disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
        // 有线耳机（即便 MAC 碰巧与指定音箱一致也必须暂停）
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = homeMac,
                disconnectedCategory = BluetoothDeviceCategory.HEADPHONES,
                isWiredHeadset = true,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
        // 指定音箱断开但关闭「断开时继续播放」开关
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = homeMac,
                disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = false,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `unspecified home speaker keeps safe fallback for speaker and headphones`() {
        // 未指定音箱：蓝牙音箱且开关开启 -> 播放中继续，暂停保持暂停
        assertEquals(
            DisconnectPlaybackDecision.KEEP_PLAYING,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:02",
                disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
                isWiredHeadset = false,
                homeBtSpeakerMac = "",
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
        assertEquals(
            DisconnectPlaybackDecision.KEEP_PAUSED,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:02",
                disconnectedCategory = BluetoothDeviceCategory.SPEAKER,
                isWiredHeadset = false,
                homeBtSpeakerMac = "",
                continueOnSpeakerDisconnect = true,
                wasPlaying = false
            )
        )
        // 未指定音箱：耳机一律暂停
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:01",
                disconnectedCategory = BluetoothDeviceCategory.HEADPHONES,
                isWiredHeadset = false,
                homeBtSpeakerMac = "",
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `4 connecting specified speaker while playing keeps seamless continuation`() {
        assertEquals(
            ConnectPlaybackDecision.SEAMLESS_CONTINUE_IF_PLAYING,
            BluetoothPlaybackPolicy.decideOnConnect(
                connectedCategory = BluetoothDeviceCategory.SPEAKER,
                wasPlaying = true
            )
        )
        // 耳机连接不改变播放策略
        assertEquals(
            ConnectPlaybackDecision.NO_CHANGE,
            BluetoothPlaybackPolicy.decideOnConnect(
                connectedCategory = BluetoothDeviceCategory.HEADPHONES,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `5 connecting speaker while paused or temp paused never starts playback`() {
        assertEquals(
            ConnectPlaybackDecision.NO_CHANGE,
            BluetoothPlaybackPolicy.decideOnConnect(
                connectedCategory = BluetoothDeviceCategory.SPEAKER,
                wasPlaying = false
            )
        )
        assertEquals(
            ConnectPlaybackDecision.NO_CHANGE,
            BluetoothPlaybackPolicy.decideOnConnect(
                connectedCategory = BluetoothDeviceCategory.HEADPHONES,
                wasPlaying = false
            )
        )
    }

    @Test
    fun `6 disconnect deduplicator isolates different devices in same 1_5s window`() {
        val dedup = BluetoothDisconnectDeduplicator(windowMs = 1_500L)
        val speakerKey = BluetoothDisconnectDeduplicator.buildDeviceKey(
            macAddress = homeMac,
            isWiredHeadset = false
        )
        val headphoneKey = BluetoothDisconnectDeduplicator.buildDeviceKey(
            macAddress = "11:22:33:44:55:66",
            isWiredHeadset = false
        )
        val wiredKey = BluetoothDisconnectDeduplicator.buildDeviceKey(
            macAddress = null,
            isWiredHeadset = true
        )

        // 同一 1.5s 窗口内不同设备（音箱 + 耳机 + 有线耳机）各自独立生效，互不误吞
        assertTrue(dedup.shouldHandle(speakerKey, nowElapsedMs = 1_000L))
        assertTrue(dedup.shouldHandle(headphoneKey, nowElapsedMs = 1_200L))
        assertTrue(dedup.shouldHandle(wiredKey, nowElapsedMs = 1_400L))

        // 同一 MAC 1.5s 内重复广播正确去重
        assertFalse(dedup.shouldHandle(speakerKey, nowElapsedMs = 1_500L))
        assertFalse(dedup.shouldHandle(speakerKey, nowElapsedMs = 2_499L))

        // 超过 1.5s 窗口后同一设备可再次处理
        assertTrue(dedup.shouldHandle(speakerKey, nowElapsedMs = 2_500L))
    }

    @Test
    fun `disconnect deduplicator fallback keys by device name or unknown`() {
        val byName = BluetoothDisconnectDeduplicator.buildDeviceKey(
            macAddress = "",
            isWiredHeadset = false,
            fallbackName = "客厅音箱"
        )
        assertEquals("NAME:客厅音箱", byName)
        assertEquals(
            BluetoothDisconnectDeduplicator.KEY_UNKNOWN,
            BluetoothDisconnectDeduplicator.buildDeviceKey(
                macAddress = null,
                isWiredHeadset = false,
                fallbackName = "  "
            )
        )
    }

    @Test
    fun `manual MAC override takes precedence over automatic inference`() {
        val overrides = mapOf(
            "11:22:33:44:55:66" to BluetoothDeviceCategory.HEADPHONES.name,
            "AA:BB:CC:DD:EE:FF" to BluetoothDeviceCategory.SPEAKER.name
        )

        // 原本命中音箱类与“小爱”关键词，手动标为耳机后必须覆盖为 HEADPHONES 并断开暂停
        val speakerOverriddenToHeadphones = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = " 11:22:33:44:55:66 ",
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_LOUDSPEAKER,
            name = "小爱音箱",
            manualOverrides = overrides
        )
        assertEquals(BluetoothDeviceCategory.HEADPHONES, speakerOverriddenToHeadphones)
        assertEquals(
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = "11:22:33:44:55:66",
                disconnectedCategory = speakerOverriddenToHeadphones,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )

        // 原本无音箱关键词且设备类未知，手动标为音箱后必须覆盖为 SPEAKER
        val unknownOverriddenToSpeaker = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = "aa:bb:cc:dd:ee:ff",
            deviceClass = 0,
            name = "Marshall Emberton",
            manualOverrides = overrides
        )
        assertEquals(BluetoothDeviceCategory.SPEAKER, unknownOverriddenToSpeaker)
        assertEquals(
            DisconnectPlaybackDecision.KEEP_PLAYING,
            BluetoothPlaybackPolicy.decideOnDisconnect(
                disconnectedMac = homeMac,
                disconnectedCategory = unknownOverriddenToSpeaker,
                isWiredHeadset = false,
                homeBtSpeakerMac = homeMac,
                continueOnSpeakerDisconnect = true,
                wasPlaying = true
            )
        )
    }

    @Test
    fun `quiet hours policy boundaries remain unchanged`() {
        assertFalse(BluetoothPlaybackPolicy.isQuietHours(LocalTime.of(6, 30)))
        assertFalse(BluetoothPlaybackPolicy.isQuietHours(LocalTime.of(22, 59)))
        assertTrue(BluetoothPlaybackPolicy.isQuietHours(LocalTime.of(23, 0)))
        assertTrue(BluetoothPlaybackPolicy.isQuietHours(LocalTime.of(0, 30)))
        assertTrue(BluetoothPlaybackPolicy.isQuietHours(LocalTime.of(6, 29)))
    }

    @Test
    fun `home speaker connect results expose concise formal chinese messages`() {
        HomeSpeakerConnectResult.entries.forEach { result ->
            assertTrue(result.userMessage.isNotBlank())
            assertFalse(result.userMessage.contains("Proxy", ignoreCase = true))
            assertFalse(result.userMessage.contains("反射"))
        }
    }

    @Test
    fun `manual mac override drives AudioEffectController bluetooth classification as single source of truth`() {
        val speakerMac = "AA:BB:CC:DD:EE:01"
        val headsetMac = "AA:BB:CC:DD:EE:02"

        // 1. 名称像耳机（My Pods），手动按 MAC 覆盖为 SPEAKER -> AudioEffectController 必须识别为 BT_SPEAKER
        val (typeAsSpeaker, nameAsSpeaker) = AudioEffectController.resolveBluetoothOutput(
            audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            deviceAddress = speakerMac,
            productName = "My Pods",
            activeTrackedDevice = null,
            manualOverrides = mapOf(speakerMac to BluetoothDeviceCategory.SPEAKER.name)
        )
        assertEquals(AudioOutputType.BT_SPEAKER, typeAsSpeaker)
        assertEquals("My Pods", nameAsSpeaker)

        // 2. 名称含音箱品牌关键词（JBL Flip 6），手动按 MAC 覆盖为 HEADPHONES -> AudioEffectController 必须识别为 BT_HEADSET（触发护耳限流）
        val (typeAsHeadset, _) = AudioEffectController.resolveBluetoothOutput(
            audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            deviceAddress = headsetMac,
            productName = "JBL Flip 6",
            activeTrackedDevice = null,
            manualOverrides = mapOf(headsetMac to BluetoothDeviceCategory.HEADPHONES.name)
        )
        assertEquals(AudioOutputType.BT_HEADSET, typeAsHeadset)

        // 3. 系统返回伪地址 02:00:00:00:00:00 时，回退读取活跃蓝牙设备 MAC 与手动覆盖
        val tracked = TrackedBluetoothDevice(
            macAddress = speakerMac,
            name = "Desk BT",
            deviceClass = BluetoothClass.Device.AUDIO_VIDEO_WEARABLE_HEADSET
        )
        val (typeFromTracked, _) = AudioEffectController.resolveBluetoothOutput(
            audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            deviceAddress = "02:00:00:00:00:00",
            productName = "Desk BT",
            activeTrackedDevice = tracked,
            manualOverrides = mapOf(speakerMac to BluetoothDeviceCategory.SPEAKER.name)
        )
        assertEquals(AudioOutputType.BT_SPEAKER, typeFromTracked)

        // 4. 无手动覆盖时统一复用 BluetoothPlaybackPolicy（含 jbl/marshall/bose 等关键词）
        val (typeByKeyword, _) = AudioEffectController.resolveBluetoothOutput(
            audioDeviceType = AudioDeviceInfo.TYPE_BLUETOOTH_A2DP,
            deviceAddress = "AA:BB:CC:DD:EE:99",
            productName = "Marshall Emberton",
            activeTrackedDevice = null,
            manualOverrides = emptyMap()
        )
        assertEquals(AudioOutputType.BT_SPEAKER, typeByKeyword)
    }
}
