package com.xunting.remote

import com.xunting.data.prefs.AppSettings
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 局域网直连 /api/info 去敏感字段与 /api/pairing PIN 鉴权安全单测。
 */
class LocalFallbackServerSecurityTest {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    private val sampleAesKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="

    private fun samplePrivateSettings(): AppSettings = AppSettings(
        deviceId = "xt-sec001",
        pin = "6789",
        mqttMode = MqttNodePool.MODE_PRIVATE,
        mqttWssUrl = "wss://private.emqxsl.cn:8084/mqtt",
        mqttUsername = "secret_mqtt_user",
        mqttPassword = "secret_mqtt_password",
        remoteAesKey = sampleAesKey,
        publicWebBaseUrl = "https://remote.example.com"
    )

    @Test
    fun `api info payload strips pairingUrl aesKey pin and private broker credentials`() {
        val settings = samplePrivateSettings()
        val infoDto = LocalFallbackServer.buildSafeInfo(
            settings = settings,
            deviceId = settings.deviceId,
            lanUrl = "http://192.168.1.50:8080"
        )
        val rawJson = json.encodeToString(infoDto)

        // 保留非敏感基础信息
        assertEquals("LOCAL_FALLBACK", infoDto.mode)
        assertEquals("xt-sec001", infoDto.deviceId)
        assertTrue(infoDto.pinRequired)
        assertEquals("http://192.168.1.50:8080", infoDto.lanUrl)
        assertEquals("https://remote.example.com", infoDto.remoteUrl)

        // 严禁包含任何敏感凭证或配对 URL
        assertFalse(rawJson.contains("pairingUrl"))
        assertFalse(rawJson.contains("#cfg="))
        assertFalse(rawJson.contains(sampleAesKey))
        assertFalse(rawJson.contains("6789"))
        assertFalse(rawJson.contains("secret_mqtt_user"))
        assertFalse(rawJson.contains("secret_mqtt_password"))
    }

    @Test
    fun `api pairing rejects missing or wrong pin with PIN_INVALID`() {
        val settings = samplePrivateSettings()
        listOf(
            "",
            "{}",
            """{"pin":""}""",
            """{"pin":"1234"}""",
            """{"pin":"9999"}""",
            "not-valid-json"
        ).forEach { body ->
            val (authorized, resp) = LocalFallbackServer.resolvePairingResponse(
                rawBody = body,
                settings = settings,
                deviceId = settings.deviceId,
                aesKey = sampleAesKey,
                lanUrl = "http://192.168.1.50:8080"
            )
            assertFalse("异常/错误 PIN 必须被拒绝: $body", authorized)
            assertFalse(resp.ok)
            assertEquals("PIN_INVALID", resp.error)
            assertEquals("", resp.pairingUrl)
        }
    }

    @Test
    fun `api pairing returns decodable pairingUrl only when pin matches`() {
        val settings = samplePrivateSettings()
        val (authorized, resp) = LocalFallbackServer.resolvePairingResponse(
            rawBody = """{"pin":"6789"}""",
            settings = settings,
            deviceId = settings.deviceId,
            aesKey = sampleAesKey,
            lanUrl = "http://192.168.1.50:8080"
        )

        assertTrue(authorized)
        assertTrue(resp.ok)
        assertTrue(resp.pairingUrl.startsWith("https://remote.example.com/#cfg="))

        val decoded = PairingLinkCodec.decodeFromUrlOrHash(resp.pairingUrl).getOrNull()
        assertNotNull(decoded)
        assertEquals("xt-sec001", decoded!!.d)
        assertEquals(sampleAesKey, decoded.k)
        assertEquals("6789", decoded.pin)
        assertEquals("http://192.168.1.50:8080", decoded.lan)
        assertEquals("secret_mqtt_user", decoded.b?.u)
        assertEquals("secret_mqtt_password", decoded.b?.w)
    }
}
