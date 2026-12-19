package com.xunting.media

import android.media.AudioDeviceInfo
import com.xunting.data.prefs.XuntingPreferences
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 外放扩音纯策略与参数映射测试：
 * 1. 4 档增益 / Limiter / Pre-EQ 参数；
 * 2. 护耳红线：仅本机扬声器生效，任何蓝牙 / 有线 / USB 外设接入立即旁路且不改写档位记忆；
 * 3. 偏好字符串规范化与非法值兜底；
 * 4. 与响度均衡共存时的融合策略（不双倍叠爆、旁路时保留响度均衡）。
 */
class AudioBoostManagerTest {

    private fun resolveOnSpeaker(
        level: AudioBoostLevel,
        loudnessNorm: Boolean = false
    ): AudioBoostResolution = AudioBoostPolicy.resolve(
        selectedLevel = level,
        route = AudioBoostRoute.PHONE_SPEAKER,
        loudnessNormEnabled = loudnessNorm
    )

    // ==================== 1. 4 档增益与 DSP 参数映射 ====================

    @Test
    fun `level gain mapping is 0 400 800 1200 mB and 0 4 8 12 dB`() {
        assertEquals(0f, AudioBoostLevel.OFF.gainDb, 0.001f)
        assertEquals(0, AudioBoostLevel.OFF.gainMb)

        assertEquals(4f, AudioBoostLevel.MILD.gainDb, 0.001f)
        assertEquals(400, AudioBoostLevel.MILD.gainMb)

        assertEquals(8f, AudioBoostLevel.OUTDOOR.gainDb, 0.001f)
        assertEquals(800, AudioBoostLevel.OUTDOOR.gainMb)

        assertEquals(12f, AudioBoostLevel.MAX.gainDb, 0.001f)
        assertEquals(1200, AudioBoostLevel.MAX.gainMb)
    }

    @Test
    fun `OFF on speaker disables boost and produces zero gain`() {
        val r = resolveOnSpeaker(AudioBoostLevel.OFF)
        assertFalse(r.boostActive)
        assertFalse(r.bypassedByExternalDevice)
        assertEquals(AudioBoostLevel.OFF, r.effectiveLevel)
        assertEquals(0f, r.inputGainDb, 0.001f)
        assertFalse(r.limiterEnabled)
        assertEquals(0, r.loudnessEnhancerGainMb)
        assertTrue(r.preEqBands.isEmpty())
    }

    @Test
    fun `MILD applies 4 dB input gain and flat EQ with anti-clipping limiter`() {
        val r = resolveOnSpeaker(AudioBoostLevel.MILD)
        assertTrue(r.boostActive)
        assertEquals(AudioBoostLevel.MILD, r.effectiveLevel)
        assertEquals(4f, r.inputGainDb, 0.001f)
        assertEquals(400, r.loudnessEnhancerGainMb)
        assertTrue(r.limiterEnabled)
        assertEquals(AudioBoostPolicy.LIMITER_THRESHOLD_DB, r.limiterThresholdDb, 0.001f)
        assertEquals(-1.0f, r.limiterThresholdDb, 0.001f)
        assertEquals(10f, r.limiterRatio, 0.001f)
        assertEquals(1f, r.limiterAttackMs, 0.001f)
        assertEquals(60f, r.limiterReleaseMs, 0.001f)
        // MILD 保持平直，不启用 Pre-EQ
        assertTrue(r.preEqBands.isEmpty())
    }

    @Test
    fun `OUTDOOR applies 8 dB gain with limiter and voice-focused Pre-EQ`() {
        val r = resolveOnSpeaker(AudioBoostLevel.OUTDOOR)
        assertTrue(r.boostActive)
        assertEquals(AudioBoostLevel.OUTDOOR, r.effectiveLevel)
        assertEquals(8f, r.inputGainDb, 0.001f)
        assertEquals(800, r.loudnessEnhancerGainMb)
        assertTrue(r.limiterEnabled)
        assertEquals(-1.0f, r.limiterThresholdDb, 0.001f)
        assertEquals(10f, r.limiterRatio, 0.001f)
        assertEquals(1f, r.limiterAttackMs, 0.001f)
        assertEquals(60f, r.limiterReleaseMs, 0.001f)
        assertPreEqActive(r)
    }

    @Test
    fun `MAX applies 12 dB gain with limiter and voice-focused Pre-EQ`() {
        val r = resolveOnSpeaker(AudioBoostLevel.MAX)
        assertTrue(r.boostActive)
        assertEquals(AudioBoostLevel.MAX, r.effectiveLevel)
        assertEquals(12f, r.inputGainDb, 0.001f)
        assertEquals(1200, r.loudnessEnhancerGainMb)
        assertTrue(r.limiterEnabled)
        assertEquals(-1.0f, r.limiterThresholdDb, 0.001f)
        assertEquals(10f, r.limiterRatio, 0.001f)
        assertEquals(1f, r.limiterAttackMs, 0.001f)
        assertEquals(60f, r.limiterReleaseMs, 0.001f)
        assertPreEqActive(r)
    }

    private fun assertPreEqActive(r: AudioBoostResolution) {
        // 超低频衰减：< 180Hz 衰减约 -4 ~ -6 dB
        val lowBand = r.preEqBands.firstOrNull { it.cutoffHz <= 180f }
        assertTrue("缺少 <180Hz 低频衰减段", lowBand != null)
        assertTrue(lowBand!!.gainDb in -6f..-4f)
        // 人声清晰度提亮：1.5kHz ~ 4kHz 提亮 +2 ~ +3 dB
        val voiceBand = r.preEqBands.firstOrNull { it.cutoffHz in 1500f..4000f }
        assertTrue("缺少 1.5kHz~4kHz 人声提亮段", voiceBand != null)
        assertTrue(voiceBand!!.gainDb in 2f..3f)
    }

    // ==================== 2. 外设隔离硬约束 ====================

    @Test
    fun `speaker OUTDOOR is active with 8 dB gain`() {
        val r = resolveOnSpeaker(AudioBoostLevel.OUTDOOR)
        assertEquals(AudioBoostLevel.OUTDOOR, r.selectedLevel)
        assertEquals(AudioBoostLevel.OUTDOOR, r.effectiveLevel)
        assertFalse(r.bypassedByExternalDevice)
        assertTrue(r.boostActive)
        assertEquals(8f, r.inputGainDb, 0.001f)
    }

    @Test
    fun `any external route bypasses OUTDOOR and keeps stored level untouched`() {
        val externalRoutes = listOf(
            AudioBoostRoute.BLUETOOTH_SPEAKER,
            AudioBoostRoute.BLUETOOTH_HEADSET,
            AudioBoostRoute.WIRED_HEADSET,
            AudioBoostRoute.USB_AUDIO
        )
        externalRoutes.forEach { route ->
            val r = AudioBoostPolicy.resolve(
                selectedLevel = AudioBoostLevel.OUTDOOR,
                route = route,
                loudnessNormEnabled = false
            )
            assertEquals("路由 $route 应旁路为 OFF", AudioBoostLevel.OFF, r.effectiveLevel)
            assertTrue("路由 $route 应标记 bypassed", r.bypassedByExternalDevice)
            assertFalse("路由 $route 不应激活扩音", r.boostActive)
            assertEquals(0f, r.inputGainDb, 0.001f)
            assertEquals(0, r.loudnessEnhancerGainMb)
            // 用户原始档位记忆保持不变，断开外设后自动恢复
            assertEquals(AudioBoostLevel.OUTDOOR, r.selectedLevel)
        }
    }

    @Test
    fun `disconnecting external device restores OUTDOOR with 8 dB gain`() {
        val bypassed = AudioBoostPolicy.resolve(
            selectedLevel = AudioBoostLevel.OUTDOOR,
            route = AudioBoostRoute.BLUETOOTH_SPEAKER,
            loudnessNormEnabled = false
        )
        assertTrue(bypassed.bypassedByExternalDevice)
        assertEquals(AudioBoostLevel.OFF, bypassed.effectiveLevel)

        val restored = AudioBoostPolicy.resolve(
            selectedLevel = bypassed.selectedLevel,
            route = AudioBoostRoute.PHONE_SPEAKER,
            loudnessNormEnabled = false
        )
        assertFalse(restored.bypassedByExternalDevice)
        assertEquals(AudioBoostLevel.OUTDOOR, restored.effectiveLevel)
        assertTrue(restored.boostActive)
        assertEquals(8f, restored.inputGainDb, 0.001f)
    }

    @Test
    fun `external audio device types include wired bluetooth ble and usb`() {
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADSET))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_WIRED_HEADPHONES))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_A2DP))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BLUETOOTH_SCO))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BLE_HEADSET))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BLE_SPEAKER))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BLE_BROADCAST))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_USB_HEADSET))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_USB_DEVICE))
        assertTrue(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_USB_ACCESSORY))
        assertFalse(AudioBoostPolicy.isExternalDeviceType(AudioDeviceInfo.TYPE_BUILTIN_SPEAKER))
    }

    @Test
    fun `usb audio connection routes to USB_AUDIO and bypasses boost`() {
        val route = AudioBoostPolicy.resolveRoute(
            outputType = AudioOutputType.WIRED_HEADSET,
            usbAudioConnected = true
        )
        assertEquals(AudioBoostRoute.USB_AUDIO, route)
        val r = AudioBoostPolicy.resolve(
            selectedLevel = AudioBoostLevel.MAX,
            route = route,
            loudnessNormEnabled = false
        )
        assertTrue(r.bypassedByExternalDevice)
        assertEquals(AudioBoostLevel.OFF, r.effectiveLevel)
        assertEquals(0f, r.inputGainDb, 0.001f)
        assertEquals(AudioBoostLevel.MAX, r.selectedLevel)
    }

    // ==================== 3. 偏好字符串规范化 ====================

    @Test
    fun `stored level strings are normalized and invalid values fallback to OFF`() {
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored(null))
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored(""))
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored("   "))
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored("TURBO"))
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored("户外"))

        assertEquals(AudioBoostLevel.MILD, AudioBoostLevel.fromStored("MILD"))
        assertEquals(AudioBoostLevel.OUTDOOR, AudioBoostLevel.fromStored(" outdoor "))
        assertEquals(AudioBoostLevel.MAX, AudioBoostLevel.fromStored("Max"))
        assertEquals(AudioBoostLevel.OFF, AudioBoostLevel.fromStored("OFF"))

        // XuntingPreferences 包装方法保持同一套规范化规则
        assertEquals(AudioBoostLevel.OUTDOOR, XuntingPreferences.normalizeSpeakerBoostLevel("Outdoor"))
        assertEquals(AudioBoostLevel.OFF, XuntingPreferences.normalizeSpeakerBoostLevel("bad-value"))
        assertEquals(AudioBoostLevel.OFF, XuntingPreferences.normalizeSpeakerBoostLevel(null))
    }

    // ==================== 4. 与响度均衡共存融合策略 ====================

    @Test
    fun `OFF or bypassed keeps original loudness normalization path`() {
        val off = resolveOnSpeaker(AudioBoostLevel.OFF, loudnessNorm = true)
        assertFalse(off.boostActive)
        assertTrue(off.loudnessNormEnabled)
        assertFalse(off.mergeLoudnessNorm)
        assertEquals(0f, off.inputGainDb, 0.001f)

        val bypassed = AudioBoostPolicy.resolve(
            selectedLevel = AudioBoostLevel.OUTDOOR,
            route = AudioBoostRoute.BLUETOOTH_HEADSET,
            loudnessNormEnabled = true
        )
        assertTrue(bypassed.bypassedByExternalDevice)
        assertFalse(bypassed.boostActive)
        assertEquals(AudioBoostLevel.OFF, bypassed.effectiveLevel)
        // 旁路时原有响度均衡继续按原逻辑工作，不受破坏
        assertTrue(bypassed.loudnessNormEnabled)
        assertFalse(bypassed.mergeLoudnessNorm)
        assertEquals(0, bypassed.loudnessEnhancerGainMb)
    }

    @Test
    fun `merged OUTDOOR with loudness norm does not stack EQs or gains`() {
        val merged = resolveOnSpeaker(AudioBoostLevel.OUTDOOR, loudnessNorm = true)
        assertTrue(merged.boostActive)
        assertTrue(merged.mergeLoudnessNorm)
        // 单一 Pre-EQ 曲线（不会出现两份 2.5dB 人声提亮叠加）
        assertEquals(3, merged.preEqBands.size)
        assertEquals(1, merged.preEqBands.count { it.cutoffHz in 1500f..4000f })
        assertPreEqActive(merged)
        // 8 dB 低于合并上限，保持原增益；MBC 预增益归零避免双倍叠加
        assertEquals(8f, merged.inputGainDb, 0.001f)
        assertEquals(0f, merged.mbcPreGainDb, 0.001f)
        assertEquals(0f, merged.mbcPostGainDb, 0.001f)
        assertTrue(merged.limiterPostGainDb <= 0f)
        assertEquals(800, merged.loudnessEnhancerGainMb)
    }

    @Test
    fun `merged MAX caps input gain and keeps limiter headroom`() {
        val merged = resolveOnSpeaker(AudioBoostLevel.MAX, loudnessNorm = true)
        assertTrue(merged.mergeLoudnessNorm)
        assertTrue(merged.inputGainDb <= AudioBoostPolicy.MERGED_INPUT_GAIN_CAP_DB)
        assertEquals(9f, merged.inputGainDb, 0.001f)
        assertTrue(merged.limiterPostGainDb < 0f)
        assertEquals(1200, merged.loudnessEnhancerGainMb)
        assertTrue(merged.limiterEnabled)
        assertEquals(-1.0f, merged.limiterThresholdDb, 0.001f)
        assertEquals(10f, merged.limiterRatio, 0.001f)
    }

    @Test
    fun `explicit boost pipeline without loudness norm keeps pure level gain`() {
        val mild = resolveOnSpeaker(AudioBoostLevel.MILD, loudnessNorm = false)
        assertEquals(4f, mild.inputGainDb, 0.001f)
        assertEquals(0f, mild.limiterPostGainDb, 0.001f)
        assertFalse(mild.mergeLoudnessNorm)

        val max = resolveOnSpeaker(AudioBoostLevel.MAX, loudnessNorm = false)
        assertEquals(12f, max.inputGainDb, 0.001f)
        assertFalse(max.mergeLoudnessNorm)
    }
}
