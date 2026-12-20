package com.xunting.media

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 网盘直连流 15 秒缓冲停滞看门狗策略单测。
 */
class NetdiskStreamStallGuardTest {

    @Test
    fun `aborts only after fifteen seconds without buffering progress`() {
        val guard = NetdiskStreamStallGuard()
        guard.onUnitStarted("u1", nowMs = 1_000L)
        assertFalse(guard.shouldAbort(nowMs = 15_999L, isWaitingForBuffer = true))
        assertTrue(guard.shouldAbort(nowMs = 16_000L, isWaitingForBuffer = true))
        // 非缓冲等待态（已 READY 播控中）绝不误熔断
        assertFalse(guard.shouldAbort(nowMs = 60_000L, isWaitingForBuffer = false))
    }

    @Test
    fun `buffer progress or ready state resets stall timer`() {
        val guard = NetdiskStreamStallGuard()
        guard.onUnitStarted("u1", nowMs = 0L)
        guard.onProgressSample(nowMs = 10_000L, progressPositionMs = 1024L, isReady = false)
        assertFalse(guard.shouldAbort(nowMs = 24_999L, isWaitingForBuffer = true))
        guard.onProgressSample(nowMs = 20_000L, progressPositionMs = 2048L, isReady = false)
        assertFalse(guard.shouldAbort(nowMs = 34_999L, isWaitingForBuffer = true))
        assertTrue(guard.shouldAbort(nowMs = 35_000L, isWaitingForBuffer = true))

        guard.onProgressSample(nowMs = 40_000L, progressPositionMs = 2048L, isReady = true)
        assertFalse(guard.shouldAbort(nowMs = 54_999L, isWaitingForBuffer = true))
        assertTrue(guard.shouldAbort(nowMs = 55_000L, isWaitingForBuffer = true))
    }

    @Test
    fun `manual reset clears stall detection`() {
        val guard = NetdiskStreamStallGuard(timeoutMs = 1_000L)
        guard.onUnitStarted("u1", nowMs = 0L)
        assertTrue(guard.shouldAbort(nowMs = 1_500L, isWaitingForBuffer = true))
        guard.reset()
        assertFalse(guard.shouldAbort(nowMs = 99_999L, isWaitingForBuffer = true))
    }
}
