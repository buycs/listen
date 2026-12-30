package com.xunting.remote

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * status 遥测新增 8 字段序列化与旧版报文向下兼容测试
 */
class DeviceTelemetryProtocolCompatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun baseSnapshot(
        deviceEnv: String = "OFFLINE",
        deviceNetworkLabel: String = "未联网",
        currentWifiSsid: String = "",
        currentSubnet: String = "",
        isHomeNetworkConfigured: Boolean = false,
        audioOutputType: String = "PHONE_SPEAKER",
        audioOutputLabel: String = "手机外放",
        audioOutputDeviceName: String = ""
    ) = StatusSnapshot(
        ts = 1765900000L,
        playing = false,
        volume = VolumeDto(
            current = 50,
            outputType = "SPEAKER",
            deviceName = "手机外放",
            loudnessNorm = true
        ),
        health = HealthTelemetryDto(
            batteryPct = 88,
            charging = true,
            batteryTempC = 31.5,
            freeStorageGb = 12.3,
            openListAlive = true,
            localWebEnabled = false
        ),
        settings = SettingsSummaryDto(
            headsetMaxVol = 45,
            softStopMaxOvertimeMin = 10,
            loudnessNorm = true,
            btSpeakerKeepAlive = false,
            rootDirPath = "/sdcard/Xunting"
        ),
        deviceEnv = deviceEnv,
        deviceNetworkLabel = deviceNetworkLabel,
        currentWifiSsid = currentWifiSsid,
        currentSubnet = currentSubnet,
        isHomeNetworkConfigured = isHomeNetworkConfigured,
        audioOutputType = audioOutputType,
        audioOutputLabel = audioOutputLabel,
        audioOutputDeviceName = audioOutputDeviceName
    )

    @Test
    fun `status snapshot serializes all eight environment and audio channel fields`() {
        val original = baseSnapshot(
            deviceEnv = "HOME_WIFI",
            deviceNetworkLabel = "居家Wi-Fi",
            currentWifiSsid = "MyHomeWiFi",
            currentSubnet = "192.168.124.x",
            isHomeNetworkConfigured = true,
            audioOutputType = "BLUETOOTH_SPEAKER",
            audioOutputLabel = "蓝牙音箱",
            audioOutputDeviceName = "卧室音箱"
        )
        val encoded = json.encodeToString(original)
        val obj = json.parseToJsonElement(encoded).jsonObject

        assertEquals("HOME_WIFI", obj["deviceEnv"]?.jsonPrimitive?.content)
        assertEquals("居家Wi-Fi", obj["deviceNetworkLabel"]?.jsonPrimitive?.content)
        assertEquals("MyHomeWiFi", obj["currentWifiSsid"]?.jsonPrimitive?.content)
        assertEquals("192.168.124.x", obj["currentSubnet"]?.jsonPrimitive?.content)
        assertEquals("true", obj["isHomeNetworkConfigured"]?.jsonPrimitive?.content)
        assertEquals("BLUETOOTH_SPEAKER", obj["audioOutputType"]?.jsonPrimitive?.content)
        assertEquals("蓝牙音箱", obj["audioOutputLabel"]?.jsonPrimitive?.content)
        assertEquals("卧室音箱", obj["audioOutputDeviceName"]?.jsonPrimitive?.content)

        val decoded = json.decodeFromString<StatusSnapshot>(encoded)
        assertEquals(original, decoded)
    }

    @Test
    fun `legacy status json without new fields decodes to safe defaults`() {
        val legacyJson = """
            {
              "ts": 1765900000,
              "playing": false,
              "volume": {"current": 50, "outputType": "SPEAKER", "deviceName": "手机外放", "loudnessNorm": true},
              "health": {
                "batteryPct": 88,
                "charging": true,
                "batteryTempC": 31.5,
                "freeStorageGb": 12.3,
                "openListAlive": true,
                "localWebEnabled": false
              },
              "settings": {
                "headsetMaxVol": 45,
                "softStopMaxOvertimeMin": 10,
                "loudnessNorm": true,
                "btSpeakerKeepAlive": false,
                "rootDirPath": "/sdcard/Xunting"
              }
            }
        """.trimIndent()

        val decoded = json.decodeFromString<StatusSnapshot>(legacyJson)
        assertEquals("OFFLINE", decoded.deviceEnv)
        assertEquals("未联网", decoded.deviceNetworkLabel)
        assertEquals("", decoded.currentWifiSsid)
        assertEquals("", decoded.currentSubnet)
        assertFalse(decoded.isHomeNetworkConfigured)
        assertEquals("PHONE_SPEAKER", decoded.audioOutputType)
        assertEquals("手机外放", decoded.audioOutputLabel)
        assertEquals("", decoded.audioOutputDeviceName)
        assertNull(decoded.tempPauseUntilMs)
        assertNull(decoded.tempPauseMinutes)
        assertTrue(decoded.health.expiredCloudProviders.isEmpty())
    }

    @Test
    fun `status snapshot serializes temp pause and expired cloud provider alerts`() {
        val base = baseSnapshot()
        val original = base.copy(
            health = base.health.copy(
                expiredCloudProviders = listOf(
                    CloudAuthAlertDto(
                        provider = "openlist",
                        label = "本机 OpenList",
                        reason = "401 Unauthorized"
                    )
                )
            ),
            tempPauseUntilMs = 1765903600000L,
            tempPauseMinutes = 10
        )
        val encoded = json.encodeToString(original)
        val obj = json.parseToJsonElement(encoded).jsonObject

        assertEquals("1765903600000", obj["tempPauseUntilMs"]?.jsonPrimitive?.content)
        assertEquals("10", obj["tempPauseMinutes"]?.jsonPrimitive?.content)
        val clouds = obj["health"]?.jsonObject?.get("expiredCloudProviders") as? JsonArray
        assertEquals(1, clouds?.size)
        val alert = clouds!![0].jsonObject
        assertEquals("openlist", alert["provider"]?.jsonPrimitive?.content)
        assertEquals("本机 OpenList", alert["label"]?.jsonPrimitive?.content)
        assertEquals("401 Unauthorized", alert["reason"]?.jsonPrimitive?.content)

        val decoded = json.decodeFromString<StatusSnapshot>(encoded)
        assertEquals(original, decoded)
        assertEquals(10, decoded.tempPauseMinutes)
        assertEquals(1765903600000L, decoded.tempPauseUntilMs)
        assertEquals(1, decoded.health.expiredCloudProviders.size)
        assertEquals("openlist", decoded.health.expiredCloudProviders.first().provider)
    }

    @Test
    fun `status snapshot without temp pause encodes compact empty defaults`() {
        val original = baseSnapshot()
        val encoded = json.encodeToString(original)
        val obj = json.parseToJsonElement(encoded).jsonObject
        assertTrue(obj["tempPauseUntilMs"]?.jsonPrimitive?.content == null ||
            obj["tempPauseUntilMs"]?.jsonPrimitive?.content == "null")
        assertTrue(obj["tempPauseMinutes"]?.jsonPrimitive?.content == null ||
            obj["tempPauseMinutes"]?.jsonPrimitive?.content == "null")
        val clouds = obj["health"]?.jsonObject?.get("expiredCloudProviders") as? JsonArray
        assertTrue(clouds?.size == 0)
        val decoded = json.decodeFromString<StatusSnapshot>(encoded)
        assertNull(decoded.tempPauseUntilMs)
        assertNull(decoded.tempPauseMinutes)
        assertTrue(decoded.health.expiredCloudProviders.isEmpty())
    }

    @Test
    fun `status health carries effective remote url and legacy json without it decodes to empty`() {
        val base = baseSnapshot()
        val original = base.copy(
            health = base.health.copy(remoteUrl = "https://listen.xtbox.top")
        )
        val encoded = json.encodeToString(original)
        val health = json.parseToJsonElement(encoded).jsonObject["health"]!!.jsonObject
        assertEquals("https://listen.xtbox.top", health["remoteUrl"]?.jsonPrimitive?.content)
        assertEquals(original, json.decodeFromString<StatusSnapshot>(encoded))

        // 旧版 App 的状态报文没有 remoteUrl：解码为空串，由 Web 端沿用内置默认公网地址
        val legacy = json.decodeFromString<StatusSnapshot>(
            encoded.replace(",\"remoteUrl\":\"https://listen.xtbox.top\"", "")
        )
        assertEquals("", legacy.health.remoteUrl)
        assertEquals("", base.health.remoteUrl)
    }

    @Test
    fun `status and schedule snapshots serialize v225 versioning and queue fields with legacy defaults`() {
        val status = baseSnapshot().copy(
            tsMs = 1765900000123L,
            rev = 42L,
            bootId = "boot1234abcd",
            queueHash = "deadbeef01234567",
            queueUnchanged = true
        )
        val encodedStatus = json.encodeToString(status)
        val decodedStatus = json.decodeFromString<StatusSnapshot>(encodedStatus)
        assertEquals(1765900000123L, decodedStatus.tsMs)
        assertEquals(42L, decodedStatus.rev)
        assertEquals("boot1234abcd", decodedStatus.bootId)
        assertEquals("deadbeef01234567", decodedStatus.queueHash)
        assertTrue(decodedStatus.queueUnchanged)

        val legacyStatus = json.decodeFromString<StatusSnapshot>(
            json.encodeToString(baseSnapshot())
                .replace(",\"tsMs\":0", "")
                .replace(",\"rev\":0", "")
                .replace(",\"bootId\":\"\"", "")
                .replace(",\"queueHash\":\"\"", "")
                .replace(",\"queueUnchanged\":false", "")
        )
        assertEquals(0L, legacyStatus.tsMs)
        assertEquals(0L, legacyStatus.rev)
        assertEquals("", legacyStatus.bootId)
        assertEquals("", legacyStatus.queueHash)
        assertFalse(legacyStatus.queueUnchanged)

        val sch = ScheduleStateDto(tsMs = 1765900000456L, rev = 7L, bootId = "boot1234abcd")
        val decodedSch = json.decodeFromString<ScheduleStateDto>(json.encodeToString(sch))
        assertEquals(1765900000456L, decodedSch.tsMs)
        assertEquals(7L, decodedSch.rev)
        assertEquals("boot1234abcd", decodedSch.bootId)
        val legacySch = json.decodeFromString<ScheduleStateDto>("{}")
        assertEquals(0L, legacySch.tsMs)
        assertEquals(0L, legacySch.rev)
        assertEquals("", legacySch.bootId)
    }

    @Test
    fun `queue hash stays stable and changes on track or order change`() {
        val q1 = listOf(
            QueueItemDto(trackId = 1, title = "A", speed = 1.0f, stepOrder = 1, durationMs = 1000),
            QueueItemDto(trackId = 2, title = "B", speed = 1.0f, stepOrder = 2, durationMs = 2000)
        )
        val q1Same = listOf(
            QueueItemDto(trackId = 1, title = "A", speed = 1.25f, stepOrder = 1, durationMs = 1000),
            QueueItemDto(trackId = 2, title = "B", speed = 1.0f, stepOrder = 2, durationMs = 2000)
        )
        val q2Reordered = listOf(q1[1], q1[0])
        assertEquals("", DeviceTelemetryBuilder.computeQueueHash(emptyList()))
        assertEquals(16, DeviceTelemetryBuilder.computeQueueHash(q1).length)
        assertEquals(DeviceTelemetryBuilder.computeQueueHash(q1), DeviceTelemetryBuilder.computeQueueHash(q1Same))
        assertTrue(DeviceTelemetryBuilder.computeQueueHash(q1) != DeviceTelemetryBuilder.computeQueueHash(q2Reordered))
    }
}
