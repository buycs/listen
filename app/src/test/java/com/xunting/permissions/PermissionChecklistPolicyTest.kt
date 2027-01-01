package com.xunting.permissions

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 权限体检分 API 策略测试（纯 JVM）：
 * - 本地音频存储权限：Android 11+（API 30+）必须授予所有文件访问（MANAGE_EXTERNAL_STORAGE），
 *   仅 READ_MEDIA_AUDIO 或传统存储权限不得通过；Android 10 及以下按 READ_EXTERNAL_STORAGE 判定；
 * - 通知权限与电池优化按开关状态判定；
 * - 精确闹钟 Android 12+ 才检测，低版本视为已满足；
 * - 首启关键项缺失计数与设置入口摘要文案。
 */
class PermissionChecklistPolicyTest {

    private fun snapshot(
        sdkInt: Int = 34,
        allFiles: Boolean = false,
        mediaAudio: Boolean = false,
        legacyStorage: Boolean = false,
        notifications: Boolean = true,
        battery: Boolean = true,
        exactAlarm: Boolean = true
    ) = PermissionSnapshot(
        sdkInt = sdkInt,
        hasAllFilesAccess = allFiles,
        hasReadMediaAudio = mediaAudio,
        hasLegacyStoragePermission = legacyStorage,
        notificationsEnabled = notifications,
        ignoringBatteryOptimizations = battery,
        canScheduleExactAlarms = exactAlarm
    )

    private fun item(items: List<PermissionChecklistItem>, id: PermissionItemId): PermissionChecklistItem =
        items.first { it.id == id }

    @Test
    fun `evaluates four checklist items in stable order with expected ids and titles`() {
        val items = PermissionChecklistPolicy.evaluate(snapshot())
        assertEquals(
            listOf(
                PermissionItemId.STORAGE,
                PermissionItemId.NOTIFICATIONS,
                PermissionItemId.BATTERY_OPTIMIZATION,
                PermissionItemId.EXACT_ALARM
            ),
            items.map { it.id }
        )
        assertEquals("本地音频存储权限", item(items, PermissionItemId.STORAGE).title)
        assertEquals("通知权限", item(items, PermissionItemId.NOTIFICATIONS).title)
        assertEquals("电池优化白名单", item(items, PermissionItemId.BATTERY_OPTIMIZATION).title)
        assertEquals("精确闹钟权限", item(items, PermissionItemId.EXACT_ALARM).title)
        assertEquals("去授权", item(items, PermissionItemId.STORAGE).actionLabel)
        assertEquals("去开启", item(items, PermissionItemId.NOTIFICATIONS).actionLabel)
        assertEquals("去豁免", item(items, PermissionItemId.BATTERY_OPTIMIZATION).actionLabel)
        // 电池优化行带一行极简品牌自启动 / 后台锁定引导
        assertTrue(item(items, PermissionItemId.BATTERY_OPTIMIZATION).desc.contains("自启动"))
        assertTrue(item(items, PermissionItemId.BATTERY_OPTIMIZATION).desc.contains("后台锁定"))
    }

    @Test
    fun `android 11 plus storage strictly requires all files access even with media audio permission`() {
        listOf(30, 31, 32, 33, 34).forEach { sdk ->
            // 两者皆无：未通过
            assertFalse(
                "API $sdk 无所有文件访问权限必须未通过",
                item(PermissionChecklistPolicy.evaluate(snapshot(sdkInt = sdk)), PermissionItemId.STORAGE).passed
            )
            // 仅 READ_MEDIA_AUDIO 不再能绕过所有文件访问权限
            assertFalse(
                "API $sdk 仅媒体音频权限不得通过本地文件权限体检",
                item(
                    PermissionChecklistPolicy.evaluate(snapshot(sdkInt = sdk, mediaAudio = true)),
                    PermissionItemId.STORAGE
                ).passed
            )
            // 所有文件访问：通过
            assertTrue(
                "API $sdk 所有文件访问必须通过",
                item(
                    PermissionChecklistPolicy.evaluate(snapshot(sdkInt = sdk, allFiles = true)),
                    PermissionItemId.STORAGE
                ).passed
            )
        }
        val desc = item(PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 33)), PermissionItemId.STORAGE).desc
        assertTrue(desc.contains("所有文件访问权限"))
        assertTrue(desc.contains("所有文件访问权限"))
        assertTrue(!desc.contains("MANAGE_EXTERNAL_STORAGE"))
    }

    @Test
    fun `android 11 to 12 storage requires all files access and ignores media audio and legacy flags`() {
        listOf(30, 31, 32).forEach { sdk ->
            // 仅媒体音频 / 传统存储权限标记为 true，但所有文件访问未授权：不通过
            assertFalse(
                "API $sdk 应以所有文件访问为准",
                item(
                    PermissionChecklistPolicy.evaluate(
                        snapshot(sdkInt = sdk, allFiles = false, mediaAudio = true, legacyStorage = true)
                    ),
                    PermissionItemId.STORAGE
                ).passed
            )
            assertTrue(
                item(
                    PermissionChecklistPolicy.evaluate(snapshot(sdkInt = sdk, allFiles = true)),
                    PermissionItemId.STORAGE
                ).passed
            )
        }
        val desc = item(PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 31)), PermissionItemId.STORAGE).desc
        assertTrue(desc.contains("所有文件访问权限"))
    }

    @Test
    fun `android 10 and below storage uses legacy storage permission`() {
        listOf(26, 28, 29).forEach { sdk ->
            assertFalse(
                item(
                    PermissionChecklistPolicy.evaluate(
                        snapshot(sdkInt = sdk, allFiles = true, legacyStorage = false)
                    ),
                    PermissionItemId.STORAGE
                ).passed
            )
            assertTrue(
                item(
                    PermissionChecklistPolicy.evaluate(
                        snapshot(sdkInt = sdk, allFiles = false, legacyStorage = true)
                    ),
                    PermissionItemId.STORAGE
                ).passed
            )
        }
        val desc = item(PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 29)), PermissionItemId.STORAGE).desc
        assertTrue(desc.contains("存储权限"))
    }

    @Test
    fun `notifications and battery follow their flags on every api level`() {
        val items = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 34, notifications = false, battery = false)
        )
        assertFalse(item(items, PermissionItemId.NOTIFICATIONS).passed)
        assertFalse(item(items, PermissionItemId.BATTERY_OPTIMIZATION).passed)
        // Android 13+ 通知说明提示需要 POST_NOTIFICATIONS 对应的系统授权
        assertTrue(item(items, PermissionItemId.NOTIFICATIONS).desc.contains("Android 13+"))
        val legacyItems = PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 32))
        assertFalse(item(legacyItems, PermissionItemId.NOTIFICATIONS).desc.contains("Android 13+"))
    }

    @Test
    fun `exact alarm is only checked on android 12 plus and treated as passed on older versions`() {
        // Android 12+：跟随真实开关
        assertFalse(
            item(
                PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 31, exactAlarm = false)),
                PermissionItemId.EXACT_ALARM
            ).passed
        )
        assertTrue(
            item(
                PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 31, exactAlarm = true)),
                PermissionItemId.EXACT_ALARM
            ).passed
        )
        // Android 11 及以下：不需要精确闹钟权限，恒通过
        listOf(26, 29, 30).forEach { sdk ->
            assertTrue(
                "API $sdk 不应要求精确闹钟权限",
                item(
                    PermissionChecklistPolicy.evaluate(snapshot(sdkInt = sdk, exactAlarm = false)),
                    PermissionItemId.EXACT_ALARM
                ).passed
            )
        }
        assertTrue(
            item(PermissionChecklistPolicy.evaluate(snapshot(sdkInt = 31)), PermissionItemId.EXACT_ALARM)
                .desc.contains("Android 12+")
        )
    }

    @Test
    fun `missing count and summary text drive first-run wizard and settings entry`() {
        val allReady = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 33, allFiles = true, notifications = true, battery = true, exactAlarm = true)
        )
        assertEquals(0, PermissionChecklistPolicy.missingRequiredCount(allReady))
        assertEquals("已就绪", PermissionChecklistPolicy.summaryText(allReady))
        assertTrue(PermissionChecklistPolicy.missingItems(allReady).isEmpty())

        val twoMissing = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 33, mediaAudio = true, allFiles = false, notifications = true, battery = false, exactAlarm = true)
        )
        assertEquals(2, PermissionChecklistPolicy.missingRequiredCount(twoMissing))
        assertEquals("2 项待开启", PermissionChecklistPolicy.summaryText(twoMissing))
        assertEquals(
            listOf(PermissionItemId.STORAGE, PermissionItemId.BATTERY_OPTIMIZATION),
            PermissionChecklistPolicy.missingItems(twoMissing).map { it.id }
        )

        val allMissing = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 33, notifications = false, battery = false, exactAlarm = false)
        )
        assertEquals(4, PermissionChecklistPolicy.missingRequiredCount(allMissing))
        assertEquals("4 项待开启", PermissionChecklistPolicy.summaryText(allMissing))
    }

    @Test
    fun `optional auto start guide does not block wizard completion`() {
        val guide = PermissionChecklistPolicy.optionalAutoStartGuide()
        assertEquals("自启动与后台", guide.title)
        assertEquals("可选", guide.badgeLabel)
        assertFalse(guide.blocksCompletion)

        val allReady = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 34, allFiles = true, notifications = true, battery = true, exactAlarm = true)
        )
        assertTrue(PermissionChecklistPolicy.isWizardCompletionReady(allReady))
        assertTrue(PermissionChecklistPolicy.isWizardCompletionReady(allReady, listOf(guide)))

        val missingOne = PermissionChecklistPolicy.evaluate(
            snapshot(sdkInt = 34, allFiles = true, notifications = false, battery = true, exactAlarm = true)
        )
        assertFalse(PermissionChecklistPolicy.isWizardCompletionReady(missingOne))
    }
}
