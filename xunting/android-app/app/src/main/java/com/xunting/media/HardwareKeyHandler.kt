package com.xunting.media

import android.os.SystemClock
import android.view.KeyEvent

/**
 * 规格书 5.4 物理按键与蓝牙耳机线控盲操处理器：
 * 1. 耳机线控双击（间隔 <= 450ms）触发「回退 10 秒复读」
 * 2. 本机音量键长按（>= 600ms）触发「回退 10 秒复读」
 */
class HardwareKeyHandler(
    private val onRewindRepeat8s: () -> Unit
) {
    companion object {
        private const val DOUBLE_CLICK_WINDOW_MS = 450L
        private const val LONG_PRESS_THRESHOLD_MS = 600L
    }

    private var lastHeadsetClickMs: Long = 0L
    private var volumeKeyDownMs: Long = 0L
    private var volumeLongPressConsumed: Boolean = false

    /**
     * 处理来自 MediaSession 的耳机线控按键事件。
     * @return true 表示已消费（触发了双击回退 10 秒复读）；false 交给 Media3 默认单击播放/暂停逻辑。
     */
    fun handleMediaButtonKeyEvent(event: KeyEvent): Boolean {
        if (event.action != KeyEvent.ACTION_DOWN) return false
        val code = event.keyCode
        if (code == KeyEvent.KEYCODE_HEADSETHOOK || code == KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE) {
            val now = SystemClock.elapsedRealtime()
            if (now - lastHeadsetClickMs in 50L..DOUBLE_CLICK_WINDOW_MS) {
                lastHeadsetClickMs = 0L
                onRewindRepeat8s()
                return true
            }
            lastHeadsetClickMs = now
        }
        return false
    }

    /**
     * 处理前台 Activity 的音量键长按盲操：长按音量下/上键 >= 600ms 回退 10 秒复读，短按保持原音量调节。
     */
    fun handleActivityVolumeKey(event: KeyEvent): Boolean {
        val code = event.keyCode
        if (code != KeyEvent.KEYCODE_VOLUME_DOWN && code != KeyEvent.KEYCODE_VOLUME_UP) {
            return false
        }
        return when (event.action) {
            KeyEvent.ACTION_DOWN -> {
                if (event.repeatCount == 0) {
                    volumeKeyDownMs = SystemClock.elapsedRealtime()
                    volumeLongPressConsumed = false
                    false
                } else {
                    val held = SystemClock.elapsedRealtime() - volumeKeyDownMs
                    if (!volumeLongPressConsumed && held >= LONG_PRESS_THRESHOLD_MS) {
                        volumeLongPressConsumed = true
                        onRewindRepeat8s()
                    }
                    volumeLongPressConsumed
                }
            }
            KeyEvent.ACTION_UP -> {
                val consumed = volumeLongPressConsumed
                volumeKeyDownMs = 0L
                volumeLongPressConsumed = false
                consumed
            }
            else -> false
        }
    }
}
