package com.xunting.domain.schedule

import androidx.room.withTransaction
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TargetType
import com.xunting.data.db.XuntingDatabase

/**
 * 新调度模型的仓库：幂等默认配置、星期互斥写入、计划解绑与孤儿清理（SPEC 1.4 / 7.4）。
 * 纯判断逻辑放在 ScheduleModeResolver / PlanBinding，这里只做事务与落库。
 */
class ListeningPlanRepository(private val db: XuntingDatabase) {

    /** 幂等预置 4 条模式配置（含旧库升级自动补齐的 CUSTOM 空星期）；覆盖安装触发破坏性迁移后也能自动补齐 */
    suspend fun ensureDefaultConfigs() {
        val dao = db.modeWeekdayConfigDao()
        dao.insertIgnore(ScheduleModeResolver.missingDefaults(dao.getAll()))
    }

    suspend fun loadConfigs(): Map<ScheduleMode, Int> {
        ensureDefaultConfigs()
        return db.modeWeekdayConfigDao().getAll().associate { it.mode to it.weekdaysMask }
    }

    /** 星期互斥写入（事务内先补齐默认配置，避免空表；CUSTOM 同样执行三方互斥） */
    suspend fun updateWeekdays(mode: ScheduleMode, newMask: Int) = db.withTransaction {
        ensureDefaultConfigs()
        val current = db.modeWeekdayConfigDao().getAll().associate { it.mode to it.weekdaysMask }
        ScheduleModeResolver.applyWeekdayUpdate(mode, newMask, current).forEach { (m, mask) ->
            db.modeWeekdayConfigDao().updateMask(m, mask)
        }
    }

    /** 删除单个步骤；共享计划独立存在，不随步骤删除 */
    suspend fun deleteStep(stepId: Long) = db.withTransaction {
        db.scheduleStepDao().deleteById(stepId)
    }

    /** 删除整个时间槽（步骤级联删除）；共享计划保留 */
    suspend fun deleteSlot(slotId: Long) = db.withTransaction {
        db.scheduleSlotDao().deleteById(slotId)
    }

    /** 删除共享计划：引用它的步骤一并移除（计划模块显式操作） */
    suspend fun deletePlan(planId: Long) = db.withTransaction {
        db.scheduleStepDao().deleteByPlan(planId)
        db.listeningPlanDao().deleteById(planId)
    }

    /**
     * 复制单个时间槽到目标模式：
     * - 复用原 planId，不复制计划本体
     * - 目标模式已有同一分钟时，overwrite=false 抛错，true 则覆盖旧槽与步骤
     */
    suspend fun copySlot(
        slotId: Long,
        targetMode: ScheduleMode,
        overwrite: Boolean
    ): Long = db.withTransaction {
        val slotDao = db.scheduleSlotDao()
        val stepDao = db.scheduleStepDao()
        val source = slotDao.getById(slotId) ?: error("时间槽不存在")
        require(source.mode != targetMode) { "不能复制到当前模式" }
        val existing = slotDao.find(targetMode, source.startTime)
        if (!ScheduleCopyPlanner.canOverwrite(existing, overwrite)) {
            error("目标模式已有 ${source.startTime} 时段")
        }
        if (existing != null) stepDao.deleteBySlot(existing.id)
        val plan = ScheduleCopyPlanner.copySlot(
            source = source,
            sourceSteps = stepDao.getBySlot(source.id),
            targetMode = targetMode,
            existingTarget = existing
        )
        val targetId = if (existing != null) {
            slotDao.update(plan.targetSlot)
            existing.id
        } else {
            slotDao.insert(plan.targetSlot)
        }
        stepDao.insertAll(plan.steps.map { it.copy(slotId = targetId) })
        targetId
    }

    /**
     * 复制整套模式：事务内清空目标模式旧槽与步骤，再完整深拷贝源模式全部时间槽与步骤。
     * - 时间槽保留：enabled / label / startTime / speakerVolOverride / headsetVolOverride
     * - 步骤保留：planId / stopType / repeatCount / durationLimitMin / maxDurationMin /
     *   speed / enabled / modeParamsJson / roleIdsJson，全部生成全新主键 ID
     * - 星期配置 mode_weekday_configs 不在本方法内改动
     */
    suspend fun copyMode(sourceMode: ScheduleMode, targetMode: ScheduleMode): List<Long> =
        db.withTransaction {
            require(sourceMode != targetMode) { "源模式与目标模式不能相同" }
            val slotDao = db.scheduleSlotDao()
            val stepDao = db.scheduleStepDao()
            slotDao.getByMode(targetMode).forEach { slot ->
                stepDao.deleteBySlot(slot.id)
                slotDao.deleteById(slot.id)
            }
            val sourceSlots = slotDao.getByMode(sourceMode)
            val stepsBySlot = sourceSlots.associate { it.id to stepDao.getBySlot(it.id) }
            val plans = ScheduleCopyPlanner.copyMode(sourceSlots, stepsBySlot, targetMode)
            plans.map { plan ->
                val targetId = slotDao.insert(plan.targetSlot.copy(id = 0))
                stepDao.insertAll(plan.steps.map { it.copy(slotId = targetId) })
                targetId
            }
        }

    /**
     * 单条时段新增或编辑（统一经 [ScheduleMutationKernel.upsertSlot] 执行星期非空与精确碰撞拦截，不自动扣减其他时段）。
     */
    suspend fun upsertSlot(
        slotId: Long = 0L,
        mode: ScheduleMode,
        startTime: String,
        daysOfWeek: Collection<Int>,
        label: String,
        enabled: Boolean = true,
        speakerVolOverride: Int? = null,
        headsetVolOverride: Int? = null
    ): Long = db.withTransaction {
        ScheduleMutationKernel.upsertSlot(
            store = RoomScheduleMutationStore(db),
            slotId = slotId,
            targetMode = mode,
            startTime = startTime,
            daysOfWeek = daysOfWeek,
            label = label,
            enabled = enabled,
            speakerVolOverride = speakerVolOverride,
            headsetVolOverride = headsetVolOverride
        )
    }

    /**
     * 批量写入指定课表（统一经 [ScheduleMutationKernel.writeSlots] 执行原子覆盖/跳过/精准扣减）。
     */
    suspend fun writeSlots(
        targetMode: ScheduleMode,
        incomingBundles: List<IncomingSlotBundle>,
        strategy: ScheduleWriteStrategy,
        conflictPolicy: ScheduleMergeConflictPolicy = ScheduleMergeConflictPolicy.SKIP
    ): ScheduleBatchWriteResult = db.withTransaction {
        ScheduleMutationKernel.writeSlots(
            store = RoomScheduleMutationStore(db),
            targetMode = targetMode,
            incomingBundles = incomingBundles,
            strategy = strategy,
            conflictPolicy = conflictPolicy
        )
    }

    /**
     * 跨课表复制（两套课表统一语义入口，保留源时段 daysOfWeek 原封不动）。
     */
    suspend fun copyTable(
        sourceTable: ScheduleTable,
        targetTable: ScheduleTable,
        slotIds: List<Long>? = null,
        strategy: ScheduleWriteStrategy = ScheduleWriteStrategy.MERGE,
        conflictPolicy: ScheduleMergeConflictPolicy = ScheduleMergeConflictPolicy.SKIP
    ): ScheduleBatchWriteResult = db.withTransaction {
        require(sourceTable != targetTable) { "源课表与目标课表不能相同" }
        val store = RoomScheduleMutationStore(db)
        val sourceSlots = store.getSlotsByMode(sourceTable.toScheduleMode())
        val selected = if (slotIds == null) sourceSlots else sourceSlots.filter { it.id in slotIds.toSet() }
        require(selected.isNotEmpty()) { "没有可复制的时段" }
        val bundles = selected.map { IncomingSlotBundle(it, store.getStepsBySlot(it.id)) }
        ScheduleMutationKernel.writeSlots(
            store = store,
            targetMode = targetTable.toScheduleMode(),
            incomingBundles = bundles,
            strategy = strategy,
            conflictPolicy = conflictPolicy
        )
    }

    /**
     * 高级模式/时间槽复制（单事务原子执行）：
     * 支持 slotIds 子集筛选、OVERWRITE / MERGE 策略与 SKIP / REPLACE / APPEND_STEPS 冲突策略。
     */
    suspend fun copySlots(request: CopySlotsRequest): CopyResult = db.withTransaction {
        ScheduleBulkService(RoomScheduleBulkStore(db)).copySlots(request)
    }

    /** 批量删除指定模式下选中的时间槽及步骤（单事务；无效/跨模式 ID 自动过滤） */
    suspend fun deleteSlots(mode: ScheduleMode, slotIds: List<Long>): Int = db.withTransaction {
        ScheduleBulkService(RoomScheduleBulkStore(db)).deleteSlots(mode, slotIds)
    }

    /** 清空指定模式全部时间槽及步骤（单事务；空模式安全返回 0） */
    suspend fun clearMode(mode: ScheduleMode): Int = db.withTransaction {
        ScheduleBulkService(RoomScheduleBulkStore(db)).clearMode(mode)
    }

    /**
     * 更换步骤的音频目录：
     * - 计划被多条步骤共用 → 新建独立计划并重指当前步骤（进度与选曲归零，不动原共享计划状态）
     * - 仅当前步骤独享 → 原地更新、重置进度与选曲，并清理 strategy_states / continue_daily_snapshots
     * 返回最终生效的 planId。
     */
    suspend fun changeStepSource(
        stepId: Long,
        newSourceUri: String,
        newSource: String? = null
    ): Long? = db.withTransaction {
        PlanSourceChangeExecutor.changeStepSource(
            store = RoomPlanSourceStore(db),
            stepId = stepId,
            newSourceUri = newSourceUri,
            newSource = newSource
        )
    }

    /** 计划编辑保存结果：返回落库后的计划实体与命中的 4 档重置级别 */
    data class PlanEditSaveResult(
        val plan: ListeningPlanEntity,
        val tier: PlanEditResetTier
    )

    companion object {
        /**
         * 第 3 档保存时对现有滑窗运行态的纯协调计算（null 表示应删除脏策略运行态）：
         * - 若现有运行态归属窗口与当前 cursorIndex 不一致，返回 null（清理脏状态）；
         * - 若为 BY_ROUNDS 且调小 targetRounds 导致 currentRound >= newTargetRounds，安全截断为 newTargetRounds - 1；
         * - 若滑窗断点续播从开切关，保留（截断后）currentRound 并仅归零 trackIndexInWindow。
         */
        internal fun reconcileSlidingRuntimeOnTier3(
            clamped: ListeningPlanEntity,
            existingRuntime: SlidingRoundsRuntime,
            slidingResumeTurnedOff: Boolean
        ): SlidingRoundsRuntime? {
            if (existingRuntime.windowCursorIndex != null &&
                existingRuntime.windowCursorIndex != clamped.cursorIndex
            ) {
                return null
            }
            val safeCursor = clamped.cursorIndex.coerceAtLeast(0)
            val nextTrackIdx = if (slidingResumeTurnedOff) 0 else existingRuntime.trackIndexInWindow
            return if (clamped.windowAdvance == com.xunting.data.db.WindowAdvance.BY_ROUNDS) {
                val newTargetRounds = com.xunting.domain.compiler.PlanModeParams.targetRounds(clamped.modeParamsJson)
                val clampedRound = if (existingRuntime.currentRound >= newTargetRounds) {
                    (newTargetRounds - 1).coerceAtLeast(0)
                } else {
                    existingRuntime.currentRound.coerceAtLeast(0)
                }
                existingRuntime.copy(
                    v = 2,
                    currentRound = clampedRound,
                    trackIndexInWindow = nextTrackIdx,
                    windowCursorIndex = safeCursor
                )
            } else if (slidingResumeTurnedOff) {
                existingRuntime.copy(
                    v = 2,
                    trackIndexInWindow = 0,
                    windowCursorIndex = safeCursor
                )
            } else {
                existingRuntime
            }
        }
    }

    /** 计划编辑落库（精准 Diff，避免误清进度），返回实际落库后的计划 */
    suspend fun savePlanEdit(edited: ListeningPlanEntity): ListeningPlanEntity? =
        savePlanEditWithResult(edited)?.plan

    /** 计划编辑落库（统一 4 档重置裁决），返回落库后的计划及命中的重置档位 */
    suspend fun savePlanEditWithResult(edited: ListeningPlanEntity): PlanEditSaveResult? = db.withTransaction {
        val old = db.listeningPlanDao().getById(edited.id) ?: return@withTransaction null
        val preSourceChanged = old.sourceUri.trim('/') != edited.sourceUri.trim('/') ||
            com.xunting.data.model.LibrarySource.normalize(old.source) !=
            com.xunting.data.model.LibrarySource.normalize(edited.source)
        val seqBoth = (old.playMode == com.xunting.data.db.PlaybackMode.ALL || old.playMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME) &&
            (edited.playMode == com.xunting.data.db.PlaybackMode.ALL || edited.playMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME)
        val (oldTrackIds, newTrackIds) = if (!preSourceChanged && seqBoth && PlanBinding.isSelectionChanged(old, edited)) {
            val normSrc = com.xunting.data.model.LibrarySource.normalize(old.source)
            val normUri = old.sourceUri.trim('/')
            val folder = db.folderDao().getBySourceAndRelativePath(normSrc, normUri)
            if (folder != null) {
                val rawTracks = db.trackDao().getByFolderAndSource(folder.id, normSrc)
                val oldIds = com.xunting.domain.compiler.PlanTrackSelection.apply(old, rawTracks).map { it.id }
                val newIds = com.xunting.domain.compiler.PlanTrackSelection.apply(edited, rawTracks).map { it.id }
                oldIds to newIds
            } else {
                null to null
            }
        } else {
            null to null
        }
        val baseTier = PlanBinding.classifyPlanEditTier(old, edited)
        val applied = PlanBinding.applyPlanEdit(old, edited, oldTrackIds, newTrackIds)
        // 游标按当前可播曲目总数钳制（编辑器 / 远控回传可能超出总集数）；目录不可解析时不改写
        val playableTotal = playableTrackCount(applied)
        val clamped = if (playableTotal > 0) {
            applied.copy(cursorIndex = PlanBinding.clampCursorIndex(applied.cursorIndex, playableTotal))
        } else {
            applied
        }
        val effectiveTier = if (baseTier == PlanEditResetTier.TIER_4_NAME_OR_NOOP && old.cursorIndex != clamped.cursorIndex) {
            PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR
        } else {
            baseTier
        }
        db.listeningPlanDao().update(clamped)

        // 已下线 continueDaily 快照，内容变更或非启用状态顺手清理旧表残留
        if (effectiveTier == PlanEditResetTier.TIER_1_CROSS_MODE_OR_SOURCE ||
            effectiveTier == PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR ||
            !clamped.continueDaily
        ) {
            db.continueDailySnapshotDao().deleteByPlan(clamped.id)
        }

        val slidingResumeTurnedOff = old.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW &&
            clamped.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW &&
            com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(old.modeParamsJson) &&
            !com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(clamped.modeParamsJson)

        when {
            // 第 1 档 / 第 2 档 / 学习日变化：彻底删除 strategy_states 与 continue_daily_snapshots
            effectiveTier == PlanEditResetTier.TIER_1_CROSS_MODE_OR_SOURCE ||
                effectiveTier == PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR ||
                old.ebbinghausDayIndex != clamped.ebbinghausDayIndex -> {
                db.strategyStateDao().deleteByItemId(clamped.id)
                db.continueDailySnapshotDao().deleteByPlan(clamped.id)
            }
            // 第 3 档：保留滑窗已播进度，BY_ROUNDS 调小 targetRounds 时安全截断，发现脏 windowCursorIndex 则清理
            effectiveTier == PlanEditResetTier.TIER_3_TARGET_OR_BEHAVIOR_ONLY &&
                clamped.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW -> {
                val existingState = db.strategyStateDao().getByItemId(clamped.id)
                if (existingState != null) {
                    val existingRuntime = SlidingRoundsCodec.decode(existingState.dailyQueueSnapshotJson)
                    val reconciled = reconcileSlidingRuntimeOnTier3(clamped, existingRuntime, slidingResumeTurnedOff)
                    if (reconciled == null) {
                        db.strategyStateDao().deleteByItemId(clamped.id)
                    } else if (reconciled != existingRuntime) {
                        db.strategyStateDao().upsert(
                            com.xunting.data.db.StrategyStateEntity(
                                scheduleItemId = clamped.id,
                                cursorIndex = clamped.cursorIndex.coerceAtLeast(0),
                                lastAdvanceDate = existingState.lastAdvanceDate,
                                ebbinghausHistoryJson = existingState.ebbinghausHistoryJson,
                                dailyQueueSnapshotJson = SlidingRoundsCodec.encode(reconciled),
                                dailySnapshotDate = null
                            )
                        )
                    }
                }
            }
            // 第 4 档：仅改名称，不触碰任何运行态与进度
            else -> Unit
        }
        PlanEditSaveResult(plan = clamped, tier = effectiveTier)
    }

    /** 重置滑窗当前窗口进度：保留 cursorIndex 不变，清零 positionMs / windowPlayedDays / lastPlayedDate 及策略运行态 */
    suspend fun resetSlidingWindowProgress(planId: Long): ListeningPlanEntity? = db.withTransaction {
        val plan = db.listeningPlanDao().getById(planId) ?: return@withTransaction null
        val updated = plan.copy(
            positionMs = 0L,
            windowPlayedDays = 0,
            lastPlayedDate = null,
            updatedAt = System.currentTimeMillis()
        )
        db.listeningPlanDao().update(updated)
        db.strategyStateDao().deleteByItemId(planId)
        db.continueDailySnapshotDao().deleteByPlan(planId)
        updated
    }

    /** 计划在当前目录下的可播曲目总数（与 SlotSessionCompiler.compile 同口径）；目录不可解析返回 0 */
    internal suspend fun playableTrackCount(plan: ListeningPlanEntity): Int {
        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
        val folder = db.folderDao().getBySourceAndRelativePath(planSource, plan.sourceUri.trim('/')) ?: return 0
        return com.xunting.domain.compiler.PlanTrackSelection.apply(
            plan,
            db.trackDao().getByFolderAndSource(folder.id, planSource)
        ).size
    }

    /** 重置艾宾浩斯学习进度：清零学习日、游标、断点与策略历史 */
    suspend fun resetEbbinghausProgress(planId: Long): ListeningPlanEntity? = db.withTransaction {
        val plan = db.listeningPlanDao().getById(planId) ?: return@withTransaction null
        val updated = plan.copy(
            ebbinghausDayIndex = 0,
            cursorIndex = 0,
            positionMs = 0L,
            lastPlayedDate = null,
            updatedAt = System.currentTimeMillis()
        )
        db.listeningPlanDao().update(updated)
        db.strategyStateDao().deleteByItemId(planId)
        db.continueDailySnapshotDao().deleteByPlan(planId)
        updated
    }

    /** 更换计划目录：内容选择与进度全部重置（含 windowPlayedDays），返回更新后的计划 */
    suspend fun changePlanSource(
        planId: Long,
        sourceUri: String,
        newSource: String? = null
    ): ListeningPlanEntity? =
        db.withTransaction {
            PlanSourceChangeExecutor.changePlanSource(
                store = RoomPlanSourceStore(db),
                planId = planId,
                sourceUri = sourceUri,
                newSource = newSource
            )
        }

    /**
     * 手动推进/修改起始集数后清空打卡日期与策略运行态，防止下一场被跨日逻辑多推一步或残留旧窗口遍数。
     * 游标按当前可播曲目总数钳制到 [0, total-1]（目录不可解析时仅保底 0），返回落库后的计划。
     */
    suspend fun markManualProgressChange(
        planId: Long,
        newCursorIndex: Int,
        newPositionMs: Long = 0L
    ): ListeningPlanEntity? = db.withTransaction {
        val plan = db.listeningPlanDao().getById(planId) ?: return@withTransaction null
        val playableTotal = playableTrackCount(plan)
        val clampedCursor = if (playableTotal > 0) {
            PlanBinding.clampCursorIndex(newCursorIndex, playableTotal)
        } else {
            newCursorIndex.coerceAtLeast(0)
        }
        val updated = PlanBinding.afterManualProgress(plan, clampedCursor, newPositionMs)
        db.listeningPlanDao().update(updated)
        db.strategyStateDao().deleteByItemId(planId)
        db.continueDailySnapshotDao().deleteByPlan(planId)
        updated
    }
}

/** Room 适配器：复用现有 DAO 操作，事务由 ListeningPlanRepository 外层 withTransaction 统一持有 */
private class RoomScheduleBulkStore(private val db: XuntingDatabase) : ScheduleBulkStore {
    private val slotDao get() = db.scheduleSlotDao()
    private val stepDao get() = db.scheduleStepDao()

    override suspend fun getSlotsByMode(mode: ScheduleMode) = slotDao.getByMode(mode)

    override suspend fun getStepsBySlot(slotId: Long) = stepDao.getBySlot(slotId)

    override suspend fun insertSlot(slot: ScheduleSlotEntity): Long = slotDao.insert(slot)

    override suspend fun updateSlot(slot: ScheduleSlotEntity) = slotDao.update(slot)

    override suspend fun insertSteps(steps: List<ScheduleStepEntity>) {
        if (steps.isNotEmpty()) stepDao.insertAll(steps)
    }

    override suspend fun deleteStepsBySlot(slotId: Long) = stepDao.deleteBySlot(slotId)

    override suspend fun deleteSlot(slotId: Long) = slotDao.deleteById(slotId)
}

/** Room 版精准冲突与扣减内核适配器（须在 db.withTransaction 内调用） */
private class RoomScheduleMutationStore(private val db: XuntingDatabase) : ScheduleMutationStore {
    private val slotDao get() = db.scheduleSlotDao()
    private val stepDao get() = db.scheduleStepDao()

    override suspend fun getSlotsByMode(mode: ScheduleMode) = slotDao.getByMode(mode)

    override suspend fun getStepsBySlot(slotId: Long) = stepDao.getBySlot(slotId)

    override suspend fun insertSlot(slot: ScheduleSlotEntity): Long = slotDao.insert(slot)

    override suspend fun updateSlot(slot: ScheduleSlotEntity) = slotDao.update(slot)

    override suspend fun deleteSlot(slotId: Long) = slotDao.deleteById(slotId)

    override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> {
        if (steps.isEmpty()) return emptyList()
        return steps.map { stepDao.insert(it) }
    }

    override suspend fun deleteStepsBySlot(slotId: Long) = stepDao.deleteBySlot(slotId)
}

/** 换目录存储抽象：支持纯 JVM 单元测试验证 strategy_states 与 continue_daily_snapshots 清理 */
internal interface PlanSourceStore {
    suspend fun getStepById(stepId: Long): ScheduleStepEntity?
    suspend fun getPlanById(planId: Long): ListeningPlanEntity?
    suspend fun countPlanReferences(planId: Long): Int
    suspend fun insertPlan(plan: ListeningPlanEntity): Long
    suspend fun updatePlan(plan: ListeningPlanEntity)
    suspend fun updateStep(step: ScheduleStepEntity)
    suspend fun deleteStrategyState(planId: Long)
    suspend fun deleteContinueDailySnapshot(planId: Long)
}

internal object PlanSourceChangeExecutor {
    suspend fun changeStepSource(
        store: PlanSourceStore,
        stepId: Long,
        newSourceUri: String,
        newSource: String? = null
    ): Long? {
        val step = store.getStepById(stepId) ?: return null
        val plan = store.getPlanById(step.planId) ?: return null
        val refCount = store.countPlanReferences(plan.id)
        val change = PlanBinding.sourceChange(plan, refCount, newSourceUri, newSource)
        return when (change.action) {
            SourceChangeAction.REBIND_NEW_PLAN -> {
                val newId = store.insertPlan(change.newPlan!!)
                store.updateStep(step.copy(planId = newId))
                newId
            }

            SourceChangeAction.UPDATE_IN_PLACE -> {
                store.updatePlan(change.updatedPlan!!)
                store.deleteStrategyState(plan.id)
                store.deleteContinueDailySnapshot(plan.id)
                plan.id
            }
        }
    }

    suspend fun changePlanSource(
        store: PlanSourceStore,
        planId: Long,
        sourceUri: String,
        newSource: String? = null
    ): ListeningPlanEntity? {
        val plan = store.getPlanById(planId) ?: return null
        val updated = PlanBinding.resetForSourceChange(
            plan.copy(
                sourceUri = sourceUri.trim('/'),
                source = newSource?.let { com.xunting.data.model.LibrarySource.normalize(it) }
                    ?: com.xunting.data.model.LibrarySource.normalize(plan.source),
                updatedAt = System.currentTimeMillis()
            )
        )
        store.updatePlan(updated)
        store.deleteStrategyState(updated.id)
        store.deleteContinueDailySnapshot(updated.id)
        return updated
    }
}

private class RoomPlanSourceStore(private val db: XuntingDatabase) : PlanSourceStore {
    override suspend fun getStepById(stepId: Long) = db.scheduleStepDao().getById(stepId)
    override suspend fun getPlanById(planId: Long) = db.listeningPlanDao().getById(planId)
    override suspend fun countPlanReferences(planId: Long) = db.listeningPlanDao().countReferences(planId)
    override suspend fun insertPlan(plan: ListeningPlanEntity) = db.listeningPlanDao().insert(plan)
    override suspend fun updatePlan(plan: ListeningPlanEntity) = db.listeningPlanDao().update(plan)
    override suspend fun updateStep(step: ScheduleStepEntity) = db.scheduleStepDao().update(step)
    override suspend fun deleteStrategyState(planId: Long) = db.strategyStateDao().deleteByItemId(planId)
    override suspend fun deleteContinueDailySnapshot(planId: Long) = db.continueDailySnapshotDao().deleteByPlan(planId)
}
