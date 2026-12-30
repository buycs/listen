package com.xunting.media

import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import androidx.media3.exoplayer.ExoPlaybackException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 长时间暂停后退化态自愈恢复、高水位断点保护与在线流重连上限单元测试。
 */
class PlaybackResumePolicyTest {

    @Test
    fun degradedStatesAlwaysReloadUnitAndPlay() {
        // STATE_IDLE（真机长暂停后卡死在 state=0 的典型场景）-> 必须重载并 prepare + play
        assertEquals(
            ResumeAction.RELOAD_UNIT_AND_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = true,
                playbackState = Player.STATE_IDLE,
                hasPlayerError = false,
                mediaItemCount = 1
            )
        )
        // 存在 playerError（如 TCP 断流 / HTTP 403 过期）-> 必须重载最新 URI
        assertEquals(
            ResumeAction.RELOAD_UNIT_AND_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = true,
                playbackState = Player.STATE_READY,
                hasPlayerError = true,
                mediaItemCount = 1
            )
        )
        // 媒体项被释放（mediaItemCount == 0）-> 必须重载
        assertEquals(
            ResumeAction.RELOAD_UNIT_AND_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = true,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
                mediaItemCount = 0
            )
        )
        // 已自然结束 -> 重载重播
        assertEquals(
            ResumeAction.RELOAD_UNIT_AND_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = true,
                playbackState = Player.STATE_ENDED,
                hasPlayerError = false,
                mediaItemCount = 1
            )
        )
        // 正常暂停态（STATE_READY + 无错 + 有媒体项）-> 直接 play()
        assertEquals(
            ResumeAction.DIRECT_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = true,
                playbackState = Player.STATE_READY,
                hasPlayerError = false,
                mediaItemCount = 1
            )
        )
        // 内存队列已空但有持久化快照 -> 恢复快照起播
        assertEquals(
            ResumeAction.RESTORE_SNAPSHOT_AND_PLAY,
            PlaybackResumePolicy.decideResumeAction(
                hasCurrentUnit = false,
                playbackState = Player.STATE_IDLE,
                hasPlayerError = false,
                mediaItemCount = 0,
                hasPersistedSnapshot = true
            )
        )
    }

    @Test
    fun safeResumePositionRespectsHighWaterAndLastKnownWhenIdleResetsPosition() {
        // 退回 STATE_IDLE 后 player.currentPosition 归零，但高水位为 20:00 -> 必须从 20:00 恢复不倒退
        assertEquals(
            1_200_000L,
            PlaybackResumePolicy.computeSafeResumePositionMs(
                currentPositionMs = 0L,
                lastKnownPositionMs = 960_000L,
                highWaterPositionMs = 1_200_000L,
                durationMs = 1_800_000L,
                playbackState = Player.STATE_IDLE
            )
        )
        // 无高水位时回落到最近记忆进度（如真机 37309ms）
        assertEquals(
            37_309L,
            PlaybackResumePolicy.computeSafeResumePositionMs(
                currentPositionMs = 0L,
                lastKnownPositionMs = 37_309L,
                highWaterPositionMs = null,
                durationMs = 600_000L,
                playbackState = Player.STATE_IDLE
            )
        )
        // 距末尾不足 3 秒时回退到距末尾 3 秒处，防一恢复立即 STATE_ENDED
        assertEquals(
            597_000L,
            PlaybackResumePolicy.computeSafeResumePositionMs(
                currentPositionMs = 599_500L,
                lastKnownPositionMs = 599_500L,
                highWaterPositionMs = null,
                durationMs = 600_000L,
                playbackState = Player.STATE_IDLE
            )
        )
        // STATE_ENDED 重播从 0ms 开始
        assertEquals(
            0L,
            PlaybackResumePolicy.computeSafeResumePositionMs(
                currentPositionMs = 600_000L,
                lastKnownPositionMs = 600_000L,
                highWaterPositionMs = 600_000L,
                durationMs = 600_000L,
                playbackState = Player.STATE_ENDED
            )
        )
    }

    @Test
    fun streamReconnectGuardEnforcesMaxRetriesAndResetsOnReadyOrTrackChange() {
        val guard = StreamReconnectGuard(maxRetries = 2)
        val unitA = "step1#0#100"
        val unitB = "step1#1#101"

        // 单曲最多自动重连 2 次，第 3 次拦截防死循环
        assertEquals(1, guard.tryConsumeRetry(unitA))
        assertEquals(2, guard.tryConsumeRetry(unitA))
        assertNull(guard.tryConsumeRetry(unitA))

        // 进入 STATE_READY 稳定恢复后清零重试额度
        guard.onPlaybackReady()
        assertEquals(1, guard.tryConsumeRetry(unitA))

        // 切到新曲目重新获得完整额度
        assertEquals(1, guard.tryConsumeRetry(unitB))
        assertEquals(2, guard.tryConsumeRetry(unitB))
        assertNull(guard.tryConsumeRetry(unitB))
    }

    @Test
    fun longPauseNetworkIoErrorsAreNotTreatedAsCorruptedFiles() {
        assertFalse(
            isTrackFileError(
                ExoPlaybackException.TYPE_SOURCE,
                PlaybackException.ERROR_CODE_IO_UNSPECIFIED
            )
        )
        assertFalse(
            isTrackFileError(
                ExoPlaybackException.TYPE_SOURCE,
                PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS
            )
        )
        assertFalse(
            isTrackFileError(
                ExoPlaybackException.TYPE_SOURCE,
                PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
            )
        )
    }

    @Test
    fun coldStartRestoreCoalescesPlayClickAndAutoPlaysOnCompletion() {
        val coordinator = PlaybackRestoreCoordinator()

        // onCreate() 发起静默恢复（autoPlay = false）
        val first = coordinator.beginOrCoalesce(autoPlay = false)
        assertTrue(first is PlaybackRestoreCoordinator.BeginDecision.Start)
        val gen1 = (first as PlaybackRestoreCoordinator.BeginDecision.Start).generation
        assertTrue(coordinator.isRestoring)

        // 恢复尚未完成时，App / 小组件 / 锁屏 / Web 任一入口触发播放：严禁起第二个恢复，转为登记 pendingAutoPlay
        assertTrue(coordinator.requestAutoPlayIfRestoring())
        assertEquals(PlaybackRestoreCoordinator.BeginDecision.Coalesced, coordinator.beginOrCoalesce(autoPlay = true))

        // 唯一恢复任务切回主线程应用快照时，应消费到 autoPlay = true 立刻起播，且随后清零
        assertTrue(coordinator.shouldApplyResult(gen1))
        assertTrue(coordinator.consumePendingAutoPlay(gen1))
        assertFalse(coordinator.consumePendingAutoPlay(gen1))

        // 有效代际结束时正常复位恢复门禁
        assertTrue(coordinator.finish(gen1))
        assertFalse(coordinator.isRestoring)
        // 空闲态再点播放不再拦截
        assertFalse(coordinator.requestAutoPlayIfRestoring())
    }

    @Test
    fun preemptingOngoingRestoreDropsStaleSnapshotAndProtectsNewGeneration() {
        val coordinator = PlaybackRestoreCoordinator()

        // 1. onCreate() 开始静默恢复（代际 1），期间收到一次播放点击
        val gen1 = (coordinator.beginOrCoalesce(autoPlay = false) as PlaybackRestoreCoordinator.BeginDecision.Start).generation
        assertTrue(coordinator.requestAutoPlayIfRestoring())

        // 2. 尚未恢复完，用户点播新专辑或定时排课槽抢占 -> 立即作废代际 1 并清零待播标记
        val preemptGen = coordinator.cancelForPreempt()
        assertTrue(preemptGen > gen1)
        assertFalse(coordinator.isRestoring)

        // 3. 旧恢复协程晚到：绝不允许应用旧快照，且其 consumePendingAutoPlay 与 finally 均不得生效
        assertFalse(coordinator.shouldApplyResult(gen1))
        assertFalse(coordinator.consumePendingAutoPlay(gen1))
        assertFalse(coordinator.finish(gen1))

        // 4. 若此时启动了新一次合法恢复（代际 3），旧代际 1 的 finish 绝不能提前解除代际 3 的门禁
        val gen3 = (coordinator.beginOrCoalesce(autoPlay = false) as PlaybackRestoreCoordinator.BeginDecision.Start).generation
        assertTrue(coordinator.isRestoring)
        assertFalse(coordinator.finish(gen1))
        assertTrue(coordinator.isRestoring)
        assertTrue(coordinator.shouldApplyResult(gen3))
        assertTrue(coordinator.finish(gen3))
        assertFalse(coordinator.isRestoring)
    }

    @Test
    fun unitStartPositionIsConsumedOnlyOnceForFirstAndMiddleSteps() {
        val consumed = mutableSetOf<Int>()

        // 队列首项 index = 0 首次起播消费 120_000ms，二次回到 0 归 0L
        assertEquals(
            120_000L,
            UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(120_000L, 0, consumed)
        )
        consumed += 0
        assertEquals(
            0L,
            UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(120_000L, 0, consumed)
        )

        // 串播第 2 步 index = 5 首次切入消费 873_000ms（19:33 回退 300s 后 14:33）
        assertEquals(
            873_000L,
            UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(873_000L, 5, consumed)
        )
        consumed += 5
        // 同场循环再次回到 index = 5 必须归 0L
        assertEquals(
            0L,
            UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(873_000L, 5, consumed)
        )
        // 无续播偏移单元安全返回 0L
        assertEquals(
            0L,
            UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(0L, 6, consumed)
        )
    }

    @Test
    fun stepTransitionClearsManualSpeedOverrideOnlyWhenCrossingSteps() {
        // 队列首次起播（previousStepId <= 0）保留传入覆盖（如恢复当前快照场景）
        assertEquals(
            1.20f,
            StepTransitionPolicy.resolveManualSpeedOverrideForStep(
                previousStepId = -1L,
                nextStepId = 10L,
                currentManualOverride = 1.20f
            )
        )
        // 同一步骤内切歌保留手动倍速覆盖
        assertEquals(
            1.20f,
            StepTransitionPolicy.resolveManualSpeedOverrideForStep(
                previousStepId = 10L,
                nextStepId = 10L,
                currentManualOverride = 1.20f
            )
        )
        // 跨步骤切换（step 10 -> step 20）必须清零前步覆盖，让新步骤 1.50x 生效
        assertNull(
            StepTransitionPolicy.resolveManualSpeedOverrideForStep(
                previousStepId = 10L,
                nextStepId = 20L,
                currentManualOverride = 1.20f
            )
        )
    }

    @Test
    fun manualSwitchResumesStartPositionOnlyWhenCrossingIntoNewStep() {
        val consumed = mutableSetOf<Int>()

        // 同一步骤内手动切歌/点播始终从 0L 起播
        assertEquals(
            0L,
            StepTransitionPolicy.resolveManualSwitchStartPositionMs(
                currentStepId = 10L,
                targetStepId = 10L,
                unitStartPositionMs = 873_000L,
                targetIndex = 5,
                consumedIndices = consumed
            )
        )

        // 手动切入第 2 步首曲（index=36）：首次接续断点 873_000ms
        assertEquals(
            873_000L,
            StepTransitionPolicy.resolveManualSwitchStartPositionMs(
                currentStepId = 10L,
                targetStepId = 20L,
                unitStartPositionMs = 873_000L,
                targetIndex = 36,
                consumedIndices = consumed
            )
        )
        consumed += 36

        // 二次再切回已消费下标归 0L
        assertEquals(
            0L,
            StepTransitionPolicy.resolveManualSwitchStartPositionMs(
                currentStepId = 10L,
                targetStepId = 20L,
                unitStartPositionMs = 873_000L,
                targetIndex = 36,
                consumedIndices = consumed
            )
        )
    }
}
