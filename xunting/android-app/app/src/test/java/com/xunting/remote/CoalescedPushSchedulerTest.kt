package com.xunting.remote

import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Collections
import java.util.concurrent.atomic.AtomicInteger

/**
 * CoalescedPushScheduler 单飞合并调度器纯 JVM 单元测试
 */
class CoalescedPushSchedulerTest {

    @Test
    fun `multiple rapid requests coalesce into single flush carrying merged flags`() = runBlocking {
        val flushCount = AtomicInteger(0)
        val received = Collections.synchronizedList(mutableListOf<Pair<Boolean, Boolean>>())
        val scheduler = CoalescedPushScheduler(
            scope = this,
            coalesceWindowMs = 60L,
            onFlush = { doStatus, doSchedules ->
                flushCount.incrementAndGet()
                received += doStatus to doSchedules
            }
        )

        scheduler.request(pushStatus = true, pushSchedules = false)
        scheduler.request(pushStatus = true, pushSchedules = true)
        scheduler.request(pushStatus = false, pushSchedules = true)

        delay(180L)
        assertEquals(1, flushCount.get())
        assertEquals(listOf(true to true), received)
    }

    @Test
    fun `dirty request arriving during flush triggers serial follow-up without overlap`() = runBlocking {
        val active = AtomicInteger(0)
        val maxConcurrent = AtomicInteger(0)
        val callCount = AtomicInteger(0)
        lateinit var scheduler: CoalescedPushScheduler
        scheduler = CoalescedPushScheduler(
            scope = this,
            coalesceWindowMs = 30L,
            onFlush = { _, _ ->
                val cur = active.incrementAndGet()
                maxConcurrent.updateAndGet { maxOf(it, cur) }
                val n = callCount.incrementAndGet()
                if (n == 1) {
                    delay(40L)
                    scheduler.request(pushStatus = true, pushSchedules = true)
                }
                delay(20L)
                active.decrementAndGet()
            }
        )

        scheduler.request(pushStatus = true, pushSchedules = false, immediate = true)
        delay(220L)

        assertEquals(1, maxConcurrent.get())
        assertTrue("应在首轮期间追加的脏标记触发第 2 轮串行 flush", callCount.get() == 2)
    }
}
