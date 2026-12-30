package com.xunting.remote

/**
 * PIN 校验结果：区分放行、单次错误（附剩余尝试次数）与限流锁定（附剩余锁定秒数）。
 */
sealed class PinVerifyResult {
    object Allowed : PinVerifyResult()
    data class Invalid(val remainingAttempts: Int) : PinVerifyResult()
    data class RateLimited(val remainingSec: Long) : PinVerifyResult()
}

/**
 * 局域网 / 远程控制 PIN 校验防暴力枚举限频器（线程安全、纯 JVM 可测）：
 * - 连续校验失败达到 [maxFailures]（默认 5 次）后锁定 [lockDurationMs]（默认 60 秒）；
 * - 锁定期间一律拒绝（即使输入正确 PIN），到期后自动解封并清零计数；
 * - 任意一次校验成功立即重置失败计数。
 */
class PinRateLimiter(
    private val maxFailures: Int = DEFAULT_MAX_FAILURES,
    private val lockDurationMs: Long = DEFAULT_LOCK_DURATION_MS,
    private val clockMs: () -> Long = System::currentTimeMillis
) {
    companion object {
        const val DEFAULT_MAX_FAILURES = 5
        const val DEFAULT_LOCK_DURATION_MS = 60_000L

        fun lockedMessage(remainingSec: Long): String =
            "PIN 尝试次数过多，请 ${remainingSec} 秒后重试"
    }

    private var consecutiveFailures: Int = 0
    private var lockedUntilMs: Long = 0L

    /** 检查当前是否处于冷却锁定中；未锁定或已过期（自动清零）返回 0，否则返回向上取整的剩余秒数。 */
    @Synchronized
    fun checkLockedRemainingSec(): Long {
        val now = clockMs()
        if (lockedUntilMs <= 0L) return 0L
        if (now >= lockedUntilMs) {
            consecutiveFailures = 0
            lockedUntilMs = 0L
            return 0L
        }
        val remainingMs = lockedUntilMs - now
        return ((remainingMs + 999L) / 1000L).coerceAtLeast(1L)
    }

    /** 记录一次 PIN 错误；返回锁定剩余秒数（未触发锁定时返回 0）。 */
    @Synchronized
    fun recordFailure(): Long {
        val lockedSec = checkLockedRemainingSec()
        if (lockedSec > 0L) return lockedSec
        consecutiveFailures++
        return if (consecutiveFailures >= maxFailures) {
            lockedUntilMs = clockMs() + lockDurationMs
            ((lockDurationMs + 999L) / 1000L).coerceAtLeast(1L)
        } else {
            0L
        }
    }

    /** 记录一次 PIN 验证成功，立即清零连续失败计数与锁定状态。 */
    @Synchronized
    fun recordSuccess() {
        consecutiveFailures = 0
        lockedUntilMs = 0L
    }

    /** 统一 PIN 校验入口（含冷却检查与失败计数更新）。 */
    @Synchronized
    fun verifyPin(
        expectedPin: String?,
        providedPin: String?,
        allowBlankExpected: Boolean = true
    ): PinVerifyResult {
        val expected = expectedPin?.trim().orEmpty()
        if (expected.isEmpty()) {
            return if (allowBlankExpected) {
                PinVerifyResult.Allowed
            } else {
                val lockedSec = checkLockedRemainingSec()
                if (lockedSec > 0L) {
                    PinVerifyResult.RateLimited(lockedSec)
                } else {
                    val triggered = recordFailure()
                    if (triggered > 0L) {
                        PinVerifyResult.RateLimited(triggered)
                    } else {
                        PinVerifyResult.Invalid((maxFailures - consecutiveFailures).coerceAtLeast(0))
                    }
                }
            }
        }

        val lockedSec = checkLockedRemainingSec()
        if (lockedSec > 0L) {
            return PinVerifyResult.RateLimited(lockedSec)
        }

        val input = providedPin?.trim().orEmpty()
        if (input.isNotEmpty() && input == expected) {
            recordSuccess()
            return PinVerifyResult.Allowed
        }

        val triggeredLockSec = recordFailure()
        return if (triggeredLockSec > 0L) {
            PinVerifyResult.RateLimited(triggeredLockSec)
        } else {
            PinVerifyResult.Invalid((maxFailures - consecutiveFailures).coerceAtLeast(0))
        }
    }
}
