package com.xunting.data.prefs

import com.xunting.data.db.BackupPreferencesSnapshot
import com.xunting.data.db.ScheduleMode
import com.xunting.domain.schedule.ScheduleModeResolver
import org.junit.Assert.assertEquals
import org.junit.Test

class CustomModeNameTest {

    @Test
    fun `valid custom name is trimmed and preserved`() {
        assertEquals("晨读时间", XuntingPreferences.normalizeCustomModeName("  晨读时间  "))
        assertEquals("自定义", XuntingPreferences.normalizeCustomModeName("自定义"))
    }

    @Test
    fun `custom name longer than eight chars is truncated`() {
        assertEquals("12345678", XuntingPreferences.normalizeCustomModeName("1234567890"))
        assertEquals("晨读时间晨读时间", XuntingPreferences.normalizeCustomModeName("晨读时间晨读时间晨读"))
        assertEquals("abcdefgh", XuntingPreferences.normalizeCustomModeName("  abcdefghij  "))
    }

    @Test
    fun `blank or null custom name falls back to default`() {
        assertEquals("自定义", XuntingPreferences.normalizeCustomModeName(""))
        assertEquals("自定义", XuntingPreferences.normalizeCustomModeName("   \t  "))
        assertEquals("自定义", XuntingPreferences.normalizeCustomModeName(null))
        assertEquals("自定义", AppSettings().customModeName)
        assertEquals("自定义", BackupPreferencesSnapshot().customModeName)
    }

    @Test
    fun `display name resolves custom mode with normalized custom name`() {
        assertEquals("晨读", ScheduleModeResolver.displayName(ScheduleMode.CUSTOM, " 晨读 "))
        assertEquals("自定义", ScheduleModeResolver.displayName(ScheduleMode.CUSTOM, "   "))
        assertEquals("12345678", ScheduleModeResolver.displayName(ScheduleMode.CUSTOM, "1234567890"))
        assertEquals("上学日", ScheduleModeResolver.displayName(ScheduleMode.SCHOOL_DAY, "晨读"))
        assertEquals("休息日", ScheduleModeResolver.displayName(ScheduleMode.REST_DAY, "晨读"))
        assertEquals("长假期", ScheduleModeResolver.displayName(ScheduleMode.LONG_HOLIDAY, "晨读"))
    }
}
