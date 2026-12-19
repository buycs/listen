package com.xunting.domain.compiler

import org.junit.Assert.assertEquals
import org.junit.Test

class StepAdvancedPolicyTest {

    @Test
    fun `step speeds are used by repeat index`() {
        val params = ModeParams(stepSpeeds = listOf(0.8f, 1.1f, 1.4f))
        assertEquals(0.8f, StepAdvancedPolicy.resolveSpeed(params, 0, 1.0f), 0.001f)
        assertEquals(1.1f, StepAdvancedPolicy.resolveSpeed(params, 1, 1.0f), 0.001f)
        assertEquals(1.4f, StepAdvancedPolicy.resolveSpeed(params, 2, 1.0f), 0.001f)
    }

    @Test
    fun `repeat index beyond the list reuses the last speed`() {
        val params = ModeParams(stepSpeeds = listOf(0.9f, 1.2f))
        assertEquals(1.2f, StepAdvancedPolicy.resolveSpeed(params, 99, 1.0f), 0.001f)
    }

    @Test
    fun `configured speeds are clamped to the supported range`() {
        val params = ModeParams(stepSpeeds = listOf(0.1f, 3.0f))
        assertEquals(0.5f, StepAdvancedPolicy.resolveSpeed(params, 0, 1.0f), 0.001f)
        assertEquals(2.0f, StepAdvancedPolicy.resolveSpeed(params, 1, 1.0f), 0.001f)
    }

    @Test
    fun `empty step speeds fall back to the default speed chain`() {
        assertEquals(1.25f, StepAdvancedPolicy.resolveSpeed(ModeParams(), 3, 1.25f), 0.001f)
    }

    @Test
    fun `explicit 1x overrides a folder default of 0_85x`() {
        assertEquals(1.0f, StepAdvancedPolicy.baseSpeed(1.0f, 0.85f), 0.001f)
    }

    @Test
    fun `null step speed follows the folder default`() {
        assertEquals(0.85f, StepAdvancedPolicy.baseSpeed(null, 0.85f), 0.001f)
    }

    @Test
    fun `null step and folder speeds fall back to 1x`() {
        assertEquals(1.0f, StepAdvancedPolicy.baseSpeed(null, null), 0.001f)
    }

    @Test
    fun `gap is clamped to non negative milliseconds`() {
        assertEquals(2_500L, StepAdvancedPolicy.gapMs(ModeParams(gapMs = 2_500L)))
        assertEquals(0L, StepAdvancedPolicy.gapMs(ModeParams(gapMs = -1L)))
    }
}
