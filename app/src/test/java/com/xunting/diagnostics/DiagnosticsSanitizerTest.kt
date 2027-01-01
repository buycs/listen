package com.xunting.diagnostics

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.security.SecureRandom

/**
 * 诊断脱敏引擎单元测试
 */
class DiagnosticsSanitizerTest {

    @Test
    fun `anonymizeTrackTitle uses id hash or unknown and never leaks title`() {
        val withId = DiagnosticsSanitizer.anonymizeTrackTitle(42L, "秘密书名")
        assertEquals("id:42", withId)
        assertFalse(withId.contains("秘密"))

        val hashOnly = DiagnosticsSanitizer.anonymizeTrackTitle(null, "秘密书名")
        assertTrue(hashOnly.matches(Regex("#[0-9a-f]{8}")))
        assertFalse(hashOnly.contains("秘密"))
        assertEquals(hashOnly, DiagnosticsSanitizer.anonymizeTrackTitle(0L, "秘密书名"))

        assertEquals("unknown", DiagnosticsSanitizer.anonymizeTrackTitle(null, "  "))
        assertEquals("unknown", DiagnosticsSanitizer.anonymizeTrackTitle(null, null))
    }

    @Test
    fun `sanitizeLogLine preserves fields and strips sensitive values`() {
        val raw = "2026-12-19 08:05:00.120 | epochMs=123 | trace=slot-1-123 | PLAYER_PREPARED " +
            "target=2026-12-19 08:05:00.000(123) driftMs=120 track=《秘密花园》 mode=setAlarmClock " +
            "error=AUTH_FAILED password=supersecret pwd=pwdvalue pin=9876 token=tokenvalue " +
            "cookie=session=xyz aesKey=aesvalue remote_aes_key=remotekey " +
            "authorization: Bearer tok123 __pus=pusvalue __puus=puusvalue " +
            "refresh_token=refreshvalue ssid=My Home WiFi bssid=AA:BB:CC:DD:EE:FF " +
            "clientId=xunting-dev-abc xunting/dev-abc/cmd ip=192.168.1.50 " +
            "public=203.0.113.8 local=127.0.0.1 path=/sdcard/Xunting/秘密.mp3 " +
            "win=C:\\Users\\Alice\\Music\\song.mp3"

        val sanitized = DiagnosticsSanitizer.sanitizeLogLine(raw)

        // 必须保留的排障字段
        assertTrue(sanitized.contains("2026-12-19 08:05:00.120"))
        assertTrue(sanitized.contains("epochMs=123"))
        assertTrue(sanitized.contains("trace=slot-1-123"))
        assertTrue(sanitized.contains("PLAYER_PREPARED"))
        assertTrue(sanitized.contains("driftMs=120"))
        assertTrue(sanitized.contains("mode=setAlarmClock"))
        assertTrue(sanitized.contains("error=AUTH_FAILED"))
        assertTrue(sanitized.contains("track=#"))
        assertTrue(sanitized.contains("192.168.*.*"))
        assertTrue(sanitized.contains("203.0.*.*"))
        assertTrue(sanitized.contains("127.0.0.1"))
        assertTrue(sanitized.contains("<local-path>"))
        assertTrue(sanitized.contains("authorization: Bearer ***"))

        // 绝不允许泄露的敏感信息
        listOf(
            "《秘密花园》", "秘密.mp3", "supersecret", "pwdvalue", "9876", "tokenvalue",
            "session=xyz", "aesvalue", "remotekey", "tok123", "pusvalue", "puusvalue",
            "refreshvalue", "My Home WiFi", "AA:BB:CC", "dev-abc",
            "192.168.1.50", "203.0.113.8", "/sdcard/", "C:\\Users", "song.mp3"
        ).forEach { sensitive ->
            assertFalse("不应包含敏感内容: $sensitive -> $sanitized", sanitized.contains(sensitive))
        }
    }

    @Test
    fun `sanitizeLogLine keeps already anonymized track identifiers`() {
        val byId = DiagnosticsSanitizer.sanitizeLogLine(
            "2026-12-19 08:05:00.120 | trace=t1 | AUDIO_PLAYING track=id:42 mode=setAlarmClock"
        )
        assertTrue(byId.contains("track=id:42"))
        assertTrue(byId.contains("mode=setAlarmClock"))

        val byHash = DiagnosticsSanitizer.sanitizeLogLine(
            "2026-12-19 08:05:00.120 | trace=t2 | PLAYER_PREPARED track=#abcd1234 driftMs=5"
        )
        assertTrue(byHash.contains("track=#abcd1234"))
        assertTrue(byHash.contains("driftMs=5"))
    }

    @Test
    fun `sanitizeBrokerHost keeps public node and hides private host and credentials`() {
        assertEquals(
            "ssl://broker.emqx.io:8883",
            DiagnosticsSanitizer.sanitizeBrokerHost("ssl://user:pass@broker.emqx.io:8883")
        )
        assertEquals(
            "ssl://[private-host]:8883",
            DiagnosticsSanitizer.sanitizeBrokerHost("ssl://user:pass@192.168.1.50:8883")
        )
        assertEquals(
            "tcp://[private-host]:1883",
            DiagnosticsSanitizer.sanitizeBrokerHost("tcp://admin:secret@10.0.0.5:1883")
        )
        assertEquals("", DiagnosticsSanitizer.sanitizeBrokerHost("   "))
    }

    @Test
    fun `DiagnosticsReportBuilder build truncates to last 80 lines and sanitizes all fields`() {
        val wakeupLines = (0 until 120).map { idx ->
            val n = idx.toString().padStart(3, '0')
            "2026-12-19 08:05:00.120 | epochMs=$idx | trace=slot-1-$n | AUDIO_PLAYING " +
                "target=2026-12-19 08:05:00.000($idx) driftMs=5 track=秘密书名-$n " +
                "password=secret-$n ip=192.168.1.50 path=/sdcard/Xunting/秘密-$n.mp3"
        }
        val input = DiagnosticsReportInput(
            appVersionName = "1.2.3",
            appVersionCode = 199,
            deviceManufacturer = "TestBrand",
            deviceModel = "TestModel",
            androidRelease = "15",
            androidSdkInt = 35,
            hasAllFilesAccess = true,
            canScheduleExactAlarms = true,
            ignoringBatteryOptimizations = false,
            notificationsEnabled = true,
            canDrawOverlays = false,
            deviceEnvLabel = "在家",
            mqttMode = "pool",
            mqttPhase = "CONNECTED",
            mqttNodeLabel = "ssl://user:pass@broker.emqx.io:8883",
            mqttLastError = "token=SECRET_TOKEN ip=192.168.1.50",
            localWebRunning = true,
            localWebPort = 8080,
            openListAlive = true,
            expiredCloudProviders = listOf("阿里云盘"),
            recentWakeupLines = wakeupLines,
            generatedAtText = "2026-12-19 09:00:00"
        )

        val report = DiagnosticsReportBuilder.build(input)

        assertTrue(report.contains("===== 拾级伴听诊断报告 ====="))
        assertFalse(report.contains("寻听"))
        assertTrue(report.contains("已自动脱敏：不含密码、PIN、密钥、Wi-Fi 名称、IP 与真实音频名"))
        assertTrue(report.contains("1.2.3"))
        assertTrue(report.contains("TestBrand"))
        assertTrue(report.contains("✅"))
        assertTrue(report.contains("❌"))
        assertTrue(report.contains("ssl://broker.emqx.io:8883"))
        // 120 行精准截取末尾 80 行：保留 040..119，丢弃 000..039
        assertTrue(report.contains("trace=slot-1-040"))
        assertTrue(report.contains("trace=slot-1-119"))
        assertFalse(report.contains("trace=slot-1-039"))
        assertFalse(report.contains("trace=slot-1-000"))

        listOf(
            "secret-", "秘密书名", "192.168.1.50", "SECRET_TOKEN", "user:pass", "pass@"
        ).forEach { sensitive ->
            assertFalse("报告不应包含敏感内容: $sensitive", report.contains(sensitive))
        }

        val emptyReport = DiagnosticsReportBuilder.build(DiagnosticsReportInput())
        assertTrue(emptyReport.contains("暂无唤醒记录"))
    }

    @Test
    fun `generateSafeRandomPin always produces non-weak 4-digit pin`() {
        val random = SecureRandom()
        repeat(200) {
            val pin = DiagnosticsSanitizer.generateSafeRandomPin(random)
            assertEquals(4, pin.length)
            assertTrue(pin.all { it.isDigit() })
            assertFalse(DiagnosticsSanitizer.isWeakPin(pin))
        }
        assertTrue(DiagnosticsSanitizer.isWeakPin("1234"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("0000"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("1111"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("4321"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("2345"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("0123"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("6789"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("1212"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("2024"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("2025"))
        assertTrue(DiagnosticsSanitizer.isWeakPin("2026"))
        assertFalse(DiagnosticsSanitizer.isWeakPin("4827"))
    }
}
