package com.xunting.media

import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 5/10 分钟临时暂停状态快照（用于 UI、锁屏通知与桌面小组件展示精确恢复时刻）。
 */
data class TempPauseState(
    val active: Boolean = false,
    val durationMinutes: Int = 0,
    val resumeAtWallMs: Long = 0L,
    val resumeAtElapsedMs: Long = 0L,
    val startedAtElapsedMs: Long = 0L,
    val token: Long = 0L
) {
    /** 格式化恢复时刻（如 "07:35"），未激活返回空串 */
    fun formatResumeTime(zoneId: ZoneId = ZoneId.systemDefault()): String {
        if (!active || resumeAtWallMs <= 0L) return ""
        return Instant.ofEpochMilli(resumeAtWallMs)
            .atZone(zoneId)
            .format(TIME_FORMATTER)
    }

    companion object {
        private val TIME_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    }
}

sealed class TempPauseDecision {
    /** 当前空闲未在播放，安全忽略，绝不误拉起历史音频 */
    data object IgnoredNoPlayback : TempPauseDecision()

    /** 进入或切换为新的临时暂停倒计时（如 5 分 -> 10 分） */
    data class Activated(val state: TempPauseState) : TempPauseDecision()

    /** 再次点击已激活的同一档位：取消临时暂停并立即恢复播放 */
    data object CancelledAndResume : TempPauseDecision()
}

/**
 * 纯 Kotlin、可 100% 确定性单测的 5/10 分钟临时暂停状态机。
 * - 仅在正在播放或已处于临时暂停时允许激活/切换；空闲无播放任务时安全忽略。
 * - 使用 wallClock 记录展示时刻（HH:mm），使用 elapsedClock 校验倒计时到期防系统改表漂移。
 */
class TempPauseController(
    private val wallClock: () -> Long = { System.currentTimeMillis() },
    private val elapsedClock: () -> Long = { System.nanoTime() / 1_000_000L }
) {
    private var state: TempPauseState = TempPauseState()
    private var nextToken: Long = 1L

    companion object {
        /** 临时暂停到期自动恢复的固定回退时长：3 秒，独立于计划级续播回退配置 */
        const val RESUME_REWIND_MS = 3_000L

        /** 计算临时暂停到期恢复时的起播位置（固定回退 3 秒，钳制 >= 0） */
        fun computeResumePositionMs(currentPositionMs: Long): Long =
            (currentPositionMs.coerceAtLeast(0L) - RESUME_REWIND_MS).coerceAtLeast(0L)
    }

    @Synchronized
    fun currentState(): TempPauseState = state

    /**
     * 开启或切换到指定分钟数的临时暂停（如 5 / 10 分钟）。
     * 若 allowToggleOff 为 true 且当前已激活同一分钟数，则返回 CancelledAndResume 以便立即恢复播放。
     */
    @Synchronized
    fun pauseTemporarily(
        minutes: Int,
        hasActivePlayback: Boolean,
        isPlaying: Boolean,
        allowToggleOff: Boolean = false
    ): TempPauseDecision {
        if (minutes <= 0) return TempPauseDecision.IgnoredNoPlayback
        if (!hasActivePlayback) return TempPauseDecision.IgnoredNoPlayback
        if (!isPlaying && !state.active) return TempPauseDecision.IgnoredNoPlayback

        if (allowToggleOff && state.active && state.durationMinutes == minutes) {
            state = TempPauseState()
            return TempPauseDecision.CancelledAndResume
        }

        val nowWall = wallClock()
        val nowElapsed = elapsedClock()
        val delayMs = minutes.toLong() * 60_000L
        val startedElapsed = if (state.active && state.startedAtElapsedMs > 0L) {
            state.startedAtElapsedMs
        } else {
            nowElapsed
        }
        val newState = TempPauseState(
            active = true,
            durationMinutes = minutes,
            resumeAtWallMs = nowWall + delayMs,
            resumeAtElapsedMs = nowElapsed + delayMs,
            startedAtElapsedMs = startedElapsed,
            token = nextToken++
        )
        state = newState
        return TempPauseDecision.Activated(newState)
    }

    /**
     * 手动播放/切歌/停止/新排课抢占时立即取消临时暂停。
     * @return 取消前处于临时暂停已流逝的毫秒数（未激活返回 0L）
     */
    @Synchronized
    fun cancel(): Long {
        if (!state.active) return 0L
        val pausedElapsed = (elapsedClock() - state.startedAtElapsedMs).coerceAtLeast(0L)
        state = TempPauseState()
        return pausedElapsed
    }

    /**
     * 定时器或 AlarmManager 到点触发校验：仅 token 匹配且已到到期时刻才放行自动恢复。
     * @return 若应恢复则返回本次临时暂停总耗时（ms）；否则返回 null
     */
    @Synchronized
    fun consumeIfDue(token: Long): Long? {
        if (!state.active) return null
        if (token != 0L && token != state.token) return null
        val nowElapsed = elapsedClock()
        if (nowElapsed < state.resumeAtElapsedMs) return null
        val pausedElapsed = (nowElapsed - state.startedAtElapsedMs).coerceAtLeast(0L)
        state = TempPauseState()
        return pausedElapsed
    }
}
