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

object PlanTrackComposer {

    /** 单步展开上限，防止「超长目录 + 多轮循环」把队列撑爆 */
    const val MAX_UNITS = 400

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
                tracks = applyStepStopType(tracks.shuffled(Random(seed)), step, folderDefaultSpeed),
                nextCursorIndex = plan.cursorIndex
            )

            PlaybackMode.EBBINGHAUS -> null // 由 SlotSessionCompiler 适配旧艾宾浩斯算法

            // ALL 与历史 FIXED_LOOP 等价：顺序全播
            else -> ComposedTracks(
                tracks = applyStepStopType(tracks, step, folderDefaultSpeed),
                nextCursorIndex = plan.cursorIndex
            )
        }
    }

    /** 五种结束条件互斥：轮数 / 每首遍数 / 总首数 / 软时长 / 硬时长 */
    private fun applyStepStopType(
        list: List<TrackEntity>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float
    ): List<TrackEntity> =
        when (step.stopType) {
            StepStopType.BY_ROUNDS -> repeatList(list, step.repeatCount.coerceAtLeast(1))
            StepStopType.BY_PER_TRACK -> perTrackRepeat(list, step.repeatCount.coerceAtLeast(1))
            StepStopType.BY_TOTAL_PLAYS -> takePlays(list, step.repeatCount.coerceAtLeast(1))
            else -> expandToCoverDuration(list, step, folderDefaultSpeed)
        }

    private fun repeatList(list: List<TrackEntity>, repeatCount: Int): List<TrackEntity> {
        val times = repeatCount.coerceAtLeast(1).coerceAtMost(20)
        val result = ArrayList<TrackEntity>(minOf(list.size * times, MAX_UNITS))
        repeat(times) {
            for (track in list) {
                if (result.size >= MAX_UNITS) return result
                result.add(track)
            }
        }
        return result
    }

    /** 按总播放首数：循环列表直到累计 N 首（上限 MAX_UNITS） */
    private fun takePlays(list: List<TrackEntity>, plays: Int): List<TrackEntity> {
        val target = plays.coerceAtLeast(1).coerceAtMost(MAX_UNITS)
        val result = ArrayList<TrackEntity>(target)
        var index = 0
        while (result.size < target) {
            result.add(list[index % list.size])
            index++
        }
        return result
    }

    /** 单曲循环：每首连续播 N 遍，列表只过一遍 */
    private fun perTrackRepeat(list: List<TrackEntity>, times: Int): List<TrackEntity> {
        val count = times.coerceAtLeast(1).coerceAtMost(20)
        val result = ArrayList<TrackEntity>(minOf(list.size * count, MAX_UNITS))
        for (track in list) {
            repeat(count) {
                if (result.size >= MAX_UNITS) return result
                result.add(track)
            }
        }
        return result
    }

    /** 按时长结束：按倍速折算，循环补齐到「目标时长 + 15 分钟余量」，避免队列提前播完 */
    private fun expandToCoverDuration(
        list: List<TrackEntity>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float
    ): List<TrackEntity> {
        val minutes = step.durationLimitMin.coerceAtLeast(1)
        val targetMs = (minutes + 15).toLong() * 60_000L
        val speed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
        val result = ArrayList<TrackEntity>(minOf(list.size * 2, MAX_UNITS))
        var accMs = 0L
        var rounds = 0
        while (result.size < MAX_UNITS && accMs < targetMs && rounds < 50) {
            for (track in list) {
                if (result.size >= MAX_UNITS) break
                result.add(track)
                val durationMs = if (track.durationMs > 0L) track.durationMs else 180_000L
                accMs += (durationMs / speed).toLong()
            }
            rounds++
        }
        return result
    }
}
