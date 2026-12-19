package com.xunting.data.db

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 居家网络指纹备份兼容测试：
 * - 旧版备份 JSON 缺少 4 个 home* 字段时无损导入并回退空字符串；
 * - 新版备份完整导出/恢复这 4 个字段。
 */
class HomeNetworkBackupCompatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `legacy backup json without home network fields falls back to empty strings`() {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "exportedAt": 1765900000000,
              "folders": [
                {"id": 1, "name": "English", "relativePath": "English", "isAlbum": 1, "lastTrackIndex": 1, "lastPositionMs": 12000, "totalPlayCount": 2}
              ],
              "preferences": {
                "dailyTargetMinutes": 45,
                "customModeName": "晨读"
              }
            }
        """.trimIndent()

        val payload = BackupPayloadCodec.parseAndValidatePayload(legacyJson)
        val prefs = payload.preferences!!
        assertEquals("", prefs.homeWifiSsid)
        assertEquals("", prefs.homeWifiBssid)
        assertEquals("", prefs.homeGatewayIp)
        assertEquals("", prefs.homeSubnetPrefix)

        val merged = BackupMergePlanner.planMerge(
            backup = payload,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )
        assertEquals("", merged.preferences?.homeWifiSsid)
        assertEquals("", merged.preferences?.homeWifiBssid)
        assertEquals("", merged.preferences?.homeGatewayIp)
        assertEquals("", merged.preferences?.homeSubnetPrefix)
        assertEquals("晨读", merged.preferences?.customModeName)
        assertEquals(45, merged.preferences?.dailyTargetMinutes)
    }

    @Test
    fun `new backup round trips home network fingerprint fields`() {
        val payload = XuntingBackupPayload(
            schemaVersion = 3,
            preferences = BackupPreferencesSnapshot(
                dailyTargetMinutes = 60,
                homeWifiSsid = "MyHomeWiFi",
                homeWifiBssid = "AA:BB:CC:DD:EE:FF",
                homeGatewayIp = "192.168.124.1",
                homeSubnetPrefix = "192.168.124.x"
            )
        )
        val rawJson = json.encodeToString(payload)
        val parsed = BackupPayloadCodec.parseAndValidatePayload(rawJson)
        val prefs = parsed.preferences!!
        assertEquals("MyHomeWiFi", prefs.homeWifiSsid)
        assertEquals("AA:BB:CC:DD:EE:FF", prefs.homeWifiBssid)
        assertEquals("192.168.124.1", prefs.homeGatewayIp)
        assertEquals("192.168.124.x", prefs.homeSubnetPrefix)

        val merged = BackupMergePlanner.planMerge(
            backup = parsed,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )
        assertEquals("MyHomeWiFi", merged.preferences?.homeWifiSsid)
        assertEquals("AA:BB:CC:DD:EE:FF", merged.preferences?.homeWifiBssid)
        assertEquals("192.168.124.1", merged.preferences?.homeGatewayIp)
        assertEquals("192.168.124.x", merged.preferences?.homeSubnetPrefix)
    }

    @Test
    fun `backup preferences snapshot defaults home network fields to empty strings`() {
        val snapshot = BackupPreferencesSnapshot()
        assertEquals("", snapshot.homeWifiSsid)
        assertEquals("", snapshot.homeWifiBssid)
        assertEquals("", snapshot.homeGatewayIp)
        assertEquals("", snapshot.homeSubnetPrefix)
    }
}
