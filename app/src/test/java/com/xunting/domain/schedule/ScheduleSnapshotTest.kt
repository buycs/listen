package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.prefs.AppSettings
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class ScheduleSnapshotTest {

    private fun plan(
        positionMs: Long = 0L,
        cursorIndex: Int = 0,
        updatedAt: Long = 1L
    ) = ListeningPlanEntity(
        id = 1L,
        name = "测试计划",
        sourceUri = "test",
        playMode = PlaybackMode.ALL,
        cursorIndex = cursorIndex,
        positionMs = positionMs,
        updatedAt = updatedAt
    )

    @Test
    fun `content key ignores high frequency position and updated time`() {
        val base = ScheduleSnapshot(plans = listOf(plan(positionMs = 0L, updatedAt = 1L)))
        val progressed = ScheduleSnapshot(plans = listOf(plan(positionMs = 15_000L, updatedAt = 999L)))
        assertEquals(base.contentKey(), progressed.contentKey())
    }

    @Test
    fun `content key still reacts to cursor and control changes`() {
        val base = ScheduleSnapshot(plans = listOf(plan(cursorIndex = 0)))
        val cursorChanged = ScheduleSnapshot(plans = listOf(plan(cursorIndex = 2)))
        assertNotEquals(base.contentKey(), cursorChanged.contentKey())

        val paused = base.copy(control = ScheduleControlState(isPaused = true))
        assertNotEquals(base.contentKey(), paused.contentKey())
    }

    @Test
    fun `content key reacts to custom mode name and custom weekday changes`() {
        val base = ScheduleSnapshot()
        val renamed = base.copy(
            customModeName = "晨读",
            settings = AppSettings(customModeName = "晨读")
        )
        assertNotEquals(base.contentKey(), renamed.contentKey())

        val customWeekdayChanged = base.copy(
            configs = mapOf(ScheduleMode.CUSTOM to (1 shl 2))
        )
        assertNotEquals(base.contentKey(), customWeekdayChanged.contentKey())
    }

    @Test
    fun `aggregator coalesces writes and ignores position-only heartbeats`() = runTest {
        val plans = MutableStateFlow(listOf(plan(positionMs = 0L, updatedAt = 1L)))
        val aggregator = ScheduleSnapshotAggregator(
            configsFlow = MutableStateFlow(emptyList()),
            plansFlow = plans,
            snapshotsFlow = MutableStateFlow(emptyList()),
            slotsFlow = MutableStateFlow(emptyList()),
            stepsFlow = MutableStateFlow(emptyList()),
            controlFlow = MutableStateFlow(ScheduleControlState()),
            nextTriggerFlow = MutableStateFlow(null),
            settingsFlow = MutableStateFlow(AppSettings()),
            ticker = flowOf(Unit),
            scope = backgroundScope
        )
        val emissions = mutableListOf<ScheduleSnapshot>()
        val job = backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            aggregator.snapshotFlow.collect { emissions.add(it) }
        }
        advanceTimeBy(300L)
        runCurrent()
        emissions.clear()

        // 仅播放位置/更新时间变化：不应广播
        plans.value = listOf(plan(positionMs = 15_000L, updatedAt = 2L))
        advanceTimeBy(300L)
        runCurrent()
        assertTrue(emissions.isEmpty())

        // 跨曲游标变化：应广播一次
        plans.value = listOf(plan(positionMs = 15_000L, cursorIndex = 1, updatedAt = 3L))
        advanceTimeBy(300L)
        runCurrent()
        assertEquals(1, emissions.size)
        assertEquals(1, emissions.first().plans.first().cursorIndex)

        job.cancel()
    }
}
