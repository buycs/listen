package com.xunting.remote

import com.xunting.data.prefs.AppSettings
import io.ktor.http.HttpStatusCode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 局域网 PIN 防暴力枚举限频单测：
 * - 连续错误 5 次锁定 60 秒并返回 429；
 * - 锁定期间即使输入正确 PIN 仍被拒绝；
 * - 到期自动解封，成功验证立即重置计数。
 */
class PinRateLimiterTest {

    @Test
    fun `five consecutive failures lock for 60s and auto unlock after cooldown`() {
        var nowMs = 1_000_000L
        val limiter = PinRateLimiter(maxFailures = 5, lockDurationMs = 60_000L) { nowMs }

        repeat(4) { idx ->
            val res = limiter.verifyPin("4321", "000$idx", allowBlankExpected = false)
            assertTrue("第 ${idx + 1} 次应返回 Invalid", res is PinVerifyResult.Invalid)
            assertEquals(4 - idx, (res as PinVerifyResult.Invalid).remainingAttempts)
        }

        val fifth = limiter.verifyPin("4321", "9999", allowBlankExpected = false)
        assertTrue("第 5 次应触发限流锁定", fifth is PinVerifyResult.RateLimited)
        assertEquals(60L, (fifth as PinVerifyResult.RateLimited).remainingSec)

        // 锁定期间即使输入正确 PIN 也必须拒绝
        val duringLock = limiter.verifyPin("4321", "4321", allowBlankExpected = false)
        assertTrue(duringLock is PinVerifyResult.RateLimited)

        // 推进 30 秒仍在锁定期
        nowMs += 30_000L
        val halfWay = limiter.verifyPin("4321", "4321", allowBlankExpected = false)
        assertTrue(halfWay is PinVerifyResult.RateLimited)
        assertEquals(30L, (halfWay as PinVerifyResult.RateLimited).remainingSec)

        // 推进至满 60 秒自动解封，正确 PIN 放行
        nowMs += 30_000L
        assertEquals(PinVerifyResult.Allowed, limiter.verifyPin("4321", "4321", allowBlankExpected = false))
    }

    @Test
    fun `valid pin resets consecutive failure counter`() {
        val limiter = PinRateLimiter(maxFailures = 5, lockDurationMs = 60_000L)
        repeat(3) {
            assertTrue(limiter.verifyPin("2468", "1111", allowBlankExpected = true) is PinVerifyResult.Invalid)
        }
        assertEquals(PinVerifyResult.Allowed, limiter.verifyPin("2468", "2468", allowBlankExpected = true))

        // 重置后再次连续错 4 次仍不应触发锁定
        repeat(4) {
            assertTrue(limiter.verifyPin("2468", "9999", allowBlankExpected = true) is PinVerifyResult.Invalid)
        }
    }

    @Test
    fun `pairing endpoint returns 429 after five invalid pin attempts`() {
        var nowMs = 5_000_000L
        val limiter = PinRateLimiter(maxFailures = 5, lockDurationMs = 60_000L) { nowMs }
        val settings = AppSettings(
            deviceId = "xt-test-dev",
            pin = "8899",
            remoteAesKey = AesGcmCrypto.generateKeyBase64()
        )
        repeat(4) {
            val (status, resp) = LocalFallbackServer.resolvePairingOutcome(
                rawBody = """{"pin":"0000"}""",
                settings = settings,
                deviceId = settings.deviceId,
                aesKey = settings.remoteAesKey,
                lanUrl = "http://192.168.1.5:8080",
                rateLimiter = limiter
            )
            assertEquals(HttpStatusCode.Unauthorized, status)
            assertFalse(resp.ok)
            assertEquals("PIN_INVALID", resp.error)
        }

        val (lockedStatus, lockedResp) = LocalFallbackServer.resolvePairingOutcome(
            rawBody = """{"pin":"0000"}""",
            settings = settings,
            deviceId = settings.deviceId,
            aesKey = settings.remoteAesKey,
            lanUrl = "http://192.168.1.5:8080",
            rateLimiter = limiter
        )
        assertEquals(HttpStatusCode.TooManyRequests, lockedStatus)
        assertFalse(lockedResp.ok)
        assertTrue(lockedResp.error.orEmpty().contains("60 秒"))

        nowMs += 60_000L
        val (okStatus, okResp) = LocalFallbackServer.resolvePairingOutcome(
            rawBody = """{"pin":"8899"}""",
            settings = settings,
            deviceId = settings.deviceId,
            aesKey = settings.remoteAesKey,
            lanUrl = "http://192.168.1.5:8080",
            rateLimiter = limiter
        )
        assertEquals(HttpStatusCode.OK, okStatus)
        assertTrue(okResp.ok)
        assertTrue(okResp.pairingUrl.contains("#cfg="))
    }
}
