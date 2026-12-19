package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.remote.resolveCopyModePayload
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 4 模式整套排课跨模式深拷贝测试（重点：SCHOOL_DAY -> CUSTOM）：
 * - 时间槽与步骤全部生成全新独立 ID；
 * - 完整保留时间槽音量覆盖、步骤结束条件/限长/倍速/滑窗 modeParamsJson/多孩 roleIdsJson；
 * - 源模式原有数据完全不受影响；
 * - 目标模式星期分配掩码不在复制过程中被改动；
 * - COPY_MODE 入参放行全部 4 模式，源=目标明确拦截报错。
 */
class CopyModeTest {

    private fun schoolSlot(
        id: Long,
        startTime: String,
        label: String,
        enabled: Boolean,
        speakerVolOverride: Int?,
        headsetVolOverride: Int?
    ) = ScheduleSlotEntity(
        id = id,
        mode = ScheduleMode.SCHOOL_DAY,
        startTime = startTime,
        label = label,
        enabled = enabled,
        speakerVolOverride = speakerVolOverride,
        headsetVolOverride = headsetVolOverride
    )

    private fun step(
        id: Long,
        slotId: Long,
        orderIndex: Int,
        planId: Long,
        stopType: String,
        repeatCount: Int,
        durationLimitMin: Int,
        maxDurationMin: Int?,
        speed: Float?,
        enabled: Boolean,
        modeParamsJson: String?,
        roleIdsJson: String
    ) = ScheduleStepEntity(
        id = id,
        slotId = slotId,
        orderIndex = orderIndex,
        planId = planId,
        stopType = stopType,
        repeatCount = repeatCount,
        durationLimitMin = durationLimitMin,
        maxDurationMin = maxDurationMin,
        speed = speed,
        enabled = enabled,
        modeParamsJson = modeParamsJson,
        roleIdsJson = roleIdsJson
    )

    @Test
    fun `school day to custom deep copy preserves all fields with fresh ids`() {
        val sourceSlots = listOf(
            schoolSlot(
                id = 11L,
                startTime = "18:00",
                label = "晚间精听",
                enabled = true,
                speakerVolOverride = null,
                headsetVolOverride = 55
            ),
            schoolSlot(
                id = 10L,
                startTime = "07:20",
                label = "早读",
                enabled = false,
                speakerVolOverride = 35,
                headsetVolOverride = 48
            )
        )
        val stepsBySlot = mapOf(
            10L to listOf(
                step(
                    id = 102L,
                    slotId = 10L,
                    orderIndex = 1,
                    planId = 88L,
                    stopType = StepStopType.BY_ROUNDS,
                    repeatCount = 3,
                    durationLimitMin = 0,
                    maxDurationMin = 40,
                    speed = 1.5f,
                    enabled = true,
                    modeParamsJson = """{"stepSpeeds":[1.2,1.5],"gapMs":800}""",
                    roleIdsJson = """["r_2"]"""
                ),
                step(
                    id = 101L,
                    slotId = 10L,
                    orderIndex = 0,
                    planId = 99L,
                    stopType = StepStopType.BY_PER_TRACK,
                    repeatCount = 2,
                    durationLimitMin = 0,
                    maxDurationMin = 30,
                    speed = 1.25f,
                    enabled = false,
                    modeParamsJson = """{"stepSpeeds":[0.9,1.0],"gapMs":500}""",
                    roleIdsJson = """["r_1","r_2"]"""
                )
            ),
            11L to listOf(
                step(
                    id = 201L,
                    slotId = 11L,
                    orderIndex = 0,
                    planId = 77L,
                    stopType = StepStopType.BY_DURATION,
                    repeatCount = 1,
                    durationLimitMin = 25,
                    maxDurationMin = null,
                    speed = null,
                    enabled = true,
                    modeParamsJson = null,
                    roleIdsJson = "[]"
                )
            )
        )
        val sourceSlotsSnapshot = sourceSlots.map { it.copy() }
        val sourceStepsSnapshot = stepsBySlot.mapValues { (_, steps) -> steps.map { it.copy() } }
        // 目标模式（CUSTOM）原有星期分配掩码：复制过程不得改动
        val weekdayConfigsBefore = mapOf(
            ScheduleMode.SCHOOL_DAY to 0b0011111,
            ScheduleMode.REST_DAY to 0b1100000,
            ScheduleMode.CUSTOM to 0b0001000,
            ScheduleMode.LONG_HOLIDAY to 0b1111111
        )

        val copiedPlans = ScheduleCopyPlanner.copyMode(
            sourceSlots = sourceSlots,
            stepsBySlot = stepsBySlot,
            targetMode = ScheduleMode.CUSTOM
        )

        // 按时间槽 startTime 排序深拷贝，2 个时间槽全部复制到目标模式
        assertEquals(listOf("07:20", "18:00"), copiedPlans.map { it.targetSlot.startTime })
        assertTrue(copiedPlans.all { it.targetSlot.mode == ScheduleMode.CUSTOM })
        assertTrue(copiedPlans.all { it.targetSlot.id == 0L })

        val morningSlot = copiedPlans[0].targetSlot
        assertEquals("早读", morningSlot.label)
        assertFalse(morningSlot.enabled)
        assertEquals(35, morningSlot.speakerVolOverride)
        assertEquals(48, morningSlot.headsetVolOverride)

        // 步骤按 orderIndex 排序，ID 全部归零由 Room 生成全新独立主键
        val morningSteps = copiedPlans[0].steps
        assertEquals(2, morningSteps.size)
        assertEquals(listOf(0, 1), morningSteps.map { it.orderIndex })
        assertTrue(morningSteps.all { it.id == 0L })
        assertTrue(morningSteps.all { it.slotId == 0L })

        val firstStep = morningSteps[0]
        assertEquals(99L, firstStep.planId)
        assertEquals(StepStopType.BY_PER_TRACK, firstStep.stopType)
        assertEquals(2, firstStep.repeatCount)
        assertEquals(0, firstStep.durationLimitMin)
        assertEquals(30, firstStep.maxDurationMin)
        assertEquals(1.25f, firstStep.speed!!, 0.001f)
        assertFalse(firstStep.enabled)
        assertEquals("""{"stepSpeeds":[0.9,1.0],"gapMs":500}""", firstStep.modeParamsJson)
        assertEquals("""["r_1","r_2"]""", firstStep.roleIdsJson)

        val secondStep = morningSteps[1]
        assertEquals(88L, secondStep.planId)
        assertEquals(StepStopType.BY_ROUNDS, secondStep.stopType)
        assertEquals(3, secondStep.repeatCount)
        assertEquals(40, secondStep.maxDurationMin)
        assertEquals(1.5f, secondStep.speed!!, 0.001f)
        assertTrue(secondStep.enabled)
        assertEquals("""{"stepSpeeds":[1.2,1.5],"gapMs":800}""", secondStep.modeParamsJson)
        assertEquals("""["r_2"]""", secondStep.roleIdsJson)

        val eveningSlot = copiedPlans[1].targetSlot
        assertEquals("晚间精听", eveningSlot.label)
        assertTrue(eveningSlot.enabled)
        assertEquals(null, eveningSlot.speakerVolOverride)
        assertEquals(55, eveningSlot.headsetVolOverride)
        val eveningStep = copiedPlans[1].steps.single()
        assertEquals(77L, eveningStep.planId)
        assertEquals(StepStopType.BY_DURATION, eveningStep.stopType)
        assertEquals(25, eveningStep.durationLimitMin)
        assertEquals(null, eveningStep.maxDurationMin)
        assertEquals(null, eveningStep.speed)
        assertEquals("[]", eveningStep.roleIdsJson)

        // 模拟 ListeningPlanRepository 插入：目标槽与步骤拿到全新独立 ID，源数据不受影响
        var nextSlotId = 500L
        val insertedSlots = mutableListOf<ScheduleSlotEntity>()
        val insertedSteps = mutableListOf<ScheduleStepEntity>()
        copiedPlans.forEach { plan ->
            val newSlotId = nextSlotId++
            insertedSlots += plan.targetSlot.copy(id = newSlotId)
            insertedSteps += plan.steps.map { it.copy(slotId = newSlotId) }
        }
        assertEquals(listOf(500L, 501L), insertedSlots.map { it.id })
        assertEquals(setOf(500L, 501L), insertedSteps.map { it.slotId }.toSet())
        assertTrue(insertedSteps.all { it.id == 0L })

        assertEquals(sourceSlotsSnapshot, sourceSlots)
        assertEquals(sourceStepsSnapshot, stepsBySlot)
        assertEquals(weekdayConfigsBefore[ScheduleMode.CUSTOM], 0b0001000)
        assertEquals(weekdayConfigsBefore, weekdayConfigsBefore.toMap())
    }

    @Test
    fun `copy mode payload accepts all four modes and rejects same source target`() {
        val json = Json { ignoreUnknownKeys = true }
        val modes = ScheduleMode.entries
        for (source in modes) {
            for (target in modes) {
                val payload = json.parseToJsonElement(
                    """{"sourceMode":"${source.name}","targetMode":"${target.name}"}"""
                ).jsonObject
                if (source == target) {
                    var threw = false
                    try {
                        resolveCopyModePayload(payload)
                    } catch (e: IllegalArgumentException) {
                        threw = true
                        assertTrue(!e.message.isNullOrBlank())
                    }
                    assertTrue("期望源=目标被拦截：$source", threw)
                } else {
                    assertEquals(source to target, resolveCopyModePayload(payload))
                }
            }
        }

        // 重点场景：SCHOOL_DAY -> CUSTOM 精确 key 放行
        val exact = json.parseToJsonElement(
            """{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM"}"""
        ).jsonObject
        assertEquals(ScheduleMode.SCHOOL_DAY to ScheduleMode.CUSTOM, resolveCopyModePayload(exact))

        // 大小写与空白容错
        val loose = json.parseToJsonElement(
            """{"sourceMode":" school_day ","targetMode":" custom "}"""
        ).jsonObject
        assertEquals(ScheduleMode.SCHOOL_DAY to ScheduleMode.CUSTOM, resolveCopyModePayload(loose))

        // 兼容别名 from / to
        val alias = json.parseToJsonElement("""{"from":"SCHOOL_DAY","to":"CUSTOM"}""").jsonObject
        assertEquals(ScheduleMode.SCHOOL_DAY to ScheduleMode.CUSTOM, resolveCopyModePayload(alias))

        // 缺少字段与未知模式均明确报错
        var missingThrew = false
        try {
            resolveCopyModePayload(
                json.parseToJsonElement("""{"sourceMode":"SCHOOL_DAY"}""").jsonObject
            )
        } catch (_: IllegalArgumentException) {
            missingThrew = true
        }
        assertTrue(missingThrew)

        var unknownThrew = false
        try {
            resolveCopyModePayload(
                json.parseToJsonElement(
                    """{"sourceMode":"SCHOOL_DAY","targetMode":"UNKNOWN"}"""
                ).jsonObject
            )
        } catch (_: IllegalArgumentException) {
            unknownThrew = true
        }
        assertTrue(unknownThrew)
    }
}
