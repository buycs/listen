package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TargetType
import com.xunting.data.db.WindowAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class PlanBindingTest {

    private fun plan(
        id: Long = 1,
        name: String = "星星日记",
        sourceUri: String = "/baidu/章节书/星星日记",
        playMode: String = PlaybackMode.SLIDING_WINDOW,
        cursor: Int = 4,
        positionMs: Long = 12_000L,
        ebbinghausDay: Int = 2,
        lastPlayed: String? = "2026-12-10"
    ) = ListeningPlanEntity(
        id = id,
        name = name,
        sourceUri = sourceUri,
        playMode = playMode,
        windowSize = 3,
        stepSize = 1,
        windowAdvance = WindowAdvance.DAILY,
        cursorIndex = cursor,
        positionMs = positionMs,
        ebbinghausDayIndex = ebbinghausDay,
        lastPlayedDate = lastPlayed,
        updatedAt = 0L
    )

    // 第 9 组：共用计划换目录自动拆出独立计划
    @Test
    fun `shared plan rebinds a new plan while sole owner updates in place`() {
        assertEquals(SourceChangeAction.UPDATE_IN_PLACE, PlanBinding.decideSourceChange(1))
        assertEquals(SourceChangeAction.REBIND_NEW_PLAN, PlanBinding.decideSourceChange(2))
        assertEquals(SourceChangeAction.REBIND_NEW_PLAN, PlanBinding.decideSourceChange(5))
    }

    @Test
    fun `shared source change clones a reset plan and leaves original untouched`() {
        val original = plan()
        val result = PlanBinding.sourceChange(original, sharedRefCount = 3, newSourceUri = "baidu/新目录")
        assertEquals(SourceChangeAction.REBIND_NEW_PLAN, result.action)
        assertNull(result.updatedPlan)
        val clone = result.newPlan!!
        assertEquals(0L, clone.id)
        assertEquals("baidu/新目录", clone.sourceUri)
        assertEquals(0, clone.cursorIndex)
        assertEquals(0L, clone.positionMs)
        assertEquals(0, clone.ebbinghausDayIndex)
        assertNull(clone.lastPlayedDate)
        // 原共享计划不被修改
        assertEquals(original, plan())
    }

    @Test
    fun `sole source change updates in place and resets progress`() {
        val result = PlanBinding.sourceChange(plan(), sharedRefCount = 1, newSourceUri = "baidu/新目录")
        assertEquals(SourceChangeAction.UPDATE_IN_PLACE, result.action)
        assertNull(result.newPlan)
        val updated = result.updatedPlan!!
        assertEquals("baidu/新目录", updated.sourceUri)
        assertEquals(0, updated.cursorIndex)
        assertEquals(0L, updated.positionMs)
        assertNull(updated.lastPlayedDate)
    }

    @Test
    fun `reset progress clears cursor position day and stamp`() {
        val reset = PlanBinding.resetProgress(plan())
        assertEquals(0, reset.cursorIndex)
        assertEquals(0L, reset.positionMs)
        assertEquals(0, reset.ebbinghausDayIndex)
        assertNull(reset.lastPlayedDate)
    }

    // 第 9 组：孤儿清理
    @Test
    fun `orphan plans are exactly the unreferenced ones`() {
        assertEquals(listOf(1L, 3L), PlanBinding.plansToDelete(listOf(1L, 2L, 3L), setOf(2L)))
        assertEquals(emptyList<Long>(), PlanBinding.plansToDelete(listOf(1L, 2L), setOf(1L, 2L)))
    }

    // 第 7 节第 2 条：精准 Diff
    @Test
    fun `renaming or changing loop and rewind params keeps progress and stamp`() {
        val old = plan(playMode = PlaybackMode.SEQ_RESUME)
        val edited = old.copy(
            name = "改名",
            modeParamsJson = """{"loopAtEnd":false,"resumeRewindSec":300}"""
        )
        val saved = PlanBinding.applyPlanEdit(old, edited)
        assertEquals(4, saved.cursorIndex)
        assertEquals(12_000L, saved.positionMs)
        assertEquals("2026-12-10", saved.lastPlayedDate)
    }

    @Test
    fun `changing sliding window structure resets position while keeping cursor and stamp`() {
        val old = plan(playMode = PlaybackMode.SLIDING_WINDOW)
        val edited = old.copy(windowSize = 5, stepSize = 2, oldTrackRepeat = 2, newTrackRepeat = 3)
        val saved = PlanBinding.applyPlanEdit(old, edited)
        assertEquals(4, saved.cursorIndex)
        assertEquals(0L, saved.positionMs)
        assertEquals("2026-12-10", saved.lastPlayedDate)
    }

    @Test
    fun `turning off sliding window resume clears position while preserving cursor days and stamp`() {
        val old = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursor = 4,
            positionMs = 95_000L,
            lastPlayed = "2026-12-10"
        ).copy(windowPlayedDays = 2, modeParamsJson = """{"targetRounds":3,"resumeEnabled":true}""")
        val edited = old.copy(modeParamsJson = """{"targetRounds":3,"resumeEnabled":false}""")
        val saved = PlanBinding.applyPlanEdit(old, edited)
        assertEquals(4, saved.cursorIndex)
        assertEquals(0L, saved.positionMs)
        assertEquals(2, saved.windowPlayedDays)
        assertEquals("2026-12-10", saved.lastPlayedDate)
    }

    @Test
    fun `changing cursor clears stamp and position`() {
        val old = plan()
        val saved = PlanBinding.applyPlanEdit(old, old.copy(cursorIndex = 6))
        assertEquals(6, saved.cursorIndex)
        assertEquals(0L, saved.positionMs)
        assertNull(saved.lastPlayedDate)
    }

    @Test
    fun `changing play mode resets position but keeps stamp`() {
        val old = plan()
        val saved = PlanBinding.applyPlanEdit(old, old.copy(playMode = PlaybackMode.SEQ_RESUME))
        assertEquals(0L, saved.positionMs)
        assertEquals("2026-12-10", saved.lastPlayedDate)
    }

    @Test
    fun `changing ebbinghaus day clears stamp but keeps position`() {
        val old = plan(playMode = PlaybackMode.EBBINGHAUS)
        val saved = PlanBinding.applyPlanEdit(old, old.copy(ebbinghausDayIndex = 5))
        assertNull(saved.lastPlayedDate)
        assertEquals(12_000L, saved.positionMs)
    }

    @Test
    fun `manual progress change clears the stamp`() {
        val saved = PlanBinding.afterManualProgress(plan(), 8)
        assertEquals(8, saved.cursorIndex)
        assertEquals(0L, saved.positionMs)
        assertNull(saved.lastPlayedDate)
    }

    @Test
    fun `folder plan edit with null vs empty trackIdsJson keeps all progress and stamp`() {
        val oldNull = plan(
            playMode = PlaybackMode.SLIDING_WINDOW,
            cursor = 4,
            positionMs = 95_000L,
            lastPlayed = "2026-12-10"
        ).copy(
            targetType = TargetType.FOLDER,
            trackIdsJson = null,
            windowPlayedDays = 2,
            ebbinghausDayIndex = 3
        )
        val editedEmpty = oldNull.copy(trackIdsJson = "[]", name = "改名")
        assertEquals(false, PlanBinding.isSelectionChanged(oldNull, editedEmpty))
        val saved1 = PlanBinding.applyPlanEdit(oldNull, editedEmpty)
        assertEquals(4, saved1.cursorIndex)
        assertEquals(95_000L, saved1.positionMs)
        assertEquals(2, saved1.windowPlayedDays)
        assertEquals(3, saved1.ebbinghausDayIndex)
        assertEquals("2026-12-10", saved1.lastPlayedDate)

        // 反向："[]" 规范化回 null 同样不能清空进度
        val saved2 = PlanBinding.applyPlanEdit(editedEmpty, editedEmpty.copy(trackIdsJson = null))
        assertEquals(false, PlanBinding.isSelectionChanged(editedEmpty, editedEmpty.copy(trackIdsJson = null)))
        assertEquals(4, saved2.cursorIndex)
        assertEquals(95_000L, saved2.positionMs)
        assertEquals(2, saved2.windowPlayedDays)
        assertEquals(3, saved2.ebbinghausDayIndex)
        assertEquals("2026-12-10", saved2.lastPlayedDate)
    }

    @Test
    fun `track range keeps progress across null vs empty trackIdsJson while specific tracks reset on change`() {
        val rangeOld = plan(
            playMode = PlaybackMode.SEQ_RESUME,
            cursor = 5,
            positionMs = 42_000L,
            lastPlayed = "2026-12-10"
        ).copy(
            targetType = TargetType.TRACK_RANGE,
            rangeStart = 1,
            rangeEnd = 20,
            trackIdsJson = null
        )
        val rangeEdited = rangeOld.copy(trackIdsJson = "[]")
        assertEquals(false, PlanBinding.isSelectionChanged(rangeOld, rangeEdited))
        val rangeSaved = PlanBinding.applyPlanEdit(rangeOld, rangeEdited)
        assertEquals(5, rangeSaved.cursorIndex)
        assertEquals(42_000L, rangeSaved.positionMs)
        assertEquals("2026-12-10", rangeSaved.lastPlayedDate)

        val specificOld = rangeOld.copy(
            targetType = TargetType.SPECIFIC_TRACKS,
            trackIdsJson = "[1,2,3]"
        )
        val specificSame = specificOld.copy(trackIdsJson = "[1, 2, 3]")
        assertEquals(false, PlanBinding.isSelectionChanged(specificOld, specificSame))
        val specificChanged = specificOld.copy(trackIdsJson = "[1,3,2]")
        assertEquals(true, PlanBinding.isSelectionChanged(specificOld, specificChanged))
        val specificSaved = PlanBinding.applyPlanEdit(specificOld, specificChanged)
        assertEquals(0, specificSaved.cursorIndex)
        assertEquals(0L, specificSaved.positionMs)
        assertNull(specificSaved.lastPlayedDate)
    }

    // 第 10 组：时间槽复制合并
    @Test
    fun `copying a slot merges into an existing slot at the same time`() {
        val slots = listOf(
            ScheduleSlotEntity(id = 7, mode = ScheduleMode.REST_DAY, startTime = "16:25"),
            ScheduleSlotEntity(id = 8, mode = ScheduleMode.REST_DAY, startTime = "20:00")
        )
        assertEquals(SlotCopyTarget.Existing(7), PlanBinding.resolveSlotCopyTarget(slots, "16:25"))
        assertEquals(SlotCopyTarget.NewSlot, PlanBinding.resolveSlotCopyTarget(slots, "17:00"))
    }

    @Test
    fun `appended step goes after the last order index`() {
        val steps = listOf(
            ScheduleStepEntity(slotId = 1, orderIndex = 0, planId = 1),
            ScheduleStepEntity(slotId = 1, orderIndex = 1, planId = 2)
        )
        assertEquals(2, PlanBinding.nextOrderIndex(steps))
        assertEquals(0, PlanBinding.nextOrderIndex(emptyList()))
    }
}
