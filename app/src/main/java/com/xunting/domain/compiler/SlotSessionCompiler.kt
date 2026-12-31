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
import com.xunting.domain.schedule.CrossDayPreview
import com.xunting.domain.schedule.EbbinghausCommitPolicy
import com.xunting.domain.schedule.EbbinghausPlanner
import com.xunting.domain.schedule.EbbinghausProgress
import com.xunting.domain.schedule.ManualReplayProgressPolicy
import com.xunting.domain.schedule.SlidingRoundUnitMark
import com.xunting.domain.schedule.SlidingRoundsEngine
import com.xunting.domain.schedule.SlidingRoundsRuntime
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

/**
 * 滑窗 DAILY 延迟推进载荷：自动到点在切入该步骤时幂等落盘（避免第 2 步未播先推）；
 * 手动试播同一载荷改在达到有效收听门槛后、与断点写入同一事务内落盘。
 * base* 为编译期基准（乐观锁）：库内游标 / 打卡日期 / 已播天数任一漂移即放弃写回。
 */
data class PendingDailyAdvance(
    val planId: Long,
    val targetCursorIndex: Int,
    val targetWindowPlayedDays: Int,
    val targetLastPlayedDate: String,
    val windowChanged: Boolean,
    val sourceUri: String = "",
    val source: String = "",
    /** 编译期库内游标（推进前）；手调起始集数后不再相等 */
    val baseCursorIndex: Int,
    /** 编译期打卡日期；手调会被置 null */
    val baseLastPlayedDate: String?,
    /** 编译期本窗已播天数；结构变更会归零 */
    val baseWindowPlayedDays: Int
)

/** 艾宾浩斯延迟推进载荷：编译期只读预演，达标后（累计 >= 35s 或整步自然播完）在事务内幂等落盘 */
data class PendingEbbinghausAdvance(
    val planId: Long,
    val targetCursorIndex: Int,
    val targetDayIndex: Int,
    val targetLastAdvanceDate: String,
    val targetHistoryJson: String,
    val compiledTodayIso: String,
    val sourceUri: String = "",
    val source: String = "",
    /** 配置指纹（乐观锁：防播放途中改选曲/改艾宾浩斯参数/切模式后旧快照反写，排除计划名称与更新时间） */
    val configFingerprint: String = "",
    /** 编译期基线学习日（乐观锁：防播放途中重置或手动调整学习日后反写） */
    val baseDayIndex: Int = 0,
    /** 编译期基线游标（乐观锁：防播放途中手调游标后反写） */
    val baseCursorIndex: Int = 0,
    /** 编译期基线打卡日期（两源取较新者） */
    val baseLastAdvanceDate: String? = null,
    /** 编译期库内是否已存在历史记录 */
    val baseHasHistory: Boolean = false,
    /** 本次预演结果是否实际需要落盘（同日巩固且状态未变化时为 false，直接短路） */
    val needsCommit: Boolean = true,
    /** 本次预演展开的曲目 ID 集合（用于核验播放归属与冷启动恢复一致性） */
    val compiledTrackIds: Set<Long> = emptySet()
)

/**
 * 艾宾浩斯延迟推进事务落盘器：
 * - 在 Room 事务内二次校验数据库最新状态、模式、源目录标识、配置指纹与基线快照，
 *   防止多场并发、换目录/重置/编辑/调游标后旧快照或同日早槽已写导致重复推进/倒写。
 */
object EbbinghausAdvanceCommitter {

    /** 纯判定逻辑（可纯 JVM 单测）：是否应把 pending 写入当前数据库状态 */
    fun shouldCommit(
        dbPlanLastPlayedDate: String?,
        dbStateLastAdvanceDate: String?,
        dbDayIndex: Int,
        dbHasHistory: Boolean,
        pending: PendingEbbinghausAdvance,
        dbPlanSourceUri: String? = null,
        dbPlanSource: String? = null,
        dbPlanPlayMode: String? = null,
        dbConfigFingerprint: String? = null,
        dbCursorIndex: Int? = null
    ): Boolean {
        if (!pending.needsCommit) return false
        if (dbPlanPlayMode != null && dbPlanPlayMode != PlaybackMode.EBBINGHAUS) return false
        if (dbPlanSourceUri != null &&
            !com.xunting.domain.schedule.PlanBinding.isSamePlanSource(
                planSourceUri = dbPlanSourceUri,
                planSource = dbPlanSource.orEmpty(),
                expectedSourceUri = pending.sourceUri,
                expectedSource = pending.source
            )
        ) {
            return false
        }
        val dbLastDate = CrossDayPreview.resolveEbbinghausLastDate(dbPlanLastPlayedDate, dbStateLastAdvanceDate)
        if (pending.configFingerprint.isNotEmpty() && dbConfigFingerprint != null) {
            if (dbConfigFingerprint != pending.configFingerprint) return false
            if (dbDayIndex != pending.baseDayIndex) return false
            if (dbHasHistory != pending.baseHasHistory) return false
            if (dbLastDate != pending.baseLastAdvanceDate) return false
            if (dbCursorIndex != null && dbCursorIndex != pending.baseCursorIndex) return false
        }
        if (dbHasHistory && dbLastDate != null) {
            val advancesToNewDay = EbbinghausProgress.isNewDay(dbLastDate, pending.targetLastAdvanceDate)
            if (!advancesToNewDay && dbDayIndex >= pending.targetDayIndex) {
                return false
            }
        }
        return true
    }

    suspend fun commitIfNeeded(db: XuntingDatabase, pending: PendingEbbinghausAdvance): Boolean {
        if (!pending.needsCommit) return false
        return db.withTransaction {
            val planDao = db.listeningPlanDao()
            val stateDao = db.strategyStateDao()
            val plan = planDao.getById(pending.planId) ?: return@withTransaction false
            if (plan.playMode != PlaybackMode.EBBINGHAUS) {
                android.util.Log.w(
                    "EbbinghausCommitter",
                    "跳过陈旧艾宾浩斯进度写回（模式已变更）: plan=${plan.id} mode=${plan.playMode}"
                )
                return@withTransaction false
            }
            if (!com.xunting.domain.schedule.PlanBinding.isSamePlanSource(plan, pending.sourceUri, pending.source)) {
                android.util.Log.w(
                    "EbbinghausCommitter",
                    "跳过陈旧艾宾浩斯进度写回: plan=${plan.id} expected=[${pending.source}:${pending.sourceUri}] actual=[${plan.source}:${plan.sourceUri}]"
                )
                return@withTransaction false
            }
            val state = stateDao.getByItemId(pending.planId)
            val shouldWrite = shouldCommit(
                dbPlanLastPlayedDate = plan.lastPlayedDate,
                dbStateLastAdvanceDate = state?.lastAdvanceDate,
                dbDayIndex = plan.ebbinghausDayIndex,
                dbHasHistory = !state?.ebbinghausHistoryJson.isNullOrBlank(),
                pending = pending,
                dbPlanSourceUri = plan.sourceUri,
                dbPlanSource = plan.source,
                dbPlanPlayMode = plan.playMode,
                dbConfigFingerprint = EbbinghausCommitPolicy.computeConfigFingerprint(plan),
                dbCursorIndex = state?.cursorIndex ?: plan.cursorIndex
            )
            if (!shouldWrite) return@withTransaction false

            val mergedLastDate = EbbinghausProgress.effectiveStampDate(
                CrossDayPreview.resolveEbbinghausLastDate(plan.lastPlayedDate, state?.lastAdvanceDate),
                pending.targetLastAdvanceDate
            )
            stateDao.upsert(
                StrategyStateEntity(
                    scheduleItemId = pending.planId,
                    cursorIndex = pending.targetCursorIndex,
                    lastAdvanceDate = mergedLastDate,
                    ebbinghausHistoryJson = pending.targetHistoryJson,
                    dailyQueueSnapshotJson = state?.dailyQueueSnapshotJson,
                    dailySnapshotDate = state?.dailySnapshotDate
                )
            )
            planDao.update(
                plan.copy(
                    cursorIndex = pending.targetCursorIndex,
                    ebbinghausDayIndex = pending.targetDayIndex,
                    lastPlayedDate = mergedLastDate,
                    updatedAt = System.currentTimeMillis()
                )
            )
            true
        }
    }
}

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
    /** 起播前原始断点（用于初始化高水位防倒退，覆盖 SEQ_RESUME / 滑窗统一游标） */
    val initialHighWaterPositionMs: Long = 0L,
    /** 滑窗每个单元对应的进度锚点（与该步骤产出的 units 一一对应） */
    val slidingRoundMarks: List<SlidingRoundUnitMark> = emptyList(),
    /** 该步骤绑定的听众角色标签（JSON 数组，默认 "[]"） */
    val roleIdsJson: String = "[]",
    /** 滑窗 DAILY 待落盘的跨日推进（仅自动触发且跨日时非空） */
    val pendingDailyAdvance: PendingDailyAdvance? = null,
    /** 艾宾浩斯待落盘的学习日与历史推进（非 dryRun 时挂载，编译期零写库） */
    val pendingEbbinghausAdvance: PendingEbbinghausAdvance? = null,
    /** 滑动窗口是否启用断点续播（缺省 true，兼容老计划） */
    val slidingResumeEnabled: Boolean = true,
    /** 编译时的源目录相对路径（trim('/')），用于写回进度前校验防旧会话反写 */
    val sourceUri: String = "",
    /** 编译时的来源（LOCAL / NETDISK），用于写回进度前校验防旧会话反写 */
    val source: String = "",
    /** 编译期库内窗口游标（乐观锁）：库内 cursor_index 漂移即放弃本会话一切写回 */
    val baseCursorIndex: Int = 0,
    /** 编译期窗口大小（乐观锁）：结构变更后放弃旧会话写回 */
    val windowSize: Int = 0,
    /** 编译期每次步进（乐观锁）：结构变更后放弃旧会话写回 */
    val stepSize: Int = 0,
    /** 编译期 BY_ROUNDS 目标遍数（供冷启动恢复快照过期检测） */
    val targetRounds: Int = PlanModeParams.MIN_TARGET_ROUNDS,
    /** 编译期计划更新时间 */
    val planUpdatedAt: Long = 0L
)

/**
 * 时间槽会话编译器（SPEC 2.2 / 2.3 / 2.4）：
 * - 空目录/断网导致曲目为空时跳过该步且绝不修改进度
 * - 艾宾浩斯：纯只读编译并挂载 pendingEbbinghausAdvance（零编译期写库），完整接入全部 5 种停止条件
 * - 滑动窗口全部 4 种推进方式（DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL）统一使用 SlidingRoundsRuntime v2 跨槽续播
 * - SLIDING_WINDOW + DAILY 编译期只预演不写库（挂载 pendingDailyAdvance）：自动到点切入步骤即落盘，手动试播达到有效门槛后与断点同事务落盘
 *   （两者均直接播放今日新窗口，口径一致；编译期零写库，日期基准取编译时刻）
 * - SEQ_RESUME 支持全部 5 种停止条件与 loopAtEnd 折返循环，并挂接回退断点、高水位与真实下标 resumeTrackIndex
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
        onlyStepId: Long? = null
    ): CompiledSlotSession? = withContext(Dispatchers.IO) {
        val slot = db.scheduleSlotDao().getById(slotId) ?: return@withContext null
        val steps = db.scheduleStepDao().getBySlot(slotId)
            .filter { it.enabled }
            .filter { onlyStepId == null || it.id == onlyStepId }
            .sortedBy { it.orderIndex }
        if (steps.isEmpty()) return@withContext null

        val units = mutableListOf<CompiledPlayUnit>()
        val bindings = mutableListOf<CompiledSlotStep>()
        val slidingRoundsStore = SlidingRoundsStore(db)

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

            // 计算本次生效的计划与滑窗 DAILY 待落盘推进。
            // 自动到点与手动试播统一预演今日窗口（口径一致）；载荷何时落库由播放服务按
            // 自动=切入步骤即提交 / 手动=达到有效收听门槛后与断点同事务提交 决定。
            var pendingDailyAdvance: PendingDailyAdvance? = null
            val effectivePlan = when {
                dryRun -> previewAdvancedPlan(plan, step, tracks, today)
                plan.playMode == PlaybackMode.SLIDING_WINDOW && plan.windowAdvance == WindowAdvance.DAILY -> {
                    if (plan.lastPlayedDate == today) {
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
                        val windowChanged = advanced.cursorIndex != plan.cursorIndex
                        pendingDailyAdvance = PendingDailyAdvance(
                            planId = plan.id,
                            targetCursorIndex = advanced.cursorIndex,
                            targetWindowPlayedDays = advanced.windowPlayedDays,
                            targetLastPlayedDate = advanced.lastPlayedDate ?: today,
                            windowChanged = windowChanged,
                            sourceUri = plan.sourceUri.trim('/'),
                            source = planSource,
                            baseCursorIndex = plan.cursorIndex,
                            baseLastPlayedDate = plan.lastPlayedDate,
                            baseWindowPlayedDays = plan.windowPlayedDays
                        )
                        plan.copy(
                            cursorIndex = advanced.cursorIndex,
                            windowPlayedDays = advanced.windowPlayedDays,
                            lastPlayedDate = advanced.lastPlayedDate,
                            // 若跨日触发窗口推进，内存中同步清零旧断点，避免误读旧窗 positionMs
                            positionMs = if (windowChanged) 0L else plan.positionMs
                        )
                    }
                }
                else -> applyDailyAdvanceOnce(plan, today, tracks.size)
            }

            // 艾宾浩斯（编译期纯只读，挂接 pendingEbbinghausAdvance 由播放器按自动/手动规则延迟落盘，完整支持 5 种停止条件）
            if (effectivePlan.playMode == PlaybackMode.EBBINGHAUS) {
                val ebbComp = compileEbbinghaus(
                    step = step, plan = effectivePlan, folder = folder,
                    tracks = tracks, today = today, dryRun = dryRun
                ) ?: continue
                val unitStart = units.size
                val ebbParams = stepModeParams(step)
                units += buildStepUnits(
                    tracks = ebbComp.tracks,
                    folder = folder,
                    step = step,
                    stepParams = ebbParams,
                    firstStartPositionMs = 0L
                )
                bindings += bindingOf(
                    step = step,
                    plan = effectivePlan,
                    nextCursor = ebbComp.nextCursorIndex,
                    atEnd = false,
                    unitStartIndex = unitStart,
                    trackCount = tracks.size,
                    pendingEbbinghausAdvance = ebbComp.pendingAdvance
                )
                continue
            }

            // 滑动窗口（DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL 全部统一接入 SlidingRoundsRuntime v2）
            if (effectivePlan.playMode == PlaybackMode.SLIDING_WINDOW) {
                val rawRuntime = slidingRoundsStore.load(effectivePlan.id)
                val effectiveRuntime = if (pendingDailyAdvance?.windowChanged == true) {
                    SlidingRoundsRuntime(
                        v = 2,
                        currentRound = 0,
                        trackIndexInWindow = 0,
                        windowCursorIndex = effectivePlan.cursorIndex
                    )
                } else {
                    rawRuntime
                }
                val roundsComp = SlidingRoundsEngine.compose(
                    plan = effectivePlan,
                    step = step,
                    tracks = tracks,
                    runtime = effectiveRuntime,
                    folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
                ) ?: continue
                val unitStart = units.size
                val stepParams = stepModeParams(step)
                units += buildStepUnits(
                    tracks = roundsComp.tracks,
                    folder = folder,
                    step = step,
                    stepParams = stepParams,
                    firstStartPositionMs = roundsComp.startPositionMs,
                    slidingRoundMarks = roundsComp.marks
                )
                val nextCursor = when (effectivePlan.windowAdvance) {
                    WindowAdvance.BY_ROUNDS ->
                        roundsComp.marks.lastOrNull()?.nextCursorIndex ?: effectivePlan.cursorIndex
                    WindowAdvance.PER_TRIGGER ->
                        com.xunting.domain.schedule.SlidingWindowCalculator.calculateWindow(
                            totalTracks = tracks.size,
                            windowSize = effectivePlan.windowSize,
                            stepSize = effectivePlan.stepSize,
                            cursorIndex = effectivePlan.cursorIndex
                        )?.nextCursorIndex ?: effectivePlan.cursorIndex
                    else -> effectivePlan.cursorIndex
                }
                bindings += bindingOf(
                    step = step,
                    plan = effectivePlan,
                    nextCursor = nextCursor,
                    atEnd = false,
                    unitStartIndex = unitStart,
                    trackCount = tracks.size,
                    initialHighWaterPositionMs = roundsComp.originPositionMs,
                    slidingRoundMarks = roundsComp.marks,
                    pendingDailyAdvance = pendingDailyAdvance,
                    slidingResumeEnabled = PlanModeParams.isSlidingResumeEnabled(effectivePlan.modeParamsJson),
                    baseCursorIndex = plan.cursorIndex
                )
                continue
            }

            // 顺序续播：支持全部 5 种停止条件与 loopAtEnd 折返循环，每单元自带真实 resumeTrackIndex
            if (effectivePlan.playMode == PlaybackMode.SEQ_RESUME) {
                val seqComp = PlanTrackComposer.composeSeqResume(
                    plan = effectivePlan,
                    step = step,
                    tracks = tracks,
                    folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
                ) ?: continue
                val unitStart = units.size
                val stepParams = stepModeParams(step)
                units += buildStepUnits(
                    tracks = seqComp.tracks,
                    folder = folder,
                    step = step,
                    stepParams = stepParams,
                    firstStartPositionMs = seqComp.startPositionMs,
                    resumeTrackIndices = seqComp.trackIndices
                )
                bindings += bindingOf(
                    step = step,
                    plan = effectivePlan,
                    nextCursor = seqComp.startIndex,
                    atEnd = false,
                    unitStartIndex = unitStart,
                    trackCount = tracks.size,
                    trackIndexOffset = seqComp.startIndex,
                    initialHighWaterPositionMs = seqComp.originPositionMs
                )
                continue
            }

            val composed = PlanTrackComposer.compose(
                effectivePlan, step, tracks, seed,
                folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
            ) ?: continue
            val played = composed.tracks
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
                trackIndexOffset = 0,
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
        firstStartPositionMs: Long,
        resumeTrackIndices: List<Int> = emptyList(),
        slidingRoundMarks: List<SlidingRoundUnitMark> = emptyList()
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
                gapMs = StepAdvancedPolicy.gapMs(stepParams),
                resumeTrackIndex = resumeTrackIndices.getOrNull(index),
                slidingRoundMark = slidingRoundMarks.getOrNull(index)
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
                // 艾宾浩斯改为延迟落盘（pendingEbbinghausAdvance），编译期绝不写库
                plan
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

    private data class EbbinghausCompilation(
        val tracks: List<TrackEntity>,
        val nextCursorIndex: Int,
        val pendingAdvance: PendingEbbinghausAdvance?
    )

    /**
     * 艾宾浩斯纯只读编译：
     * - 使用 CrossDayPreview.resolveEbbinghausLastDate 统一权威日期（防单源缺失与时钟回拨）
     * - 彻底隔离 windowAdvance / advanceEveryNDays
     * - 生成当日池子（到期复习 + 今日新学）后，接入 PlanTrackComposer.applyStepStopType 支持全部 5 种停止条件
     * - 编译期绝不写库，仅在 !dryRun 时挂载 PendingEbbinghausAdvance 交由播放服务延迟幂等落盘
     */
    private suspend fun compileEbbinghaus(
        step: ScheduleStepEntity,
        plan: ListeningPlanEntity,
        folder: FolderEntity,
        tracks: List<TrackEntity>,
        today: String,
        dryRun: Boolean
    ): EbbinghausCompilation? {
        val params = plan.modeParamsJson
            ?.let { runCatching { json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()
        val state = db.strategyStateDao().getByItemId(plan.id)
        val effectiveLastDate = CrossDayPreview.resolveEbbinghausLastDate(
            plan.lastPlayedDate,
            state?.lastAdvanceDate
        )
        val baseCursor = state?.cursorIndex ?: plan.cursorIndex
        val baseHasHistory = !state?.ebbinghausHistoryJson.isNullOrBlank()
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = state?.ebbinghausHistoryJson,
            cursorIndex = baseCursor,
            lastAdvanceDate = effectiveLastDate,
            params = params,
            todayIso = today,
            dayIndex = plan.ebbinghausDayIndex
        ) ?: return null
        val expanded = PlanTrackComposer.applyStepStopType(
            list = result.tracks,
            step = step,
            folderDefaultSpeed = folder.defaultSpeed ?: 1.0f
        )
        if (expanded.isEmpty()) return null
        val pending = if (dryRun) {
            null
        } else {
            val needsCommit = !baseHasHistory ||
                effectiveLastDate != result.lastAdvanceDate ||
                plan.ebbinghausDayIndex != result.nextDayIndex ||
                baseCursor != result.nextCursorIndex ||
                state?.ebbinghausHistoryJson != result.historyJson
            PendingEbbinghausAdvance(
                planId = plan.id,
                targetCursorIndex = result.nextCursorIndex,
                targetDayIndex = result.nextDayIndex,
                targetLastAdvanceDate = result.lastAdvanceDate,
                targetHistoryJson = result.historyJson,
                compiledTodayIso = today,
                sourceUri = plan.sourceUri.trim('/'),
                source = com.xunting.data.model.LibrarySource.normalize(plan.source),
                configFingerprint = EbbinghausCommitPolicy.computeConfigFingerprint(plan),
                baseDayIndex = plan.ebbinghausDayIndex,
                baseCursorIndex = baseCursor,
                baseLastAdvanceDate = effectiveLastDate,
                baseHasHistory = baseHasHistory,
                needsCommit = needsCommit,
                compiledTrackIds = expanded.map { it.id }.toSet()
            )
        }
        return EbbinghausCompilation(
            tracks = expanded,
            nextCursorIndex = result.nextCursorIndex,
            pendingAdvance = pending
        )
    }

    private fun unitOf(
        track: TrackEntity,
        folder: FolderEntity,
        step: ScheduleStepEntity,
        startPositionMs: Long,
        speed: Float,
        gapMs: Long,
        resumeTrackIndex: Int? = null,
        slidingRoundMark: SlidingRoundUnitMark? = null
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
        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson),
        resumeTrackIndex = resumeTrackIndex,
        slidingRoundMark = slidingRoundMark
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
        slidingRoundMarks: List<SlidingRoundUnitMark> = emptyList(),
        pendingDailyAdvance: PendingDailyAdvance? = null,
        pendingEbbinghausAdvance: PendingEbbinghausAdvance? = null,
        slidingResumeEnabled: Boolean = true,
        baseCursorIndex: Int = plan.cursorIndex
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
        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson),
        pendingDailyAdvance = pendingDailyAdvance,
        pendingEbbinghausAdvance = pendingEbbinghausAdvance,
        slidingResumeEnabled = slidingResumeEnabled,
        sourceUri = plan.sourceUri.trim('/'),
        source = com.xunting.data.model.LibrarySource.normalize(plan.source),
        baseCursorIndex = baseCursorIndex,
        windowSize = plan.windowSize,
        stepSize = plan.stepSize,
        targetRounds = PlanModeParams.targetRounds(plan.modeParamsJson),
        planUpdatedAt = plan.updatedAt
    )
}
