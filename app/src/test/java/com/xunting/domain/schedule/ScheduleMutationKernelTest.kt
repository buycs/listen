package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test

/**
 * 唯一精准冲突、复制与扣减内核全场景单元测试。
 */
class ScheduleMutationKernelTest {

    private class InMemoryMutationStore(
        initialSlots: List<ScheduleSlotEntity> = emptyList(),
        initialSteps: List<ScheduleStepEntity> = emptyList()
    ) : ScheduleMutationStore {
        val slots = LinkedHashMap<Long, ScheduleSlotEntity>()
        val steps = LinkedHashMap<Long, ScheduleStepEntity>()
        private var nextSlotId = (initialSlots.maxOfOrNull { it.id } ?: 0L) + 1L
        private var nextStepId = (initialSteps.maxOfOrNull { it.id } ?: 0L) + 1L

        init {
            initialSlots.forEach { slots[it.id] = it }
            initialSteps.forEach { steps[it.id] = it }
        }

        override suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity> =
            slots.values.filter { it.mode == mode }

        override suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity> =
            steps.values.filter { it.slotId == slotId }.sortedBy { it.orderIndex }

        override suspend fun insertSlot(slot: ScheduleSlotEntity): Long {
            val id = nextSlotId++
            slots[id] = slot.copy(id = id)
            return id
        }

        override suspend fun updateSlot(slot: ScheduleSlotEntity) {
            slots[slot.id] = slot
        }

        override suspend fun deleteSlot(slotId: Long) {
            slots.remove(slotId)
        }

        override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> {
            return steps.map { step ->
                val id = nextStepId++
                this.steps[id] = step.copy(id = id)
                id
            }
        }

        override suspend fun deleteStepsBySlot(slotId: Long) {
            steps.values.filter { it.slotId == slotId }.map { it.id }.forEach { steps.remove(it) }
        }
    }

    @Test
    fun `disjoint days at same time coexist without conflict`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", daysOfWeek = listOf(1, 3, 5))
            )
        )
        assertNull(
            ScheduleMutationKernel.findConflicts(
                targetMode = ScheduleMode.REGULAR,
                startTime = "8:00",
                daysOfWeek = listOf(2, 4),
                existingSlots = store.getSlotsByMode(ScheduleMode.REGULAR)
            )
        )

        val newId = ScheduleMutationKernel.upsertSlot(
            store = store,
            slotId = 0L,
            targetMode = ScheduleMode.REGULAR,
            startTime = "8:00",
            daysOfWeek = listOf(4, 2),
            label = "周二四"
        )
        assertEquals(2, store.slots.size)
        assertEquals(listOf(2, 4), store.slots[newId]!!.daysOfWeek)
        assertEquals("08:00", store.slots[newId]!!.startTime)
    }

    @Test
    fun `disabled target slot still participates in conflict detection`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(
                    id = 1L,
                    mode = ScheduleMode.REGULAR,
                    startTime = "07:30",
                    label = "已停用",
                    enabled = false,
                    daysOfWeek = listOf(1, 2, 3)
                )
            )
        )

        val conflict = ScheduleMutationKernel.findConflicts(
            targetMode = ScheduleMode.REGULAR,
            startTime = "07:30",
            daysOfWeek = listOf(3, 4),
            existingSlots = store.getSlotsByMode(ScheduleMode.REGULAR)
        )
        assertNotNull(conflict)
        assertEquals(listOf(3), conflict!!.allOverlapDays)
        assertFalse(conflict.overlaps.single().targetEnabled)
    }

    @Test
    fun `single slot edit rejects conflict without deducting other slots`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", daysOfWeek = listOf(1, 2, 3, 4, 5)),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "09:00", daysOfWeek = listOf(3, 6))
            )
        )

        try {
            ScheduleMutationKernel.upsertSlot(
                store = store,
                slotId = 2L,
                targetMode = ScheduleMode.REGULAR,
                startTime = "08:00",
                daysOfWeek = listOf(3, 6),
                label = "撞车编辑"
            )
            fail("单条编辑撞车必须抛异常拦截")
        } catch (e: ScheduleSlotConflictException) {
            assertEquals(listOf(3), e.conflict.allOverlapDays)
        }

        // 原时段绝不被扣减，被编辑时段保持原状
        assertEquals(listOf(1, 2, 3, 4, 5), store.slots[1L]!!.daysOfWeek)
        assertEquals("09:00", store.slots[2L]!!.startTime)
    }

    @Test
    fun `merge SKIP skips overlapping source and records exact overlapDays`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", daysOfWeek = listOf(1, 2, 3))
            )
        )
        val result = ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = ScheduleMode.REGULAR,
            incomingBundles = listOf(
                IncomingSlotBundle(
                    ScheduleSlotEntity(id = 10L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "冲突源", daysOfWeek = listOf(2, 3, 4))
                ),
                IncomingSlotBundle(
                    ScheduleSlotEntity(id = 11L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "不冲突源", daysOfWeek = listOf(6, 7))
                )
            ),
            strategy = ScheduleWriteStrategy.MERGE,
            conflictPolicy = ScheduleMergeConflictPolicy.SKIP
        )

        assertEquals(1, result.skippedSlots)
        assertEquals(1, result.insertedSlots)
        assertEquals(listOf(2, 3), result.conflicts.single().allOverlapDays)
        // 星期原封不动（保留 [6,7]，未改写成每天）
        val inserted = store.slots.values.single { it.label == "不冲突源" }
        assertEquals(listOf(6, 7), inserted.daysOfWeek)
    }

    @Test
    fun `merge REPLACE performs partial deduction keeping non-overlapping days`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "工作日旧", daysOfWeek = listOf(1, 2, 3, 4, 5))
            ),
            initialSteps = listOf(
                ScheduleStepEntity(id = 100L, slotId = 1L, orderIndex = 0, planId = 50L)
            )
        )
        val result = ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = ScheduleMode.REGULAR,
            incomingBundles = listOf(
                IncomingSlotBundle(
                    slot = ScheduleSlotEntity(id = 10L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "一三五新", daysOfWeek = listOf(1, 3, 5)),
                    steps = listOf(ScheduleStepEntity(id = 200L, slotId = 10L, orderIndex = 0, planId = 60L))
                )
            ),
            strategy = ScheduleWriteStrategy.MERGE,
            conflictPolicy = ScheduleMergeConflictPolicy.REPLACE
        )

        assertEquals(1, result.replacedSourceSlots)
        assertEquals(1, result.shrunkExistingSlots)
        assertEquals(0, result.deletedExistingSlots)

        assertEquals(listOf(2, 4), store.slots[1L]!!.daysOfWeek)
        assertEquals(50L, store.getStepsBySlot(1L).single().planId)
        val newSlot = store.slots.values.single { it.label == "一三五新" }
        assertEquals(listOf(1, 3, 5), newSlot.daysOfWeek)
        assertEquals(60L, store.getStepsBySlot(newSlot.id).single().planId)
    }

    @Test
    fun `merge REPLACE deletes existing slot when completely covered`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "旧槽", daysOfWeek = listOf(1, 2, 3, 4, 5))
            ),
            initialSteps = listOf(
                ScheduleStepEntity(id = 100L, slotId = 1L, orderIndex = 0, planId = 50L)
            )
        )
        val result = ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = ScheduleMode.REGULAR,
            incomingBundles = listOf(
                IncomingSlotBundle(
                    slot = ScheduleSlotEntity(id = 10L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "全覆盖新", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS),
                    steps = listOf(ScheduleStepEntity(id = 200L, slotId = 10L, orderIndex = 0, planId = 70L))
                )
            ),
            strategy = ScheduleWriteStrategy.MERGE,
            conflictPolicy = ScheduleMergeConflictPolicy.REPLACE
        )

        assertEquals(0, result.shrunkExistingSlots)
        assertEquals(1, result.deletedExistingSlots)
        assertNull(store.slots[1L])
        assertTrue(store.getStepsBySlot(1L).isEmpty())
        val newSlot = store.slots.values.single()
        assertEquals("全覆盖新", newSlot.label)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, newSlot.daysOfWeek)
    }

    @Test
    fun `merge REPLACE performs one-to-many cross-slot deduction accurately`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "一二", daysOfWeek = listOf(1, 2)),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "四五", daysOfWeek = listOf(4, 5))
            )
        )
        val result = ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = ScheduleMode.REGULAR,
            incomingBundles = listOf(
                IncomingSlotBundle(
                    slot = ScheduleSlotEntity(id = 10L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "二三四", daysOfWeek = listOf(2, 3, 4))
                )
            ),
            strategy = ScheduleWriteStrategy.MERGE,
            conflictPolicy = ScheduleMergeConflictPolicy.REPLACE
        )

        assertEquals(2, result.shrunkExistingSlots)
        assertEquals(0, result.deletedExistingSlots)
        assertEquals(1, result.replacedSourceSlots)
        assertEquals(listOf(1), store.slots[1L]!!.daysOfWeek)
        assertEquals(listOf(5), store.slots[2L]!!.daysOfWeek)
        val inserted = store.slots.values.single { it.label == "二三四" }
        assertEquals(listOf(2, 3, 4), inserted.daysOfWeek)
    }

    @Test
    fun `OVERWRITE_TARGET clears target table and preserves incoming daysOfWeek verbatim`() = runBlocking {
        val store = InMemoryMutationStore(
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "07:00", label = "旧1", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.HOLIDAY, startTime = "09:00", label = "假期不受影响", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
            )
        )
        val result = ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = ScheduleMode.REGULAR,
            incomingBundles = listOf(
                IncomingSlotBundle(
                    ScheduleSlotEntity(id = 20L, mode = ScheduleMode.HOLIDAY, startTime = "18:30", label = "新周末", daysOfWeek = listOf(6, 7))
                )
            ),
            strategy = ScheduleWriteStrategy.OVERWRITE_TARGET
        )

        assertEquals(1, result.deletedExistingSlots)
        assertEquals(1, result.insertedSlots)
        val reg = store.getSlotsByMode(ScheduleMode.REGULAR)
        assertEquals(1, reg.size)
        assertEquals("18:30", reg[0].startTime)
        assertEquals(listOf(6, 7), reg[0].daysOfWeek)
        assertEquals(1, store.getSlotsByMode(ScheduleMode.HOLIDAY).size)
    }
}
