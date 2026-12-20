package com.xunting.domain.compiler

import androidx.room.withTransaction
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StrategyStateEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.data.db.XuntingDatabase
import com.xunting.domain.schedule.EbbinghausPlanner
import com.xunting.domain.schedule.ManualReplayProgressPolicy
import com.xunting.domain.schedule.SlidingRoundUnitMark
import com.xunting.domain.schedule.SlidingRoundsEngine
import com.xunting.domain.schedule.SlidingRoundsStore
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * 一次时间槽触发后编译出的完整会话。
 */
data class CompiledSlotSession(
    val slotId: Long,
    val mode: ScheduleMode,
    val label: String,
    val plan: CompiledPlan,
    val steps: List<CompiledSlotStep>
)

/** 单个步骤的绑定信息：播放器据此在步骤结束时推进/保存进度 */
data class CompiledSlotStep(
    val stepId: Long,
    val planId: Long,
    val orderIndex: Int,
    val playMode: String,
    val windowAdvance: String,
    val nextCursorIndex: Int,
    val atEnd: Boolean,
    /** 该步骤首个单元在整条队列中的下标 */
    val unitStartIndex: Int = 0,
    /** 计划目录的曲目总数（顺序续播落库用） */
    val trackCount: Int = 0,
    /** SEQ_RESUME 切片起播时的原始目录偏移量（保证写回 cursorIndex 不错位） */
    val trackIndexOffset: Int = 0,
    /** 起播前原始断点（用于初始化高水位防倒退，覆盖 SEQ_RESUME / BY_ROUNDS / 当日接力） */
    val initialHighWaterPositionMs: Long = 0L,
    /** 滑窗 BY_ROUNDS 每个单元对应的进度锚点（与该步骤产出的 units 一一对应） */
    val slidingRoundMarks: List<SlidingRoundUnitMark> = emptyList(),
    /** 该步骤绑定的听众角色标签（JSON 数组，默认 "[]"） */
    val roleIdsJson: String = "[]"
)

/**
 * 时间槽会话编译器（SPEC 2.2 / 2.3 / 2.4）：
 * - 空目录/断网导致曲目为空时跳过该步且绝不修改进度
 * - DAILY / 艾宾浩斯按「当天首次实际播放」推进一次
 * - BY_ROUNDS 跨场跨天零点不清零，从 (cursorIndex, currentRound, trackIndexInWindow, rewound positionMs) 续播并无缝衔接下一窗口
 * - continueDaily 仅在 SLIDING_WINDOW + DAILY 生效，重映射晚场步骤参数并在尾巴后无缝追加晚场循环队列
 * - SEQ_RESUME 严格从 composed.startIndex 切片起播并挂接回退断点与高水位保护
 */
class SlotSessionCompiler(
    private val db: XuntingDatabase,
    private val speakerVol: Int = 50,
    private val headsetMaxVol: Int = 45,
    private val headsetSafetyCap: Int = 100
) {

    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    suspend fun compile(
        slotId: Long,
        today: String = LocalDate.now().toString(),
        dryRun: Boolean = false,
        seed: Long = System.currentTimeMillis(),
        onlyStepId: Long? = null,
        deferDailyAdvance: Boolean = false
    ): CompiledSlotSession? = withContext(Dispatchers.IO) {
        val slot = db.scheduleSlotDao().getById(slotId) ?: return@withContext null
        val steps = db.scheduleStepDao().getBySlot(slotId)
            .filter { it.enabled }
            .filter { onlyStepId == null || it.id == onlyStepId }
            .sortedBy { it.orderIndex }
        if (steps.isEmpty()) return@withContext null

        val units = mutableListOf<CompiledPlayUnit>()
        val bindings = mutableListOf<CompiledSlotStep>()
        val continueStore = ContinueDailyStore(db)
        val slidingRoundsStore = SlidingRoundsStore(db)
        val restoredPlanIds = mutableSetOf<Long>()

        for (step in steps) {
            val plan = db.listeningPlanDao().getById(step.planId) ?: continue
            val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
            val folder = db.folderDao().getBySourceAndRelativePath(
                planSource,
                plan.sourceUri.trim('/')
            ) ?: continue
            val tracks = PlanTrackSelection.apply(
                plan,
                db.trackDao().getByFolderAndSource(folder.id, planSource)
            )
            // 铁律：拉不到有效曲目时跳过本步，不改动任何进度字段
            if (tracks.isEmpty()) continue

            val effectivePlan = when {
                dryRun -> previewAdvancedPlan(plan, step, tracks, today)
                deferDailyAdvance -> ManualReplayProgressPolicy.previewForManual(
                    plan = plan,
                    playMode = plan.playMode,
                    totalTracks = tracks.size,
                    today = today
                )
                else -> applyDailyAdvanceOnce(plan, today, tracks.size)
            }

            // 当日接力：仅 SLIDING_WINDOW + DAILY 生效；重映射晚场步骤参数并接尾追加晚场循环队列
            if (ContinueDailyPolicy.eligible(effectivePlan.continueDaily, effectivePlan.playMode, effectivePlan.windowAdvance) &&
                effectivePlan.id !in restoredPlanIds
            ) {
                val restored = continueStore.load(effectivePlan.id, today)
                if (!restored.isNullOrEmpty()) {
                    val stepParams = stepModeParams(step)
                    val tailComposed = PlanTrackComposer.compose(
                        effectivePlan, step, tracks, seed,
                        folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
                    )
                    val tailUnits = buildStepUnits(
                        tracks = tailComposed?.tracks.orEmpty(),
                        folder = folder,
                        step = step,
                        stepParams = stepParams,
                        firstStartPositionMs = 0L
                    )
                    val merged = ContinueDailyComposer.remapAndAppend(
                        restoredUnits = restored,
                        tailUnits = tailUnits,
                        step = step,
                        folderDefaultSpeed = folder.defaultSpeed,
                        stepParams = stepParams,
                        resumeRewindMs = PlanModeParams.resumeRewindMs(effectivePlan.modeParamsJson)
                    )
                    if (merged.units.isNotEmpty()) {
                        val unitStart = units.size
                        units += merged.units
                        bindings += bindingOf(
                            step = step,
                            plan = effectivePlan,
                            nextCursor = tailComposed?.nextCursorIndex ?: effectivePlan.cursorIndex,
                            atEnd = tailComposed?.atEnd ?: false,
                            unitStartIndex = unitStart,
                            trackCount = tracks.size,
                            initialHighWaterPositionMs = merged.originFirstPositionMs
                        )
                        restoredPlanIds += effectivePlan.id
                        continue
                    }
                }
            }

            // 艾宾浩斯
            if (effectivePlan.playMode == PlaybackMode.EBBINGHAUS) {
                val (ordered, nextCursor, atEnd) = compileEbbinghaus(
                    step = step, plan = effectivePlan, folder = folder,
                    tracks = tracks, today = today, dryRun = dryRun
                ) ?: continue
                val unitStart = units.size
                val ebbParams = stepModeParams(step)
                units += buildStepUnits(
                    tracks = ordered,
                    folder = folder,
                    step = step,
                    stepParams = ebbParams,
                    firstStartPositionMs = 0L
                )
                bindings += bindingOf(
                    step = step,
                    plan = effectivePlan,
                    nextCursor = nextCursor,
                    atEnd = atEnd,
                    unitStartIndex = unitStart,
                    trackCount = tracks.size
                )
                continue
            }

            // 滑动窗口「遍数（BY_ROUNDS）」：跨场跨天零点不清零，带单元进度锚点支持满遍后无缝续接下一窗口
            if (effectivePlan.playMode == PlaybackMode.SLIDING_WINDOW &&
                effectivePlan.windowAdvance == WindowAdvance.BY_ROUNDS
            ) {
                val runtime = slidingRoundsStore.load(effectivePlan.id)
                val roundsComp = SlidingRoundsEngine.compose(
                    plan = effectivePlan,
                    step = step,
                    tracks = tracks,
                    runtime = runtime,
                    folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
                ) ?: continue
                val unitStart = units.size
                val stepParams = stepModeParams(step)
                units += buildStepUnits(
                    tracks = roundsComp.tracks,
                    folder = folder,
                    step = step,
                    stepParams = stepParams,
                    firstStartPositionMs = roundsComp.startPositionMs
                )
                bindings += bindingOf(
                    step = step,
                    plan = effectivePlan,
                    nextCursor = roundsComp.marks.lastOrNull()?.nextCursorIndex ?: effectivePlan.cursorIndex,
                    atEnd = false,
                    unitStartIndex = unitStart,
                    trackCount = tracks.size,
                    initialHighWaterPositionMs = roundsComp.originPositionMs,
                    slidingRoundMarks = roundsComp.marks
                )
                continue
            }

            val composed = PlanTrackComposer.compose(
                effectivePlan, step, tracks, seed,
                folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
            ) ?: continue
            // SEQ_RESUME 必须严格从 composed.startIndex 对应曲目切片起播，避免从第 0 首错播并挂错断点
            val startOffset = if (effectivePlan.playMode == PlaybackMode.SEQ_RESUME) {
                composed.startIndex.coerceIn(0, (composed.tracks.size - 1).coerceAtLeast(0))
            } else {
                0
            }
            val played = if (startOffset > 0) composed.tracks.drop(startOffset) else composed.tracks
            if (played.isEmpty()) continue

            val unitStart = units.size
            val stepParams = stepModeParams(step)
            units += buildStepUnits(
                tracks = played,
                folder = folder,
                step = step,
                stepParams = stepParams,
                firstStartPositionMs = composed.startPositionMs
            )
            bindings += bindingOf(
                step = step,
                plan = effectivePlan,
                nextCursor = composed.nextCursorIndex,
                atEnd = composed.atEnd,
                unitStartIndex = unitStart,
                trackCount = tracks.size,
                trackIndexOffset = startOffset,
                initialHighWaterPositionMs = composed.originPositionMs
            )
        }

        if (units.isEmpty()) return@withContext null

        val resolvedVolumes = com.xunting.domain.schedule.ScheduleVolumeResolver.resolve(
            slot = slot,
            globalSpeakerVol = speakerVol,
            globalHeadsetVol = headsetMaxVol,
            headsetSafetyCap = headsetSafetyCap
        )
        val compiledPlan = CompiledPlan(
            scheduleId = slot.id,
            scheduleName = slot.label.ifBlank { slot.startTime },
            triggerId = null,
            slotPolicy = slot.mode.name,
            speakerVol = resolvedVolumes.speakerVol,
            headsetMaxVol = resolvedVolumes.headsetMaxVol,
            units = units,
            estimatedWallMs = units.sumOf { it.estimatedWallDurationMs() },
            updatedStates = emptyList()
        )
        CompiledSlotSession(
            slotId = slot.id,
            mode = slot.mode,
            label = slot.label,
            plan = compiledPlan,
            steps = bindings
        )
    }

    private fun buildStepUnits(
        tracks: List<TrackEntity>,
        folder: FolderEntity,
        step: ScheduleStepEntity,
        stepParams: ModeParams,
        firstStartPositionMs: Long
    ): List<CompiledPlayUnit> {
        val occurrence = mutableMapOf<Long, Int>()
        return tracks.mapIndexed { index, track ->
            val repeatIndex = occurrence.getOrDefault(track.id, 0)
            occurrence[track.id] = repeatIndex + 1
            unitOf(
                track = track,
                folder = folder,
                step = step,
                startPositionMs = if (index == 0) firstStartPositionMs else 0L,
                speed = resolveStepSpeed(step, folder, stepParams, repeatIndex),
                gapMs = StepAdvancedPolicy.gapMs(stepParams)
            )
        }
    }

    /**
     * 当天首次实际播放时推进一次：
     * - 滑动窗口 DAILY：跨日推进 1 步（BY_ROUNDS / PER_TRIGGER / MANUAL 零点绝不推进）
     * - 艾宾浩斯：学习日 +1
     */
    private suspend fun applyDailyAdvanceOnce(
        plan: ListeningPlanEntity,
        today: String,
        totalTracks: Int
    ): ListeningPlanEntity {
        if (plan.lastPlayedDate == today) return plan
        return when (plan.playMode) {
            PlaybackMode.EBBINGHAUS -> {
                val updated = plan.copy(lastPlayedDate = today)
                db.listeningPlanDao().update(updated)
                updated
            }

            PlaybackMode.SLIDING_WINDOW -> {
                if (plan.windowAdvance != WindowAdvance.DAILY) return plan
                val advanced = com.xunting.domain.schedule.SlidingWindowCalculator.advanceOnPlayDay(
                    totalTracks = totalTracks,
                    windowSize = plan.windowSize,
                    stepSize = plan.stepSize,
                    cursorIndex = plan.cursorIndex,
                    lastPlayedDate = plan.lastPlayedDate,
                    today = today,
                    windowPlayedDays = plan.windowPlayedDays,
                    advanceEveryNDays = plan.advanceEveryNDays
                )
                val updated = plan.copy(
                    cursorIndex = advanced.cursorIndex,
                    windowPlayedDays = advanced.windowPlayedDays,
                    lastPlayedDate = advanced.lastPlayedDate
                )
                db.listeningPlanDao().update(updated)
                updated
            }

            else -> plan
        }
    }

    /** 预览（dryRun）：内存中虚拟推进，不写库 */
    private fun previewAdvancedPlan(
        plan: ListeningPlanEntity,
        step: ScheduleStepEntity,
        tracks: List<TrackEntity>,
        today: String
    ): ListeningPlanEntity = when (plan.playMode) {
        PlaybackMode.EBBINGHAUS -> plan.copy(lastPlayedDate = today)
        PlaybackMode.SLIDING_WINDOW -> {
            if (plan.windowAdvance != WindowAdvance.DAILY) {
                plan
            } else {
                val advanced = com.xunting.domain.schedule.SlidingWindowCalculator.advanceOnPlayDay(
                    totalTracks = tracks.size,
                    windowSize = plan.windowSize,
                    stepSize = plan.stepSize,
                    cursorIndex = plan.cursorIndex,
                    lastPlayedDate = plan.lastPlayedDate,
                    today = today,
                    windowPlayedDays = plan.windowPlayedDays,
                    advanceEveryNDays = plan.advanceEveryNDays
                )
                plan.copy(
                    cursorIndex = advanced.cursorIndex,
                    windowPlayedDays = advanced.windowPlayedDays,
                    lastPlayedDate = advanced.lastPlayedDate
                )
            }
        }
        else -> plan
    }

    /**
     * 艾宾浩斯：复用迁移后的 EbbinghausPlanner，运行历史以 planId 为键写入 strategy_states。
     */
    private suspend fun compileEbbinghaus(
        step: ScheduleStepEntity,
        plan: ListeningPlanEntity,
        folder: FolderEntity,
        tracks: List<TrackEntity>,
        today: String,
        dryRun: Boolean
    ): Triple<List<TrackEntity>, Int, Boolean>? {
        val params = plan.modeParamsJson
            ?.let { runCatching { json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()
        val state = db.strategyStateDao().getByItemId(plan.id)
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = state?.ebbinghausHistoryJson,
            cursorIndex = state?.cursorIndex ?: plan.cursorIndex,
            lastAdvanceDate = state?.lastAdvanceDate,
            params = params,
            windowAdvance = plan.windowAdvance,
            todayIso = today,
            dayIndex = plan.ebbinghausDayIndex
        ) ?: return null
        if (!dryRun) {
            db.withTransaction {
                db.strategyStateDao().upsert(
                    StrategyStateEntity(
                        scheduleItemId = plan.id,
                        cursorIndex = result.nextCursorIndex,
                        lastAdvanceDate = result.lastAdvanceDate,
                        ebbinghausHistoryJson = result.historyJson,
                        dailyQueueSnapshotJson = state?.dailyQueueSnapshotJson,
                        dailySnapshotDate = state?.dailySnapshotDate
                    )
                )
                db.listeningPlanDao().update(
                    plan.copy(
                        ebbinghausDayIndex = result.nextDayIndex,
                        lastPlayedDate = today,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            }
        }
        return Triple(result.tracks, result.nextCursorIndex, false)
    }

    private fun unitOf(
        track: TrackEntity,
        folder: FolderEntity,
        step: ScheduleStepEntity,
        startPositionMs: Long,
        speed: Float,
        gapMs: Long
    ) = CompiledPlayUnit(
        trackId = track.id,
        folderId = folder.id,
        title = track.title,
        folderName = folder.relativePath,
        source = com.xunting.data.model.LibrarySource.normalize(folder.source),
        localPath = track.localPath,
        remotePath = track.remotePath,
        durationMs = track.durationMs,
        speed = speed,
        gapAfterMs = gapMs.coerceAtLeast(0L),
        startPositionMs = startPositionMs.coerceAtLeast(0L),
        stepOrder = step.orderIndex,
        sourceStepId = step.id,
        stopType = StepStopMapping.toStopType(step.stopType),
        stopValue = StepStopMapping.stopValue(
            step.stopType, step.repeatCount, step.durationLimitMin
        ),
        maxDurationMin = StepStopMapping.maxDurationMin(
            step.stopType, step.durationLimitMin, step.maxDurationMin
        ),
        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
    )

    private fun stepModeParams(step: ScheduleStepEntity): ModeParams =
        step.modeParamsJson
            ?.let { runCatching { json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()

    private fun resolveStepSpeed(
        step: ScheduleStepEntity,
        folder: FolderEntity,
        params: ModeParams,
        repeatIndex: Int
    ): Float = StepAdvancedPolicy.resolveSpeed(params, repeatIndex, effectiveSpeed(step, folder))

    private fun effectiveSpeed(step: ScheduleStepEntity, folder: FolderEntity): Float =
        StepAdvancedPolicy.baseSpeed(step.speed, folder.defaultSpeed)

    private fun bindingOf(
        step: ScheduleStepEntity,
        plan: ListeningPlanEntity,
        nextCursor: Int,
        atEnd: Boolean,
        unitStartIndex: Int,
        trackCount: Int,
        trackIndexOffset: Int = 0,
        initialHighWaterPositionMs: Long = 0L,
        slidingRoundMarks: List<SlidingRoundUnitMark> = emptyList()
    ) = CompiledSlotStep(
        stepId = step.id,
        planId = plan.id,
        orderIndex = step.orderIndex,
        playMode = plan.playMode,
        windowAdvance = plan.windowAdvance,
        nextCursorIndex = nextCursor,
        atEnd = atEnd,
        unitStartIndex = unitStartIndex,
        trackCount = trackCount,
        trackIndexOffset = trackIndexOffset,
        initialHighWaterPositionMs = initialHighWaterPositionMs,
        slidingRoundMarks = slidingRoundMarks,
        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
    )
}
