package com.xunting.remote

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * 单飞合并推送调度器：
 * - 将短时间窗（默认 120ms）内的重复状态/排课通知合并为 1 次推送；
 * - 同一时刻仅允许 1 个 flush 在途执行，杜绝并发组装快照引起的乱序覆盖；
 * - flush 执行期间新到达的脏标记会在当前轮完成后立即补跑一轮，绝不丢状态。
 */
class CoalescedPushScheduler(
    private val scope: CoroutineScope,
    private val coalesceWindowMs: Long = 120L,
    private val onFlush: suspend (pushStatus: Boolean, pushSchedules: Boolean) -> Unit
) {
    private val stateLock = Any()
    private val flushMutex = Mutex()
    private var pendingStatus = false
    private var pendingSchedules = false
    private var workerJob: Job? = null

    fun request(
        pushStatus: Boolean = true,
        pushSchedules: Boolean = false,
        immediate: Boolean = false
    ) {
        if (!pushStatus && !pushSchedules) return
        val shouldLaunch = synchronized(stateLock) {
            if (pushStatus) pendingStatus = true
            if (pushSchedules) pendingSchedules = true
            if (workerJob?.isActive == true) {
                false
            } else {
                true
            }
        }
        if (shouldLaunch) {
            synchronized(stateLock) {
                if (workerJob?.isActive == true) return
                workerJob = scope.launch(Dispatchers.IO) {
                    if (!immediate && coalesceWindowMs > 0L) {
                        delay(coalesceWindowMs)
                    }
                    flushLoop()
                }
            }
        }
    }

    private suspend fun flushLoop() {
        flushMutex.withLock {
            while (true) {
                val (doStatus, doSchedules) = synchronized(stateLock) {
                    val s = pendingStatus
                    val sc = pendingSchedules
                    pendingStatus = false
                    pendingSchedules = false
                    if (!s && !sc) {
                        workerJob = null
                    }
                    s to sc
                }
                if (!doStatus && !doSchedules) return
                runCatching { onFlush(doStatus, doSchedules) }
                // 若 flush 期间又积压了新标记，略等合并窗再发下一轮，避免连续抖动
                val hasMore = synchronized(stateLock) { pendingStatus || pendingSchedules }
                if (hasMore && coalesceWindowMs > 0L) {
                    delay(coalesceWindowMs)
                }
            }
        }
    }

    fun cancel() {
        synchronized(stateLock) {
            pendingStatus = false
            pendingSchedules = false
            workerJob?.cancel()
            workerJob = null
        }
    }
}
