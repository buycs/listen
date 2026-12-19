package com.xunting.domain.scheduler

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.domain.schedule.ScheduleControlState
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.media.XuntingPlaybackService
import com.xunting.sync.DownloadQueueService
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.delay
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNotNull
import org.junit.Test
import java.time.LocalDateTime
import java.util.concurrent.atomic.AtomicInteger

/**
 * 定时重排并发互斥、延迟唤醒防误补播与通知 ID 隔离单测。
 */
class SlotSchedulerBoundaryTest {

    @Test
    fun `delayed trigger skips already missed intermediate slot instead of misfiring`() {
        // 场景：08:00 槽因息屏/Doze 延迟到 08:20 才触发；期间存在已过期的 08:10 槽，以及未来的 08:30 槽
        val triggerAt = LocalDateTime.of(2026, 12, 18, 8, 0, 0)
        val actualNow = LocalDateTime.of(2026, 12, 18, 8, 20, 0)
        val nextFloor = SlotScheduler.computeNextSearchFloor(triggerAt = triggerAt, now = actualNow)
        assertEquals(actualNow, nextFloor)

        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "08:00", label = "早读1", enabled = true),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.SCHOOL_DAY, startTime = "08:10", label = "早读2", enabled = true),
            ScheduleSlotEntity(id = 3L, mode = ScheduleMode.SCHOOL_DAY, startTime = "08:30", label = "早读3", enabled = true)
        )
        val configs = mapOf(
            ScheduleMode.SCHOOL_DAY to ScheduleModeResolver.ALL_DAYS_MASK,
            ScheduleMode.REST_DAY to 0,
            ScheduleMode.CUSTOM to 0,
            ScheduleMode.LONG_HOLIDAY to ScheduleModeResolver.ALL_DAYS_MASK
        )
        val next = ScheduleModeResolver.findNextTrigger(
            now = nextFloor,
            control = ScheduleControlState(lastFiredTriggerAt = triggerAt.toString()),
            configs = configs,
            slotsProvider = { mode -> if (mode == ScheduleMode.SCHOOL_DAY) slots else emptyList() }
        )

        assertNotNull(next)
        // 必须跳过已过期的 08:10，直接命中未来的 08:30，绝不往过去时间注册导致立刻误补播
        assertEquals(3L, next!!.slot.id)
        assertEquals(LocalDateTime.of(2026, 12, 18, 8, 30, 0), next.triggerAt)
    }

    @Test
    fun `slightly early trigger still uses triggerAt plus 1s to prevent same slot replay`() {
        // AlarmManager 可能提前几十毫秒触发（07:59:59），此时下界应为 08:00:01，防止重播 08:00 槽
        val triggerAt = LocalDateTime.of(2026, 12, 18, 8, 0, 0)
        val earlyNow = LocalDateTime.of(2026, 12, 18, 7, 59, 59)
        val nextFloor = SlotScheduler.computeNextSearchFloor(triggerAt = triggerAt, now = earlyNow)
        assertEquals(LocalDateTime.of(2026, 12, 18, 8, 0, 1), nextFloor)
    }

    @Test
    fun `schedule serialization lock enforces strict mutual exclusion under concurrent calls`() = runTest {
        val lock = ScheduleSerializationLock()
        val inCriticalSection = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val completedOrder = mutableListOf<Int>()

        val jobs = (1..8).map { idx ->
            async {
                lock.withLock {
                    val active = inCriticalSection.incrementAndGet()
                    maxConcurrent.updateAndGet { prev -> maxOf(prev, active) }
                    delay(10L)
                    completedOrder += idx
                    inCriticalSection.decrementAndGet()
                }
            }
        }
        jobs.awaitAll()

        assertEquals(1, maxConcurrent.get())
        assertEquals(8, completedOrder.size)
    }

    @Test
    fun `download foreground notification id does not collide with lockscreen fsi notification`() {
        assertNotEquals(XuntingPlaybackService.LOCKSCREEN_NOTIFICATION_ID, DownloadQueueService.NOTIFICATION_ID)
        assertEquals(1003, DownloadQueueService.NOTIFICATION_ID)
    }
}
