package com.xunting.domain.compiler

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.data.db.XuntingDatabase
import com.xunting.domain.schedule.CrossDayPreview
import com.xunting.domain.schedule.EbbinghausPlanner
import com.xunting.domain.schedule.SlidingRoundsCodec
import com.xunting.domain.schedule.SlidingRoundsEngine
import com.xunting.domain.schedule.SlidingRoundsRuntime
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import java.time.LocalDate

@Serializable
data class StepPreviewItem(val title: String, val durationMs: Long)

/** 步骤播放预览：按当前结束条件展开后的曲目与总时长（墙钟，含倍速折算） */
@Serializable
data class StepPreview(
    val items: List<StepPreviewItem>,
    val totalCount: Int,
    val totalWallMs: Long,
    val truncated: Boolean = false,
    val note: String? = null,
    /** 预览使用了跨日虚拟推进（不写库） */
    val pendingCrossDay: Boolean = false
)

/** 跨日预览上下文：虚拟计划 + 艾宾浩斯预生成队列 */
data class StepPreviewContext(
    val plan: ListeningPlanEntity,
    val pendingCrossDay: Boolean,
    val ebbinghausTracks: List<TrackEntity>? = null
)

object StepPreviewCalculator {
    const val MAX_PREVIEW_ITEMS = 30

    fun calculate(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        maxItems: Int = MAX_PREVIEW_ITEMS,
        folderDefaultSpeed: Float = 1.0f,
        ebbinghausTracks: List<TrackEntity>? = null,
        pendingCrossDay: Boolean = false,
        slidingRoundsRuntime: SlidingRoundsRuntime? = null
    ): StepPreview? {
        if (tracks.isEmpty() && ebbinghausTracks.isNullOrEmpty()) return null

        val ordered = when {
            plan.playMode == PlaybackMode.EBBINGHAUS -> {
                val pool = ebbinghausTracks ?: return null
                PlanTrackComposer.applyStepStopType(pool, step, folderDefaultSpeed)
            }
            plan.playMode == PlaybackMode.SLIDING_WINDOW -> {
                val effectiveRuntime = if (pendingCrossDay) {
                    SlidingRoundsRuntime(v = 2, windowCursorIndex = plan.cursorIndex)
                } else {
                    slidingRoundsRuntime ?: SlidingRoundsRuntime()
                }
                SlidingRoundsEngine.compose(
                    plan = plan,
                    step = step,
                    tracks = tracks,
                    runtime = effectiveRuntime,
                    folderDefaultSpeed = folderDefaultSpeed
                )?.tracks ?: return null
            }
            plan.playMode == PlaybackMode.SEQ_RESUME -> {
                PlanTrackComposer.composeSeqResume(
                    plan = plan,
                    step = step,
                    tracks = tracks,
                    folderDefaultSpeed = folderDefaultSpeed
                )?.tracks ?: return null
            }
            else -> {
                PlanTrackComposer.compose(
                    plan, step, tracks,
                    folderDefaultSpeed = folderDefaultSpeed
                )?.tracks ?: return null
            }
        }
        if (ordered.isEmpty()) return null

        val speed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
        val notes = mutableListOf<String>()
        if (plan.playMode == PlaybackMode.SHUFFLE) notes += "随机模式，实际播放顺序可能不同"
        if (plan.playMode == PlaybackMode.SEQ_RESUME) {
            notes += "从第 ${plan.cursorIndex + 1} 集续播"
        }
        if (plan.playMode == PlaybackMode.SLIDING_WINDOW) {
            val slidingResumeEnabled = PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
            if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
                val targetRounds = PlanModeParams.targetRounds(plan.modeParamsJson)
                val currentRound = if (pendingCrossDay) {
                    0
                } else {
                    (slidingRoundsRuntime?.currentRound ?: 0).coerceIn(0, (targetRounds - 1).coerceAtLeast(0))
                }
                notes += "满遍推进：当前第 ${currentRound + 1}/$targetRounds 遍"
            } else if (slidingResumeEnabled && !pendingCrossDay && (slidingRoundsRuntime?.trackIndexInWindow ?: 0) > 0) {
                notes += "窗内第 ${(slidingRoundsRuntime?.trackIndexInWindow ?: 0) + 1} 首续播"
            }
        }
        if (plan.playMode == PlaybackMode.EBBINGHAUS) notes += "按今日复习队列"

        var shown = ordered
        var totalWall = ordered.sumOf { wallMs(it, speed) }
        var totalCount = ordered.size
        if (step.stopType == StepStopType.BY_DURATION ||
            step.stopType == StepStopType.BY_DURATION_HARD
        ) {
            val minutes = step.durationLimitMin.coerceAtLeast(1)
            val limitMs = minutes * 60_000L
            var acc = 0L
            val trimmed = mutableListOf<TrackEntity>()
            for (track in ordered) {
                if (acc >= limitMs) break
                trimmed += track
                acc += wallMs(track, speed)
            }
            shown = trimmed
            totalCount = trimmed.size
            totalWall = minOf(acc, limitMs)
            notes += if (step.stopType == StepStopType.BY_DURATION_HARD) {
                "到 $minutes 分钟立刻停止，列表不足会自动循环"
            } else {
                "到 $minutes 分钟播完当前这首停止，列表不足会自动循环"
            }
        }

        return StepPreview(
            items = shown.take(maxItems).map { StepPreviewItem(it.title, wallMs(it, speed)) },
            totalCount = totalCount,
            totalWallMs = totalWall,
            truncated = shown.size > maxItems,
            note = notes.takeIf { it.isNotEmpty() }?.joinToString("；"),
            pendingCrossDay = pendingCrossDay
        )
    }

    private fun wallMs(track: TrackEntity, speed: Float): Long {
        val duration = if (track.durationMs > 0L) track.durationMs else 180_000L
        return (duration / speed).toLong()
    }
}

/** 跨日虚拟预览（纯内存）：双端计划卡片与 PREVIEW_STEP 共用 */
object StepPreviewPlanner {
    private val json = Json { ignoreUnknownKeys = true }

    fun context(
        plan: ListeningPlanEntity,
        tracks: List<TrackEntity>,
        today: String,
        ebbinghausHistoryJson: String? = null,
        ebbinghausCursorIndex: Int? = null,
        ebbinghausLastAdvanceDate: String? = null
    ): StepPreviewContext {
        return when (plan.playMode) {
            PlaybackMode.SLIDING_WINDOW -> {
                val cross = CrossDayPreview.sliding(plan, tracks.size, today)
                StepPreviewContext(cross.plan, cross.pending)
            }

            PlaybackMode.EBBINGHAUS -> {
                val effectiveLast = CrossDayPreview.resolveEbbinghausLastDate(
                    plan.lastPlayedDate,
                    ebbinghausLastAdvanceDate
                )
                val cross = CrossDayPreview.ebbinghaus(
                    plan, ebbinghausLastAdvanceDate, today
                )
                val params = plan.modeParamsJson
                    ?.let { runCatching { json.decodeFromString<ModeParams>(it) }.getOrNull() }
                    ?: ModeParams()
                val result = EbbinghausPlanner.plan(
                    tracks = tracks,
                    historyJson = ebbinghausHistoryJson,
                    cursorIndex = ebbinghausCursorIndex ?: plan.cursorIndex,
                    lastAdvanceDate = effectiveLast,
                    params = params,
                    todayIso = today,
                    dayIndex = plan.ebbinghausDayIndex
                )
                StepPreviewContext(
                    plan = if (result != null) {
                        cross.plan.copy(
                            ebbinghausDayIndex = result.nextDayIndex,
                            lastPlayedDate = today
                        )
                    } else {
                        cross.plan
                    },
                    pendingCrossDay = cross.pending,
                    ebbinghausTracks = result?.tracks
                )
            }

            else -> StepPreviewContext(plan, false)
        }
    }

    fun build(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        folderDefaultSpeed: Float,
        today: String,
        ebbinghausHistoryJson: String? = null,
        ebbinghausCursorIndex: Int? = null,
        ebbinghausLastAdvanceDate: String? = null,
        slidingRoundsRuntime: SlidingRoundsRuntime? = null
    ): StepPreview? {
        val ctx = context(
            plan, tracks, today,
            ebbinghausHistoryJson, ebbinghausCursorIndex, ebbinghausLastAdvanceDate
        )
        return StepPreviewCalculator.calculate(
            plan = ctx.plan,
            step = step,
            tracks = tracks,
            folderDefaultSpeed = folderDefaultSpeed,
            ebbinghausTracks = ctx.ebbinghausTracks,
            pendingCrossDay = ctx.pendingCrossDay,
            slidingRoundsRuntime = slidingRoundsRuntime
        )
    }
}

/** 从数据库加载计划曲目并生成预览（本地弹窗与网页 PREVIEW_STEP 共用） */
class StepPreviewBuilder(private val db: XuntingDatabase) {
    suspend fun build(
        planId: Long,
        stopType: String,
        repeatCount: Int,
        durationLimitMin: Int,
        speed: Float?,
        today: String = LocalDate.now().toString()
    ): StepPreview? = withContext(Dispatchers.IO) {
        val plan = db.listeningPlanDao().getById(planId) ?: return@withContext null
        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
        val folder = db.folderDao().getBySourceAndRelativePath(
            planSource,
            plan.sourceUri.trim('/')
        ) ?: return@withContext null
        val tracks = PlanTrackSelection.apply(
            plan,
            db.trackDao().getByFolderAndSource(folder.id, planSource)
        )
        val step = ScheduleStepEntity(
            slotId = 0L,
            orderIndex = 0,
            planId = planId,
            stopType = stopType.takeIf { it in StepStopType.ALL } ?: StepStopType.BY_DURATION,
            repeatCount = repeatCount,
            durationLimitMin = durationLimitMin,
            speed = speed
        )
        val state = db.strategyStateDao().getByItemId(plan.id)
        StepPreviewPlanner.build(
            plan = plan,
            step = step,
            tracks = tracks,
            folderDefaultSpeed = folder.defaultSpeed ?: 1.0f,
            today = today,
            ebbinghausHistoryJson = state?.ebbinghausHistoryJson,
            ebbinghausCursorIndex = state?.cursorIndex,
            ebbinghausLastAdvanceDate = state?.lastAdvanceDate,
            slidingRoundsRuntime = SlidingRoundsCodec.decode(state?.dailyQueueSnapshotJson)
        )
    }
}
