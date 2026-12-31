package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.StrategyStateEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.compiler.PlanTrackComposer
import com.xunting.domain.compiler.StepAdvancedPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 滑动窗口统一运行态（v2，覆盖 DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL 全部推进方式，零点不清零）：
 * - 持久化在 strategy_states 表的 daily_queue_snapshot_json 列中（按 planId 隔离，天然随 BackupManager 备份恢复）
 * - 毫秒断点复用 listening_plans.position_ms（已受 ScheduleSnapshotRepository.contentKey 隔离，避免心跳风暴）
 * - windowCursorIndex 用于校验窗口是否发生推进/切换；v1 老数据反序列化时自动为 null（向后兼容）
 */
@Serializable
data class SlidingRoundsRuntime(
    val v: Int = 2,
    /** 当前处于第几遍（0-based：0 表示第 1 遍，仅 BY_ROUNDS 语义使用） */
    val currentRound: Int = 0,
    /** 当前窗口展开序列中的曲目下标（0-based） */
    val trackIndexInWindow: Int = 0,
    /** 该运行态归属的窗口起点游标（用于跨日/按场推进后自动归零窗内进度） */
    val windowCursorIndex: Int? = null
)

/**
 * 编排出的单个播放单元对应的进度锚点：
 * - 播放中落盘（心跳/暂停/销毁）记录当前 (cursorIndex, currentRound, trackIndexInWindow, positionMs)
 * - 单曲播完（或距末尾 <= 3s）推进到 (nextCursorIndex, nextRound, nextTrackIndexInWindow, 0ms)
 */
@Serializable
data class SlidingRoundUnitMark(
    val cursorIndex: Int,
    val currentRound: Int,
    val trackIndexInWindow: Int,
    val nextCursorIndex: Int,
    val nextRound: Int,
    val nextTrackIndexInWindow: Int,
    /** 是否为当前窗口展开序列的最后一首（仅末首完播才触发遍数 +1 或满遍滑窗；null 兼容旧快照） */
    val isWindowLastTrack: Boolean? = null
) {
    /** 兼容旧快照缺省 isWindowLastTrack：显式值优先，旧数据按 nextTrackIndexInWindow == 0 推断 */
    fun resolvedIsWindowLastTrack(): Boolean = isWindowLastTrack ?: (
        nextTrackIndexInWindow == 0 &&
            (nextRound != currentRound || nextCursorIndex != cursorIndex || trackIndexInWindow > 0)
        )
}

/** 满遍模式单次会话编排结果 */
data class SlidingRoundsComposition(
    val tracks: List<TrackEntity>,
    val marks: List<SlidingRoundUnitMark>,
    /** 经计划级 resumeRewindSec 回退后的首曲起播位置 */
    val startPositionMs: Long,
    /** 回退前的原始数据库断点（用于初始化高水位防倒退） */
    val originPositionMs: Long
)

object SlidingRoundsCodec {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    fun encode(runtime: SlidingRoundsRuntime): String = json.encodeToString(
        runtime.copy(
            v = 2,
            currentRound = runtime.currentRound.coerceAtLeast(0),
            trackIndexInWindow = runtime.trackIndexInWindow.coerceAtLeast(0),
            windowCursorIndex = runtime.windowCursorIndex?.coerceAtLeast(0)
        )
    )

    fun decode(raw: String?): SlidingRoundsRuntime {
        if (raw.isNullOrBlank()) return SlidingRoundsRuntime()
        val parsed = runCatching { json.decodeFromString<SlidingRoundsRuntime>(raw) }.getOrNull()
            ?: return SlidingRoundsRuntime()
        return parsed.copy(
            currentRound = parsed.currentRound.coerceAtLeast(0),
            trackIndexInWindow = parsed.trackIndexInWindow.coerceAtLeast(0),
            windowCursorIndex = parsed.windowCursorIndex?.coerceAtLeast(0)
        )
    }
}

/** 读写 strategy_states 中的滑窗统一运行态（零 Room 迁移，零点不清零） */
class SlidingRoundsStore(private val db: XuntingDatabase) {

    suspend fun load(planId: Long): SlidingRoundsRuntime = withContext(Dispatchers.IO) {
        val state = db.strategyStateDao().getByItemId(planId)
        SlidingRoundsCodec.decode(state?.dailyQueueSnapshotJson)
    }

    suspend fun save(planId: Long, cursorIndex: Int, runtime: SlidingRoundsRuntime) = withContext(Dispatchers.IO) {
        val existing = db.strategyStateDao().getByItemId(planId)
        val safeCursor = cursorIndex.coerceAtLeast(0)
        db.strategyStateDao().upsert(
            StrategyStateEntity(
                scheduleItemId = planId,
                cursorIndex = safeCursor,
                lastAdvanceDate = existing?.lastAdvanceDate,
                ebbinghausHistoryJson = existing?.ebbinghausHistoryJson,
                dailyQueueSnapshotJson = SlidingRoundsCodec.encode(
                    runtime.copy(windowCursorIndex = safeCursor)
                ),
                dailySnapshotDate = null
            )
        )
    }

    suspend fun clear(planId: Long) = withContext(Dispatchers.IO) {
        db.strategyStateDao().deleteByItemId(planId)
    }
}

/**
 * 滑动窗口「遍数（BY_ROUNDS）」纯逻辑编排引擎：
 * - 跨场跨天严格从 (cursorIndex, currentRound, trackIndexInWindow, rewound positionMs) 接力续播，零点不清零
 * - 播完当前窗口第 targetRounds 遍的最后一首自动按步进推进 cursorIndex（沿用尾部落单不回绕规则）并重置为 (0, 0)
 * - 本场时间/数量仍有富余时，无缝继续展开下一窗口曲目
 */
object SlidingRoundsEngine {

    /** 计算某 cursorIndex 下单遍窗口展开后的曲目下标列表 */
    fun expandedWindowIndices(
        totalTracks: Int,
        windowSize: Int,
        stepSize: Int,
        oldTrackRepeat: Int,
        newTrackRepeat: Int,
        cursorIndex: Int
    ): Pair<WindowSliceResult, List<Int>>? {
        val slice = SlidingWindowCalculator.calculateWindow(
            totalTracks = totalTracks,
            windowSize = windowSize,
            stepSize = stepSize,
            cursorIndex = cursorIndex
        ) ?: return null
        val sliceIndices = (slice.startIndex until slice.endExclusive).toList()
        val expanded = SlidingWindowCalculator.expandWindowTracks(
            sliceIndices = sliceIndices,
            startIndex = slice.startIndex,
            stepSize = stepSize,
            windowSize = windowSize,
            oldTrackRepeat = oldTrackRepeat,
            newTrackRepeat = newTrackRepeat
        )
        if (expanded.isEmpty()) return null
        return slice to expanded
    }

    /**
     * 计算播完当前单元 (cursorIndex, currentRound, trackIndexInWindow) 后的下一状态：
     * - 未到窗口末曲：trackIndexInWindow + 1
     * - 到窗口末曲且未满 targetRounds：currentRound + 1，trackIndexInWindow 归 0
     * - 到窗口末曲且已满 targetRounds：推进到 slice.nextCursorIndex（尾部触底原地停留），归零 (0, 0)
     */
    fun nextStateAfterUnit(
        slice: WindowSliceResult,
        expandedSize: Int,
        targetRounds: Int,
        currentRound: Int,
        trackIndexInWindow: Int
    ): Triple<Int, Int, Int> {
        val safeTarget = targetRounds.coerceIn(PlanModeParams.MIN_TARGET_ROUNDS, PlanModeParams.MAX_TARGET_ROUNDS)
        val nextTrack = trackIndexInWindow + 1
        if (nextTrack < expandedSize) {
            return Triple(slice.startIndex, currentRound, nextTrack)
        }
        val nextRound = currentRound + 1
        if (nextRound < safeTarget) {
            return Triple(slice.startIndex, nextRound, 0)
        }
        return Triple(slice.nextCursorIndex, 0, 0)
    }

    /** 判断本次单元完播是否恰好完成一整遍（解耦编译期写死的 nextRound，仅认本窗展开末曲标记） */
    fun isFullRoundCompletion(mark: SlidingRoundUnitMark): Boolean =
        mark.resolvedIsWindowLastTrack()

    /**
     * 按当前步骤的停止条件展开连续播放序列，统一支持全部 4 种推进方式：
     * - BY_ROUNDS：满 targetRounds 遍后无缝推进下一窗口；
     * - DAILY / PER_TRIGGER / MANUAL：在当前窗口内接力续播并按停止条件同窗折返循环，绝不提前跳窗；
     * - 校验 runtime.windowCursorIndex：与当前窗口起点不一致时自动归零窗内进度与断点；
     * - resumeEnabled == false 时固定从窗首 00:00 起播（不应用 resumeRewindSec），但保留 BY_ROUNDS 已完成遍数；
     * - 完整支持 BY_PER_TRACK（每首连播 N 遍）。
     */
    fun compose(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        runtime: SlidingRoundsRuntime,
        folderDefaultSpeed: Float = 1.0f
    ): SlidingRoundsComposition? {
        if (tracks.isEmpty()) return null
        val params = PlanModeParams.parse(plan.modeParamsJson)
        val resumeEnabled = PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
        val isByRoundsAdvance = plan.windowAdvance == com.xunting.data.db.WindowAdvance.BY_ROUNDS
        val targetRounds = params.targetRounds.coerceIn(
            PlanModeParams.MIN_TARGET_ROUNDS,
            PlanModeParams.MAX_TARGET_ROUNDS
        )
        val rewindMs = params.resumeRewindSec.coerceIn(
            PlanModeParams.MIN_RESUME_REWIND_SEC,
            PlanModeParams.MAX_RESUME_REWIND_SEC
        ) * 1_000L

        var cursor = plan.cursorIndex.coerceIn(0, tracks.lastIndex)
        val firstWindow = expandedWindowIndices(
            totalTracks = tracks.size,
            windowSize = plan.windowSize,
            stepSize = plan.stepSize,
            oldTrackRepeat = plan.oldTrackRepeat,
            newTrackRepeat = plan.newTrackRepeat,
            cursorIndex = cursor
        ) ?: return null

        // 若运行态记录的归属窗口与当前窗口不一致，说明窗口已推进/切换，自动归零窗内进度与断点
        val windowMismatched = runtime.windowCursorIndex != null && runtime.windowCursorIndex != cursor
        var round = when {
            windowMismatched || !isByRoundsAdvance -> 0
            else -> runtime.currentRound.coerceIn(0, targetRounds - 1)
        }
        var trackIdxInWin = if (windowMismatched || !resumeEnabled) {
            0
        } else {
            runtime.trackIndexInWindow.coerceIn(0, firstWindow.second.lastIndex)
        }

        val originPosMs = if (windowMismatched || !resumeEnabled) 0L else plan.positionMs.coerceAtLeast(0L)
        val startPosMs = if (!resumeEnabled) 0L else (originPosMs - rewindMs).coerceAtLeast(0L)

        val speed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
        val resultTracks = mutableListOf<TrackEntity>()
        val resultMarks = mutableListOf<SlidingRoundUnitMark>()

        val isDuration = step.stopType == StepStopType.BY_DURATION || step.stopType == StepStopType.BY_DURATION_HARD
        val isPerTrack = step.stopType == StepStopType.BY_PER_TRACK
        val perTrackRepeatCount = if (isPerTrack) step.repeatCount.coerceIn(1, 20) else 1
        val targetDurationMs = if (isDuration) (step.durationLimitMin.coerceAtLeast(1) + 15).toLong() * 60_000L else 0L
        val targetUnits = when (step.stopType) {
            StepStopType.BY_TOTAL_PLAYS -> step.repeatCount.coerceAtLeast(1).coerceAtMost(PlanTrackComposer.MAX_UNITS)
            StepStopType.BY_ROUNDS -> {
                val baseLen = firstWindow.second.size
                (baseLen * step.repeatCount.coerceAtLeast(1)).coerceAtMost(PlanTrackComposer.MAX_UNITS)
            }
            StepStopType.BY_PER_TRACK -> {
                val baseLen = firstWindow.second.size
                (baseLen * perTrackRepeatCount).coerceAtMost(PlanTrackComposer.MAX_UNITS)
            }
            else -> PlanTrackComposer.MAX_UNITS
        }

        var accWallMs = 0L
        while (resultTracks.size < PlanTrackComposer.MAX_UNITS) {
            if (isDuration) {
                if (accWallMs >= targetDurationMs && resultTracks.isNotEmpty()) break
            } else {
                if (resultTracks.size >= targetUnits) break
            }

            val windowPair = expandedWindowIndices(
                totalTracks = tracks.size,
                windowSize = plan.windowSize,
                stepSize = plan.stepSize,
                oldTrackRepeat = plan.oldTrackRepeat,
                newTrackRepeat = plan.newTrackRepeat,
                cursorIndex = cursor
            ) ?: break
            val (slice, expanded) = windowPair
            val safeTrackIdx = trackIdxInWin.coerceIn(0, expanded.lastIndex)
            val track = tracks[expanded[safeTrackIdx]]
            val (nextCursor, nextRound, nextTrackIdx) = if (isByRoundsAdvance) {
                nextStateAfterUnit(
                    slice = slice,
                    expandedSize = expanded.size,
                    targetRounds = targetRounds,
                    currentRound = round,
                    trackIndexInWindow = safeTrackIdx
                )
            } else {
                // DAILY / PER_TRIGGER / MANUAL：同窗内循环，不自动推进 plan.cursorIndex
                val nextTrack = safeTrackIdx + 1
                if (nextTrack < expanded.size) {
                    Triple(slice.startIndex, 0, nextTrack)
                } else {
                    Triple(slice.startIndex, 0, 0)
                }
            }

            val emitCount = if (isPerTrack) perTrackRepeatCount else 1
            for (rep in 0 until emitCount) {
                if (resultTracks.size >= PlanTrackComposer.MAX_UNITS) break
                val isLastRep = rep == emitCount - 1
                resultTracks += track
                resultMarks += if (isLastRep) {
                    SlidingRoundUnitMark(
                        cursorIndex = slice.startIndex,
                        currentRound = round,
                        trackIndexInWindow = safeTrackIdx,
                        nextCursorIndex = nextCursor,
                        nextRound = nextRound,
                        nextTrackIndexInWindow = nextTrackIdx,
                        isWindowLastTrack = (safeTrackIdx + 1 >= expanded.size)
                    )
                } else {
                    // 非末遍播完仍停留在同一窗内单元，确保中途打断或未播满 N 遍时不跳过该首
                    SlidingRoundUnitMark(
                        cursorIndex = slice.startIndex,
                        currentRound = round,
                        trackIndexInWindow = safeTrackIdx,
                        nextCursorIndex = slice.startIndex,
                        nextRound = round,
                        nextTrackIndexInWindow = safeTrackIdx,
                        isWindowLastTrack = false
                    )
                }

                val durMs = if (track.durationMs > 0L) track.durationMs else 180_000L
                val effectiveDurMs = if (resultTracks.size == 1 && startPosMs > 0L && startPosMs < durMs) {
                    durMs - startPosMs
                } else {
                    durMs
                }
                accWallMs += (effectiveDurMs / speed).toLong()
            }

            cursor = nextCursor
            round = nextRound
            trackIdxInWin = nextTrackIdx
        }

        if (resultTracks.isEmpty()) return null
        return SlidingRoundsComposition(
            tracks = resultTracks,
            marks = resultMarks,
            startPositionMs = startPosMs,
            originPositionMs = originPosMs
        )
    }
}
