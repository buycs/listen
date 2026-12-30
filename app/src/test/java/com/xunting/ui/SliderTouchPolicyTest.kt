package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 滑块防误触与步进吸附单元测试：覆盖 0.05x 倍速吸附、5% 音量吸附、进度条防误触与纵向滚动让渡。
 */
class SliderTouchPolicyTest {

    @Test
    fun `speed snaps to 0_05 step without random decimals`() {
        val range = 0.5f..2.0f
        assertEquals(1.60f, SliderTouchPolicy.snapValue(1.62f, range, 0.05f), 0.0001f)
        assertEquals(1.65f, SliderTouchPolicy.snapValue(1.63f, range, 0.05f), 0.0001f)
        assertEquals(1.15f, SliderTouchPolicy.snapValue(1.149f, range, 0.05f), 0.0001f)
        assertEquals(0.50f, SliderTouchPolicy.snapValue(0.2f, range, 0.05f), 0.0001f)
        assertEquals(2.00f, SliderTouchPolicy.snapValue(2.5f, range, 0.05f), 0.0001f)
    }

    @Test
    fun `volume snaps to 5 percent step`() {
        val range = 0f..100f
        assertEquals(70f, SliderTouchPolicy.snapValue(72f, range, 5f), 0.0001f)
        assertEquals(75f, SliderTouchPolicy.snapValue(73f, range, 5f), 0.0001f)
        assertEquals(0f, SliderTouchPolicy.snapValue(-10f, range, 5f), 0.0001f)
        assertEquals(100f, SliderTouchPolicy.snapValue(108f, range, 5f), 0.0001f)
    }

    @Test
    fun `thumb hit area detects touches within radius`() {
        assertTrue(SliderTouchPolicy.isInsideThumbHitArea(120f, 100f, 24f))
        assertFalse(SliderTouchPolicy.isInsideThumbHitArea(130f, 100f, 24f))
    }

    @Test
    fun `progress bar yields to vertical scroll and blocks quick off-thumb swipes`() {
        // 纵向划屏必须优先交还页面滚动
        assertEquals(
            SliderTouchPolicy.DragDecision.YIELD_TO_SCROLL,
            SliderTouchPolicy.evaluateDragStart(
                dx = 6f,
                dy = 22f,
                touchSlop = 16f,
                startedOnThumb = true,
                holdDurationMs = 50L,
                requireThumbOrLongPressDrag = true
            )
        )
        // 未按中拇指且按住不足 250ms：不激活拖拽，避免单手握持边缘误触
        assertEquals(
            SliderTouchPolicy.DragDecision.CONTINUE,
            SliderTouchPolicy.evaluateDragStart(
                dx = 28f,
                dy = 2f,
                touchSlop = 16f,
                startedOnThumb = false,
                holdDurationMs = 120L,
                requireThumbOrLongPressDrag = true
            )
        )
        // 未按中拇指但按住满 250ms 后横向拖动：允许激活拖拽
        assertEquals(
            SliderTouchPolicy.DragDecision.START_DRAG,
            SliderTouchPolicy.evaluateDragStart(
                dx = 28f,
                dy = 4f,
                touchSlop = 16f,
                startedOnThumb = false,
                holdDurationMs = 260L,
                requireThumbOrLongPressDrag = true
            )
        )
        // 按中拇指后小幅横向拖动：立即响应
        assertEquals(
            SliderTouchPolicy.DragDecision.START_DRAG,
            SliderTouchPolicy.evaluateDragStart(
                dx = 10f,
                dy = 2f,
                touchSlop = 16f,
                startedOnThumb = true,
                holdDurationMs = 20L,
                requireThumbOrLongPressDrag = true
            )
        )
    }

    @Test
    fun `speed and volume sliders require horizontal dominance over vertical scroll`() {
        // 偏纵向滑动直接让给页面滚动
        assertEquals(
            SliderTouchPolicy.DragDecision.YIELD_TO_SCROLL,
            SliderTouchPolicy.evaluateDragStart(
                dx = 12f,
                dy = 20f,
                touchSlop = 16f,
                startedOnThumb = false,
                holdDurationMs = 30L,
                requireThumbOrLongPressDrag = false
            )
        )
        // 明显横向拖动才接管滑块
        assertEquals(
            SliderTouchPolicy.DragDecision.START_DRAG,
            SliderTouchPolicy.evaluateDragStart(
                dx = 24f,
                dy = 4f,
                touchSlop = 16f,
                startedOnThumb = false,
                holdDurationMs = 30L,
                requireThumbOrLongPressDrag = false
            )
        )
    }
}
