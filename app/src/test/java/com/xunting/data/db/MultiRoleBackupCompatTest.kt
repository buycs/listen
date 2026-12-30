package com.xunting.data.db

import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多孩角色新旧版本备份 JSON 无损兼容测试：
 * - 旧版备份无 childRolesJson 与 roleIdsJson 字段 -> 自动回退 "[]"，不报错、不丢失旧数据；
 * - 新版备份完整导出/还原多角色配置与 schedule_steps / play_logs 的 roleIdsJson。
 */
class MultiRoleBackupCompatTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `legacy backup without role fields falls back to empty arrays losslessly`() {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "exportedAt": 1765900000000,
              "folders": [
                {"id": 1, "name": "English", "relativePath": "English", "isAlbum": 1, "lastTrackIndex": 1, "lastPositionMs": 12000, "totalPlayCount": 2}
              ],
              "tracks": [
                {"id": 10, "folderId": 1, "title": "01", "fileName": "01.mp3", "localPath": "/sdcard/Xunting/English/01.mp3", "isCached": 1, "durationMs": 120000, "playCount": 2}
              ],
              "plans": [
                {"id": 1, "name": "旧计划", "sourceUri": "English", "playMode": "ALL", "cursorIndex": 1}
              ],
              "slots": [
                {"id": 1, "mode": "SCHOOL_DAY", "startTime": "07:20", "label": "早间熏听", "enabled": true}
              ],
              "steps": [
                {"id": 1, "slotId": 1, "orderIndex": 0, "planId": 1, "stopType": "BY_DURATION", "durationLimitMin": 20, "enabled": true}
              ],
              "playLogs": [
                {"id": 100, "trackId": 10, "rootFolderName": "English", "playedAt": 1765900000000, "effectiveDurationSec": 900, "speedUsed": 1.0, "endedAt": 1765900000000, "completed": 1}
              ],
              "preferences": {
                "dailyTargetMinutes": 45,
                "customModeName": "晨读"
              }
            }
        """.trimIndent()

        val payload = BackupPayloadCodec.parseAndValidatePayload(legacyJson)
        assertEquals(3, payload.schemaVersion)
        assertEquals("[]", payload.steps.single().roleIdsJson)
        assertEquals("[]", payload.playLogs.single().roleIdsJson)
        assertEquals("[]", payload.preferences?.childRolesJson)
        assertTrue(ChildRolePolicy.parseRolesJson(payload.preferences?.childRolesJson).isEmpty())

        val merged = BackupMergePlanner.planMerge(
            backup = payload,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )
        // 旧数据完整保留且角色标签回退 []
        assertEquals(1, merged.plans.size)
        assertEquals(1, merged.slots.size)
        assertEquals(1, merged.steps.size)
        assertEquals("[]", merged.steps.single().roleIdsJson)
        assertEquals(1, merged.playLogs.size)
        assertEquals(900, merged.playLogs.single().effectiveDurationSec)
        assertEquals("[]", merged.playLogs.single().roleIdsJson)
        assertEquals(45, merged.preferences?.dailyTargetMinutes)
        assertEquals("晨读", merged.preferences?.customModeName)
        assertEquals("[]", merged.preferences?.childRolesJson)
        assertTrue(ChildRolePolicy.parseRolesJson(merged.preferences?.childRolesJson).isEmpty())
    }

    @Test
    fun `new backup round trips child roles and schedule step play log role tags`() {
        val roles = listOf(
            ChildRole(id = "r_1", name = "大宝", colorHex = "#4E8A6E", dailyTargetMinutes = 120),
            ChildRole(id = "r_2", name = "二宝", colorHex = "#5B7FA6", dailyTargetMinutes = 90)
        )
        val payload = XuntingBackupPayload(
            schemaVersion = 3,
            plans = listOf(
                ListeningPlanEntity(id = 1, name = "共享计划", sourceUri = "English")
            ),
            slots = listOf(
                ScheduleSlotEntity(id = 1, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:20", label = "早间")
            ),
            steps = listOf(
                ScheduleStepEntity(
                    id = 1,
                    slotId = 1,
                    orderIndex = 0,
                    planId = 1,
                    stopType = StepStopType.BY_DURATION,
                    durationLimitMin = 20,
                    roleIdsJson = """["r_1","r_2"]"""
                )
            ),
            playLogs = listOf(
                PlayLogEntity(
                    id = 100,
                    trackId = 10,
                    rootFolderName = "English",
                    playedAt = 1765900000000,
                    effectiveDurationSec = 900,
                    completed = 1,
                    roleIdsJson = """["r_2"]"""
                ),
                PlayLogEntity(
                    id = 101,
                    trackId = 11,
                    rootFolderName = "English",
                    playedAt = 1765900600000,
                    effectiveDurationSec = 300,
                    completed = 1,
                    roleIdsJson = "[]"
                )
            ),
            preferences = BackupPreferencesSnapshot(
                dailyTargetMinutes = 60,
                customModeName = "晨读",
                childRolesJson = ChildRolePolicy.encodeRolesJson(roles)
            )
        )

        val rawJson = json.encodeToString(payload)
        val parsed = BackupPayloadCodec.parseAndValidatePayload(rawJson)
        assertEquals("""["r_1","r_2"]""", parsed.steps.single().roleIdsJson)
        assertEquals(listOf("""["r_2"]""", "[]"), parsed.playLogs.map { it.roleIdsJson })

        val restoredRoles = ChildRolePolicy.parseRolesJson(parsed.preferences?.childRolesJson)
        assertEquals(roles, restoredRoles)

        val merged = BackupMergePlanner.planMerge(
            backup = parsed,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )
        assertEquals(1, merged.steps.size)
        assertEquals("""["r_1","r_2"]""", merged.steps.single().roleIdsJson)
        assertEquals(setOf("""["r_2"]""", "[]"), merged.playLogs.map { it.roleIdsJson }.toSet())
        assertEquals(roles, ChildRolePolicy.parseRolesJson(merged.preferences?.childRolesJson))
        assertEquals(roles, ChildRolePolicy.parseRolesJson(merged.preferences?.childRolesJson))
    }

    @Test
    fun `backup preferences snapshot defaults child roles json to empty array`() {
        assertEquals("[]", BackupPreferencesSnapshot().childRolesJson)
        val snapshot = BackupPreferencesSnapshot(childRolesJson = "not-json")
        assertTrue(ChildRolePolicy.parseRolesJson(snapshot.childRolesJson).isEmpty())
    }
}
