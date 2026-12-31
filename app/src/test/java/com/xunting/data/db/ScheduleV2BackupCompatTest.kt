package com.xunting.data.db

import com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleMergeConflictPolicy
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * v2 排课（两套课表 + daysOfWeek + scheduleSchemaVersion=2）完整备份与模块化分享兼容性单测。
 */
class ScheduleV2BackupCompatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private class SimpleAppendStore : BackupAppendStore {
        val sources = mutableListOf<CloudSourceEntity>()
        val folders = mutableListOf<FolderEntity>()
        val tracks = mutableListOf<TrackEntity>()
        val plans = mutableListOf<ListeningPlanEntity>()
        val states = mutableMapOf<Long, StrategyStateEntity>()
        val configs = mutableMapOf<ScheduleMode, ModeWeekdayConfigEntity>()
        val slots = mutableListOf<ScheduleSlotEntity>()
        val steps = mutableListOf<ScheduleStepEntity>()
        val snapshots = mutableMapOf<Long, ContinueDailySnapshotEntity>()
        val logs = mutableListOf<PlayLogEntity>()
        private var nextId = 100L

        override suspend fun getAllCloudSources() = sources.toList()
        override suspend fun getAllFolders() = folders.toList()
        override suspend fun getAllTracks() = tracks.toList()
        override suspend fun getAllPlans() = plans.toList()
        override suspend fun getAllSlots() = slots.toList()
        override suspend fun getStepsBySlot(slotId: Long) = steps.filter { it.slotId == slotId }.sortedBy { it.orderIndex }
        override suspend fun getAllPlayLogs() = logs.toList()
        override suspend fun insertCloudSource(entity: CloudSourceEntity): Long = (++nextId).also { sources += entity.copy(id = it) }
        override suspend fun updateCloudSource(entity: CloudSourceEntity) {}
        override suspend fun insertFolder(entity: FolderEntity): Long = (++nextId).also { folders += entity.copy(id = it) }
        override suspend fun insertTrack(entity: TrackEntity): Long = (++nextId).also { tracks += entity.copy(id = it) }
        override suspend fun insertPlan(entity: ListeningPlanEntity): Long = (++nextId).also { plans += entity.copy(id = it) }
        override suspend fun upsertStrategyState(entity: StrategyStateEntity) { states[entity.scheduleItemId] = entity }
        override suspend fun insertIgnoreWeekdayConfigs(rows: List<ModeWeekdayConfigEntity>) {
            rows.forEach { configs.putIfAbsent(it.mode, it) }
        }
        override suspend fun insertSlot(entity: ScheduleSlotEntity): Long = (++nextId).also { slots += entity.copy(id = it) }
        override suspend fun updateSlot(entity: ScheduleSlotEntity) {
            val idx = slots.indexOfFirst { it.id == entity.id }
            if (idx >= 0) slots[idx] = entity
        }
        override suspend fun deleteSlot(slotId: Long) { slots.removeAll { it.id == slotId } }
        override suspend fun insertStep(entity: ScheduleStepEntity): Long = (++nextId).also { steps += entity.copy(id = it) }
        override suspend fun deleteStepsBySlot(slotId: Long) { steps.removeAll { it.slotId == slotId } }
        override suspend fun upsertContinueSnapshot(entity: ContinueDailySnapshotEntity) { snapshots[entity.planId] = entity }
        override suspend fun insertPlayLog(entity: PlayLogEntity): Long = (++nextId).also { logs += entity.copy(id = it) }
    }

    @Test
    fun `legacy v1011 backup and share json auto migrate through unified migrator`() {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "exportedAt": 1766000000000,
              "modules": ["PLANS", "SCHEDULES", "PREFERENCES"],
              "plans": [{"id": 1, "name": "共享计划", "sourceUri": "English"}],
              "slots": [
                {"id": 1, "mode": "SCHOOL_DAY", "startTime": "07:30", "label": "上学", "enabled": true},
                {"id": 2, "mode": "REST_DAY", "startTime": "07:30", "label": "周末", "enabled": true},
                {"id": 3, "mode": "CUSTOM", "startTime": "14:00", "label": "假期备选", "enabled": true}
              ],
              "steps": [
                {"id": 10, "slotId": 1, "orderIndex": 0, "planId": 1},
                {"id": 20, "slotId": 2, "orderIndex": 0, "planId": 1},
                {"id": 30, "slotId": 3, "orderIndex": 0, "planId": 1}
              ],
              "weekdayConfigs": [
                {"mode": "SCHOOL_DAY", "weekdaysMask": 31},
                {"mode": "REST_DAY", "weekdaysMask": 96},
                {"mode": "CUSTOM", "weekdaysMask": 0}
              ],
              "preferences": {"scheduleLongHoliday": true}
            }
        """.trimIndent()

        val parsed = BackupPayloadCodec.parseAndValidatePayload(legacyJson)
        assertTrue(BackupScheduleCompatibility.isLegacySchedule(parsed))

        val normalized = BackupScheduleCompatibility.normalizeToV2(parsed)
        assertTrue(normalized.migratedFromLegacy)
        assertEquals(SCHEDULE_SCHEMA_VERSION_V2, normalized.payload.scheduleSchemaVersion)
        assertEquals(true, normalized.payload.preferences?.holidayModeEnabled)
        assertEquals(true, normalized.payload.preferences?.scheduleLongHoliday)

        val reg = normalized.payload.slots.filter { it.mode == ScheduleMode.REGULAR }
        val hol = normalized.payload.slots.filter { it.mode == ScheduleMode.HOLIDAY }
        assertEquals(2, reg.size)
        assertEquals(listOf(1, 2, 3, 4, 5), reg[0].daysOfWeek)
        assertEquals(listOf(6, 7), reg[1].daysOfWeek)
        assertEquals(1, hol.size)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, hol[0].daysOfWeek)
    }

    @Test
    fun `v2 full backup roundtrip preserves both tables daysOfWeek and holidayModeEnabled`() {
        val v2 = XuntingBackupPayload(
            schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
            scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
            plans = listOf(ListeningPlanEntity(id = 1L, name = "Plan", sourceUri = "English")),
            slots = listOf(
                ScheduleSlotEntity(id = 1L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "一三五", daysOfWeek = listOf(1, 3, 5)),
                ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "二四", daysOfWeek = listOf(2, 4)),
                ScheduleSlotEntity(id = 3L, mode = ScheduleMode.HOLIDAY, startTime = "09:30", label = "假期", daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS)
            ),
            steps = listOf(
                ScheduleStepEntity(id = 10L, slotId = 1L, orderIndex = 0, planId = 1L),
                ScheduleStepEntity(id = 11L, slotId = 2L, orderIndex = 0, planId = 1L),
                ScheduleStepEntity(id = 12L, slotId = 3L, orderIndex = 0, planId = 1L)
            ),
            preferences = BackupPreferencesSnapshot(scheduleLongHoliday = false, holidayModeEnabled = false)
        )

        val encoded = json.encodeToString(v2)
        val decoded = BackupPayloadCodec.parseAndValidatePayload(encoded)
        assertFalse(BackupScheduleCompatibility.isLegacySchedule(decoded))
        assertEquals(SCHEDULE_SCHEMA_VERSION_V2, decoded.scheduleSchemaVersion)

        val merged = BackupMergePlanner.planMerge(decoded, ExistingLibraryState(), localFileExists = { false })
        assertEquals(3, merged.slots.size)
        assertEquals(listOf(1, 3, 5), merged.slots.single { it.label == "一三五" }.daysOfWeek)
        assertEquals(listOf(2, 4), merged.slots.single { it.label == "二四" }.daysOfWeek)
        assertEquals(ScheduleDaysOfWeek.ALL_DAYS, merged.slots.single { it.label == "假期" }.daysOfWeek)
        assertEquals(false, merged.preferences?.holidayModeEnabled)
    }

    @Test
    fun `append merge routes through precise deduction kernel`() = runBlocking {
        val store = SimpleAppendStore()
        store.slots += ScheduleSlotEntity(
            id = 1L,
            mode = ScheduleMode.REGULAR,
            startTime = "08:00",
            label = "本机工作日",
            daysOfWeek = listOf(1, 2, 3, 4, 5)
        )
        store.steps += ScheduleStepEntity(id = 10L, slotId = 1L, orderIndex = 0, planId = 1L)

        val incoming = XuntingBackupPayload(
            schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
            scheduleSchemaVersion = SCHEDULE_SCHEMA_VERSION_V2,
            modules = listOf("PLANS", "SCHEDULES"),
            plans = listOf(ListeningPlanEntity(id = 2L, name = "分享计划", sourceUri = "English")),
            slots = listOf(
                ScheduleSlotEntity(id = 20L, mode = ScheduleMode.REGULAR, startTime = "08:00", label = "分享一三五", daysOfWeek = listOf(1, 3, 5))
            ),
            steps = listOf(ScheduleStepEntity(id = 200L, slotId = 20L, orderIndex = 0, planId = 2L))
        )

        val res = BackupAppendMerger.executeAppend(
            backup = incoming,
            selectedModules = setOf(BackupModule.PLANS, BackupModule.SCHEDULES),
            store = store,
            scheduleConflictPolicy = ScheduleMergeConflictPolicy.REPLACE
        )
        assertEquals(1, res.conflictedSlotCount)
        assertEquals(listOf(2, 4), store.slots.single { it.id == 1L }.daysOfWeek)
        val imported = store.slots.single { it.label == "分享一三五" }
        assertEquals(listOf(1, 3, 5), imported.daysOfWeek)
    }
}
