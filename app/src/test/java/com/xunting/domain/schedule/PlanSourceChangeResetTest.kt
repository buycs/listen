package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TargetType
import com.xunting.data.db.WindowAdvance
import com.xunting.data.model.LibrarySource
import com.xunting.domain.compiler.EbbinghausAdvanceCommitter
import com.xunting.domain.compiler.PendingEbbinghausAdvance
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 换目录全量重置与旧运行态反写拦截回归单测（纯 JVM）。
 */
class PlanSourceChangeResetTest {

    private fun richPlan(
        id: Long = 10L,
        sourceUri: String = "English/BookA",
        source: String = LibrarySource.LOCAL,
        targetType: String = TargetType.TRACK_RANGE,
        rangeStart: Int? = 26,
        rangeEnd: Int? = 50,
        trackIdsJson: String? = null,
        cursorIndex: Int = 25,
        positionMs: Long = 68_000L,
        ebbinghausDayIndex: Int = 4,
        windowPlayedDays: Int = 3,
        lastPlayedDate: String? = "2026-12-23"
    ) = ListeningPlanEntity(
        id = id,
        name = "原计划",
        sourceUri = sourceUri,
        source = source,
        targetType = targetType,
        rangeStart = rangeStart,
        rangeEnd = rangeEnd,
        trackIdsJson = trackIdsJson,
        playMode = PlaybackMode.SLIDING_WINDOW,
        windowSize = 3,
        stepSize = 1,
        windowAdvance = WindowAdvance.DAILY,
        windowPlayedDays = windowPlayedDays,
        cursorIndex = cursorIndex,
        positionMs = positionMs,
        ebbinghausDayIndex = ebbinghausDayIndex,
        lastPlayedDate = lastPlayedDate,
        updatedAt = 100L
    )

    @Test
    fun `resetProgress clears windowPlayedDays and progress while keeping TRACK_RANGE and SPECIFIC_TRACKS selection`() {
        val rangePlan = richPlan(
            targetType = TargetType.TRACK_RANGE,
            rangeStart = 10,
            rangeEnd = 30
        )
        val resetRange = PlanBinding.resetProgress(rangePlan)
        assertEquals(0, resetRange.cursorIndex)
        assertEquals(0L, resetRange.positionMs)
        assertEquals(0, resetRange.ebbinghausDayIndex)
        assertEquals(0, resetRange.windowPlayedDays)
        assertNull(resetRange.lastPlayedDate)
        assertEquals(TargetType.TRACK_RANGE, resetRange.targetType)
        assertEquals(10, resetRange.rangeStart)
        assertEquals(30, resetRange.rangeEnd)

        val specificPlan = richPlan(
            targetType = TargetType.SPECIFIC_TRACKS,
            rangeStart = null,
            rangeEnd = null,
            trackIdsJson = "[101,102,103]"
        )
        val resetSpecific = PlanBinding.resetProgress(specificPlan)
        assertEquals(0, resetSpecific.cursorIndex)
        assertEquals(0L, resetSpecific.positionMs)
        assertEquals(0, resetSpecific.ebbinghausDayIndex)
        assertEquals(0, resetSpecific.windowPlayedDays)
        assertNull(resetSpecific.lastPlayedDate)
        assertEquals(TargetType.SPECIFIC_TRACKS, resetSpecific.targetType)
        assertEquals("[101,102,103]", resetSpecific.trackIdsJson)
    }

    @Test
    fun `resetForSourceChange and sourceChange reset both progress and selection`() {
        val old = richPlan(
            targetType = TargetType.TRACK_RANGE,
            rangeStart = 26,
            rangeEnd = 60,
            trackIdsJson = "[5,6,7]"
        )

        val inPlace = PlanBinding.sourceChange(
            plan = old,
            sharedRefCount = 1,
            newSourceUri = "/English/BookB/",
            newSource = LibrarySource.NETDISK
        )
        assertEquals(SourceChangeAction.UPDATE_IN_PLACE, inPlace.action)
        val updated = inPlace.updatedPlan!!
        assertEquals("English/BookB", updated.sourceUri)
        assertEquals(LibrarySource.NETDISK, updated.source)
        assertEquals(TargetType.FOLDER, updated.targetType)
        assertNull(updated.rangeStart)
        assertNull(updated.rangeEnd)
        assertNull(updated.trackIdsJson)
        assertEquals(0, updated.cursorIndex)
        assertEquals(0L, updated.positionMs)
        assertEquals(0, updated.ebbinghausDayIndex)
        assertEquals(0, updated.windowPlayedDays)
        assertNull(updated.lastPlayedDate)

        val rebind = PlanBinding.sourceChange(
            plan = old,
            sharedRefCount = 2,
            newSourceUri = "English/BookC",
            newSource = LibrarySource.LOCAL
        )
        assertEquals(SourceChangeAction.REBIND_NEW_PLAN, rebind.action)
        val clone = rebind.newPlan!!
        assertEquals(0L, clone.id)
        assertEquals("English/BookC", clone.sourceUri)
        assertEquals(TargetType.FOLDER, clone.targetType)
        assertNull(clone.rangeStart)
        assertNull(clone.rangeEnd)
        assertNull(clone.trackIdsJson)
        assertEquals(0, clone.windowPlayedDays)
        assertEquals(0, clone.cursorIndex)
        assertEquals(0L, clone.positionMs)
    }

    @Test
    fun `applyPlanEdit resets progress and selection when sourceUri or source changes`() {
        val old = richPlan()

        // 改目录路径 -> 全量重置
        val uriChanged = PlanBinding.applyPlanEdit(
            old = old,
            edited = old.copy(sourceUri = "English/BookB", name = "改目录")
        )
        assertEquals("English/BookB", uriChanged.sourceUri)
        assertEquals(TargetType.FOLDER, uriChanged.targetType)
        assertNull(uriChanged.rangeStart)
        assertNull(uriChanged.rangeEnd)
        assertNull(uriChanged.trackIdsJson)
        assertEquals(0, uriChanged.cursorIndex)
        assertEquals(0L, uriChanged.positionMs)
        assertEquals(0, uriChanged.ebbinghausDayIndex)
        assertEquals(0, uriChanged.windowPlayedDays)
        assertNull(uriChanged.lastPlayedDate)

        // 改来源 LOCAL -> NETDISK -> 全量重置
        val sourceChanged = PlanBinding.applyPlanEdit(
            old = old,
            edited = old.copy(source = LibrarySource.NETDISK)
        )
        assertEquals(LibrarySource.NETDISK, sourceChanged.source)
        assertEquals(TargetType.FOLDER, sourceChanged.targetType)
        assertEquals(0, sourceChanged.cursorIndex)
        assertEquals(0, sourceChanged.windowPlayedDays)
        assertNull(sourceChanged.lastPlayedDate)

        // 仅首尾斜杠或大小写差异 -> 不误清进度与选曲
        val sameNormalized = PlanBinding.applyPlanEdit(
            old = old,
            edited = old.copy(sourceUri = "/English/BookA/", source = "local", name = "改名")
        )
        assertEquals(25, sameNormalized.cursorIndex)
        assertEquals(68_000L, sameNormalized.positionMs)
        assertEquals(4, sameNormalized.ebbinghausDayIndex)
        assertEquals(3, sameNormalized.windowPlayedDays)
        assertEquals("2026-12-23", sameNormalized.lastPlayedDate)
        assertEquals(TargetType.TRACK_RANGE, sameNormalized.targetType)
        assertEquals(26, sameNormalized.rangeStart)
    }

    @Test
    fun `changeStepSource UPDATE_IN_PLACE clears strategy_states and continue_daily_snapshots and selection`() = runTest {
        val store = FakePlanSourceStore(
            plans = mutableMapOf(10L to richPlan(id = 10L)),
            steps = mutableMapOf(1L to ScheduleStepEntity(id = 1L, slotId = 100L, orderIndex = 0, planId = 10L)),
            refCounts = mutableMapOf(10L to 1)
        )
        val resultPlanId = PlanSourceChangeExecutor.changeStepSource(
            store = store,
            stepId = 1L,
            newSourceUri = "/English/NewBook/",
            newSource = LibrarySource.LOCAL
        )
        assertEquals(10L, resultPlanId)
        val updated = store.plans[10L]!!
        assertEquals("English/NewBook", updated.sourceUri)
        assertEquals(0, updated.cursorIndex)
        assertEquals(0L, updated.positionMs)
        assertEquals(0, updated.windowPlayedDays)
        assertEquals(0, updated.ebbinghausDayIndex)
        assertNull(updated.lastPlayedDate)
        assertEquals(TargetType.FOLDER, updated.targetType)
        assertNull(updated.rangeStart)
        assertNull(updated.rangeEnd)
        assertNull(updated.trackIdsJson)
        assertEquals(listOf(10L), store.deletedStrategyStatePlanIds)
        assertEquals(listOf(10L), store.deletedSnapshotPlanIds)
    }

    @Test
    fun `changeStepSource REBIND_NEW_PLAN clones plan and keeps shared original state intact`() = runTest {
        val original = richPlan(id = 10L)
        val store = FakePlanSourceStore(
            plans = mutableMapOf(10L to original),
            steps = mutableMapOf(1L to ScheduleStepEntity(id = 1L, slotId = 100L, orderIndex = 0, planId = 10L)),
            refCounts = mutableMapOf(10L to 2)
        )
        val newPlanId = PlanSourceChangeExecutor.changeStepSource(
            store = store,
            stepId = 1L,
            newSourceUri = "English/SplitBook",
            newSource = LibrarySource.NETDISK
        )
        assertNotNull(newPlanId)
        assertEquals(11L, newPlanId)
        assertEquals(11L, store.steps[1L]!!.planId)
        // 原共享计划保持不动且不删其 strategy_states
        assertEquals(original, store.plans[10L])
        assertTrue(store.deletedStrategyStatePlanIds.isEmpty())
        assertTrue(store.deletedSnapshotPlanIds.isEmpty())
        val cloned = store.plans[11L]!!
        assertEquals("English/SplitBook", cloned.sourceUri)
        assertEquals(LibrarySource.NETDISK, cloned.source)
        assertEquals(TargetType.FOLDER, cloned.targetType)
        assertEquals(0, cloned.cursorIndex)
        assertEquals(0, cloned.windowPlayedDays)
    }

    @Test
    fun `changePlanSource resets windowPlayedDays and clears strategy_states and continue_daily_snapshots`() = runTest {
        val store = FakePlanSourceStore(
            plans = mutableMapOf(10L to richPlan(id = 10L, windowPlayedDays = 5)),
            steps = mutableMapOf(),
            refCounts = mutableMapOf()
        )
        val updated = PlanSourceChangeExecutor.changePlanSource(
            store = store,
            planId = 10L,
            sourceUri = "/English/Other/",
            newSource = LibrarySource.NETDISK
        )
        assertNotNull(updated)
        assertEquals("English/Other", updated!!.sourceUri)
        assertEquals(LibrarySource.NETDISK, updated.source)
        assertEquals(TargetType.FOLDER, updated.targetType)
        assertNull(updated.rangeStart)
        assertNull(updated.rangeEnd)
        assertNull(updated.trackIdsJson)
        assertEquals(0, updated.cursorIndex)
        assertEquals(0L, updated.positionMs)
        assertEquals(0, updated.ebbinghausDayIndex)
        assertEquals(0, updated.windowPlayedDays)
        assertNull(updated.lastPlayedDate)
        assertEquals(listOf(10L), store.deletedStrategyStatePlanIds)
        assertEquals(listOf(10L), store.deletedSnapshotPlanIds)
    }

    @Test
    fun `isSamePlanSource normalizes slashes and source case and rejects stale or blank expectedUri`() {
        val plan = richPlan(sourceUri = "English/BookA", source = LibrarySource.LOCAL)
        assertTrue(PlanBinding.isSamePlanSource(plan, "/English/BookA/", "local"))
        assertFalse(PlanBinding.isSamePlanSource(plan, "English/BookB", "LOCAL"))
        assertFalse(PlanBinding.isSamePlanSource(plan, "English/BookA", "NETDISK"))
        assertFalse(PlanBinding.isSamePlanSource(plan, "", "LOCAL"))
        assertFalse(PlanBinding.isSamePlanSource(plan, "///", "LOCAL"))
    }

    @Test
    fun `EbbinghausAdvanceCommitter rejects commit when db sourceUri or source changed`() {
        val pending = PendingEbbinghausAdvance(
            planId = 10L,
            targetCursorIndex = 26,
            targetDayIndex = 5,
            targetLastAdvanceDate = "2026-12-24",
            targetHistoryJson = """{"1":"4"}""",
            compiledTodayIso = "2026-12-24",
            sourceUri = "English/BookA",
            source = LibrarySource.LOCAL
        )
        // 目录已变更 -> 拒绝反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pending,
                dbPlanSourceUri = "English/BookB",
                dbPlanSource = LibrarySource.LOCAL
            )
        )
        // 来源已变更 -> 拒绝反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pending,
                dbPlanSourceUri = "English/BookA",
                dbPlanSource = LibrarySource.NETDISK
            )
        )
        // 源完全一致 -> 正常允许提交
        assertTrue(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pending,
                dbPlanSourceUri = "/English/BookA/",
                dbPlanSource = "local"
            )
        )
    }

    @Test
    fun `EbbinghausAdvanceCommitter rejects stale snapshot after reset or cursor edit on same source`() {
        val basePlan = richPlan(
            sourceUri = "English/BookA",
            source = LibrarySource.LOCAL,
            cursorIndex = 25,
            ebbinghausDayIndex = 4,
            lastPlayedDate = "2026-12-23"
        ).copy(playMode = PlaybackMode.EBBINGHAUS)
        val fp = EbbinghausCommitPolicy.computeConfigFingerprint(basePlan)
        val pending = PendingEbbinghausAdvance(
            planId = 10L,
            targetCursorIndex = 26,
            targetDayIndex = 5,
            targetLastAdvanceDate = "2026-12-24",
            targetHistoryJson = """{"1":"4","2":"5"}""",
            compiledTodayIso = "2026-12-24",
            sourceUri = "English/BookA",
            source = LibrarySource.LOCAL,
            configFingerprint = fp,
            baseDayIndex = 4,
            baseCursorIndex = 25,
            baseLastAdvanceDate = "2026-12-23",
            baseHasHistory = true
        )
        // 同源但已重置 -> 拦截
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pending,
                dbPlanSourceUri = "English/BookA",
                dbPlanSource = LibrarySource.LOCAL,
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 0
            )
        )
        // 同源仅游标变更 -> 拦截
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-23",
                dbStateLastAdvanceDate = "2026-12-23",
                dbDayIndex = 4,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "English/BookA",
                dbPlanSource = LibrarySource.LOCAL,
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 28
            )
        )
    }

    private class FakePlanSourceStore(
        val plans: MutableMap<Long, ListeningPlanEntity>,
        val steps: MutableMap<Long, ScheduleStepEntity>,
        val refCounts: MutableMap<Long, Int>
    ) : PlanSourceStore {
        private var nextPlanId = 11L
        val deletedStrategyStatePlanIds = mutableListOf<Long>()
        val deletedSnapshotPlanIds = mutableListOf<Long>()

        override suspend fun getStepById(stepId: Long) = steps[stepId]
        override suspend fun getPlanById(planId: Long) = plans[planId]
        override suspend fun countPlanReferences(planId: Long) = refCounts[planId] ?: 0
        override suspend fun insertPlan(plan: ListeningPlanEntity): Long {
            val id = nextPlanId++
            plans[id] = plan.copy(id = id)
            return id
        }
        override suspend fun updatePlan(plan: ListeningPlanEntity) {
            plans[plan.id] = plan
        }
        override suspend fun updateStep(step: ScheduleStepEntity) {
            steps[step.id] = step
        }
        override suspend fun deleteStrategyState(planId: Long) {
            deletedStrategyStatePlanIds += planId
        }
        override suspend fun deleteContinueDailySnapshot(planId: Long) {
            deletedSnapshotPlanIds += planId
        }
    }
}
