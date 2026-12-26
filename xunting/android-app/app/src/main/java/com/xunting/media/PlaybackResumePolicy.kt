package com.xunting.media

import androidx.media3.common.Player

/**
 * 暂停后点击继续播放的恢复动作决策。
 */
enum class ResumeAction {
    /** 播放器处于 READY/BUFFERING 且无错，直接 play() 即可 */
    DIRECT_PLAY,

    /** 播放器已退化（STATE_IDLE / STATE_ENDED / 存在 playerError / 媒体项为空），需重载最新 URI + 高水位断点 + prepare + play */
    RELOAD_UNIT_AND_PLAY,

    /** 内存队列已空但存在持久化快照，先恢复快照再起播 */
    RESTORE_SNAPSHOT_AND_PLAY,

    /** 既无内存队列也无持久化快照，安全忽略 */
    IGNORE
}

/**
 * 长时间暂停后自愈恢复策略（纯函数，便于单元测试）：
 * - 解决暂停 15~30 分钟后 ExoPlayer 退回 STATE_IDLE、底层流超时/302 过期报错、或服务重建后无法激活播放的问题；
 * - 恢复位置严格尊重高水位断点，绝不因退化态 player.currentPosition==0 导致进度归零或倒退。
 */
object PlaybackResumePolicy {

    private const val END_GUARD_MS = 3_000L

    fun decideResumeAction(
        hasCurrentUnit: Boolean,
        playbackState: Int,
        hasPlayerError: Boolean,
        mediaItemCount: Int,
        hasPersistedSnapshot: Boolean = false
    ): ResumeAction {
        if (!hasCurrentUnit) {
            return if (hasPersistedSnapshot) ResumeAction.RESTORE_SNAPSHOT_AND_PLAY else ResumeAction.IGNORE
        }
        val degraded = hasPlayerError ||
            mediaItemCount <= 0 ||
            playbackState == Player.STATE_IDLE ||
            playbackState == Player.STATE_ENDED
        return if (degraded) ResumeAction.RELOAD_UNIT_AND_PLAY else ResumeAction.DIRECT_PLAY
    }

    /**
     * 计算重载/重连后的安全起播位置：
     * - 若本曲已自然播完（STATE_ENDED）且用户重新点播放，从 0ms 重播；
     * - 否则综合当前 position、记忆 position 与高水位断点取最大值，防进度归零或倒退；
     * - 若已知总时长且位置距末尾 <= 3 秒，适度回退到距末尾 3 秒处避免一恢复就瞬时 STATE_ENDED。
     */
    fun computeSafeResumePositionMs(
        currentPositionMs: Long,
        lastKnownPositionMs: Long,
        highWaterPositionMs: Long?,
        durationMs: Long,
        playbackState: Int
    ): Long {
        if (playbackState == Player.STATE_ENDED) return 0L
        val best = maxOf(
            currentPositionMs.coerceAtLeast(0L),
            lastKnownPositionMs.coerceAtLeast(0L),
            (highWaterPositionMs ?: 0L).coerceAtLeast(0L)
        )
        if (durationMs > END_GUARD_MS && best >= durationMs - END_GUARD_MS) {
            return (durationMs - END_GUARD_MS).coerceAtLeast(0L)
        }
        return best
    }
}

/**
 * 整列自然播完自动归位第 1 首待命 + 统一播放入口末曲尾端兜底重播策略（纯函数，便于单测）：
 * - 仅整列自然播完且无后续步骤、非限时/睡眠停播、队列非空时进入待命；
 * - 待命态、STATE_ENDED 或处于最后一首末尾 500ms 内时，统一从第 1 首 00:00 重新起播。
 */
object QueueEndStandbyPolicy {

    const val TRACK_END_RESTART_THRESHOLD_MS: Long = 500L

    /** 是否应在整列自然播完收尾时归位第 1 首进入静默暂停待命态 */
    fun shouldEnterQueueEndStandby(
        isNaturalQueueEnd: Boolean,
        hasNextStep: Boolean,
        isTimedOrSleepStop: Boolean,
        queueSize: Int
    ): Boolean {
        return isNaturalQueueEnd && !hasNextStep && !isTimedOrSleepStop && queueSize > 0
    }

    /** 统一播放入口兜底：是否需要放弃原断点、从第 1 首 00:00 重新起播 */
    fun shouldRestartQueueFromBeginning(
        queueSize: Int,
        currentIndex: Int,
        playbackState: Int,
        currentPositionMs: Long,
        durationMs: Long,
        queueEndedStandby: Boolean
    ): Boolean {
        if (queueSize <= 0) return false
        if (queueEndedStandby) return true
        if (playbackState == Player.STATE_ENDED) return true
        if (currentIndex == queueSize - 1 && durationMs > 0L &&
            currentPositionMs >= (durationMs - TRACK_END_RESTART_THRESHOLD_MS).coerceAtLeast(0L)
        ) {
            return true
        }
        return false
    }

    /**
     * 是否存在已加载且未彻底停止的曲目会话（含普通手动暂停）；
     * 整列播完进入待命态后必须为 false，确保锁屏快捷播控页自动退出且息屏不误弹。
     */
    fun hasLoadedTrackSession(
        queueEndedStandby: Boolean,
        currentIndex: Int,
        queueSize: Int,
        playbackState: Int
    ): Boolean {
        return !queueEndedStandby &&
            currentIndex in 0 until queueSize &&
            playbackState != Player.STATE_IDLE
    }

    /** 整列自然播完归位待命的纯状态机演练结果（用于验证账本零新增与锁屏可正常关闭） */
    data class QueueEndStandbyResult(
        val enterStandby: Boolean,
        val targetIndex: Int,
        val targetPositionMs: Long,
        val playLogStartedCount: Int,
        val hasLoadedTrackSession: Boolean
    )

    /**
     * 整列自然播完的分支推演：
     * - 进入待命时归位 index=0、position=0ms、账本零新增（不触发 onTrackStarted）；
     * - 待命态下即使播放器 prepare 到 STATE_READY，hasLoadedTrackSession 仍为 false。
     */
    fun resolveEndOfQueueTransition(
        isNaturalQueueEnd: Boolean,
        hasNextStep: Boolean,
        isTimedOrSleepStop: Boolean,
        queueSize: Int,
        currentIndex: Int,
        playbackState: Int = Player.STATE_READY
    ): QueueEndStandbyResult {
        val enterStandby = shouldEnterQueueEndStandby(
            isNaturalQueueEnd = isNaturalQueueEnd,
            hasNextStep = hasNextStep,
            isTimedOrSleepStop = isTimedOrSleepStop,
            queueSize = queueSize
        )
        return if (enterStandby) {
            QueueEndStandbyResult(
                enterStandby = true,
                targetIndex = 0,
                targetPositionMs = 0L,
                playLogStartedCount = 0,
                hasLoadedTrackSession = hasLoadedTrackSession(
                    queueEndedStandby = true,
                    currentIndex = 0,
                    queueSize = queueSize,
                    playbackState = playbackState
                )
            )
        } else {
            QueueEndStandbyResult(
                enterStandby = false,
                targetIndex = currentIndex,
                targetPositionMs = 0L,
                playLogStartedCount = 0,
                hasLoadedTrackSession = hasLoadedTrackSession(
                    queueEndedStandby = false,
                    currentIndex = currentIndex,
                    queueSize = queueSize,
                    playbackState = playbackState
                )
            )
        }
    }
}

/**
 * 在线流断连/直链过期自动重连防死循环守卫：
 * - 单曲最多允许自动重连 [maxRetries] 次（默认 2 次）；
 * - 切到新单元或成功进入 STATE_READY 后自动清零。
 */
class StreamReconnectGuard(
    val maxRetries: Int = DEFAULT_MAX_RETRIES
) {
    companion object {
        const val DEFAULT_MAX_RETRIES = 2
    }

    private var activeUnitKey: String? = null
    private var retryCount: Int = 0

    /**
     * 尝试消耗一次自动重连额度：
     * - 允许重试时返回当前第几次重试（1..maxRetries）；
     * - 超过上限返回 null，调用方应中止自动重连避免死循环。
     */
    @Synchronized
    fun tryConsumeRetry(unitKey: String): Int? {
        if (activeUnitKey != unitKey) {
            activeUnitKey = unitKey
            retryCount = 0
        }
        if (retryCount >= maxRetries) return null
        retryCount++
        return retryCount
    }

    /** 播放器成功进入 STATE_READY 稳定出声后清零重试计数 */
    @Synchronized
    fun onPlaybackReady() {
        retryCount = 0
    }

    @Synchronized
    fun reset() {
        activeUnitKey = null
        retryCount = 0
    }

    @Synchronized
    fun currentRetryCount(unitKey: String): Int =
        if (activeUnitKey == unitKey) retryCount else 0
}

/**
 * 网盘在线直连流「连接/缓冲停滞」看门狗：
 * - 连续 [timeoutMs] 毫秒既无缓冲位置推进也未进入 READY，则判定停滞需要熔断；
 * - 切歌/暂停/停止/手动 seek 后由调用方 reset()，不误伤正常加载。
 */
class NetdiskStreamStallGuard(
    val timeoutMs: Long = DEFAULT_STALL_TIMEOUT_MS
) {
    companion object {
        const val DEFAULT_STALL_TIMEOUT_MS = 15_000L
    }

    private var activeKey: String? = null
    private var lastProgressAtMs: Long = 0L
    private var lastProgressPosition: Long = -1L

    @Synchronized
    fun onUnitStarted(unitKey: String, nowMs: Long) {
        activeKey = unitKey
        lastProgressAtMs = nowMs
        lastProgressPosition = -1L
    }

    /** 采样播放器进展：READY 或 buffered/current 位置推进均视为有效进展 */
    @Synchronized
    fun onProgressSample(nowMs: Long, progressPositionMs: Long, isReady: Boolean) {
        if (activeKey == null) return
        if (isReady || progressPositionMs > lastProgressPosition) {
            lastProgressPosition = maxOf(progressPositionMs, 0L)
            lastProgressAtMs = nowMs
        }
    }

    @Synchronized
    fun shouldAbort(nowMs: Long, isWaitingForBuffer: Boolean): Boolean {
        if (activeKey == null) return false
        if (!isWaitingForBuffer) return false
        return nowMs - lastProgressAtMs >= timeoutMs
    }

    @Synchronized
    fun reset() {
        activeKey = null
        lastProgressAtMs = 0L
        lastProgressPosition = -1L
    }
}

/**
 * 冷启动实时播放现场恢复协调器（纯状态机，线程安全，便于 JVM 单测）：
 * - 强制全服务同时最多只有 1 个恢复任务在运行，杜绝 onCreate 与四入口点击并发启动双恢复；
 * - 恢复进行中若任一入口请求起播，不并发新任务，而是置 pendingAutoPlay=true 等当前恢复完成后立刻自动起播；
 * - 恢复进行中若被新点播/定时排课抢占，递增代际号并清空待播标记，确保旧快照晚到时被丢弃且不误清门禁。
 */
class PlaybackRestoreCoordinator {

    sealed class BeginDecision {
        /** 允许启动唯一恢复任务，持有本次有效代际号 */
        data class Start(val generation: Long) : BeginDecision()

        /** 已有恢复任务在运行，已合并（若 autoPlay=true 则已登记待播），调用方严禁再起新协程 */
        object Coalesced : BeginDecision()
    }

    private var generation: Long = 0L
    private var activeGeneration: Long? = null
    private var pendingAutoPlay: Boolean = false

    val isRestoring: Boolean
        @Synchronized get() = activeGeneration != null

    /** 请求开始一次恢复；若已有恢复在进行中则合并并按需提升待播标志 */
    @Synchronized
    fun beginOrCoalesce(autoPlay: Boolean): BeginDecision {
        if (activeGeneration != null) {
            if (autoPlay) pendingAutoPlay = true
            return BeginDecision.Coalesced
        }
        generation += 1L
        activeGeneration = generation
        pendingAutoPlay = autoPlay
        return BeginDecision.Start(generation)
    }

    /**
     * 任一播控入口在恢复期内触发“播放/继续”时调用：
     * - 若当前正在恢复，置 pendingAutoPlay=true 并返回 true（由调用方直接返回等待恢复自动起播）；
     * - 否则返回 false（走正常恢复/起播逻辑）。
     */
    @Synchronized
    fun requestAutoPlayIfRestoring(): Boolean {
        if (activeGeneration == null) return false
        pendingAutoPlay = true
        return true
    }

    /** 新播控目标（点播专辑/单曲、定时排课、服务销毁）抢占时调用：作废旧代际并清空待播标志 */
    @Synchronized
    fun cancelForPreempt(): Long {
        generation += 1L
        activeGeneration = null
        pendingAutoPlay = false
        return generation
    }

    /** 校验指定代际的恢复结果是否仍有效（未被抢占或过期） */
    @Synchronized
    fun shouldApplyResult(gen: Long): Boolean = activeGeneration == gen

    /** 消费指定有效代际对应的最终 autoPlay 决策并清零待播标志 */
    @Synchronized
    fun consumePendingAutoPlay(gen: Long): Boolean {
        if (activeGeneration != gen) return false
        val result = pendingAutoPlay
        pendingAutoPlay = false
        return result
    }

    /** 仅当仍为当前有效代际时才复位恢复门禁，杜绝过期协程 finally 提前解锁 */
    @Synchronized
    fun finish(gen: Long): Boolean {
        if (activeGeneration != gen) return false
        activeGeneration = null
        pendingAutoPlay = false
        return true
    }
}

/**
 * 串播单元起播偏移（startPositionMs）一次性消费策略（纯函数，便于 JVM 单测）：
 * - 每个队列下标的续播偏移仅在首次自动切入或首次起播时消费一次；
 * - 同场循环回到同一 index 或手动重播时归 0L；
 * - 若该单元因网络抖动/403 在进入 STATE_READY 前触发重试，由播放器保留 activeUnitResolvedStartPosMs 沿用，不重复经过本函数。
 */
object UnitStartPositionPolicy {
    fun resolveAutoAdvanceStartPositionMs(
        unitStartPositionMs: Long,
        targetIndex: Int,
        consumedIndices: Set<Int>
    ): Long {
        if (targetIndex in consumedIndices) return 0L
        return unitStartPositionMs.coerceAtLeast(0L)
    }
}

/**
 * 跨步骤切换策略（纯函数，便于 JVM 单测）：
 * - 跨步骤切入时清零前一步骤的临时手动倍速覆盖，确保新步骤按自身设定倍速生效；
 * - 手动切歌/播放列表点播跨入新步骤时，接续该步骤已编译的断点偏移（仅首次消费）；同步骤内切歌仍从 0L 起播。
 */
object StepTransitionPolicy {

    /**
     * 在 activeStepId 更新为 nextStepId 之前调用：
     * 仅当从已有有效步骤（previousStepId > 0L）切换到不同步骤时清零手动倍速覆盖。
     */
    fun resolveManualSpeedOverrideForStep(
        previousStepId: Long,
        nextStepId: Long,
        currentManualOverride: Float?
    ): Float? {
        return if (previousStepId > 0L && nextStepId != previousStepId) {
            null
        } else {
            currentManualOverride
        }
    }

    /**
     * 计算手动切歌/点播目标单元的起播位置：
     * - 跨步骤切换时委托 UnitStartPositionPolicy 一次性消费目标单元断点；
     * - 同一步骤内切换返回 0L。
     */
    fun resolveManualSwitchStartPositionMs(
        currentStepId: Long,
        targetStepId: Long,
        unitStartPositionMs: Long,
        targetIndex: Int,
        consumedIndices: Set<Int>
    ): Long {
        if (targetStepId == currentStepId) return 0L
        return UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(
            unitStartPositionMs = unitStartPositionMs,
            targetIndex = targetIndex,
            consumedIndices = consumedIndices
        )
    }
}

/**
 * 曲间停顿（gapMs）协调状态机（线程安全，带代际号防过期协程 finally 竞态）：
 * - 仅在同一步骤内（currentStepId == nextStepId）且下一曲有效时才等待 gapMs，跨步骤直接衔接；
 * - 停顿倒计时期间点击播放/暂停视为暂停：取消停顿、复位 inGapPause 并保留 pendingNextIndex 供恢复时直接播下一首；
 * - 切歌、停播、清队列、新开播等操作通过 cancelGap(preserveNextForResume = false) 立即清空 pendingNextIndex。
 */
class GapPauseCoordinator {

    private var generation: Long = 0L
    private var inGapPause: Boolean = false
    private var activeGapNextIndex: Int? = null
    private var pendingGapNextIndex: Int? = null

    val isInGapPause: Boolean
        @Synchronized get() = inGapPause

    val pendingNextIndex: Int?
        @Synchronized get() = pendingGapNextIndex

    /** 是否应在当前曲自然结束后等待 gapMs 静音停顿 */
    fun shouldWaitGapAfterTrack(
        gapMs: Long,
        currentStepId: Long?,
        nextStepId: Long?,
        nextIndex: Int,
        queueSize: Int
    ): Boolean {
        if (gapMs <= 0L) return false
        if (nextIndex !in 0 until queueSize) return false
        if (currentStepId != nextStepId) return false
        return true
    }

    /** 点击 togglePlayPause 时是否应视为暂停（播放器出声中或正处于曲间停顿倒计时） */
    @Synchronized
    fun shouldPauseOnToggle(isPlayerPlaying: Boolean, isGapJobActive: Boolean): Boolean {
        return isPlayerPlaying || isGapJobActive || inGapPause
    }

    /** 开启新一轮曲间停顿倒计时，返回本次停顿的唯一代际号 */
    @Synchronized
    fun beginGap(nextIndex: Int): Long {
        generation += 1L
        inGapPause = true
        activeGapNextIndex = nextIndex
        pendingGapNextIndex = null
        return generation
    }

    /** 仅当仍属于当前有效代际时复位 inGapPause，防止被取消的旧协程误清新一轮停顿 */
    @Synchronized
    fun finishGap(gen: Long): Boolean {
        if (gen != generation) return false
        inGapPause = false
        activeGapNextIndex = null
        return true
    }

    /**
     * 取消当前停顿并复位状态；返回值表示取消前是否处于停顿中。
     * - preserveNextForResume = true：停顿期暂停时保留待续播下一首下标（若重复暂停且当前不在停顿中，保持既有 pending 不被覆盖）
     * - preserveNextForResume = false：切歌/停播/清队列/新开播时彻底清空待续播下标
     */
    @Synchronized
    fun cancelGap(preserveNextForResume: Boolean): Boolean {
        val wasInGap = inGapPause
        if (preserveNextForResume) {
            if (wasInGap) {
                pendingGapNextIndex = activeGapNextIndex
            }
        } else {
            pendingGapNextIndex = null
        }
        generation += 1L
        inGapPause = false
        activeGapNextIndex = null
        return wasInGap
    }

    /** 消费并返回有效的待续播下一首下标（越界时安全返回 null） */
    @Synchronized
    fun consumePendingNextIndex(queueSize: Int): Int? {
        val next = pendingGapNextIndex
        pendingGapNextIndex = null
        return next?.takeIf { it in 0 until queueSize }
    }
}

/** 步骤到点淡出切换策略（纯函数，便于单测） */
object StepFadeOutPolicy {
    /** 淡出停播后若存在待衔接的同槽下一步，保持 WakeLock 持锁直至切入下一步，消除无锁切换空窗 */
    fun shouldReleaseWakeLockOnPause(hasNextStep: Boolean): Boolean = !hasNextStep
}
