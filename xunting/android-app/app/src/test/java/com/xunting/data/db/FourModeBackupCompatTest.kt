package com.xunting.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 旧版 3 模式备份 JSON 兼容性测试：
 * 不含 customModeName、无 CUSTOM 星期记录时 100% 无损导入并自动补齐默认值。
 */
class FourModeBackupCompatTest {

    @Test
    fun `legacy three mode backup json imports losslessly and backfills custom mode defaults`() {
        val legacyJson = """
            {
              "schemaVersion": 3,
              "exportedAt": 1765900000000,
              "folders": [
                {"id": 1, "name": "English", "relativePath": "English", "isAlbum": 1, "lastTrackIndex": 2, "lastPositionMs": 45000, "totalPlayCount": 8}
              ],
              "tracks": [
                {"id": 10, "folderId": 1, "title": "01", "fileName": "01.mp3", "localPath": "/sdcard/Xunting/English/01.mp3", "isCached": 1, "durationMs": 120000, "playCount": 4}
              ],
              "plans": [
                {"id": 1, "name": "旧计划", "sourceUri": "English", "playMode": "SLIDING_WINDOW", "windowSize": 3, "stepSize": 1, "cursorIndex": 2, "positionMs": 45000}
              ],
              "slots": [
                {"id": 1, "mode": "SCHOOL_DAY", "startTime": "07:20", "label": "早间熏听", "enabled": true}
              ],
              "steps": [
                {"id": 1, "slotId": 1, "orderIndex": 0, "planId": 1, "stopType": "BY_DURATION", "durationLimitMin": 20, "enabled": true}
              ],
              "weekdayConfigs": [
                {"mode": "SCHOOL_DAY", "weekdaysMask": 31},
                {"mode": "REST_DAY", "weekdaysMask": 96}
              ],
              "preferences": {
                "dailyTargetMinutes": 45,
                "speakerDefaultVolPercent": 65
              }
            }
        """.trimIndent()

        val payload = BackupPayloadCodec.parseAndValidatePayload(legacyJson)
        assertEquals(3, payload.schemaVersion)
        assertEquals("旧计划", payload.plans.single().name)
        assertEquals(2, payload.plans.single().cursorIndex)
        assertEquals(1, payload.slots.size)
        assertEquals(ScheduleMode.SCHOOL_DAY, payload.slots.single().mode)
        assertEquals(1, payload.steps.size)
        assertEquals(2, payload.weekdayConfigs.size)
        // 旧 JSON 无 customModeName 字段，反序列化自动回退默认值
        assertEquals("自定义", payload.preferences?.customModeName)
        assertEquals(45, payload.preferences?.dailyTargetMinutes)
        assertEquals(65, payload.preferences?.speakerDefaultVolPercent)

        val merged = BackupMergePlanner.planMerge(
            backup = payload,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )

        // 原 3 模式数据无损保留
        assertEquals(1, merged.plans.size)
        assertEquals("旧计划", merged.plans.single().name)
        assertEquals(2, merged.plans.single().cursorIndex)
        assertEquals(1, merged.slots.size)
        assertEquals("07:20", merged.slots.single().startTime)
        assertEquals(1, merged.steps.size)
        assertEquals(45, merged.preferences?.dailyTargetMinutes)
        assertEquals("自定义", merged.preferences?.customModeName)

        // 补齐 CUSTOM 空星期，且原有 SCHOOL_DAY / REST_DAY 配置不被覆盖
        val weekdayByMode = merged.weekdayConfigs.associate { it.mode to it.weekdaysMask }
        assertEquals(0b0011111, weekdayByMode[ScheduleMode.SCHOOL_DAY])
        assertEquals(0b1100000, weekdayByMode[ScheduleMode.REST_DAY])
        assertTrue(weekdayByMode.containsKey(ScheduleMode.CUSTOM))
        assertEquals(0, weekdayByMode[ScheduleMode.CUSTOM])
    }

    @Test
    fun `new four mode backup preserves custom mode name and custom weekdays`() {
        val payload = XuntingBackupPayload(
            schemaVersion = 3,
            weekdayConfigs = listOf(
                ModeWeekdayConfigEntity(ScheduleMode.SCHOOL_DAY, 0b0011011),
                ModeWeekdayConfigEntity(ScheduleMode.REST_DAY, 0b1100000),
                ModeWeekdayConfigEntity(ScheduleMode.CUSTOM, 1 shl 2),
                ModeWeekdayConfigEntity(ScheduleMode.LONG_HOLIDAY, 0b1111111)
            ),
            preferences = BackupPreferencesSnapshot(
                customModeName = "  晨读  ",
                dailyTargetMinutes = 30
            )
        )
        val merged = BackupMergePlanner.planMerge(
            backup = payload,
            existing = ExistingLibraryState(),
            localFileExists = { false }
        )
        val weekdayByMode = merged.weekdayConfigs.associate { it.mode to it.weekdaysMask }
        assertEquals(1 shl 2, weekdayByMode[ScheduleMode.CUSTOM])
        assertEquals("晨读", merged.preferences?.customModeName)
        assertEquals(30, merged.preferences?.dailyTargetMinutes)
    }
}
