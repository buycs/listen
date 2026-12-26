package com.xunting.media

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 曲间停顿（gapMs）协调状态机与步骤淡出 WakeLock 策略单元测试
 */
class GapPauseCoordinatorTest {

    @Test
    fun `同一步骤且存在后续曲目时才触发曲间停顿_跨步与末曲不等待`() {
        val coordinator = GapPauseCoordinator()

        // 同一步骤内正常停顿
        assertTrue(
            coordinator.shouldWaitGapAfterTrack(
                gapMs = 1_500L,
                currentStepId = 10L,
                nextStepId = 10L,
                nextIndex = 1,
                queueSize = 3
            )
        )
        // 手动专辑（stepId 同为 0/null）也视为同组允许停顿
        assertTrue(
            coordinator.shouldWaitGapAfterTrack(
                gapMs = 1_000L,
                currentStepId = null,
                nextStepId = null,
                nextIndex = 1,
                queueSize = 3
            )
        )
        // 跨步骤切换（步骤 1 末曲 -> 步骤 2 首曲）直接衔接，不再多等上一步 gapMs
        assertFalse(
            coordinator.shouldWaitGapAfterTrack(
                gapMs = 2_000L,
                currentStepId = 10L,
                nextStepId = 20L,
                nextIndex = 2,
                queueSize = 4
            )
        )
        // 整列末曲越界不等待
        assertFalse(
            coordinator.shouldWaitGapAfterTrack(
                gapMs = 2_000L,
                currentStepId = 10L,
                nextStepId = null,
                nextIndex = 3,
                queueSize = 3
            )
        )
        // gapMs <= 0 不等待
        assertFalse(
            coordinator.shouldWaitGapAfterTrack(
                gapMs = 0L,
                currentStepId = 10L,
                nextStepId = 10L,
                nextIndex = 1,
                queueSize = 3
            )
        )
    }

    @Test
    fun `停顿正常结束与取消均可可靠复位inGapPause_且旧代际不误清新停顿`() {
        val coordinator = GapPauseCoordinator()
        assertFalse(coordinator.isInGapPause)

        val gen1 = coordinator.beginGap(nextIndex = 1)
        assertTrue(coordinator.isInGapPause)
        assertTrue(coordinator.finishGap(gen1))
        assertFalse(coordinator.isInGapPause)

        val gen2 = coordinator.beginGap(nextIndex = 2)
        assertTrue(coordinator.cancelGap(preserveNextForResume = false))
        assertFalse(coordinator.isInGapPause)

        // 新一轮停顿开启后，旧代际 finishGap 必须被忽略
        val gen3 = coordinator.beginGap(nextIndex = 3)
        assertTrue(coordinator.isInGapPause)
        assertFalse(coordinator.finishGap(gen2))
        assertTrue(coordinator.isInGapPause)
        assertTrue(coordinator.finishGap(gen3))
        assertFalse(coordinator.isInGapPause)
    }

    @Test
    fun `停顿期点击toggle视为暂停_再次恢复直奔下一首而非重播旧曲`() {
        val coordinator = GapPauseCoordinator()
        assertFalse(coordinator.shouldPauseOnToggle(isPlayerPlaying = false, isGapJobActive = false))

        coordinator.beginGap(nextIndex = 2)
        assertTrue(coordinator.shouldPauseOnToggle(isPlayerPlaying = false, isGapJobActive = true))
        assertTrue(coordinator.shouldPauseOnToggle(isPlayerPlaying = false, isGapJobActive = false))

        // 停顿期点击暂停：取消停顿、复位 inGapPause、保存待续播下一首下标
        assertTrue(coordinator.cancelGap(preserveNextForResume = true))
        assertFalse(coordinator.isInGapPause)
        assertEquals(2, coordinator.pendingNextIndex)

        // 重复触发暂停（此时已不在停顿中）不得覆盖冲掉已保存的下一首
        assertFalse(coordinator.cancelGap(preserveNextForResume = true))
        assertEquals(2, coordinator.pendingNextIndex)

        // 恢复时精准消费下一首下标并清零
        assertEquals(2, coordinator.consumePendingNextIndex(queueSize = 5))
        assertNull(coordinator.pendingNextIndex)
        assertNull(coordinator.consumePendingNextIndex(queueSize = 5))
    }

    @Test
    fun `切歌或停播立即清空待续播下标_越界时安全返回null`() {
        val coordinator = GapPauseCoordinator()

        coordinator.beginGap(nextIndex = 3)
        assertTrue(coordinator.cancelGap(preserveNextForResume = true))
        assertEquals(3, coordinator.pendingNextIndex)

        // 手动切歌/停止/清队列/重新开播 -> 强制清空
        assertFalse(coordinator.cancelGap(preserveNextForResume = false))
        assertNull(coordinator.pendingNextIndex)

        // 队列变短导致越界时安全返回 null 并清空
        coordinator.beginGap(nextIndex = 4)
        coordinator.cancelGap(preserveNextForResume = true)
        assertNull(coordinator.consumePendingNextIndex(queueSize = 3))
        assertNull(coordinator.pendingNextIndex)
    }

    @Test
    fun `步骤淡出有后续步骤时暂不释放WakeLock_无后续步骤才释放`() {
        assertFalse(StepFadeOutPolicy.shouldReleaseWakeLockOnPause(hasNextStep = true))
        assertTrue(StepFadeOutPolicy.shouldReleaseWakeLockOnPause(hasNextStep = false))
    }
}
