package com.xunting.media

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch

/**
 * 播放器软音量淡入淡出控制器（无 Android / Media3 外部依赖）：
 * - 全程仅通过 [getVolume] / [setVolume] 操作播放器软音量系数（0f..1f），绝不修改系统媒体音量。
 * - 绑定播放服务 Main 协程作用域，确保与播放器主线程状态一致。
 */
class AudioFadeController(
    private val scope: CoroutineScope,
    private val getVolume: () -> Float,
    private val setVolume: (Float) -> Unit,
    private val isEnabled: () -> Boolean
) {
    companion object {
        const val STEP_INTERVAL_MS = 50L
        const val FADE_IN_DURATION_MS = 1_800L
        const val FADE_IN_START_VOLUME = 0.20f
        const val FADE_OUT_DURATION_MS = 7_000L
        const val FADE_OUT_RESET_DELAY_MS = 100L
    }

    private var fadeJob: Job? = null

    val isFading: Boolean
        get() = fadeJob?.isActive == true

    /**
     * 柔和淡入：先取消旧任务；关闭时直接置 1.0f 并执行 [onBeforeStart]；
     * 开启时先置起始音量 0.20f -> 执行 [onBeforeStart] -> 按平方缓入曲线在 1800ms 内升至 1.0f。
     */
    fun startFadeIn(onBeforeStart: () -> Unit) {
        fadeJob?.cancel()
        fadeJob = null

        if (!isEnabled()) {
            setVolume(1.0f)
            onBeforeStart()
            return
        }

        setVolume(FADE_IN_START_VOLUME)
        onBeforeStart()

        val steps = (FADE_IN_DURATION_MS / STEP_INTERVAL_MS).toInt().coerceAtLeast(1)
        val delta = 1.0f - FADE_IN_START_VOLUME
        var job: Job? = null
        job = scope.launch {
            try {
                for (step in 1..steps) {
                    delay(STEP_INTERVAL_MS)
                    val progress = step.toFloat() / steps.toFloat()
                    val vol = (FADE_IN_START_VOLUME + delta * (progress * progress))
                        .coerceIn(FADE_IN_START_VOLUME, 1.0f)
                    setVolume(vol)
                }
                setVolume(1.0f)
            } finally {
                if (fadeJob === job) {
                    fadeJob = null
                }
            }
        }
        fadeJob = job
    }

    /**
     * 平缓淡出后停播（仅用于排课到点停播、睡眠定时关闭）：
     * 从当前软音量按平方先降后缓曲线在 7000ms 内降至 0f，调用 [onPause]，
     * 延迟 100ms 排空音频缓冲区后再复位音量至 1.0f，避免尾音咔哒声。
     */
    fun startFadeOutAndPause(
        onPause: () -> Unit,
        onCompleted: (() -> Unit)? = null
    ) {
        fadeJob?.cancel()
        fadeJob = null

        if (!isEnabled()) {
            onPause()
            setVolume(1.0f)
            onCompleted?.invoke()
            return
        }

        val startVol = getVolume().coerceIn(0f, 1f)
        val steps = (FADE_OUT_DURATION_MS / STEP_INTERVAL_MS).toInt().coerceAtLeast(1)
        var job: Job? = null
        job = scope.launch {
            try {
                if (startVol > 0f) {
                    for (step in 1..steps) {
                        delay(STEP_INTERVAL_MS)
                        val remaining = 1.0f - (step.toFloat() / steps.toFloat())
                        val vol = (startVol * (remaining * remaining)).coerceIn(0f, 1f)
                        setVolume(vol)
                    }
                }
                setVolume(0f)
                onPause()
                delay(FADE_OUT_RESET_DELAY_MS)
                setVolume(1.0f)
                onCompleted?.invoke()
            } finally {
                if (fadeJob === job) {
                    fadeJob = null
                }
            }
        }
        fadeJob = job
    }

    /**
     * 瞬停复位：立即取消进行中的渐变任务、置空引用并恢复软音量至 1.0f。
     */
    fun cancelAndReset() {
        fadeJob?.cancel()
        fadeJob = null
        setVolume(1.0f)
    }
}
