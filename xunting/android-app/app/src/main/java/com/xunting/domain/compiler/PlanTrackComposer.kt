package com.xunting.domain.compiler

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.domain.schedule.SeqResumeState
import com.xunting.domain.schedule.SlidingWindowCalculator
import java.util.Random

/**
 * 按计划模式把目录曲目编排成一次播放序列（纯逻辑，可单测）。
 */
data class ComposedTracks(
    /** 本次实际播放顺序 */
    val tracks: List<TrackEntity>,
    /** 从第几首开始（顺序续播用） */
    val startIndex: Int = 0,
    /** 经续播回退计算后的起播位置毫秒（顺序续播断点） */
    val startPositionMs: Long = 0L,
    /** 回退前的原始数据库断点毫秒（用于初始化高水位防倒退） */
    val originPositionMs: Long = 0L,
    /** 本次结束后应推进到的游标 */
    val nextCursorIndex: Int = 0,
    /** 是否已触底（滑动窗口原地停留） */
    val atEnd: Boolean = false
)

/**
 * 顺序续播完整展开结果：同时携带每一项对应的原目录 0-based 真实下标，
 * 保证折返循环与冷启动恢复时落库 cursorIndex 绝不错位。
 */
data class SeqResumeComposition(
    val tracks: List<TrackEntity>,
    val trackIndices: List<Int>,
    val startIndex: Int,
    val startPositionMs: Long,
    val originPositionMs: Long
)

object PlanTrackComposer {

    /** 单步展开上限，防止「超长目录 + 多轮循环」把队列撑爆 */
    const val MAX_UNITS = 400

    /**
     * 顺序续播完整展开：支持全部 5 种 StepStopType 与 loopAtEnd（播完到尾是否折返循环）。
     */
    fun composeSeqResume(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        folderDefaultSpeed: Float = 1.0f
    ): SeqResumeComposition? {
        if (tracks.isEmpty()) return null
        val rewindMs = PlanModeParams.resumeRewindMs(plan.modeParamsJson)
        val loopAtEnd = PlanModeParams.loopAtEnd(plan.modeParamsJson)
        val (startIndex, startPosMs) = SeqResumeState.resolveStartState(
            cursorIndex = plan.cursorIndex,
            positionMs = plan.positionMs,
            totalTracks = tracks.size,
            rewindMs = rewindMs
        )
        val originPosMs = plan.positionMs.coerceAtLeast(0L)
        val indexed = tracks.mapIndexed { idx, track -> idx to track }
        val baseSequence = if (loopAtEnd) {
            indexed.drop(startIndex) + indexed.take(startIndex)
        } else {
            indexed.drop(startIndex)
        }
        val expanded = applyStepStopTypeIndexed(
            list = baseSequence,
            step = step,
            folderDefaultSpeed = folderDefaultSpeed,
            allowLoop = loopAtEnd,
            firstStartOffsetMs = startPosMs
        )
        if (expanded.isEmpty()) return null
        return SeqResumeComposition(
            tracks = expanded.map { it.second },
            trackIndices = expanded.map { it.first },
            startIndex = startIndex,
            startPositionMs = startPosMs,
            originPositionMs = originPosMs
        )
    }

    fun compose(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        seed: Long = 0L,
        folderDefaultSpeed: Float = 1.0f
    ): ComposedTracks? {
        if (tracks.isEmpty()) return null
        return when (plan.playMode) {
            PlaybackMode.SEQ_RESUME -> {
                val rewindMs = PlanModeParams.resumeRewindMs(plan.modeParamsJson)
                val (index, position) = SeqResumeState.resolveStartState(
                    cursorIndex = plan.cursorIndex,
                    positionMs = plan.positionMs,
                    totalTracks = tracks.size,
                    rewindMs = rewindMs
                )
                ComposedTracks(
                    tracks = tracks,
                    startIndex = index,
                    startPositionMs = position,
                    originPositionMs = plan.positionMs.coerceAtLeast(0L),
                    nextCursorIndex = index
                )
            }

            PlaybackMode.SLIDING_WINDOW -> {
                val slice = SlidingWindowCalculator.calculateWindow(
                    totalTracks = tracks.size,
                    windowSize = plan.windowSize,
                    stepSize = plan.stepSize,
                    cursorIndex = plan.cursorIndex
                ) ?: return null
                val indices = (slice.startIndex until slice.endExclusive).toList()
                val expanded = SlidingWindowCalculator.expandWindowTracks(
                    sliceIndices = indices,
                    startIndex = slice.startIndex,
                    stepSize = plan.stepSize,
                    windowSize = plan.windowSize,
                    oldTrackRepeat = plan.oldTrackRepeat,
                    newTrackRepeat = plan.newTrackRepeat
                )
                ComposedTracks(
                    tracks = applyStepStopType(expanded.map { tracks[it] }, step, folderDefaultSpeed),
                    nextCursorIndex = slice.nextCursorIndex,
                    atEnd = slice.isAtEnd
                )
            }

            PlaybackMode.SHUFFLE -> ComposedTracks(
                tracks = composeShuffle(tracks, step, seed, folderDefaultSpeed),
                nextCursorIndex = plan.cursorIndex
            )

            PlaybackMode.EBBINGHAUS -> null // 由 SlotSessionCompiler 适配旧艾宾浩斯算法

            // ALL 与历史 FIXED_LOOP 等价：顺序全播（支持 loopAtEnd 控制到尾是否折返循环）
            else -> {
                val loopAtEnd = PlanModeParams.loopAtEnd(plan.modeParamsJson)
                val expanded = applyStepStopTypeIndexed(
                    list = tracks.mapIndexed { idx, t -> idx to t },
                    step = step,
                    folderDefaultSpeed = folderDefaultSpeed,
                    allowLoop = loopAtEnd
                )
                ComposedTracks(
                    tracks = expanded.map { it.second },
                    nextCursorIndex = plan.cursorIndex
                )
            }
        }
    }

    /**
     * 随机抽取展开：
     * - BY_PER_TRACK：洗牌一次后每首连播 N 遍
     * - BY_ROUNDS / BY_TOTAL_PLAYS / BY_DURATION / BY_DURATION_HARD：每轮基于完整目录重新洗牌，
     *   当曲目数 >= 2 时保证新一轮第 1 首与上一轮最后 1 首不同（防跨轮首尾连播重复）
     * - 全部受 MAX_UNITS 上限兜底，不碰心跳与任何进度/断点落盘
     */
    private fun composeShuffle(
        tracks: List<TrackEntity>,
        step: ScheduleStepEntity,
        seed: Long,
        folderDefaultSpeed: Float
    ): List<TrackEntity> {
        if (tracks.isEmpty()) return emptyList()
        val rng = Random(seed)
        return when (step.stopType) {
            StepStopType.BY_PER_TRACK -> {
                val firstRound = shuffleRound(tracks, rng, null)
                val count = step.repeatCount.coerceAtLeast(1).coerceAtMost(20)
                val result = ArrayList<TrackEntity>(minOf(firstRound.size * count, MAX_UNITS))
                for (track in firstRound) {
                    repeat(count) {
                        if (result.size >= MAX_UNITS) return result
                        result.add(track)
                    }
                }
                result
            }
            StepStopType.BY_ROUNDS -> {
                val times = step.repeatCount.coerceAtLeast(1).coerceAtMost(20)
                val result = ArrayList<TrackEntity>(minOf(tracks.size * times, MAX_UNITS))
                var lastTrackId: Long? = null
                repeat(times) {
                    val round = shuffleRound(tracks, rng, lastTrackId)
                    for (track in round) {
                        if (result.size >= MAX_UNITS) return result
                        result.add(track)
                        lastTrackId = track.id
                    }
                }
                result
            }
            StepStopType.BY_TOTAL_PLAYS -> {
                val target = step.repeatCount.coerceAtLeast(1).coerceAtMost(MAX_UNITS)
                val result = ArrayList<TrackEntity>(target)
                var lastTrackId: Long? = null
                while (result.size < target) {
                    val round = shuffleRound(tracks, rng, lastTrackId)
                    for (track in round) {
                        if (result.size >= target) return result
                        result.add(track)
                        lastTrackId = track.id
                    }
                }
                result
            }
            else -> {
                val minutes = step.durationLimitMin.coerceAtLeast(1)
                val targetMs = (minutes + 15).toLong() * 60_000L
                val speed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
                val result = ArrayList<TrackEntity>(minOf(tracks.size * 2, MAX_UNITS))
                var accMs = 0L
                var lastTrackId: Long? = null
                while (result.size < MAX_UNITS && accMs < targetMs) {
                    val round = shuffleRound(tracks, rng, lastTrackId)
                    for (track in round) {
                        if (result.size >= MAX_UNITS) break
                        result.add(track)
                        lastTrackId = track.id
                        val durationMs = if (track.durationMs > 0L) track.durationMs else 180_000L
                        accMs += (durationMs / speed).toLong().coerceAtLeast(1L)
                    }
                }
                result
            }
        }
    }

    /**
     * 对完整候选目录执行一次洗牌，若指定了上一轮末曲 ID 且目录中存在其他不同 ID 曲目，
     * 随机交换一个不同 ID 曲目到首位以消除跨轮首尾连播重复。
     */
    private fun shuffleRound(
        tracks: List<TrackEntity>,
        rng: Random,
        avoidFirstTrackId: Long?
    ): List<TrackEntity> {
        if (tracks.size <= 1) return tracks.toList()
        val round = tracks.shuffled(rng).toMutableList()
        if (avoidFirstTrackId != null && round.first().id == avoidFirstTrackId) {
            val candidates = (1 until round.size).filter { round[it].id != avoidFirstTrackId }
            if (candidates.isNotEmpty()) {
                val swapIdx = candidates[rng.nextInt(candidates.size)]
                val tmp = round[0]
                round[0] = round[swapIdx]
                round[swapIdx] = tmp
            }
        }
        return round
    }

    /** 五种结束条件互斥：轮数 / 每首遍数 / 总首数 / 软时长 / 硬时长 */
    internal fun applyStepStopType(
        list: List<TrackEntity>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float
    ): List<TrackEntity> =
        applyStepStopTypeIndexed(
            list = list.mapIndexed { idx, t -> idx to t },
            step = step,
            folderDefaultSpeed = folderDefaultSpeed,
            allowLoop = true
        ).map { it.second }

    private fun applyStepStopTypeIndexed(
        list: List<Pair<Int, TrackEntity>>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float,
        allowLoop: Boolean,
        firstStartOffsetMs: Long = 0L
    ): List<Pair<Int, TrackEntity>> {
        if (list.isEmpty()) return emptyList()
        return when (step.stopType) {
            StepStopType.BY_ROUNDS -> {
                val rounds = if (allowLoop) step.repeatCount.coerceAtLeast(1) else 1
                repeatListIndexed(list, rounds)
            }
            StepStopType.BY_PER_TRACK -> perTrackRepeatIndexed(list, step.repeatCount.coerceAtLeast(1))
            StepStopType.BY_TOTAL_PLAYS -> {
                val count = step.repeatCount.coerceAtLeast(1)
                if (allowLoop) takePlaysIndexed(list, count) else list.take(count.coerceAtMost(MAX_UNITS))
            }
            else -> {
                if (allowLoop) {
                    expandToCoverDurationIndexed(list, step, folderDefaultSpeed, firstStartOffsetMs)
                } else {
                    list.take(MAX_UNITS)
                }
            }
        }
    }

    private fun repeatListIndexed(
        list: List<Pair<Int, TrackEntity>>,
        repeatCount: Int
    ): List<Pair<Int, TrackEntity>> {
        val times = repeatCount.coerceAtLeast(1).coerceAtMost(20)
        val result = ArrayList<Pair<Int, TrackEntity>>(minOf(list.size * times, MAX_UNITS))
        repeat(times) {
            for (item in list) {
                if (result.size >= MAX_UNITS) return result
                result.add(item)
            }
        }
        return result
    }

    /** 按总播放首数：循环列表直到累计 N 首（上限 MAX_UNITS） */
    private fun takePlaysIndexed(
        list: List<Pair<Int, TrackEntity>>,
        plays: Int
    ): List<Pair<Int, TrackEntity>> {
        val target = plays.coerceAtLeast(1).coerceAtMost(MAX_UNITS)
        val result = ArrayList<Pair<Int, TrackEntity>>(target)
        var index = 0
        while (result.size < target) {
            result.add(list[index % list.size])
            index++
        }
        return result
    }

    /** 单曲循环：每首连续播 N 遍，列表只过一遍 */
    private fun perTrackRepeatIndexed(
        list: List<Pair<Int, TrackEntity>>,
        times: Int
    ): List<Pair<Int, TrackEntity>> {
        val count = times.coerceAtLeast(1).coerceAtMost(20)
        val result = ArrayList<Pair<Int, TrackEntity>>(minOf(list.size * count, MAX_UNITS))
        for (item in list) {
            repeat(count) {
                if (result.size >= MAX_UNITS) return result
                result.add(item)
            }
        }
        return result
    }

    /** 按时长结束：按倍速折算，循环补齐到「目标时长 + 15 分钟余量」，仅以 MAX_UNITS 兜底避免极短单曲提前结束 */
    private fun expandToCoverDurationIndexed(
        list: List<Pair<Int, TrackEntity>>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float,
        firstStartOffsetMs: Long = 0L
    ): List<Pair<Int, TrackEntity>> {
        if (list.isEmpty()) return emptyList()
        val minutes = step.durationLimitMin.coerceAtLeast(1)
        val targetMs = (minutes + 15).toLong() * 60_000L
        val speed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
        val result = ArrayList<Pair<Int, TrackEntity>>(minOf(list.size * 2, MAX_UNITS))
        var accMs = 0L
        var first = true
        while (result.size < MAX_UNITS && accMs < targetMs) {
            for (item in list) {
                if (result.size >= MAX_UNITS) break
                result.add(item)
                val durationMs = if (item.second.durationMs > 0L) item.second.durationMs else 180_000L
                val effectiveMs = if (first && firstStartOffsetMs > 0L && firstStartOffsetMs < durationMs) {
                    durationMs - firstStartOffsetMs
                } else {
                    durationMs
                }
                first = false
                accMs += (effectiveMs / speed).toLong().coerceAtLeast(1L)
            }
        }
        return result
    }
}
