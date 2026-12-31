package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.remote.resolveCopyModeRequest
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 高级模式/时间槽复制（OVERWRITE / MERGE + SKIP/REPLACE/APPEND_STEPS）、
 * 批量删除与清空模式的完整事务内逻辑测试（通过内存 Store 驱动同一套 ScheduleBulkService）。
 */
class ScheduleBulkServiceTest {

    private class InMemoryBulkStore(
        slots: List<ScheduleSlotEntity> = emptyList(),
        steps: List<ScheduleStepEntity> = emptyList()
    ) : ScheduleBulkStore {
        val slotsById = LinkedHashMap<Long, ScheduleSlotEntity>()
        val stepsById = LinkedHashMap<Long, ScheduleStepEntity>()
        private var nextSlotId = (slots.maxOfOrNull { it.id } ?: 0L) + 1L
        private var nextStepId = (steps.maxOfOrNull { it.id } ?: 0L) + 1L

        init {
            slots.forEach { require(it.id > 0L); slotsById[it.id] = it }
            steps.forEach { require(it.id > 0L); stepsById[it.id] = it }
        }

        override suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity> =
            slotsById.values.filter { it.mode == mode }.sortedBy { it.startTime }

        override suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity> =
            stepsById.values.filter { it.slotId == slotId }.sortedBy { it.orderIndex }

        override suspend fun insertSlot(slot: ScheduleSlotEntity): Long {
            require(slot.id == 0L) { "新建时间槽必须使用全新主键占位 0" }
            val id = nextSlotId++
            slotsById[id] = slot.copy(id = id)
            return id
        }

        override suspend fun updateSlot(slot: ScheduleSlotEntity) {
            require(slot.id > 0L && slot.id in slotsById) { "待更新时段不存在: ${slot.id}" }
            slotsById[slot.id] = slot
        }

        override suspend fun insertSteps(steps: List<ScheduleStepEntity>) {
            steps.forEach { step ->
                require(step.id == 0L) { "新建步骤必须使用全新主键占位 0" }
                val id = nextStepId++
                stepsById[id] = step.copy(id = id)
            }
        }

        override suspend fun deleteStepsBySlot(slotId: Long) {
            stepsById.values.filter { it.slotId == slotId }.map { it.id }.forEach { stepsById.remove(it) }
        }

        override suspend fun deleteSlot(slotId: Long) {
            slotsById.remove(slotId)
        }

        fun slotsOf(mode: ScheduleMode): List<ScheduleSlotEntity> =
            slotsById.values.filter { it.mode == mode }.sortedBy { it.startTime }

        fun stepsOf(slotId: Long): List<ScheduleStepEntity> =
            stepsById.values.filter { it.slotId == slotId }.sortedBy { it.orderIndex }

        fun snapshot(): Pair<Map<Long, ScheduleSlotEntity>, Map<Long, ScheduleStepEntity>> =
            slotsById.toMap() to stepsById.toMap()
    }

    private fun slot(
        id: Long,
        mode: ScheduleMode,
        startTime: String,
        label: String = "槽-$id",
        enabled: Boolean = true,
        speakerVol: Int? = null,
        headsetVol: Int? = null
    ) = ScheduleSlotEntity(
        id = id,
        mode = mode,
        startTime = startTime,
        label = label,
        enabled = enabled,
        speakerVolOverride = speakerVol,
        headsetVolOverride = headsetVol
    )

    private fun step(
        id: Long,
        slotId: Long,
        orderIndex: Int,
        planId: Long,
        roleIdsJson: String = "[]",
        stopType: String = StepStopType.BY_DURATION,
        repeatCount: Int = 1,
        durationLimitMin: Int = 20,
        maxDurationMin: Int? = null,
        speed: Float? = null,
        enabled: Boolean = true,
        modeParamsJson: String? = null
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

    private fun assertStepDeepCopied(
        source: ScheduleStepEntity,
        copied: ScheduleStepEntity,
        expectedSlotId: Long,
        expectedOrderIndex: Int
    ) {
        assertNotEquals("步骤必须生成全新主键", source.id, copied.id)
        assertEquals(expectedSlotId, copied.slotId)
        assertEquals(expectedOrderIndex, copied.orderIndex)
        assertEquals(source.planId, copied.planId)
        assertEquals(source.stopType, copied.stopType)
        assertEquals(source.repeatCount, copied.repeatCount)
        assertEquals(source.durationLimitMin, copied.durationLimitMin)
        assertEquals(source.maxDurationMin, copied.maxDurationMin)
        assertEquals(source.speed, copied.speed)
        assertEquals(source.enabled, copied.enabled)
        assertEquals(source.modeParamsJson, copied.modeParamsJson)
        assertEquals(source.roleIdsJson, copied.roleIdsJson)
    }

    @Test
    fun `self copy is rejected with zero data mutation`() = runBlocking {
        val initialSlots = listOf(
            slot(1L, ScheduleMode.SCHOOL_DAY, "08:00", enabled = false, speakerVol = 30),
            slot(2L, ScheduleMode.SCHOOL_DAY, "18:00")
        )
        val initialSteps = listOf(
            step(10L, 1L, 0, 100L, roleIdsJson = """["r_1"]"""),
            step(11L, 2L, 0, 101L)
        )
        val store = InMemoryBulkStore(initialSlots, initialSteps)
        val before = store.snapshot()
        val service = ScheduleBulkService(store)

        for (strategy in CopyStrategy.entries) {
            for (policy in ConflictPolicy.entries) {
                val failure = runCatching {
                    service.copySlots(
                        CopySlotsRequest(
                            sourceMode = ScheduleMode.SCHOOL_DAY,
                            targetMode = ScheduleMode.SCHOOL_DAY,
                            slotIds = listOf(1L),
                            strategy = strategy,
                            conflictPolicy = policy
                        )
                    )
                }.exceptionOrNull()
                assertTrue(failure is IllegalArgumentException)
                assertEquals("源模式与目标模式不能相同", failure?.message)
            }
        }
        assertEquals(before, store.snapshot())
    }

    @Test
    fun `legacy copy mode payload defaults to full overwrite and copies all source slots`() = runBlocking {
        val json = Json { ignoreUnknownKeys = true }
        val request = resolveCopyModeRequest(
            json.parseToJsonElement("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM"}""").jsonObject
        )
        assertEquals(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                slotIds = null,
                strategy = CopyStrategy.OVERWRITE,
                conflictPolicy = ConflictPolicy.SKIP
            ),
            request
        )

        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "07:20", "早读", enabled = false, speakerVol = 35, headsetVol = 48),
                slot(2L, ScheduleMode.SCHOOL_DAY, "18:00", "晚间精听", headsetVol = 55),
                slot(3L, ScheduleMode.CUSTOM, "09:00", "目标旧槽")
            ),
            steps = listOf(
                step(10L, 1L, 1, 88L, roleIdsJson = """["r_2"]"""),
                step(11L, 1L, 0, 99L, roleIdsJson = """["r_1","r_2"]"""),
                step(12L, 2L, 0, 77L),
                step(13L, 3L, 0, 66L)
            )
        )
        val result = ScheduleBulkService(store).copySlots(request)

        assertEquals(2, result.copiedSlots)
        assertEquals(0, result.skippedSlots)
        assertEquals(0, result.replacedSlots)
        assertEquals(0, result.appendedSlots)
        assertEquals(3, result.copiedSteps)
        assertEquals(2, result.targetSlotIds.size)

        val targetSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(listOf("07:20", "18:00"), targetSlots.map { it.startTime })
        assertTrue(targetSlots.none { it.id == 3L })
        // 旧目标步骤全部清理
        assertTrue(store.stepsById.values.none { it.slotId == 3L || it.id == 13L })
        // 源模式数据保持不变
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(3, store.stepsById.values.count { it.slotId == 1L || it.slotId == 2L })

        val morning = targetSlots.first()
        val morningSteps = store.stepsOf(morning.id)
        assertEquals(listOf(0, 1), morningSteps.map { it.orderIndex })
        assertEquals(listOf(99L, 88L), morningSteps.map { it.planId })
        assertEquals("""["r_1","r_2"]""", morningSteps[0].roleIdsJson)
        assertEquals("""["r_2"]""", morningSteps[1].roleIdsJson)
        assertStepDeepCopied(step(11L, 1L, 0, 99L, roleIdsJson = """["r_1","r_2"]"""), morningSteps[0], morning.id, 0)
        assertStepDeepCopied(step(10L, 1L, 1, 88L, roleIdsJson = """["r_2"]"""), morningSteps[1], morning.id, 1)
    }

    @Test
    fun `empty target full copy and partial slotIds copy preserve every field with fresh ids`() = runBlocking {
        val sourceSlot1 = slot(
            1L, ScheduleMode.SCHOOL_DAY, "07:20", "早读",
            enabled = false, speakerVol = 35, headsetVol = 48
        )
        val sourceSlot2 = slot(2L, ScheduleMode.SCHOOL_DAY, "18:00", "晚间精听", headsetVol = 55)
        val sourceStep1 = step(
            100L, 1L, 0, 99L,
            roleIdsJson = """["r_1","r_2"]""",
            stopType = StepStopType.BY_PER_TRACK,
            repeatCount = 2,
            durationLimitMin = 0,
            maxDurationMin = 30,
            speed = 1.25f,
            enabled = false,
            modeParamsJson = """{"stepSpeeds":[0.9,1.0],"gapMs":500}"""
        )
        val sourceStep2 = step(
            101L, 1L, 1, 88L,
            roleIdsJson = """["r_2"]""",
            stopType = StepStopType.BY_ROUNDS,
            repeatCount = 3,
            durationLimitMin = 0,
            maxDurationMin = 40,
            speed = 1.5f,
            modeParamsJson = """{"stepSpeeds":[1.2,1.5],"gapMs":800}"""
        )
        val sourceStep3 = step(102L, 2L, 0, 77L)
        val store = InMemoryBulkStore(
            slots = listOf(sourceSlot1, sourceSlot2),
            steps = listOf(sourceStep1, sourceStep2, sourceStep3)
        )
        val service = ScheduleBulkService(store)

        val fullResult = service.copySlots(
            CopySlotsRequest(ScheduleMode.SCHOOL_DAY, ScheduleMode.CUSTOM)
        )
        assertEquals(2, fullResult.copiedSlots)
        assertEquals(3, fullResult.copiedSteps)
        val customSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(listOf("07:20", "18:00"), customSlots.map { it.startTime })

        val copied1 = customSlots[0]
        assertNotEquals(sourceSlot1.id, copied1.id)
        assertEquals(ScheduleMode.CUSTOM, copied1.mode)
        assertEquals("早读", copied1.label)
        assertFalse(copied1.enabled)
        assertEquals(35, copied1.speakerVolOverride)
        assertEquals(48, copied1.headsetVolOverride)

        val copiedSteps1 = store.stepsOf(copied1.id)
        assertEquals(2, copiedSteps1.size)
        assertStepDeepCopied(sourceStep1, copiedSteps1[0], copied1.id, 0)
        assertStepDeepCopied(sourceStep2, copiedSteps1[1], copied1.id, 1)
        assertEquals(1, store.stepsOf(customSlots[1].id).size)

        // 源数据零改动
        assertEquals(sourceSlot1, store.slotsById[1L])
        assertEquals(sourceSlot2, store.slotsById[2L])
        assertEquals(sourceStep1, store.stepsById[100L])
        assertEquals(sourceStep2, store.stepsById[101L])
        assertEquals(sourceStep3, store.stepsById[102L])

        // 部分 slotIds 复制到空目标：只复制选中的 1 号槽，并保留顺序/角色/播放参数
        val partialStore = InMemoryBulkStore(
            slots = listOf(sourceSlot1, sourceSlot2),
            steps = listOf(sourceStep1, sourceStep2, sourceStep3)
        )
        val partialResult = ScheduleBulkService(partialStore).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.REST_DAY,
                slotIds = listOf(1L)
            )
        )
        assertEquals(1, partialResult.copiedSlots)
        assertEquals(2, partialResult.copiedSteps)
        val restSlots = partialStore.slotsOf(ScheduleMode.REST_DAY)
        assertEquals(1, restSlots.size)
        assertEquals("07:20", restSlots.single().startTime)
        val restSteps = partialStore.stepsOf(restSlots.single().id)
        assertEquals(listOf("""["r_1","r_2"]""", """["r_2"]"""), restSteps.map { it.roleIdsJson })
        assertEquals(listOf(0, 1), restSteps.map { it.orderIndex })
    }

    @Test
    fun `overwrite clears all target slots and steps then writes only selected source slots`() = runBlocking {
        val sourceSlot1 = slot(1L, ScheduleMode.SCHOOL_DAY, "08:00", "源槽一")
        val sourceSlot2 = slot(2L, ScheduleMode.SCHOOL_DAY, "10:00", "源槽二")
        val store = InMemoryBulkStore(
            slots = listOf(
                sourceSlot1,
                sourceSlot2,
                slot(20L, ScheduleMode.CUSTOM, "08:00", "目标旧一"),
                slot(21L, ScheduleMode.CUSTOM, "12:00", "目标旧二")
            ),
            steps = listOf(
                step(100L, 1L, 0, 501L),
                step(101L, 2L, 0, 502L),
                step(201L, 20L, 0, 601L),
                step(202L, 21L, 0, 602L)
            )
        )
        val result = ScheduleBulkService(store).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                slotIds = listOf(1L),
                strategy = CopyStrategy.OVERWRITE
            )
        )
        assertEquals(1, result.copiedSlots)
        assertEquals(1, result.copiedSteps)
        val customSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(1, customSlots.size)
        assertEquals("08:00", customSlots.single().startTime)
        assertEquals("源槽一", customSlots.single().label)
        assertNotEquals(20L, customSlots.single().id)
        assertNotEquals(21L, customSlots.single().id)
        assertTrue(store.stepsById.values.none { it.id == 201L || it.id == 202L })
        assertEquals(1, store.stepsOf(customSlots.single().id).size)
        // 源数据及其他模式文档不受影响
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(2, store.stepsById.values.count { it.slotId == 1L || it.slotId == 2L })
    }

    @Test
    fun `merge skip keeps conflicting target untouched and adds non-conflicting slots`() = runBlocking {
        val targetConflictSlot = slot(20L, ScheduleMode.CUSTOM, "08:00", "目标原槽", enabled = false, speakerVol = 25)
        val targetKeepSlot = slot(21L, ScheduleMode.CUSTOM, "09:00", "目标保留槽")
        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00", "源冲突槽"),
                slot(2L, ScheduleMode.SCHOOL_DAY, "10:00", "源新槽"),
                targetConflictSlot,
                targetKeepSlot
            ),
            steps = listOf(
                step(100L, 1L, 0, 501L, roleIdsJson = """["r_1"]"""),
                step(101L, 2L, 0, 502L, roleIdsJson = """["r_2"]"""),
                step(102L, 2L, 1, 503L),
                step(201L, 20L, 0, 601L, roleIdsJson = """["r_3"]"""),
                step(202L, 20L, 1, 602L),
                step(203L, 21L, 0, 603L)
            )
        )
        val targetBefore = store.slotsOf(ScheduleMode.CUSTOM).associateBy { it.id }
        val conflictStepsBefore = store.stepsOf(20L)
        val result = ScheduleBulkService(store).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                strategy = CopyStrategy.MERGE,
                conflictPolicy = ConflictPolicy.SKIP
            )
        )
        assertEquals(1, result.copiedSlots)
        assertEquals(1, result.skippedSlots)
        assertEquals(0, result.replacedSlots)
        assertEquals(0, result.appendedSlots)
        assertEquals(2, result.copiedSteps)
        assertEquals(1, result.targetSlotIds.size)

        // 冲突目标槽保留原样（ID、字段、步骤完全不变）
        assertEquals(targetBefore[20L], store.slotsById[20L])
        assertEquals(conflictStepsBefore, store.stepsOf(20L))
        // 非冲突目标槽不受影响
        assertEquals(targetBefore[21L], store.slotsById[21L])
        assertEquals(1, store.stepsOf(21L).size)
        // 新时段被加入
        val customSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(listOf("08:00", "09:00", "10:00"), customSlots.map { it.startTime })
        val added = customSlots.first { it.startTime == "10:00" }
        assertEquals("源新槽", added.label)
        assertTrue(added.id in result.targetSlotIds)
        val addedSteps = store.stepsOf(added.id)
        assertEquals(listOf(502L, 503L), addedSteps.map { it.planId })
        assertEquals(listOf("""["r_2"]""", "[]"), addedSteps.map { it.roleIdsJson })
    }

    @Test
    fun `merge replace swaps conflicting target slot and leaves other target slots intact`() = runBlocking {
        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00", "源替换槽", enabled = false, speakerVol = 30, headsetVol = 40),
                slot(2L, ScheduleMode.SCHOOL_DAY, "10:00", "源新增槽"),
                slot(20L, ScheduleMode.CUSTOM, "08:00", "目标旧冲突槽"),
                slot(21L, ScheduleMode.CUSTOM, "09:00", "目标其他槽", enabled = false)
            ),
            steps = listOf(
                step(
                    100L, 1L, 0, 501L,
                    roleIdsJson = """["r_5"]""",
                    stopType = StepStopType.BY_TOTAL_PLAYS,
                    repeatCount = 4,
                    durationLimitMin = 0,
                    maxDurationMin = 25,
                    speed = 1.35f,
                    enabled = false,
                    modeParamsJson = """{"stepSpeeds":[1.1],"gapMs":300}"""
                ),
                step(101L, 2L, 0, 502L),
                step(201L, 20L, 0, 601L),
                step(202L, 20L, 1, 602L),
                step(203L, 21L, 0, 603L)
            )
        )
        val result = ScheduleBulkService(store).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                strategy = CopyStrategy.MERGE,
                conflictPolicy = ConflictPolicy.REPLACE
            )
        )
        assertEquals(1, result.copiedSlots)
        assertEquals(0, result.skippedSlots)
        assertEquals(1, result.replacedSlots)
        assertEquals(0, result.appendedSlots)
        assertEquals(2, result.copiedSteps)
        assertEquals(2, result.targetSlotIds.size)

        // 旧冲突槽及其步骤被清理
        assertTrue(store.slotsById[20L] == null)
        assertTrue(store.stepsById.values.none { it.id == 201L || it.id == 202L })
        // 其他目标槽不受影响
        assertEquals("目标其他槽", store.slotsById[21L]?.label)
        assertFalse(store.slotsById[21L]!!.enabled)
        assertEquals(listOf(603L), store.stepsOf(21L).map { it.planId })

        val customSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(listOf("08:00", "09:00", "10:00"), customSlots.map { it.startTime })
        val replaced = customSlots.first { it.startTime == "08:00" }
        assertNotEquals(20L, replaced.id)
        assertEquals("源替换槽", replaced.label)
        assertFalse(replaced.enabled)
        assertEquals(30, replaced.speakerVolOverride)
        assertEquals(40, replaced.headsetVolOverride)
        val replacedSteps = store.stepsOf(replaced.id)
        assertEquals(1, replacedSteps.size)
        val sourceStep = step(
            100L, 1L, 0, 501L,
            roleIdsJson = """["r_5"]""",
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 4,
            durationLimitMin = 0,
            maxDurationMin = 25,
            speed = 1.35f,
            enabled = false,
            modeParamsJson = """{"stepSpeeds":[1.1],"gapMs":300}"""
        )
        assertEquals("""["r_5"]""", replacedSteps.single().roleIdsJson)
        assertEquals(sourceStep.planId, replacedSteps.single().planId)
        assertEquals(sourceStep.stopType, replacedSteps.single().stopType)
        assertEquals(sourceStep.repeatCount, replacedSteps.single().repeatCount)
        assertEquals(sourceStep.maxDurationMin, replacedSteps.single().maxDurationMin)
        assertEquals(sourceStep.speed, replacedSteps.single().speed)
        assertFalse(replacedSteps.single().enabled)
        assertEquals(sourceStep.modeParamsJson, replacedSteps.single().modeParamsJson)
        assertTrue(replaced.id in result.targetSlotIds)

        // 源模式数据保持不变
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(1, store.stepsOf(1L).size)
        assertEquals(1, store.stepsOf(2L).size)
    }

    @Test
    fun `merge append steps keeps target slot metadata and appends with contiguous order indexes and roles`() = runBlocking {
        val targetSlot = slot(20L, ScheduleMode.CUSTOM, "08:00", "目标原槽", enabled = false, speakerVol = 25, headsetVol = 35)
        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00", "源追加槽"),
                slot(2L, ScheduleMode.SCHOOL_DAY, "10:00", "源新槽"),
                targetSlot,
                slot(21L, ScheduleMode.CUSTOM, "09:00", "目标其他槽")
            ),
            steps = listOf(
                step(101L, 1L, 0, 501L, roleIdsJson = """["r_8"]""", stopType = StepStopType.BY_ROUNDS, repeatCount = 2, durationLimitMin = 0),
                step(102L, 1L, 1, 502L, roleIdsJson = """["r_8","r_9"]""", speed = 1.4f, modeParamsJson = """{"gapMs":600}"""),
                step(103L, 2L, 0, 503L),
                step(201L, 20L, 0, 601L, roleIdsJson = """["r_1"]"""),
                step(202L, 20L, 1, 602L, roleIdsJson = """["r_2","r_3"]"""),
                step(203L, 21L, 0, 603L)
            )
        )
        val existingStepsBefore = store.stepsOf(20L)
        val result = ScheduleBulkService(store).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                strategy = CopyStrategy.MERGE,
                conflictPolicy = ConflictPolicy.APPEND_STEPS
            )
        )
        assertEquals(1, result.copiedSlots)
        assertEquals(0, result.skippedSlots)
        assertEquals(0, result.replacedSlots)
        assertEquals(1, result.appendedSlots)
        assertEquals(3, result.copiedSteps)
        assertTrue(20L in result.targetSlotIds)

        // 目标槽元数据与 ID 保持原样
        assertEquals(targetSlot, store.slotsById[20L])
        // 原步骤保持原样
        assertEquals(existingStepsBefore, store.stepsOf(20L).take(2))
        // 追加步骤顺延且连续无重复
        val allSteps = store.stepsOf(20L)
        assertEquals(4, allSteps.size)
        assertEquals(listOf(0, 1, 2, 3), allSteps.map { it.orderIndex })
        assertEquals(listOf(601L, 602L), allSteps.map { it.planId }.take(2))
        assertEquals(listOf(501L, 502L), allSteps.map { it.planId }.drop(2))
        assertEquals("""["r_8"]""", allSteps[2].roleIdsJson)
        assertEquals("""["r_8","r_9"]""", allSteps[3].roleIdsJson)
        assertEquals(StepStopType.BY_ROUNDS, allSteps[2].stopType)
        assertEquals(2, allSteps[2].repeatCount)
        assertEquals(1.4f, allSteps[3].speed)
        assertTrue(allSteps.drop(2).all { it.id > 202L && it.slotId == 20L })
        // 源步骤不受影响
        assertEquals(2, store.stepsOf(1L).size)
        assertTrue(store.stepsOf(1L).all { it.id == 101L || it.id == 102L })
        // 非冲突新槽仍正常复制
        val added = store.slotsOf(ScheduleMode.CUSTOM).first { it.startTime == "10:00" }
        assertEquals("源新槽", added.label)
        assertEquals(1, store.stepsOf(added.id).size)
    }

    @Test
    fun `invalid or cross-mode slot ids are filtered without copying or deleting wrong data`() = runBlocking {
        // 过滤：slotIds 同时包含合法源槽、其他模式槽、不存在 ID 与重复 ID
        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00"),
                slot(2L, ScheduleMode.SCHOOL_DAY, "10:00"),
                slot(9L, ScheduleMode.REST_DAY, "08:00"),
                slot(20L, ScheduleMode.CUSTOM, "08:00", "目标旧槽")
            ),
            steps = listOf(
                step(101L, 1L, 0, 501L),
                step(102L, 2L, 0, 502L),
                step(109L, 9L, 0, 509L),
                step(201L, 20L, 0, 601L)
            )
        )
        val result = ScheduleBulkService(store).copySlots(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                slotIds = listOf(2L, 9L, 999L, 2L)
            )
        )
        assertEquals(1, result.copiedSlots)
        val customSlots = store.slotsOf(ScheduleMode.CUSTOM)
        assertEquals(1, customSlots.size)
        assertEquals("10:00", customSlots.single().startTime)
        assertEquals(listOf(502L), store.stepsOf(customSlots.single().id).map { it.planId })
        assertEquals(1, store.stepsOf(9L).size)
        assertEquals(509L, store.stepsById[109L]?.planId)

        // 全部无效：必须复制前校验失败，绝不能先清空目标
        val emptyCopyStore = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00"),
                slot(20L, ScheduleMode.CUSTOM, "08:00", "目标保留槽")
            ),
            steps = listOf(step(101L, 1L, 0, 501L), step(201L, 20L, 0, 601L))
        )
        val before = emptyCopyStore.snapshot()
        val failure = runCatching {
            ScheduleBulkService(emptyCopyStore).copySlots(
                CopySlotsRequest(
                    sourceMode = ScheduleMode.SCHOOL_DAY,
                    targetMode = ScheduleMode.CUSTOM,
                    slotIds = listOf(999L, 9L),
                    strategy = CopyStrategy.OVERWRITE
                )
            )
        }.exceptionOrNull()
        assertTrue(failure is IllegalArgumentException)
        assertEquals("没有可复制的时间槽", failure?.message)
        assertEquals(before, emptyCopyStore.snapshot())

        // 空数组同样视为无槽可复制
        val emptyIdsFailure = runCatching {
            ScheduleBulkService(emptyCopyStore).copySlots(
                CopySlotsRequest(
                    sourceMode = ScheduleMode.SCHOOL_DAY,
                    targetMode = ScheduleMode.CUSTOM,
                    slotIds = emptyList()
                )
            )
        }.exceptionOrNull()
        assertTrue(emptyIdsFailure is IllegalArgumentException)
        assertEquals("没有可复制的时间槽", emptyIdsFailure?.message)
        assertEquals(before, emptyCopyStore.snapshot())

        // 批量删除同样过滤跨模式 ID
        val deleted = ScheduleBulkService(store).deleteSlots(
            mode = ScheduleMode.SCHOOL_DAY,
            slotIds = listOf(1L, 9L, 999L)
        )
        assertEquals(1, deleted)
        assertTrue(store.slotsById[1L] == null)
        assertTrue(store.slotsById[2L] != null)
        assertEquals(1, store.stepsOf(9L).size)
        assertEquals(1, store.stepsOf(2L).size)
    }

    @Test
    fun `batch delete and clear mode only touch target mode and empty clear is idempotent`() = runBlocking {
        val store = InMemoryBulkStore(
            slots = listOf(
                slot(1L, ScheduleMode.SCHOOL_DAY, "08:00"),
                slot(2L, ScheduleMode.SCHOOL_DAY, "09:00"),
                slot(3L, ScheduleMode.REST_DAY, "08:00"),
                slot(4L, ScheduleMode.CUSTOM, "08:00"),
                slot(5L, ScheduleMode.CUSTOM, "09:00")
            ),
            steps = listOf(
                step(101L, 1L, 0, 501L),
                step(102L, 2L, 0, 502L),
                step(103L, 3L, 0, 503L),
                step(104L, 4L, 0, 504L),
                step(105L, 5L, 0, 505L)
            )
        )
        val service = ScheduleBulkService(store)

        val deleted = service.deleteSlots(
            mode = ScheduleMode.CUSTOM,
            slotIds = listOf(4L, 3L, 999L)
        )
        assertEquals(1, deleted)
        assertNotNull(store.slotsById[5L])
        assertTrue(store.slotsById[4L] == null)
        assertTrue(store.stepsById[104L] == null)
        assertNotNull(store.stepsById[105L])
        // 其他 3 个模式完好
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(listOf(3L), store.slotsOf(ScheduleMode.REST_DAY).map { it.id })
        assertEquals(listOf(503L), store.stepsOf(3L).map { it.planId })

        val clearedCustom = service.clearMode(ScheduleMode.CUSTOM)
        assertEquals(1, clearedCustom)
        assertTrue(store.slotsOf(ScheduleMode.CUSTOM).isEmpty())
        assertTrue(store.stepsById[105L] == null)
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(listOf(3L), store.slotsOf(ScheduleMode.REST_DAY).map { it.id })

        val clearedRest = service.clearMode(ScheduleMode.REST_DAY)
        assertEquals(1, clearedRest)
        assertTrue(store.slotsOf(ScheduleMode.REST_DAY).isEmpty())
        assertTrue(store.stepsById[103L] == null)
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
        assertEquals(2, store.stepsById.values.count { it.slotId == 1L || it.slotId == 2L })

        // 空模式清空幂等安全：首次 0，再次 0
        val snapshotBeforeEmpty = store.snapshot()
        assertEquals(0, service.clearMode(ScheduleMode.LONG_HOLIDAY))
        assertEquals(0, service.clearMode(ScheduleMode.LONG_HOLIDAY))
        assertEquals(snapshotBeforeEmpty, store.snapshot())

        // 其他模式未被误删/未误清空
        assertEquals(listOf(1L, 2L), store.slotsOf(ScheduleMode.SCHOOL_DAY).map { it.id })
    }

    @Test
    fun `normalize slot time key converts single digit hour and trims whitespace`() {
        assertEquals("08:05", normalizeSlotTimeKey("8:05"))
        assertEquals("16:25", normalizeSlotTimeKey(" 16:25 "))
        assertEquals("23:59", normalizeSlotTimeKey("23:59"))
        assertEquals("24:00", normalizeSlotTimeKey("24:00"))
        assertEquals("abc", normalizeSlotTimeKey(" abc "))
    }
}
