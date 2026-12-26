package com.xunting.ui

import com.xunting.remote.HealthTelemetryDto
import com.xunting.remote.SettingsSummaryDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 批次一核心修复单元测试：
 * 1. 跟读停顿秒/毫秒互转（含整秒与小数秒兼容）
 * 2. 遥测 totalStorageGb 与旧报文兼容反序列化
 * 3. 排课耳机默认音量安全回退值（45%）
 */
class Batch1FixesTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun gapMs_formatsToSecondsAndParsesBack() {
        assertEquals("", formatGapMsToSecondsText(0L))
        assertEquals("", formatGapMsToSecondsText(-500L))
        assertEquals("2", formatGapMsToSecondsText(2000L))
        assertEquals("1.5", formatGapMsToSecondsText(1500L))
        assertEquals("0.5", formatGapMsToSecondsText(500L))

        assertEquals(0L, parseGapSecondsTextToMs(""))
        assertEquals(0L, parseGapSecondsTextToMs("abc"))
        assertEquals(2000L, parseGapSecondsTextToMs("2"))
        assertEquals(1500L, parseGapSecondsTextToMs("1.5"))
        assertEquals(600_000L, parseGapSecondsTextToMs("999"))
    }

    @Test
    fun healthTelemetry_backwardCompatibleWithoutTotalStorage() {
        val oldPayload = """
            {
              "batteryPct": 82,
              "charging": true,
              "batteryTempC": 31.2,
              "freeStorageGb": 12.4,
              "openListAlive": true,
              "localWebEnabled": true
            }
        """.trimIndent()
        val parsed = json.decodeFromString<HealthTelemetryDto>(oldPayload)
        assertEquals(82, parsed.batteryPct)
        assertEquals(true, parsed.charging)
        assertEquals(12.4, parsed.freeStorageGb, 0.001)
        assertEquals(0.0, parsed.totalStorageGb, 0.001)
    }

    @Test
    fun settingsSummary_defaultsScheduleHeadsetVolToSafe45() {
        val dto = SettingsSummaryDto(
            headsetMaxVol = 80,
            softStopMaxOvertimeMin = 10,
            loudnessNorm = true,
            btSpeakerKeepAlive = false,
            rootDirPath = "/sdcard/Xunting"
        )
        assertEquals(45, dto.scheduleHeadsetVol)
    }

    @Test
    fun formatHardwareBatteryDisplay_separatesTempIntoSubtitle() {
        val full = formatHardwareBatteryDisplay(batteryPct = 100, charging = true, batteryTempC = 28.4)
        assertEquals("100%", full.pctText)
        assertEquals("已充满", full.chargingLabel)
        assertEquals("28°C", full.tempText)
        assertEquals(false, full.isLowBattery)
        assertEquals(false, full.isHighTemp)

        val noTemp = formatHardwareBatteryDisplay(batteryPct = 82, charging = true, batteryTempC = 0.0)
        assertEquals("82%", noTemp.pctText)
        assertEquals("充电中", noTemp.chargingLabel)
        assertEquals(null, noTemp.tempText)
        assertEquals(false, noTemp.isLowBattery)
        assertEquals(false, noTemp.isHighTemp)

        val lowAndHot = formatHardwareBatteryDisplay(batteryPct = 12, charging = false, batteryTempC = 43.0)
        assertEquals("12%", lowAndHot.pctText)
        assertEquals("未充电", lowAndHot.chargingLabel)
        assertEquals("43°C", lowAndHot.tempText)
        assertEquals(true, lowAndHot.isLowBattery)
        assertEquals(true, lowAndHot.isHighTemp)
    }
}
