package com.xunting.data.model

import com.xunting.data.prefs.AppSettings
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 多孩角色条件显隐（单孩零打扰）与校验/规范化策略测试。
 */
class ChildRolePolicyTest {

    private fun role(id: String, name: String = "角色$id", target: Int = 60) =
        ChildRole(id = id, name = name, colorHex = "#4E8A6E", dailyTargetMinutes = target)

    @Test
    fun `multi role UI only enabled with two or more roles`() {
        val zero = emptyList<ChildRole>()
        val one = listOf(role("r_1", "大宝"))
        val two = listOf(role("r_1", "大宝"), role("r_2", "二宝"))

        assertFalse(ChildRolePolicy.isMultiRoleEnabled(zero))
        assertFalse(ChildRolePolicy.isMultiRoleEnabled(one))
        assertTrue(ChildRolePolicy.isMultiRoleEnabled(two))

        // 删除至 1 个角色重新隐藏多角色 UI
        val afterDelete = two.filterNot { it.id == "r_2" }
        assertFalse(ChildRolePolicy.isMultiRoleEnabled(afterDelete))

        // AppSettings 统一属性与纯函数一致
        assertFalse(AppSettings().isMultiRoleEnabled)
        assertFalse(AppSettings(childRoles = zero).isMultiRoleEnabled)
        assertFalse(AppSettings(childRoles = one).isMultiRoleEnabled)
        assertTrue(AppSettings(childRoles = two).isMultiRoleEnabled)
        assertFalse(AppSettings(childRoles = afterDelete).isMultiRoleEnabled)
    }

    @Test
    fun `preset colors provide six low saturation distinct hex colors`() {
        assertEquals(6, ChildRolePolicy.PRESET_COLORS.size)
        assertEquals(6, ChildRolePolicy.PRESET_COLORS.distinct().size)
        assertTrue(ChildRolePolicy.PRESET_COLORS.all { Regex("^#[0-9A-F]{6}$").matches(it) })
        assertEquals(ChildRolePolicy.PRESET_COLORS[0], ChildRolePolicy.nextPresetColor(0))
        assertEquals(
            ChildRolePolicy.PRESET_COLORS[0],
            ChildRolePolicy.nextPresetColor(ChildRolePolicy.PRESET_COLORS.size)
        )
        assertEquals("#5B7FA6", ChildRolePolicy.normalizeColorHex(" #5b7fa6 ", 0))
        assertEquals(ChildRolePolicy.PRESET_COLORS[2], ChildRolePolicy.normalizeColorHex("bad", 2))
    }

    @Test
    fun `name trim max eight chars and non empty validation`() {
        assertEquals("大宝", ChildRolePolicy.normalizeName("  大宝  "))
        assertEquals("一二三四五六七八", ChildRolePolicy.normalizeName("一二三四五六七八九十"))
        assertEquals(8, ChildRolePolicy.normalizeName("1234567890").length)

        var blankFailed = false
        try {
            ChildRolePolicy.requireValidName("   ")
        } catch (e: IllegalArgumentException) {
            blankFailed = true
        }
        assertTrue(blankFailed)
    }

    @Test
    fun `daily target minutes must stay within 5 to 600`() {
        assertEquals(5, ChildRolePolicy.requireValidDailyTargetMinutes(5))
        assertEquals(600, ChildRolePolicy.requireValidDailyTargetMinutes(600))
        var lowFailed = false
        runCatching { ChildRolePolicy.requireValidDailyTargetMinutes(4) }.onFailure { lowFailed = true }
        var highFailed = false
        runCatching { ChildRolePolicy.requireValidDailyTargetMinutes(601) }.onFailure { highFailed = true }
        assertTrue(lowFailed)
        assertTrue(highFailed)
        assertEquals(60, ChildRolePolicy.sanitizeDailyTargetMinutes(0))
        assertEquals(60, ChildRolePolicy.sanitizeDailyTargetMinutes(-2))
        assertEquals(600, ChildRolePolicy.sanitizeDailyTargetMinutes(999))
    }

    @Test
    fun `new role generates stable unique short id and reuses defaults`() {
        val existing = listOf(role("r_existing", "大宝", 90))
        val saved = ChildRolePolicy.normalizeRoleForSave(
            raw = ChildRole(id = "", name = "  二宝  ", colorHex = "", dailyTargetMinutes = 0),
            existing = existing,
            defaultDailyTargetMinutes = 75
        )
        assertTrue(saved.id.startsWith("r_"))
        assertEquals(10, saved.id.length)
        assertTrue(existing.none { it.id == saved.id })
        assertEquals("二宝", saved.name)
        assertEquals(75, saved.dailyTargetMinutes)
        assertEquals(ChildRolePolicy.PRESET_COLORS[1], saved.colorHex)

        // 整表保存逐条校验并补齐 ID
        val batch = ChildRolePolicy.normalizeRolesForSave(
            listOf(
                ChildRole("", "大宝", "", 0),
                ChildRole("r_2", "二宝", "#8A6DA8", 120)
            ),
            defaultDailyTargetMinutes = 45
        )
        assertEquals(2, batch.size)
        assertTrue(batch[0].id.startsWith("r_"))
        assertEquals(45, batch[0].dailyTargetMinutes)
        assertEquals("r_2", batch[1].id)
        assertEquals("#8A6DA8", batch[1].colorHex)
        assertEquals(120, batch[1].dailyTargetMinutes)
    }

    @Test
    fun `role ids json normalization dedupes drops blanks and falls back to empty array`() {
        assertEquals("[\"r_1\",\"r_2\"]", ChildRolePolicy.normalizeRoleIdsJson("[\" r_1 \",\"\",\"r_2\",\"r_1\"]"))
        assertEquals("[]", ChildRolePolicy.normalizeRoleIdsJson(null))
        assertEquals("[]", ChildRolePolicy.normalizeRoleIdsJson(""))
        assertEquals("[]", ChildRolePolicy.normalizeRoleIdsJson("not-json"))
        assertEquals("[]", ChildRolePolicy.normalizeRoleIdsJson("[]"))
        assertEquals(listOf("r_2"), ChildRolePolicy.parseRoleIds("[\"r_2\",\"r_2\"]"))
        assertEquals(listOf("r_1", "r_2"), ChildRolePolicy.normalizeRoleIds(listOf(" r_1 ", "r_2", "", "r_1")))
    }

    @Test
    fun `roles json round trip and lenient parse`() {
        val roles = listOf(
            ChildRole("r_1", "大宝", "#4E8A6E", 120),
            ChildRole("r_2", "二宝", "#5B7FA6", 90)
        )
        val encoded = ChildRolePolicy.encodeRolesJson(roles)
        assertEquals(roles, ChildRolePolicy.parseRolesJson(encoded))
        assertEquals(emptyList<ChildRole>(), ChildRolePolicy.parseRolesJson(null))
        assertEquals(emptyList<ChildRole>(), ChildRolePolicy.parseRolesJson("[]"))

        // 历史数据字段缺失时宽松回退默认值
        val lenient = ChildRolePolicy.parseRolesJson(
            """[{"id":"r_1","name":" 大宝 "},{"id":"","name":"二宝","colorHex":"oops","dailyTargetMinutes":0}]"""
        )
        assertEquals(2, lenient.size)
        assertEquals("大宝", lenient[0].name)
        assertEquals(ChildRolePolicy.DEFAULT_DAILY_TARGET_MINUTES, lenient[0].dailyTargetMinutes)
        assertEquals(ChildRolePolicy.PRESET_COLORS[0], lenient[0].colorHex)
        assertTrue(lenient[1].id.startsWith("r_"))
        assertEquals(ChildRolePolicy.PRESET_COLORS[1], lenient[1].colorHex)
    }
}
