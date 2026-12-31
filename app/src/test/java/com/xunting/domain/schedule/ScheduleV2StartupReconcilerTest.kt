package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 启动期 DataStore「长假接管」幂等对账单元测试。
 */
class ScheduleV2StartupReconcilerTest {

    private class InMemoryReconcileStore(
        var migrated: Boolean = false,
        var legacyLongHoliday: Boolean = false,
        initialSlots: List<ScheduleSlotEntity> = emptyList(),
        initialSteps: List<ScheduleStepEntity> = emptyList()
    ) : ScheduleV2ReconcileStore {
        var writeHolidayModeCalls = 0
        var writeHolidaySlotsCalls = 0
        var markMigratedCalls = 0
        val slots = initialSlots.toMutableList()
        val steps = initialSteps.toMutableList()
        private var nextSlotId = (initialSlots.maxOfOrNull { it.id } ?: 0L) + 1L
        private var nextStepId = (initialSteps.maxOfOrNull { it.id } ?: 0L) + 1L

        override suspend fun isMigrated(): Boolean = migrated
        override suspend fun markMigrated() {
            markMigratedCalls++
            migrated = true
        }
        override suspend fun readLegacyLongHoliday(): Boolean = legacyLongHoliday
        override suspend fun writeHolidayMode(enabled: Boolean) {
            writeHolidayModeCalls++
            legacyLongHoliday = enabled
        }
        override suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity> =
            slots.filter { it.mode == mode }
        override suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity> =
            steps.filter { it.slotId == slotId }.sortedBy { it.orderIndex }

        override suspend fun writeHolidaySlots(bundles: List<IncomingSlotBundle>): ScheduleBatchWriteResult {
            writeHolidaySlotsCalls++
            slots.removeAll { it.mode == ScheduleMode.HOLIDAY }
            var insertedSlots = 0
            var insertedSteps = 0
            bundles.forEach { bundle ->
                val newId = nextSlotId++
                slots += bundle.slot.copy(id = newId, mode = ScheduleMode.HOLIDAY)
                bundle.steps.forEachIndexed { idx, step ->
                    steps += step.copy(id = nextStepId++, slotId = newId, orderIndex = idx)
                    insertedSteps++
                }
                insertedSlots++
            }
            return ScheduleBatchWriteResult(insertedSlots = insertedSlots, insertedSteps = insertedSteps)
        }
    }

    @Test
    fun `legacy long holiday true with empty holiday table triggers anti-mute fallback and merges same-time regular slots`() = runBlocking {
        val store = InMemoryReconcileStore(
            migrated = false,
            legacyLongHoliday = true,
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "平日早听", daysOfWeek = listOf(1, 2, 3, 4, 5)),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "8:00", label = "周末早听", daysOfWeek = listOf(6, 7)),
                ScheduleSlotEntity(id = 3L, mode = ScheduleMode.REGULAR, startTime = "20:00", label = "睡前", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
            ),
            initialSteps = listOf(
                ScheduleStepEntity(id = 10L, slotId = 1L, orderIndex = 0, planId = 100L),
                ScheduleStepEntity(id = 11L, slotId = 2L, orderIndex = 0, planId = 101L),
                ScheduleStepEntity(id = 12L, slotId = 3L, orderIndex = 0, planId = 102L)
            )
        )

        val result = ScheduleV2StartupReconciler.reconcileIfNeeded(store)
        assertFalse(result.alreadyMigrated)
        assertTrue(result.holidayModeEnabled)
        assertEquals(2, result.antiMuteFallbackCopiedSlots)
        assertTrue(store.migrated)
        assertEquals(1, store.writeHolidayModeCalls)
        assertEquals(1, store.writeHolidaySlotsCalls)
        assertEquals(1, store.markMigratedCalls)

        val holidaySlots = store.slots.filter { it.mode == ScheduleMode.HOLIDAY }.sortedBy { it.startTime }
        assertEquals(listOf("08:00", "20:00"), holidaySlots.map { it.startTime })
        assertTrue(holidaySlots.all { it.daysOfWeek == ScheduleDaysOfWeek.ALL_DAYS })
        // 08:00 两条常规时段合并为 1 条假期时段，步骤全部保留不丢失
        val morningSteps = store.getStepsBySlot(holidaySlots[0].id)
        assertEquals(listOf(100L, 101L), morningSteps.map { it.planId })
        assertEquals(listOf(0, 1), morningSteps.map { it.orderIndex })
    }

    @Test
    fun `legacy long holiday true with existing holiday slots keeps them untouched`() = runBlocking {
        val store = InMemoryReconcileStore(
            migrated = false,
            legacyLongHoliday = true,
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "07:00", daysOfWeek = listOf(1, 2, 3, 4, 5)),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.HOLIDAY, startTime = "09:30", label = "已有假期", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
            )
        )

        val result = ScheduleV2StartupReconciler.reconcileIfNeeded(store)
        assertTrue(result.holidayModeEnabled)
        assertEquals(0, result.antiMuteFallbackCopiedSlots)
        assertEquals(0, store.writeHolidaySlotsCalls)
        assertEquals(1, store.slots.count { it.mode == ScheduleMode.HOLIDAY })
        assertEquals("已有假期", store.slots.single { it.mode == ScheduleMode.HOLIDAY }.label)
    }

    @Test
    fun `legacy long holiday false keeps regular active and second run is strictly idempotent`() = runBlocking {
        val store = InMemoryReconcileStore(
            migrated = false,
            legacyLongHoliday = false,
            initialSlots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "07:00", daysOfWeek = listOf(1, 2, 3, 4, 5))
            )
        )

        val first = ScheduleV2StartupReconciler.reconcileIfNeeded(store)
        assertFalse(first.alreadyMigrated)
        assertFalse(first.holidayModeEnabled)
        assertEquals(0, first.antiMuteFallbackCopiedSlots)
        assertEquals(1, store.writeHolidayModeCalls)
        assertEquals(1, store.markMigratedCalls)

        // 二次启动：零写入副作用
        val second = ScheduleV2StartupReconciler.reconcileIfNeeded(store)
        assertTrue(second.alreadyMigrated)
        assertEquals(0, second.antiMuteFallbackCopiedSlots)
        assertEquals(1, store.writeHolidayModeCalls)
        assertEquals(0, store.writeHolidaySlotsCalls)
        assertEquals(1, store.markMigratedCalls)
    }
}
