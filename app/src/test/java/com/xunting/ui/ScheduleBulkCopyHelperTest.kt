package com.xunting.ui

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyStrategy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ScheduleBulkCopyHelperTest {

    private fun slot(
        id: Long,
        mode: ScheduleMode,
        startTime: String,
        label: String = ""
    ) = ScheduleSlotEntity(
        id = id,
        mode = mode,
        startTime = startTime,
        label = label
    )

    private fun step(id: Long, slotId: Long, orderIndex: Int = 0, planId: Long = 1L) =
        ScheduleStepEntity(
            id = id,
            slotId = slotId,
            orderIndex = orderIndex,
            planId = planId
        )

    @Test
    fun copySlotCountText_matchesSharedCopy() {
        assertEquals("当前为空", copySlotCountText(0))
        assertEquals("当前为空", copySlotCountText(-1))
        assertEquals("已有 3 个时段", copySlotCountText(3))
    }

    @Test
    fun hasSingleSlotTimeConflict_normalizesLeadingZero() {
        val source = slot(1L, ScheduleMode.SCHOOL_DAY, "8:05", "晨读")
        val all = listOf(
            source,
            slot(2L, ScheduleMode.REST_DAY, "08:05", "早听"),
            slot(3L, ScheduleMode.CUSTOM, "09:00", "自由")
        )
        assertTrue(hasSingleSlotTimeConflict(source, ScheduleMode.REST_DAY, all))
        assertFalse(hasSingleSlotTimeConflict(source, ScheduleMode.CUSTOM, all))
        assertFalse(hasSingleSlotTimeConflict(source, ScheduleMode.LONG_HOLIDAY, all))
    }

    @Test
    fun singleSlotCopyTexts_matchWebCopy() {
        val withLabel = slot(1L, ScheduleMode.SCHOOL_DAY, "07:30", "晨读")
        val noLabel = slot(2L, ScheduleMode.SCHOOL_DAY, "19:00", "")

        assertEquals(
            "复制 07:30 · 晨读（共 2 个步骤），共用原计划学习进度。",
            buildSingleSlotCopySubtitle(withLabel, 2)
        )
        assertEquals(
            "复制 19:00（共 0 个步骤），共用原计划学习进度。",
            buildSingleSlotCopySubtitle(noLabel, 0)
        )
        assertEquals("当前为空", buildSingleSlotTargetSubtitle(0, hasConflict = false))
        assertEquals("已有 2 个时段", buildSingleSlotTargetSubtitle(2, hasConflict = false))
        assertEquals("已有 2 个时段 · 同时间将覆盖", buildSingleSlotTargetSubtitle(2, hasConflict = true))
        assertEquals(
            "目标模式「休息日」已有 07:30 时段，确认覆盖其原有步骤？",
            buildSingleSlotOverwriteMessage("休息日", "07:30")
        )
    }

    @Test
    fun formatBulkModePillLabel_andResolveStrategy() {
        assertEquals("休息日(3)", formatBulkModePillLabel("休息日", 3))
        assertEquals("长假期(空)", formatBulkModePillLabel("长假期", 0))
        assertEquals("自定义(空)", formatBulkModePillLabel("自定义", -1))

        assertEquals(CopyStrategy.MERGE, resolveBulkEffectiveStrategy(CopyStrategy.MERGE, targetEmpty = true, allSourceSelected = true))
        assertEquals(CopyStrategy.OVERWRITE, resolveBulkEffectiveStrategy(CopyStrategy.OVERWRITE, targetEmpty = false, allSourceSelected = false))
        assertEquals(CopyStrategy.OVERWRITE, resolveBulkEffectiveStrategy(null, targetEmpty = true, allSourceSelected = false))
        assertEquals(CopyStrategy.OVERWRITE, resolveBulkEffectiveStrategy(null, targetEmpty = false, allSourceSelected = true))
        assertEquals(CopyStrategy.MERGE, resolveBulkEffectiveStrategy(null, targetEmpty = false, allSourceSelected = false))
    }

    @Test
    fun computeBulkCopyResultPlan_coversOverwriteAndMergePolicies() {
        val s1 = slot(1L, ScheduleMode.SCHOOL_DAY, "07:30", "晨读")
        val s2 = slot(2L, ScheduleMode.SCHOOL_DAY, "8:05", "上学")
        val s3 = slot(3L, ScheduleMode.SCHOOL_DAY, "20:00", "")
        val tConflict = slot(10L, ScheduleMode.REST_DAY, "08:05", "早听")
        val tOther = slot(11L, ScheduleMode.REST_DAY, "15:00", "午后")
        val steps = mapOf(
            1L to listOf(step(101L, 1L, 0), step(102L, 1L, 1)),
            2L to listOf(step(103L, 2L, 0)),
            3L to emptyList(),
            10L to listOf(step(201L, 10L, 0), step(202L, 10L, 1)),
            11L to listOf(step(203L, 11L, 0))
        )

        // 1. 覆盖非空目标（警示红）
        val overwriteNonEmpty = computeBulkCopyResultPlan(
            targetModeLabel = "休息日",
            selectedSlots = listOf(s2, s1),
            targetSlots = listOf(tConflict, tOther),
            stepsBySlot = steps,
            strategy = CopyStrategy.OVERWRITE,
            conflictPolicy = ConflictPolicy.SKIP
        )
        assertEquals("清空「休息日」原有 2 个时段，写入 2 个", overwriteNonEmpty.summaryText)
        assertEquals(BulkCopyResultTone.DANGER, overwriteNonEmpty.summaryTone)
        assertTrue(overwriteNonEmpty.isDestructiveOverwrite)
        assertEquals(listOf("07:30", "8:05"), overwriteNonEmpty.items.map { it.time })
        assertEquals(listOf("写入", "写入"), overwriteNonEmpty.items.map { it.badgeText })
        assertEquals(listOf("2 步", "1 步"), overwriteNonEmpty.items.map { it.subtitle })

        // 2. 覆盖空目标（温和态）
        val overwriteEmpty = computeBulkCopyResultPlan(
            targetModeLabel = "长假期",
            selectedSlots = listOf(s3),
            targetSlots = emptyList(),
            stepsBySlot = steps,
            strategy = CopyStrategy.OVERWRITE,
            conflictPolicy = ConflictPolicy.SKIP
        )
        assertEquals("将写入 1 个时段到「长假期」", overwriteEmpty.summaryText)
        assertEquals(BulkCopyResultTone.CALM, overwriteEmpty.summaryTone)
        assertFalse(overwriteEmpty.isDestructiveOverwrite)
        assertEquals("串播", overwriteEmpty.items[0].title)
        assertEquals("0 步", overwriteEmpty.items[0].subtitle)

        // 3. 合并无冲突
        val mergeNoConflict = computeBulkCopyResultPlan(
            targetModeLabel = "休息日",
            selectedSlots = listOf(s1),
            targetSlots = listOf(tOther),
            stepsBySlot = steps,
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.SKIP
        )
        assertEquals("合入「休息日」：新增 1 · 保留 1", mergeNoConflict.summaryText)
        assertEquals(BulkCopyResultTone.CALM, mergeNoConflict.summaryTone)
        assertFalse(mergeNoConflict.isDestructiveOverwrite)
        assertEquals(listOf(BulkCopyBadgeKind.ADD, BulkCopyBadgeKind.KEEP), mergeNoConflict.items.map { it.badgeKind })

        // 4. 合并冲突 - 跳过（兼容 8:05 vs 08:05）
        val mergeSkip = computeBulkCopyResultPlan(
            targetModeLabel = "休息日",
            selectedSlots = listOf(s1, s2),
            targetSlots = listOf(tConflict, tOther),
            stepsBySlot = steps,
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.SKIP
        )
        assertEquals("合入「休息日」：新增 1 · 保留 2", mergeSkip.summaryText)
        assertEquals(listOf("07:30", "08:05", "15:00"), mergeSkip.items.map { it.time })
        assertEquals(listOf("新增", "保留", "保留"), mergeSkip.items.map { it.badgeText })
        assertEquals("保留原时段", mergeSkip.items[1].subtitle)

        // 5. 合并冲突 - 替换
        val mergeReplace = computeBulkCopyResultPlan(
            targetModeLabel = "休息日",
            selectedSlots = listOf(s1, s2),
            targetSlots = listOf(tConflict, tOther),
            stepsBySlot = steps,
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.REPLACE
        )
        assertEquals("合入「休息日」：新增 1 · 替换 1 · 保留 1", mergeReplace.summaryText)
        assertEquals(BulkCopyResultTone.CALM, mergeReplace.summaryTone)
        assertFalse(mergeReplace.isDestructiveOverwrite)
        assertEquals("替换原「早听」", mergeReplace.items[1].subtitle)
        assertEquals(BulkCopyBadgeKind.REPLACE, mergeReplace.items[1].badgeKind)

        // 6. 合并冲突 - 追加步骤
        val mergeAppend = computeBulkCopyResultPlan(
            targetModeLabel = "休息日",
            selectedSlots = listOf(s1, s2),
            targetSlots = listOf(tConflict, tOther),
            stepsBySlot = steps,
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.APPEND_STEPS
        )
        assertEquals("合入「休息日」：新增 1 · 追加 1 · 保留 1", mergeAppend.summaryText)
        assertEquals("原 2 步 + 新 1 步", mergeAppend.items[1].subtitle)
        assertEquals(BulkCopyBadgeKind.APPEND, mergeAppend.items[1].badgeKind)
    }
}
