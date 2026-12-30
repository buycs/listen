package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Test

class ScheduleCopyPlannerTest {

    private fun slot(
        id: Long,
        mode: ScheduleMode = ScheduleMode.SCHOOL_DAY,
        startTime: String = "16:25"
    ) = ScheduleSlotEntity(
        id = id,
        mode = mode,
        startTime = startTime,
        label = "放学",
        enabled = false,
        speakerVolOverride = 30,
        headsetVolOverride = 40
    )

    private fun step(id: Long, slotId: Long, order: Int, planId: Long) = ScheduleStepEntity(
        id = id,
        slotId = slotId,
        orderIndex = order,
        planId = planId,
        stopType = StepStopType.BY_PER_TRACK,
        repeatCount = 2,
        durationLimitMin = 0,
        maxDurationMin = 30,
        speed = 1.25f,
        modeParamsJson = """{"stepSpeeds":[0.9,1.0],"gapMs":500}"""
    )

    @Test
    fun `existing target requires explicit overwrite`() {
        val target = slot(7, ScheduleMode.REST_DAY)
        assertFalse(ScheduleCopyPlanner.canOverwrite(target, overwrite = false))
        assertEquals(true, ScheduleCopyPlanner.canOverwrite(target, overwrite = true))
        assertEquals(true, ScheduleCopyPlanner.canOverwrite(null, overwrite = false))
    }

    @Test
    fun `copying a slot keeps volumes enabled steps and plan ids`() {
        val source = slot(1)
        val steps = listOf(step(10, 1, 1, 99), step(11, 1, 0, 88))
        val plan = ScheduleCopyPlanner.copySlot(source, steps, ScheduleMode.REST_DAY)

        assertEquals(ScheduleMode.REST_DAY, plan.targetSlot.mode)
        assertEquals("16:25", plan.targetSlot.startTime)
        assertFalse(plan.targetSlot.enabled)
        assertEquals(30, plan.targetSlot.speakerVolOverride)
        assertEquals(40, plan.targetSlot.headsetVolOverride)
        assertEquals(listOf(88L, 99L), plan.steps.map { it.planId })
        assertEquals(listOf(0, 1), plan.steps.map { it.orderIndex })
        assertEquals(1.25f, plan.steps.first().speed!!, 0.001f)
        assertEquals(StepStopType.BY_PER_TRACK, plan.steps.first().stopType)
        assertEquals("""{"stepSpeeds":[0.9,1.0],"gapMs":500}""", plan.steps.first().modeParamsJson)
    }

    @Test
    fun `copying into an existing target keeps target id and overwrites its steps`() {
        val target = slot(7, ScheduleMode.REST_DAY)
        val plan = ScheduleCopyPlanner.copySlot(
            source = slot(1),
            sourceSteps = listOf(step(10, 1, 0, 99)),
            targetMode = ScheduleMode.REST_DAY,
            existingTarget = target
        )
        assertEquals(7L, plan.targetSlot.id)
        assertEquals(7L, plan.steps.single().slotId)
        assertEquals(99L, plan.steps.single().planId)
    }

    @Test
    fun `copying a whole mode keeps source order and shared plans`() {
        val first = slot(1, startTime = "07:20")
        val second = slot(2, startTime = "18:00")
        val plans = ScheduleCopyPlanner.copyMode(
            sourceSlots = listOf(second, first),
            stepsBySlot = mapOf(
                1L to listOf(step(10, 1, 0, 99)),
                2L to listOf(step(20, 2, 0, 99), step(21, 2, 1, 88))
            ),
            targetMode = ScheduleMode.LONG_HOLIDAY
        )
        assertEquals(listOf("07:20", "18:00"), plans.map { it.targetSlot.startTime })
        assertEquals(listOf(99L), plans[0].steps.map { it.planId })
        assertEquals(listOf(99L, 88L), plans[1].steps.map { it.planId })
        assertEquals(ScheduleMode.LONG_HOLIDAY, plans[1].targetSlot.mode)
    }
}
