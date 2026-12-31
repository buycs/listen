package com.xunting.remote

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.IncomingSlotBundle
import com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2
import com.xunting.domain.schedule.ScheduleBatchWriteResult
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleMergeConflictPolicy
import com.xunting.domain.schedule.ScheduleMutationKernel
import com.xunting.domain.schedule.ScheduleMutationStore
import com.xunting.domain.schedule.ScheduleTable
import com.xunting.domain.schedule.ScheduleWriteStrategy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 排课 v2 远控协议与跨版本防脏写护栏单测。
 */
class ScheduleV2RemoteProtocolTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class FakeV2Port : ScheduleV2RemotePort {
        var holidayMode = false
        var alarmRecalcCount = 0
        var mutationCount = 0
        val slots = LinkedHashMap<Long, ScheduleSlotEntity>()
        val steps = LinkedHashMap<Long, ScheduleStepEntity>()
        private var nextSlotId = 1L
        private var nextStepId = 1L

        private val mutationStore = object : ScheduleMutationStore {
            override suspend fun getSlotsByMode(mode: ScheduleMode) = slots.values.filter { it.mode == mode }
            override suspend fun getStepsBySlot(slotId: Long) = steps.values.filter { it.slotId == slotId }.sortedBy { it.orderIndex }
            override suspend fun insertSlot(slot: ScheduleSlotEntity): Long = (nextSlotId++).also { slots[it] = slot.copy(id = it) }
            override suspend fun updateSlot(slot: ScheduleSlotEntity) { slots[slot.id] = slot }
            override suspend fun deleteSlot(slotId: Long) { slots.remove(slotId) }
            override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> =
                steps.map { s -> (nextStepId++).also { this@FakeV2Port.steps[it] = s.copy(id = it) } }
            override suspend fun deleteStepsBySlot(slotId: Long) {
                steps.values.filter { it.slotId == slotId }.map { it.id }.forEach { steps.remove(it) }
            }
        }

        fun seedSlot(slot: ScheduleSlotEntity): Long {
            val id = if (slot.id > 0L) slot.id else nextSlotId++
            if (id >= nextSlotId) nextSlotId = id + 1L
            slots[id] = slot.copy(id = id)
            return id
        }

        override suspend fun setHolidayMode(enabled: Boolean) {
            mutationCount++
            holidayMode = enabled
        }

        override suspend fun getSlotById(slotId: Long): ScheduleSlotEntity? = slots[slotId]

        override suspend fun upsertSlot(
            slotId: Long,
            table: ScheduleTable,
            startTime: String,
            daysOfWeek: List<Int>,
            label: String,
            enabled: Boolean,
            speakerVolOverride: Int?,
            headsetVolOverride: Int?
        ): Long {
            val id = ScheduleMutationKernel.upsertSlot(
                store = mutationStore,
                slotId = slotId,
                targetMode = table.toScheduleMode(),
                startTime = startTime,
                daysOfWeek = daysOfWeek,
                label = label,
                enabled = enabled,
                speakerVolOverride = speakerVolOverride,
                headsetVolOverride = headsetVolOverride
            )
            mutationCount++
            return id
        }

        override suspend fun copyTable(
            sourceTable: ScheduleTable,
            targetTable: ScheduleTable,
            slotIds: List<Long>?,
            strategy: ScheduleWriteStrategy,
            conflictPolicy: ScheduleMergeConflictPolicy
        ): ScheduleBatchWriteResult {
            val src = mutationStore.getSlotsByMode(sourceTable.toScheduleMode())
            val selected = if (slotIds == null) src else src.filter { it.id in slotIds.toSet() }
            val bundles = selected.map { IncomingSlotBundle(it, mutationStore.getStepsBySlot(it.id)) }
            return writeSlots(targetTable, bundles, strategy, conflictPolicy)
        }

        override suspend fun writeSlots(
            targetTable: ScheduleTable,
            bundles: List<IncomingSlotBundle>,
            strategy: ScheduleWriteStrategy,
            conflictPolicy: ScheduleMergeConflictPolicy
        ): ScheduleBatchWriteResult {
            val res = ScheduleMutationKernel.writeSlots(
                store = mutationStore,
                targetMode = targetTable.toScheduleMode(),
                incomingBundles = bundles,
                strategy = strategy,
                conflictPolicy = conflictPolicy
            )
            mutationCount++
            return res
        }

        override suspend fun deleteSlots(table: ScheduleTable, slotIds: List<Long>): Int {
            val matched = slots.values.filter { it.mode == table.toScheduleMode() && it.id in slotIds.toSet() }
            matched.forEach { slots.remove(it.id) }
            mutationCount++
            return matched.size
        }

        override suspend fun clearTable(table: ScheduleTable): Int {
            val matched = slots.values.filter { it.mode == table.toScheduleMode() }
            matched.forEach { slots.remove(it.id) }
            mutationCount++
            return matched.size
        }

        override suspend fun onScheduleChanged(
            recalculateAlarm: Boolean,
            precacheSlotIds: List<Long>,
            backupReason: String?
        ) {
            if (recalculateAlarm) alarmRecalcCount++
        }
    }

    @Test
    fun `telemetry and schedule state serialize v2 schema fields and daysOfWeek`() {
        val status = StatusSnapshot(
            ts = 1000L,
            playing = false,
            volume = VolumeDto(50, "PHONE_SPEAKER", "", true),
            health = HealthTelemetryDto(90, false, 30.0, 10.0, 32.0, true, false),
            settings = SettingsSummaryDto(45, 50, 45, 10, true, false, "/sdcard/Xunting"),
            isHolidayMode = true,
            activeScheduleTable = "HOLIDAY"
        )
        val statusJson = json.parseToJsonElement(json.encodeToString(status)).jsonObject
        assertEquals(2, statusJson["scheduleSchemaVersion"]?.jsonPrimitive?.intOrNull)
        assertEquals(true, statusJson["isHolidayMode"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("HOLIDAY", statusJson["activeScheduleTable"]?.jsonPrimitive?.content)

        val state = ScheduleStateDto(
            control = ScheduleControlDto(isLongHoliday = true),
            slots = listOf(
                ScheduleSlotDto(id = 1L, mode = "HOLIDAY", startTime = "09:00", daysOfWeek = listOf(1, 2, 3, 4, 5, 6, 7))
            )
        )
        val stateJson = json.parseToJsonElement(json.encodeToString(state)).jsonObject
        assertEquals(2, stateJson["scheduleSchemaVersion"]?.jsonPrimitive?.intOrNull)
        assertEquals(true, stateJson["isHolidayMode"]?.jsonPrimitive?.booleanOrNull)
        assertEquals("HOLIDAY", stateJson["activeScheduleTable"]?.jsonPrimitive?.content)
        assertEquals(
            listOf(1, 2, 3, 4, 5, 6, 7),
            stateJson["slots"]!!.jsonArray[0].jsonObject["daysOfWeek"]!!.jsonArray.map { it.jsonPrimitive.intOrNull }
        )
    }

    @Test
    fun `version guard blocks missing or v1 schedule writes without touching db and allows non-schedule commands`() {
        val legacyWrites = listOf(
            RemoteCommandRequest(reqId = "1", action = "UPSERT_SLOT"),
            RemoteCommandRequest(reqId = "2", action = "COPY_MODE", scheduleSchemaVersion = 1),
            RemoteCommandRequest(reqId = "3", action = "SET_LONG_HOLIDAY", payload = json.parseToJsonElement("""{"enabled":true}""").jsonObject),
            RemoteCommandRequest(reqId = "4", action = "SET_WEEKDAYS", scheduleSchemaVersion = 2),
            RemoteCommandRequest(reqId = "5", action = "DELETE_SLOT", scheduleSchemaVersion = 1),
            RemoteCommandRequest(reqId = "6", action = "CLEAR_MODE")
        )
        legacyWrites.forEach { req ->
            val blocked = ScheduleRemoteVersionGuard.check(req)
            assertNotNull("应拦截旧版写命令: ${req.action}", blocked)
            assertFalse(blocked!!.ok)
            assertEquals(ScheduleRemoteErrorCodes.SCHEDULE_SCHEMA_MISMATCH, blocked.errorCode)
            assertTrue(blocked.error!!.contains("版本不一致"))
        }

        // payload 内携带 scheduleSchemaVersion = 2 同样放行
        val payloadVersioned = RemoteCommandRequest(
            reqId = "ok-1",
            action = "UPSERT_SLOT",
            payload = json.parseToJsonElement("""{"scheduleSchemaVersion":2}""").jsonObject
        )
        assertNull(ScheduleRemoteVersionGuard.check(payloadVersioned))

        // 非排课命令无版本号 100% 放行
        val nonSchedule = listOf(
            "GET_STATUS", "GET_SCHEDULE_STATE", "PLAY_TRACK", "PAUSE_RESUME",
            "NEXT_TRACK", "PREV_TRACK", "SET_VOLUME", "SET_SPEED", "SET_AB_LOOP",
            "SET_SCHEDULE_PAUSED", "GET_STATS", "LIST_LOCAL_DIR"
        )
        nonSchedule.forEach { action ->
            assertNull(
                "非排课命令不得被拦截: $action",
                ScheduleRemoteVersionGuard.check(RemoteCommandRequest(reqId = action, action = action))
            )
        }
    }

    @Test
    fun `UPSERT_SLOT returns structured SCHEDULE_SLOT_CONFLICT with exact overlapDays including disabled slot`() = runBlocking {
        val port = FakeV2Port()
        port.seedSlot(
            ScheduleSlotEntity(
                id = 1L,
                mode = ScheduleMode.REGULAR,
                startTime = "08:30",
                label = "已停用早听",
                enabled = false,
                daysOfWeek = listOf(2, 4, 6)
            )
        )
        val dispatcher = ScheduleV2RemoteDispatcher(port)

        // 撞车（包含已停用时段）
        val conflictResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "c1",
                action = "UPSERT_SLOT",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement(
                    """{"mode":"REGULAR","startTime":"8:30","label":"新早听","daysOfWeek":[1,2,4]}"""
                ).jsonObject
            )
        )
        assertFalse(conflictResp.ok)
        assertEquals(ScheduleRemoteErrorCodes.SCHEDULE_SLOT_CONFLICT, conflictResp.errorCode)
        assertTrue(conflictResp.error!!.contains("08:30"))
        assertTrue(conflictResp.error!!.contains("二"))
        assertTrue(conflictResp.error!!.contains("四"))
        val overlapDays = conflictResp.data!!.jsonObject["overlapDays"]!!.jsonArray.map { it.jsonPrimitive.intOrNull }
        assertEquals(listOf(2, 4), overlapDays)
        assertEquals(0, port.mutationCount)
        assertEquals(0, port.alarmRecalcCount)

        // 空 daysOfWeek 拦截
        val emptyResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "c2",
                action = "UPSERT_SLOT",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement(
                    """{"mode":"REGULAR","startTime":"08:30","daysOfWeek":[]}"""
                ).jsonObject
            )
        )
        assertFalse(emptyResp.ok)
        assertTrue(emptyResp.error!!.contains("至少选择一天"))
    }

    @Test
    fun `COPY_SCHEDULE_SLOTS performs precise deduction and returns full counters`() = runBlocking {
        val port = FakeV2Port()
        port.seedSlot(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "常规工作日", daysOfWeek = listOf(1, 2, 3, 4, 5))
        )
        port.seedSlot(
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.HOLIDAY, startTime = "08:00", label = "假期一三五", daysOfWeek = listOf(1, 3, 5))
        )
        val dispatcher = ScheduleV2RemoteDispatcher(port)

        val resp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "cp1",
                action = "COPY_SCHEDULE_SLOTS",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement(
                    """{"sourceTable":"HOLIDAY","targetTable":"REGULAR","slotIds":[2],"strategy":"MERGE","conflictPolicy":"REPLACE"}"""
                ).jsonObject
            )
        )
        assertTrue(resp.ok)
        val data = resp.data!!.jsonObject
        assertEquals(1, data["written"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, data["skipped"]?.jsonPrimitive?.intOrNull)
        assertEquals(1, data["shrunkExistingSlots"]?.jsonPrimitive?.intOrNull)
        assertEquals(0, data["deletedExistingSlots"]?.jsonPrimitive?.intOrNull)
        assertEquals(listOf(2, 4), port.slots[1L]!!.daysOfWeek)
        assertEquals(1, port.alarmRecalcCount)
    }

    @Test
    fun `SET_HOLIDAY_MODE template batch delete and clear table recalculate alarm`() = runBlocking {
        val port = FakeV2Port()
        val dispatcher = ScheduleV2RemoteDispatcher(port)

        val toggleResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "h1",
                action = "SET_HOLIDAY_MODE",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement("""{"isHolidayMode":true}""").jsonObject
            )
        )
        assertTrue(toggleResp.ok)
        assertTrue(port.holidayMode)
        assertEquals("HOLIDAY", toggleResp.data!!.jsonObject["activeScheduleTable"]?.jsonPrimitive?.content)

        val tplResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "t1",
                action = "APPLY_SCHEDULE_TEMPLATE",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement("""{"table":"HOLIDAY"}""").jsonObject
            )
        )
        assertTrue(tplResp.ok)
        assertTrue(port.slots.values.all { it.mode == ScheduleMode.HOLIDAY && it.daysOfWeek == ScheduleDaysOfWeek.ALL_DAYS })

        val firstId = port.slots.keys.first()
        val delResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "d1",
                action = "BATCH_DELETE_SLOTS",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement("""{"table":"HOLIDAY","slotIds":[$firstId]}""").jsonObject
            )
        )
        assertTrue(delResp.ok)
        assertEquals(1, delResp.data!!.jsonObject["deletedSlots"]?.jsonPrimitive?.intOrNull)

        val clearResp = dispatcher.dispatch(
            RemoteCommandRequest(
                reqId = "cl1",
                action = "CLEAR_SCHEDULE_TABLE",
                scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
                payload = json.parseToJsonElement("""{"table":"HOLIDAY"}""").jsonObject
            )
        )
        assertTrue(clearResp.ok)
        assertTrue(port.slots.isEmpty())
        assertEquals(4, port.alarmRecalcCount)
    }
}
