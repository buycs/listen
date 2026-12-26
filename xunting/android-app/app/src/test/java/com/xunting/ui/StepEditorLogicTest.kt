package com.xunting.ui

import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 批次二第 2 弹纠偏：步骤播放方式弹层纯逻辑单元测试
 */
class StepEditorLogicTest {

    @Test
    fun `步进整数按范围安全夹紧`() {
        assertEquals(1, stepIntValue(current = 1, delta = -1, min = 1, max = 999))
        assertEquals(999, stepIntValue(current = 999, delta = 1, min = 1, max = 999))
        assertEquals(1, stepIntValue(current = 3, delta = -5, min = 1, max = 600))
        assertEquals(600, stepIntValue(current = 598, delta = 5, min = 1, max = 600))
        assertEquals(0, stepIntValue(current = 3, delta = -5, min = 0, max = 600))
    }

    @Test
    fun `倍速步进四舍五入到0_05并夹紧范围`() {
        assertEquals(1.05f, snapStepSpeed(1.049f), 0.0001f)
        assertEquals(0.50f, snapStepSpeed(0.40f), 0.0001f)
        assertEquals(2.00f, snapStepSpeed(2.25f), 0.0001f)
        assertEquals(1.25f, snapStepSpeed(1.20f + 0.05f), 0.0001f)
    }

    @Test
    fun `倍速调回1_00x等同默认跟随_调离即生效自定义倍速`() {
        assertNull(resolveEffectiveStepSpeed(1.0f))
        assertNull(resolveEffectiveStepSpeed(1.01f))
        assertEquals(1.05f, resolveEffectiveStepSpeed(1.05f)!!, 0.0001f)
        assertEquals(0.85f, resolveEffectiveStepSpeed(0.85f)!!, 0.0001f)
        assertEquals(0.50f, resolveEffectiveStepSpeed(0.40f)!!, 0.0001f)
        assertEquals(2.00f, resolveEffectiveStepSpeed(2.30f)!!, 0.0001f)
    }

    @Test
    fun `跟读停顿保持秒为单位并支持0_5秒步进与无损转换`() {
        assertEquals("", formatGapStepSec(0.0))
        assertEquals("", formatGapStepSec(-0.5))
        assertEquals("0.5", formatGapStepSec(0.5))
        assertEquals("1", formatGapStepSec(1.0))
        assertEquals("1.5", formatGapStepSec(1.5))
        assertEquals("600", formatGapStepSec(650.0))

        assertEquals("不停顿", formatGapDisplayLabel(0.0))
        assertEquals("0.5 秒", formatGapDisplayLabel(0.5))
        assertEquals("2 秒", formatGapDisplayLabel(2.0))
        assertEquals("1.5 秒", formatGapDisplayLabel(1.5))

        assertEquals("不停顿", formatCompactGapLabel(0.0))
        assertEquals("1.5秒", formatCompactGapLabel(1.5))
        assertEquals("2秒", formatCompactGapLabel(2.0))

        assertEquals(1500L, parseGapSecondsTextToMs(formatGapStepSec(1.5)))
        assertEquals("1.5", formatGapMsToSecondsText(1500L))
    }

    @Test
    fun `高级设置摘要按实际配置生成`() {
        assertEquals("", buildStepAdvancedSummary(hasStepSpeeds = false, gapMs = 0L))
        assertEquals("阶梯变速", buildStepAdvancedSummary(hasStepSpeeds = true, gapMs = 0L))
        assertEquals("停顿 1.5 秒", buildStepAdvancedSummary(hasStepSpeeds = false, gapMs = 1500L))
        assertEquals("阶梯变速 · 停顿 2 秒", buildStepAdvancedSummary(hasStepSpeeds = true, gapMs = 2000L))
    }

    @Test
    fun `编辑态切换计划后草稿真实透传新planId并保留原步骤标识`() {
        val original = ScheduleStepEntity(
            id = 77L,
            slotId = 5L,
            orderIndex = 2,
            planId = 11L,
            stopType = StepStopType.BY_DURATION,
            repeatCount = 1,
            durationLimitMin = 20,
            maxDurationMin = null,
            speed = 1.0f,
            roleIdsJson = "[\"r2\"]"
        )
        val draft = buildStepDraft(
            original = original,
            planId = 12L,
            stopType = StepStopType.BY_ROUNDS,
            rounds = 3,
            perTrack = 1,
            totalPlays = 10,
            softMinutes = 20,
            hardMinutes = 20,
            maxDurationMin = 30,
            speed = 1.25f,
            modeParamsJson = "{\"gapMs\":1500}",
            roleIdsJson = "[\"r2\"]"
        )
        assertEquals(77L, draft.id)
        assertEquals(5L, draft.slotId)
        assertEquals(2, draft.orderIndex)
        assertEquals(12L, draft.planId)
        assertEquals(StepStopType.BY_ROUNDS, draft.stopType)
        assertEquals(3, draft.repeatCount)
        assertEquals(0, draft.durationLimitMin)
        assertEquals(30, draft.maxDurationMin)
        assertEquals(1.25f, draft.speed!!, 0.0001f)
        assertEquals("{\"gapMs\":1500}", draft.modeParamsJson)
        assertEquals("[\"r2\"]", draft.roleIdsJson)
    }
}
