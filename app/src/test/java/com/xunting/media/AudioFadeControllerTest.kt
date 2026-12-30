package com.xunting.media

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AudioFadeControllerTest {

    @Test
    fun disabledFadeInBypassesImmediately() = runTest {
        var volume = 0.35f
        val events = mutableListOf<String>()
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = {
                volume = it
                events += "vol:$it"
            },
            isEnabled = { false }
        )

        controller.startFadeIn { events += "play" }

        assertEquals(1.0f, volume, 0.0001f)
        assertEquals(listOf("vol:1.0", "play"), events)
        assertFalse(controller.isFading)
    }

    @Test
    fun disabledFadeOutPausesAndResetsImmediately() = runTest {
        var volume = 0.7f
        var paused = 0
        var completed = 0
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isEnabled = { false }
        )

        controller.startFadeOutAndPause(
            onPause = { paused++ },
            onCompleted = { completed++ }
        )

        assertEquals(1, paused)
        assertEquals(1, completed)
        assertEquals(1.0f, volume, 0.0001f)
        assertFalse(controller.isFading)
    }

    @Test
    fun fadeInStartsAt020BeforePlayAndFollowsQuadraticCurve() = runTest {
        var volume = 1.0f
        val events = mutableListOf<String>()
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = {
                volume = it
                events += "vol:$it"
            },
            isEnabled = { true }
        )

        controller.startFadeIn { events += "play" }
        assertEquals(0.20f, volume, 0.0001f)
        assertEquals("vol:0.2", events[0])
        assertEquals("play", events[1])
        assertTrue(controller.isFading)

        // 中点 900ms（progress = 0.5 -> 0.20 + 0.80 * 0.25 = 0.40）
        advanceTimeBy(900L)
        runCurrent()
        assertEquals(0.40f, volume, 0.001f)

        // 终点 1800ms -> 精确到达 1.0f 且任务结束
        advanceTimeBy(900L)
        runCurrent()
        assertEquals(1.0f, volume, 0.0001f)
        assertFalse(controller.isFading)
    }

    @Test
    fun fadeOutFollowsQuadraticCurveAndDelaysResetBy100Ms() = runTest {
        var volume = 0.80f
        var paused = 0
        var completed = 0
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isEnabled = { true }
        )

        controller.startFadeOutAndPause(
            onPause = { paused++ },
            onCompleted = { completed++ }
        )

        // 中点 3500ms（remaining = 0.5 -> 0.80 * 0.25 = 0.20）
        advanceTimeBy(3_500L)
        runCurrent()
        assertEquals(0.20f, volume, 0.001f)
        assertEquals(0, paused)

        // 到达 7000ms：降到 0f 并触发 onPause，但尚未复位为 1.0f
        advanceTimeBy(3_500L)
        runCurrent()
        assertEquals(0.0f, volume, 0.0001f)
        assertEquals(1, paused)
        assertEquals(0, completed)

        // 再推进 50ms（7050ms）：仍保持 0f，等待排空缓冲区
        advanceTimeBy(50L)
        runCurrent()
        assertEquals(0.0f, volume, 0.0001f)
        assertEquals(0, completed)

        // 再推进 50ms（7100ms）：满 100ms 后复位为 1.0f 并触发 onCompleted
        advanceTimeBy(50L)
        runCurrent()
        assertEquals(1.0f, volume, 0.0001f)
        assertEquals(1, completed)
        assertFalse(controller.isFading)
    }

    @Test
    fun cancelAndResetInterruptsFadeOutWithoutCallingPause() = runTest {
        var volume = 1.0f
        var paused = 0
        var completed = 0
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isEnabled = { true }
        )

        controller.startFadeOutAndPause(
            onPause = { paused++ },
            onCompleted = { completed++ }
        )
        advanceTimeBy(3_000L)
        runCurrent()
        assertTrue(volume < 1.0f)

        controller.cancelAndReset()
        assertEquals(1.0f, volume, 0.0001f)
        assertFalse(controller.isFading)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, paused)
        assertEquals(0, completed)
    }

    @Test
    fun newFadeInInterruptsFadeOutWithoutTriggeringOldPause() = runTest {
        var volume = 1.0f
        var oldPaused = 0
        var oldCompleted = 0
        var newPlayCalled = 0
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isEnabled = { true }
        )

        controller.startFadeOutAndPause(
            onPause = { oldPaused++ },
            onCompleted = { oldCompleted++ }
        )
        advanceTimeBy(3_000L)
        runCurrent()

        controller.startFadeIn { newPlayCalled++ }
        assertEquals(1, newPlayCalled)
        assertEquals(0.20f, volume, 0.0001f)

        advanceTimeBy(1_800L)
        runCurrent()
        assertEquals(1.0f, volume, 0.0001f)
        assertFalse(controller.isFading)

        advanceTimeBy(10_000L)
        runCurrent()
        assertEquals(0, oldPaused)
        assertEquals(0, oldCompleted)
    }

    @Test
    fun newFadeInDuringResetDelayCancelsPendingVolumeReset() = runTest {
        var volume = 1.0f
        var oldPaused = 0
        var oldCompleted = 0
        var newPlayCalled = 0
        val controller = AudioFadeController(
            scope = this,
            getVolume = { volume },
            setVolume = { volume = it },
            isEnabled = { true }
        )

        controller.startFadeOutAndPause(
            onPause = { oldPaused++ },
            onCompleted = { oldCompleted++ }
        )
        advanceTimeBy(7_050L)
        runCurrent()
        assertEquals(1, oldPaused)
        assertEquals(0.0f, volume, 0.0001f)

        // 在 100ms 复位延迟未满时立即开始新淡入
        controller.startFadeIn { newPlayCalled++ }
        assertEquals(1, newPlayCalled)
        assertEquals(0.20f, volume, 0.0001f)

        // 推进 50ms 到 7100ms：旧延迟已被取消，不能把音量强行拉回 1.0f
        advanceTimeBy(50L)
        runCurrent()
        assertTrue(volume < 0.25f)
        assertEquals(0, oldCompleted)

        // 完成新淡入
        advanceTimeBy(1_750L)
        runCurrent()
        assertEquals(1.0f, volume, 0.0001f)
        assertEquals(0, oldCompleted)
    }
}
