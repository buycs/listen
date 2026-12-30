package com.xunting.media

import com.xunting.data.prefs.AppSettings
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 锁屏快捷播控页方案 B 策略单元测试：
 * - 播放中、倒计时暂停、普通手动暂停（有已加载曲目/未清空队列）均放行；
 * - 仅彻底播完/清空队列进入真正空待机才拦截并自动关闭；
 * - 用户本次锁屏手动退出不重弹，下次息屏复位。
 */
class LockScreenTriggerPolicyTest {

    @Test
    fun defaultSettingEnablesLockScreenPlayer() {
        assertTrue(AppSettings().lockScreenPlayerEnabled)
    }

    @Test
    fun planBAllowsPlayingTempPauseAndManualPausedWithLoadedTrack() {
        // 1. 播放中 -> 放行
        assertTrue(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                hasLoadedTrack = true
            )
        )
        // 2. 倒计时暂停中 -> 放行
        assertTrue(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = 1_700_000_300_000L,
                hasLoadedTrack = true
            )
        )
        // 3. 普通手动暂停（仍有已加载曲目/未清空队列）-> 放行
        assertTrue(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                hasLoadedTrack = true
            )
        )
        // 4. 真正空待机（彻底播完/队列为空）-> 严格拦截
        assertFalse(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                hasLoadedTrack = false
            )
        )
        assertFalse(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = 0L,
                hasLoadedTrack = false
            )
        )
        // 5. 开关关闭 -> 一律拦截
        assertFalse(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = false,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                hasLoadedTrack = true
            )
        )
        assertFalse(
            LockScreenTriggerPolicy.shouldShowOnLockScreen(
                featureEnabled = false,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                hasLoadedTrack = true
            )
        )
    }

    @Test
    fun screenOnRespectsPlanBAndUserDismissReset() {
        // 普通手动暂停（有曲目）锁屏亮屏 -> 补拉
        assertTrue(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = true,
                dismissedByUserInCurrentLock = false
            )
        )
        // 同次锁屏已被用户手动点退出 -> 不重弹
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = true,
                dismissedByUserInCurrentLock = true
            )
        )
        // 下次息屏复位 dismissedByUserInCurrentLock = false 后 -> 重新放行
        assertTrue(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = true,
                dismissedByUserInCurrentLock = false
            )
        )
        // 真正空待机 -> 不拉起
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = false,
                dismissedByUserInCurrentLock = false
            )
        )
        // 已在前台或未锁屏 -> 不拉起
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = true,
                hasLoadedTrack = true
            )
        )
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = false,
                isActivityVisible = false,
                hasLoadedTrack = true
            )
        )
    }

    @Test
    fun playbackStateChangeTriggersOnLockScreenAndRespectsUserDismiss() {
        assertTrue(
            LockScreenTriggerPolicy.shouldLaunchOnPlaybackStateChanged(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = true,
                dismissedByUserInCurrentLock = false
            )
        )
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnPlaybackStateChanged(
                featureEnabled = true,
                isPlaying = true,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = true,
                dismissedByUserInCurrentLock = true
            )
        )
        assertFalse(
            LockScreenTriggerPolicy.shouldLaunchOnPlaybackStateChanged(
                featureEnabled = true,
                isPlaying = false,
                tempPauseResumeAtMs = null,
                isKeyguardLocked = true,
                isActivityVisible = false,
                hasLoadedTrack = false,
                dismissedByUserInCurrentLock = false
            )
        )
    }

    @Test
    fun autoClosesOnlyOnTrueEmptyIdleAndNeverOnManualPause() {
        // 真正空待机（彻底播完/清空队列）-> 自动关闭
        assertTrue(
            LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                isPlaying = false,
                tempPauseResumeAtMs = null,
                hasActiveTrack = false
            )
        )
        // 正在播放 -> 不关闭
        assertFalse(
            LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                isPlaying = true,
                tempPauseResumeAtMs = null,
                hasActiveTrack = true
            )
        )
        // 倒计时暂停 -> 不关闭
        assertFalse(
            LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                isPlaying = false,
                tempPauseResumeAtMs = 1_700_000_300_000L,
                hasActiveTrack = true
            )
        )
        // 普通手动暂停（仍有已加载曲目）-> 保持常驻不关闭
        assertFalse(
            LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                isPlaying = false,
                tempPauseResumeAtMs = null,
                hasActiveTrack = true
            )
        )
    }
}
