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
        assertEquals("private", infoDto.mqttMode)
        assertTrue(infoDto.pairingRevision.matches(Regex("[0-9a-f]{12}")))
        assertEquals(
            com.xunting.data.prefs.XuntingPreferences.computePairingRevision(settings),
            infoDto.pairingRevision
        )

        // 严禁包含任何敏感凭证、WSS 地址或配对 URL
        assertFalse(rawJson.contains("pairingUrl"))
        assertFalse(rawJson.contains("#cfg="))
        assertFalse(rawJson.contains(sampleAesKey))
        assertFalse(rawJson.contains("6789"))
        assertFalse(rawJson.contains("secret_mqtt_user"))
        assertFalse(rawJson.contains("secret_mqtt_password"))
        assertFalse(rawJson.contains("private.emqxsl.cn"))
        assertFalse(rawJson.contains("wss://"))
        assertFalse(rawJson.contains("mqttWssUrl"))
        assertFalse(rawJson.contains("mqttPassword"))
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
        assertEquals(
            com.xunting.data.prefs.XuntingPreferences.computePairingRevision(settings),
            resp.pairingRevision
        )

        val decoded = PairingLinkCodec.decodeFromUrlOrHash(resp.pairingUrl).getOrNull()
        assertNotNull(decoded)
        assertEquals("xt-sec001", decoded!!.d)
        assertEquals(sampleAesKey, decoded.k)
        assertEquals("6789", decoded.pin)
        assertEquals("http://192.168.1.50:8080", decoded.lan)
        assertEquals("secret_mqtt_user", decoded.b?.u)
        assertEquals("secret_mqtt_password", decoded.b?.w)
    }

    @Test
    fun `api pairing rejects private mode with missing or invalid wss instead of emitting incomplete snapshot`() {
        listOf("", "   ", "wss://").forEach { badWss ->
            val settings = samplePrivateSettings().copy(mqttWssUrl = badWss)
            val (authorized, resp) = LocalFallbackServer.resolvePairingResponse(
                rawBody = """{"pin":"6789"}""",
                settings = settings,
                deviceId = settings.deviceId,
                aesKey = sampleAesKey,
                lanUrl = "http://192.168.1.50:8080"
            )
            // PIN 校验已通过，但私有配置不完整：必须 ok=false 且不签发残缺 pairingUrl
            assertTrue(authorized)
            assertFalse("坏 WSS 不应返回成功快照: [$badWss]", resp.ok)
            assertTrue(resp.error.orEmpty().contains("WSS"))
            assertEquals("", resp.pairingUrl)
            assertEquals(
                com.xunting.data.prefs.XuntingPreferences.computePairingRevision(settings),
                resp.pairingRevision
            )
        }
    }

    // ==================== 公网地址口径：手动填写 > 内置默认 > 局域网 ====================

    private val lanUrl = "http://192.168.1.50:8080"
    private val builtInDefault = com.xunting.data.prefs.XuntingPreferences.DEFAULT_PUBLIC_WEB_BASE_URL

    /** 公共池模式且用户未手动填写公网地址的常见配置 */
    private fun unconfiguredPoolSettings(): AppSettings = AppSettings(
        deviceId = "xt-pair001",
        pin = "2468",
        remoteAesKey = sampleAesKey,
        publicWebBaseUrl = ""
    )

    @Test
    fun `api info reports built-in default public url when user has not configured one`() {
        val settings = unconfiguredPoolSettings()
        val infoDto = LocalFallbackServer.buildSafeInfo(
            settings = settings,
            deviceId = settings.deviceId,
            lanUrl = lanUrl
        )
        assertEquals(lanUrl, infoDto.lanUrl)
        // 未手动填写时下发内置默认公网地址；严禁把局域网地址当作公网地址，否则 Web「切回外出」会原地跳回局域网页
        assertEquals(builtInDefault, infoDto.remoteUrl)
        assertEquals(builtInDefault, infoDto.publicWebUrl)
        assertTrue(infoDto.remoteUrl.startsWith("https://"))
    }

    @Test
    fun `api info prefers manually configured public url over built-in default`() {
        val settings = unconfiguredPoolSettings().copy(publicWebBaseUrl = " https://remote.example.com/ ")
        val infoDto = LocalFallbackServer.buildSafeInfo(settings, settings.deviceId, lanUrl)
        assertEquals("https://remote.example.com", infoDto.remoteUrl)
        assertEquals("https://remote.example.com", infoDto.publicWebUrl)
    }

    @Test
    fun `api pairing url targets built-in default public url when user has not configured one`() {
        val settings = unconfiguredPoolSettings()
        val (authorized, resp) = LocalFallbackServer.resolvePairingResponse(
            rawBody = """{"pin":"2468"}""",
            settings = settings,
            deviceId = settings.deviceId,
            aesKey = sampleAesKey,
            lanUrl = lanUrl
        )
        assertTrue(authorized)
        // 配对码直达 HTTPS 公网页，浏览器打开后才能调用摄像头做实时扫码
        assertTrue(resp.pairingUrl.startsWith("$builtInDefault/#cfg="))
        assertEquals(builtInDefault, resp.remoteUrl)
        assertEquals(lanUrl, resp.lanUrl)
        val decoded = PairingLinkCodec.decodeFromUrlOrHash(resp.pairingUrl).getOrNull()
        assertNotNull(decoded)
        assertEquals(builtInDefault, decoded!!.pub)
        assertEquals(lanUrl, decoded.lan)
        assertEquals(MqttNodePool.MODE_POOL, decoded.m)
    }

    @Test
    fun `legacy workers dev public url in settings is migrated for info and pairing`() {
        val legacySettings = unconfiguredPoolSettings().copy(
            publicWebBaseUrl = "https://listen.xunting.workers.dev/"
        )
        val infoDto = LocalFallbackServer.buildSafeInfo(legacySettings, legacySettings.deviceId, lanUrl)
        assertEquals(builtInDefault, infoDto.remoteUrl)
        assertEquals(builtInDefault, infoDto.publicWebUrl)

        val (authorized, resp) = LocalFallbackServer.resolvePairingResponse(
            rawBody = """{"pin":"2468"}""",
            settings = legacySettings,
            deviceId = legacySettings.deviceId,
            aesKey = sampleAesKey,
            lanUrl = lanUrl
        )
        assertTrue(authorized)
        assertEquals(builtInDefault, resp.remoteUrl)
        assertTrue(resp.pairingUrl.startsWith("$builtInDefault/#cfg="))
    }

    @Test
    fun `cors allows new default legacy default and configured custom origin only`() {
        val configured = "https://remote.example.com"
        // 新默认公网页（含尾斜杠/大小写）允许跨域
        assertEquals(
            "https://listen.xtbox.top",
            LocalFallbackServer.resolveAllowedCorsOrigin(
                "https://listen.xtbox.top", configured
            )
        )
        assertEquals(
            "https://listen.xtbox.top",
            LocalFallbackServer.resolveAllowedCorsOrigin(
                "HTTPS://LISTEN.XTBOX.TOP/", ""
            )
        )
        // 历史默认 workers.dev 在升级过渡期仍允许
        assertEquals(
            "https://listen.xunting.workers.dev",
            LocalFallbackServer.resolveAllowedCorsOrigin(
                "https://listen.xunting.workers.dev", configured
            )
        )
        // 用户自定义公网页 Origin 允许
        assertEquals(
            "https://remote.example.com",
            LocalFallbackServer.resolveAllowedCorsOrigin(
                "https://remote.example.com", "https://remote.example.com/console"
            )
        )
        // 未配置时未知 Origin、空 Origin 一律拒绝
        assertEquals(
            null,
            LocalFallbackServer.resolveAllowedCorsOrigin("https://evil.example.com", configured)
        )
        assertEquals(null, LocalFallbackServer.resolveAllowedCorsOrigin(null, configured))
        assertEquals(null, LocalFallbackServer.resolveAllowedCorsOrigin("", configured))
        assertEquals(null, LocalFallbackServer.resolveAllowedCorsOrigin("null", configured))
        assertEquals(null, LocalFallbackServer.resolveAllowedCorsOrigin("http://listen.xtbox.top", configured))
    }
}
