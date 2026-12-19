package com.xunting.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 5/10 分钟临时暂停状态机单元测试：
 * 覆盖空闲忽略、开启、5/10 分重复切换、同档位切换取消、手动恢复取消、到点自动恢复与过期 token 防护。
 */
class TempPauseControllerTest {

    @Test
    fun ignoresWhenIdleOrAlreadyManuallyPaused() {
        val wall = 1_700_000_000_000L
        val elapsed = 10_000L
        val ctrl = TempPauseController(wallClock = { wall }, elapsedClock = { elapsed })

        // 无播放任务时安全忽略
        assertEquals(
            TempPauseDecision.IgnoredNoPlayback,
            ctrl.pauseTemporarily(minutes = 5, hasActivePlayback = false, isPlaying = false)
        )
        // 有队列但处于普通手动暂停（非播放且非临时暂停）时安全忽略，不误拉起音频
        assertEquals(
            TempPauseDecision.IgnoredNoPlayback,
            ctrl.pauseTemporarily(minutes = 5, hasActivePlayback = true, isPlaying = false)
        )
        assertFalse(ctrl.currentState().active)
    }

    @Test
    fun activatesAndSwitchesBetweenFiveAndTenMinutes() {
        var wall = 1_700_000_000_000L
        var elapsed = 50_000L
        val ctrl = TempPauseController(wallClock = { wall }, elapsedClock = { elapsed })

        // 播放中开启 5 分钟临时暂停
        val d1 = ctrl.pauseTemporarily(minutes = 5, hasActivePlayback = true, isPlaying = true)
        assertTrue(d1 is TempPauseDecision.Activated)
        val s1 = (d1 as TempPauseDecision.Activated).state
        assertTrue(s1.active)
        assertEquals(5, s1.durationMinutes)
        assertEquals(wall + 5 * 60_000L, s1.resumeAtWallMs)
        assertEquals(elapsed + 5 * 60_000L, s1.resumeAtElapsedMs)

        // 1 分钟后在临时暂停态切换为 10 分钟（isPlaying 此时为 false，但 state.active 为 true，应允许切换）
        wall += 60_000L
        elapsed += 60_000L
        val d2 = ctrl.pauseTemporarily(minutes = 10, hasActivePlayback = true, isPlaying = false, allowToggleOff = true)
        assertTrue(d2 is TempPauseDecision.Activated)
        val s2 = (d2 as TempPauseDecision.Activated).state
        assertEquals(10, s2.durationMinutes)
        assertEquals(wall + 10 * 60_000L, s2.resumeAtWallMs)
        assertEquals(elapsed + 10 * 60_000L, s2.resumeAtElapsedMs)
        assertEquals(50_000L, s2.startedAtElapsedMs)

        // 旧 token 即使时间到原 5 分钟点也绝不能触发恢复
        elapsed = s1.resumeAtElapsedMs + 1_000L
        assertNull(ctrl.consumeIfDue(s1.token))
        assertTrue(ctrl.currentState().active)

        // 再次点击当前已激活的 10 分钟（allowToggleOff=true）应取消并恢复
        val d3 = ctrl.pauseTemporarily(minutes = 10, hasActivePlayback = true, isPlaying = false, allowToggleOff = true)
        assertEquals(TempPauseDecision.CancelledAndResume, d3)
        assertFalse(ctrl.currentState().active)
    }

    @Test
    fun manualCancelClearsStateAndReturnsElapsedPauseMs() {
        var wall = 1_700_000_000_000L
        var elapsed = 100_000L
        val ctrl = TempPauseController(wallClock = { wall }, elapsedClock = { elapsed })

        ctrl.pauseTemporarily(minutes = 5, hasActivePlayback = true, isPlaying = true)
        elapsed += 45_000L
        wall += 45_000L

        val pausedMs = ctrl.cancel()
        assertEquals(45_000L, pausedMs)
        assertFalse(ctrl.currentState().active)
        assertEquals(0L, ctrl.cancel())
    }

    @Test
    fun autoResumesOnlyWhenDueAndClearsState() {
        var wall = 1_700_000_000_000L
        var elapsed = 200_000L
        val ctrl = TempPauseController(wallClock = { wall }, elapsedClock = { elapsed })

        val s = (ctrl.pauseTemporarily(minutes = 5, hasActivePlayback = true, isPlaying = true) as TempPauseDecision.Activated).state

        // 未到点不应触发
        elapsed = s.resumeAtElapsedMs - 500L
        assertNull(ctrl.consumeIfDue(s.token))
        assertTrue(ctrl.currentState().active)

        // 到点触发自动恢复并清空状态，重复触发幂等返回 null
        elapsed = s.resumeAtElapsedMs
        val totalPausedMs = ctrl.consumeIfDue(s.token)
        assertEquals(5 * 60_000L, totalPausedMs)
        assertFalse(ctrl.currentState().active)
        assertNull(ctrl.consumeIfDue(s.token))
    }
}
