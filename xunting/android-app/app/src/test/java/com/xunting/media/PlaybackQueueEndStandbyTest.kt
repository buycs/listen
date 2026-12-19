package com.xunting.media

import androidx.media3.common.Player
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 整列自然播完自动归位第 1 首待命 + 统一播放入口双保险兜底策略单元测试。
 */
class PlaybackQueueEndStandbyTest {

    @Test
    fun naturalQueueEndEntersStandbyAtFirstTrackWithoutNewPlayLog() {
        // 手动队列或整列多步骤播完最后一步：自然播完、无后续步骤、非限时/睡眠停播、队列非空 -> 进入待命
        assertTrue(
            QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
                isNaturalQueueEnd = true,
                hasNextStep = false,
                isTimedOrSleepStop = false,
                queueSize = 5
            )
        )

        // 结束时处于最后一首（index=4），待命归位后应为第 1 首（index=0）、00:00、账本零新增
        val result = QueueEndStandbyPolicy.resolveEndOfQueueTransition(
            isNaturalQueueEnd = true,
            hasNextStep = false,
            isTimedOrSleepStop = false,
            queueSize = 5,
            currentIndex = 4,
            playbackState = Player.STATE_READY
        )
        assertTrue(result.enterStandby)
        assertEquals(0, result.targetIndex)
        assertEquals(0L, result.targetPositionMs)
        assertEquals(0, result.playLogStartedCount)
        // 虽然播放器已静默 prepare 成 STATE_READY，但待命态不算活动会话 -> 锁屏页可自动退出且息屏不误弹
        assertFalse(result.hasLoadedTrackSession)
        assertFalse(
            QueueEndStandbyPolicy.hasLoadedTrackSession(
                queueEndedStandby = true,
                currentIndex = 0,
                queueSize = 5,
                playbackState = Player.STATE_READY
            )
        )
        // 对照：普通暂停仍保持活动会话，锁屏页不被误关
        assertTrue(
            QueueEndStandbyPolicy.hasLoadedTrackSession(
                queueEndedStandby = false,
                currentIndex = 0,
                queueSize = 5,
                playbackState = Player.STATE_READY
            )
        )
        // 空队列绝不进入待命
        assertFalse(
            QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
                isNaturalQueueEnd = true,
                hasNextStep = false,
                isTimedOrSleepStop = false,
                queueSize = 0
            )
        )
    }

    @Test
    fun standbyEndedAndLastTrackTailRestartQueueFromBeginning() {
        // 待命态：从第 1 首 00:00 起播
        assertTrue(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 0,
                playbackState = Player.STATE_READY,
                currentPositionMs = 0L,
                durationMs = 300_000L,
                queueEndedStandby = true
            )
        )
        // STATE_ENDED：无论进度如何都重播整列
        assertTrue(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_ENDED,
                currentPositionMs = 300_000L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        // 最后一首距离结尾恰好 500ms / 已到结尾：兜底判定为重头起播
        assertTrue(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_READY,
                currentPositionMs = 299_500L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        assertTrue(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_IDLE,
                currentPositionMs = 300_000L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        // 最后一首距离结尾超过 500ms：保持原断点续播，不误跳回第 1 首
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_READY,
                currentPositionMs = 299_000L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_READY,
                currentPositionMs = 100_000L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        // 空队列一律返回 false
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 0,
                currentIndex = 0,
                playbackState = Player.STATE_ENDED,
                currentPositionMs = 0L,
                durationMs = 0L,
                queueEndedStandby = true
            )
        )
    }

    @Test
    fun boundariesProtectMultiStepTimedSleepStopAndMidQueuePause() {
        // 多步骤排课还有后续步骤：不进入待命
        assertFalse(
            QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
                isNaturalQueueEnd = true,
                hasNextStep = true,
                isTimedOrSleepStop = false,
                queueSize = 5
            )
        )
        // 限时/睡眠播完当前首停播：绝不重置到第 1 首
        assertFalse(
            QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
                isNaturalQueueEnd = true,
                hasNextStep = false,
                isTimedOrSleepStop = true,
                queueSize = 5
            )
        )
        // 非自然队列结束（手动暂停/耳机断开/异常清理）：不进入待命
        assertFalse(
            QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
                isNaturalQueueEnd = false,
                hasNextStep = false,
                isTimedOrSleepStop = false,
                queueSize = 5
            )
        )

        // 未进入待命时纯状态机保留原索引、不改变账本
        val nonStandby = QueueEndStandbyPolicy.resolveEndOfQueueTransition(
            isNaturalQueueEnd = true,
            hasNextStep = false,
            isTimedOrSleepStop = true,
            queueSize = 5,
            currentIndex = 2,
            playbackState = Player.STATE_READY
        )
        assertFalse(nonStandby.enterStandby)
        assertEquals(2, nonStandby.targetIndex)
        assertEquals(0, nonStandby.playLogStartedCount)
        assertTrue(nonStandby.hasLoadedTrackSession)

        // 非最后一首暂停：即使进度在末尾 500ms 内也不得误判回第 1 首
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 1,
                playbackState = Player.STATE_READY,
                currentPositionMs = 299_800L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
        // 最后一首但时长未知（durationMs <= 0）时不做末尾兜底
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_READY,
                currentPositionMs = 0L,
                durationMs = 0L,
                queueEndedStandby = false
            )
        )
        // 最后一首恰好距末尾 501ms：仍按普通暂停原地续播
        assertFalse(
            QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = 4,
                currentIndex = 3,
                playbackState = Player.STATE_READY,
                currentPositionMs = 299_499L,
                durationMs = 300_000L,
                queueEndedStandby = false
            )
        )
    }
}
