package com.xunting.domain.scheduler

enum class PreemptAction {
    WAIT_FOR_TRACK_END,
    FADE_AND_TAKE_OVER
}

/** 撞车抢占判定：当前曲目剩余不足 30 秒时等播完，否则渐弱抢占。 */
object PreemptPolicy {
    const val WAIT_THRESHOLD_MS = 30_000L

    fun decide(remainingMs: Long?): PreemptAction =
        if (remainingMs != null && remainingMs in 1L..WAIT_THRESHOLD_MS) {
            PreemptAction.WAIT_FOR_TRACK_END
        } else {
            PreemptAction.FADE_AND_TAKE_OVER
        }
}
