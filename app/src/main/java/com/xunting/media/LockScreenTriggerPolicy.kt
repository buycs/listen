package com.xunting.media

/**
 * 锁屏快捷播控页唤起与自动退出判定策略（方案 B，纯函数便于单元测试）：
 * - 有活动播放任务（hasActiveSession）定义：正在播放、倒计时暂停中、或普通手动暂停但仍有已加载曲目/未清空队列；
 * - 方案 B：只要开关开启且 hasActiveSession 为 true，锁屏即展示；仅彻底播完/清空队列进入空待机才拦截并自动关闭。
 */
object LockScreenTriggerPolicy {

    /**
     * 统一判定是否存在活动播放任务：
     * - 正在播放（isPlaying）
     * - 倒计时暂停中（tempPauseResumeAtMs > 0）
     * - 普通手动暂停但仍有已加载曲目/未清空队列（hasLoadedTrack）
     */
    fun hasActiveSession(
        isPlaying: Boolean,
        tempPauseResumeAtMs: Long?,
        hasLoadedTrack: Boolean
    ): Boolean {
        val inTempPause = tempPauseResumeAtMs != null && tempPauseResumeAtMs > 0L
        return isPlaying || inTempPause || hasLoadedTrack
    }

    /**
     * 息屏预挂或锁屏触发时判断是否应该展示锁屏快捷播控页。
     */
    fun shouldShowOnLockScreen(
        featureEnabled: Boolean,
        isPlaying: Boolean,
        tempPauseResumeAtMs: Long?,
        hasLoadedTrack: Boolean = false
    ): Boolean {
        if (!featureEnabled) return false
        return hasActiveSession(
            isPlaying = isPlaying,
            tempPauseResumeAtMs = tempPauseResumeAtMs,
            hasLoadedTrack = hasLoadedTrack
        )
    }

    /**
     * 亮屏时（ACTION_SCREEN_ON）是否需要补拉锁屏播控页：
     * 仅在锁屏中、页面不在前台、未被用户本次锁屏手动退出、且满足方案 B 展示条件时补拉。
     */
    fun shouldLaunchOnScreenOn(
        featureEnabled: Boolean,
        isPlaying: Boolean,
        tempPauseResumeAtMs: Long?,
        isKeyguardLocked: Boolean,
        isActivityVisible: Boolean,
        hasLoadedTrack: Boolean = false,
        dismissedByUserInCurrentLock: Boolean = false
    ): Boolean {
        if (!isKeyguardLocked || isActivityVisible || dismissedByUserInCurrentLock) return false
        return shouldShowOnLockScreen(featureEnabled, isPlaying, tempPauseResumeAtMs, hasLoadedTrack)
    }

    /**
     * 播放状态变化（例如锁屏时定时课表到点起播）是否需要拉起锁屏播控页。
     */
    fun shouldLaunchOnPlaybackStateChanged(
        featureEnabled: Boolean,
        isPlaying: Boolean,
        tempPauseResumeAtMs: Long?,
        isKeyguardLocked: Boolean,
        isActivityVisible: Boolean,
        hasLoadedTrack: Boolean = false,
        dismissedByUserInCurrentLock: Boolean = false
    ): Boolean {
        if (!isKeyguardLocked || isActivityVisible || dismissedByUserInCurrentLock) return false
        return shouldShowOnLockScreen(featureEnabled, isPlaying, tempPauseResumeAtMs, hasLoadedTrack)
    }

    /**
     * 仅在彻底播完/清空队列进入真正空待机（!hasActiveSession）时返回 true，自动关闭锁屏页；
     * 普通手动暂停（仍有已加载曲目）返回 false，保持锁屏页常驻不关闭。
     */
    fun shouldAutoCloseOnIdle(
        isPlaying: Boolean,
        tempPauseResumeAtMs: Long?,
        hasActiveTrack: Boolean
    ): Boolean = !hasActiveSession(
        isPlaying = isPlaying,
        tempPauseResumeAtMs = tempPauseResumeAtMs,
        hasLoadedTrack = hasActiveTrack
    )
}
