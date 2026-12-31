package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TargetType

/** 更换音频目录时的处理方式 */
enum class SourceChangeAction {
    /** 原计划被多条步骤共用：为当前步骤新建独立计划，不污染其他时段 */
    REBIND_NEW_PLAN,

    /** 原计划只被当前步骤引用：原地更新并重置进度 */
    UPDATE_IN_PLACE
}

/** 更换目录的纯计算结果 */
data class SourceChangeResult(
    val action: SourceChangeAction,
    /** 原地更新时写回的计划 */
    val updatedPlan: ListeningPlanEntity? = null,
    /** 共享计划拆分时新建的计划（id = 0 待插入） */
    val newPlan: ListeningPlanEntity? = null
)

/** 计划保存时的 4 档重置裁决（仅在点击「保存」时对比库内原计划 vs 本次提交参数） */
enum class PlanEditResetTier {
    /** 第 1 档：跨取数模式或换音频源（含非顺序组选曲变更）——清空全部旧进度 */
    TIER_1_CROSS_MODE_OR_SOURCE,

    /** 第 2 档：滑窗内改结构、切换推进方式或改起始集数——清空全部窗内进度标记 */
    TIER_2_SLIDING_STRUCTURE_OR_CURSOR,

    /** 第 3 档：同推进方式下仅调目标数值（targetRounds / advanceEveryNDays）或行为参数——保留已播进度，BY_ROUNDS 调小目标时安全截断 */
    TIER_3_TARGET_OR_BEHAVIOR_ONLY,

    /** 第 4 档：仅改名称或无影响运行的变更——零进度变动 */
    TIER_4_NAME_OR_NOOP
}

/**
 * 共享计划的解绑、孤儿清理与精准 Diff（SPEC 1.4 / 7.2 / 7.4）。
 */
object PlanBinding {

    /**
     * 判定计划编辑落库应命中的 4 档重置级别：
     * - 顺序大模式内（ALL ↔ SEQ_RESUME）仅开关断点续播归入第 3 档，不清空进度；
     * - 仅改计划名称或无实质参数变化归入第 4 档。
     */
    fun classifyPlanEditTier(
        old: ListeningPlanEntity,
        edited: ListeningPlanEntity
    ): PlanEditResetTier {
        val normalizedOldUri = old.sourceUri.trim('/')
        val normalizedEditedUri = edited.sourceUri.trim('/')
        val normalizedOldSource = com.xunting.data.model.LibrarySource.normalize(old.source)
        val normalizedEditedSource = com.xunting.data.model.LibrarySource.normalize(edited.source)
        val sourceChanged = normalizedEditedUri != normalizedOldUri ||
            normalizedEditedSource != normalizedOldSource
        val seqGroupBoth = isSequentialGroup(old.playMode) && isSequentialGroup(edited.playMode)
        val crossGroupModeChanged = edited.playMode != old.playMode && !seqGroupBoth
        val selectionChanged = isSelectionChanged(old, edited)

        // 第 1 档：跨取数模式或换音频源（含非顺序组选曲变更）
        if (sourceChanged || crossGroupModeChanged || (selectionChanged && !seqGroupBoth)) {
            return PlanEditResetTier.TIER_1_CROSS_MODE_OR_SOURCE
        }

        val bothSliding = old.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW &&
            edited.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW
        if (bothSliding) {
            val windowStructureChanged = edited.windowSize != old.windowSize ||
                edited.stepSize != old.stepSize ||
                edited.oldTrackRepeat != old.oldTrackRepeat ||
                edited.newTrackRepeat != old.newTrackRepeat ||
                edited.windowAdvance != old.windowAdvance ||
                edited.cursorIndex != old.cursorIndex
            if (windowStructureChanged) {
                return PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR
            }
        } else if (edited.cursorIndex != old.cursorIndex ||
            edited.ebbinghausDayIndex != old.ebbinghausDayIndex ||
            (seqGroupBoth && selectionChanged)
        ) {
            return PlanEditResetTier.TIER_2_SLIDING_STRUCTURE_OR_CURSOR
        }

        val oldParams = com.xunting.domain.compiler.PlanModeParams.parse(old.modeParamsJson)
        val editedParams = com.xunting.domain.compiler.PlanModeParams.parse(edited.modeParamsJson)
        val behaviorChanged = edited.advanceEveryNDays != old.advanceEveryNDays ||
            (seqGroupBoth && edited.playMode != old.playMode) ||
            editedParams.targetRounds != oldParams.targetRounds ||
            editedParams.resumeRewindSec != oldParams.resumeRewindSec ||
            editedParams.resumeEnabled != oldParams.resumeEnabled ||
            editedParams.dailyNew != oldParams.dailyNew ||
            editedParams.intervals != oldParams.intervals ||
            editedParams.reviewRepeat != oldParams.reviewRepeat ||
            editedParams.newRepeat != oldParams.newRepeat
        if (behaviorChanged) {
            return PlanEditResetTier.TIER_3_TARGET_OR_BEHAVIOR_ONLY
        }
        return PlanEditResetTier.TIER_4_NAME_OR_NOOP
    }

    fun decideSourceChange(sharedRefCount: Int): SourceChangeAction =
        if (sharedRefCount > 1) SourceChangeAction.REBIND_NEW_PLAN else SourceChangeAction.UPDATE_IN_PLACE

    /**
     * 步骤换目录：
     * - 共享计划：克隆副本并重置进度，原计划完全不动
     * - 独享计划：原地更新 sourceUri 并重置进度
     */
    fun sourceChange(
        plan: ListeningPlanEntity,
        sharedRefCount: Int,
        newSourceUri: String,
        newSource: String? = null
    ): SourceChangeResult {
        val action = decideSourceChange(sharedRefCount)
        val trimmed = newSourceUri.trim('/')
        val resolvedSource = newSource?.let { com.xunting.data.model.LibrarySource.normalize(it) }
            ?: com.xunting.data.model.LibrarySource.normalize(plan.source)
        return when (action) {
            SourceChangeAction.REBIND_NEW_PLAN -> SourceChangeResult(
                action = action,
                newPlan = resetForSourceChange(
                    plan.copy(
                        id = 0,
                        name = trimmed.trimEnd('/').substringAfterLast('/').ifBlank { plan.name },
                        sourceUri = trimmed,
                        source = resolvedSource,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            )

            SourceChangeAction.UPDATE_IN_PLACE -> SourceChangeResult(
                action = action,
                updatedPlan = resetForSourceChange(
                    plan.copy(
                        sourceUri = trimmed,
                        source = resolvedSource,
                        updatedAt = System.currentTimeMillis()
                    )
                )
            )
        }
    }

    /** 全量计划中，已无步骤引用的孤儿计划 */
    fun plansToDelete(allPlanIds: Collection<Long>, referencedPlanIds: Set<Long>): List<Long> =
        allPlanIds.filter { it !in referencedPlanIds }

    /** 手动重置时的纯进度归零（保留选曲范围） */
    fun resetProgress(plan: ListeningPlanEntity): ListeningPlanEntity = plan.copy(
        cursorIndex = 0,
        positionMs = 0L,
        ebbinghausDayIndex = 0,
        windowPlayedDays = 0,
        lastPlayedDate = null
    )

    /** 更换目录时的全量重置：在进度归零基础上同步清空选曲范围 */
    fun resetForSourceChange(plan: ListeningPlanEntity): ListeningPlanEntity =
        resetProgress(plan).copy(
            targetType = TargetType.FOLDER,
            rangeStart = null,
            rangeEnd = null,
            trackIdsJson = null
        )

    /** 校验库内计划与运行态/快照记录的源标识是否一致（空 expectedSourceUri 视为不安全直接拒写） */
    fun isSamePlanSource(
        plan: ListeningPlanEntity,
        expectedSourceUri: String,
        expectedSource: String
    ): Boolean = isSamePlanSource(
        planSourceUri = plan.sourceUri,
        planSource = plan.source,
        expectedSourceUri = expectedSourceUri,
        expectedSource = expectedSource
    )

    /** 规范化比对两个源标识（trim('/') + LibrarySource.normalize）；expectedSourceUri 为空直接返回 false */
    fun isSamePlanSource(
        planSourceUri: String,
        planSource: String,
        expectedSourceUri: String,
        expectedSource: String
    ): Boolean {
        val normExpectedUri = expectedSourceUri.trim('/')
        if (normExpectedUri.isEmpty()) return false
        if (planSourceUri.trim('/') != normExpectedUri) return false
        if (expectedSource.isNotBlank()) {
            val normPlanSrc = com.xunting.data.model.LibrarySource.normalize(planSource)
            val normExpectedSrc = com.xunting.data.model.LibrarySource.normalize(expectedSource)
            if (normPlanSrc != normExpectedSrc) return false
        }
        return true
    }

    /**
     * 规范化内容选择变更判定：
     * - FOLDER 模式不因 trackIdsJson 的 null 与 "[]" 或无关范围字段误判变更；
     * - TRACK_RANGE 仅比较起止范围；
     * - SPECIFIC_TRACKS 按解析后的曲目 ID 列表比较。
     */
    fun isSelectionChanged(old: ListeningPlanEntity, edited: ListeningPlanEntity): Boolean {
        if (edited.targetType != old.targetType) return true
        return when (edited.targetType) {
            TargetType.TRACK_RANGE ->
                edited.rangeStart != old.rangeStart || edited.rangeEnd != old.rangeEnd
            TargetType.SPECIFIC_TRACKS ->
                com.xunting.domain.compiler.PlanTrackSelection.parseIds(edited.trackIdsJson) !=
                    com.xunting.domain.compiler.PlanTrackSelection.parseIds(old.trackIdsJson)
            else -> false
        }
    }

    private fun isSequentialGroup(playMode: String): Boolean =
        playMode == com.xunting.data.db.PlaybackMode.ALL ||
            playMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME

    /**
     * 顺序模式（ALL / SEQ_RESUME）修改内容范围后的进度映射与越界兜底：
     * - 返回 (newCursorIndex, preserved)
     * - preserved = true：原播放曲目仍在新范围内，精准映射到新下标并保留 positionMs
     * - preserved = false：原进度已越界或不在新集合内，修正到新范围第 1 首并清零 positionMs
     */
    private fun resolveSequentialCursorAfterSelectionChange(
        old: ListeningPlanEntity,
        edited: ListeningPlanEntity,
        oldSelectedTrackIds: List<Long>?,
        newSelectedTrackIds: List<Long>?
    ): Pair<Int, Boolean> {
        if (oldSelectedTrackIds != null && newSelectedTrackIds != null) {
            val oldTrackId = oldSelectedTrackIds.getOrNull(old.cursorIndex) ?: return 0 to false
            val mappedIdx = newSelectedTrackIds.indexOf(oldTrackId)
            return if (mappedIdx >= 0) mappedIdx to true else 0 to false
        }
        return when {
            old.targetType == TargetType.SPECIFIC_TRACKS && edited.targetType == TargetType.SPECIFIC_TRACKS -> {
                val oldIds = com.xunting.domain.compiler.PlanTrackSelection.parseIds(old.trackIdsJson)
                val newIds = com.xunting.domain.compiler.PlanTrackSelection.parseIds(edited.trackIdsJson)
                val oldTrackId = oldIds.getOrNull(old.cursorIndex) ?: return 0 to false
                val mappedIdx = newIds.indexOf(oldTrackId)
                if (mappedIdx >= 0) mappedIdx to true else 0 to false
            }
            old.targetType != TargetType.SPECIFIC_TRACKS && edited.targetType != TargetType.SPECIFIC_TRACKS -> {
                val oldStart = if (old.targetType == TargetType.TRACK_RANGE) (old.rangeStart ?: 1).coerceAtLeast(1) else 1
                val oldAbs = oldStart + old.cursorIndex.coerceAtLeast(0)
                val newStart = if (edited.targetType == TargetType.TRACK_RANGE) (edited.rangeStart ?: 1).coerceAtLeast(1) else 1
                val newEnd = if (edited.targetType == TargetType.TRACK_RANGE) {
                    (edited.rangeEnd ?: Int.MAX_VALUE).coerceAtLeast(newStart)
                } else {
                    Int.MAX_VALUE
                }
                if (oldAbs in newStart..newEnd) (oldAbs - newStart) to true else 0 to false
            }
            else -> 0 to false
        }
    }

    /**
     * 精准 Diff 落库（唯一真源 4 档重置裁决）：
     * - 第 1 档（换源 / 跨取数模式 / 非顺序组选曲变更）：彻底清空全部旧进度（positionMs / windowPlayedDays / lastPlayedDate / 异模式游标）
     * - 第 2 档（滑窗改结构 / 推进方式 / 游标，或非滑窗改游标 / 学习日）：清空窗内进度与打卡日期
     * - 第 3 档（同推进方式仅调 targetRounds / advanceEveryNDays / 回退 / 续播开关）：保留已播进度（仅滑窗关续播清零 positionMs）
     * - 第 4 档（仅改名称）：零进度变动
     */
    fun applyPlanEdit(
        old: ListeningPlanEntity,
        edited: ListeningPlanEntity,
        oldSelectedTrackIds: List<Long>? = null,
        newSelectedTrackIds: List<Long>? = null
    ): ListeningPlanEntity {
        val normalizedOldUri = old.sourceUri.trim('/')
        val normalizedEditedUri = edited.sourceUri.trim('/')
        val normalizedOldSource = com.xunting.data.model.LibrarySource.normalize(old.source)
        val normalizedEditedSource = com.xunting.data.model.LibrarySource.normalize(edited.source)
        val sourceChanged = normalizedEditedUri != normalizedOldUri ||
            normalizedEditedSource != normalizedOldSource
        if (sourceChanged) {
            return resetForSourceChange(
                edited.copy(
                    sourceUri = normalizedEditedUri,
                    source = normalizedEditedSource,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
        val selectionChanged = isSelectionChanged(old, edited)
        val seqGroupBoth = isSequentialGroup(old.playMode) && isSequentialGroup(edited.playMode)
        val crossGroupModeChanged = edited.playMode != old.playMode && !seqGroupBoth
        if (crossGroupModeChanged) {
            // 第 1 档：跨取数模式保存，仅保留名称/目录与本次提交的选曲及新模式参数，彻底清空旧进度
            val nextCursor = when (edited.playMode) {
                com.xunting.data.db.PlaybackMode.SLIDING_WINDOW,
                com.xunting.data.db.PlaybackMode.SEQ_RESUME -> edited.cursorIndex.coerceAtLeast(0)
                else -> 0
            }
            val nextEbbDay = if (edited.playMode == com.xunting.data.db.PlaybackMode.EBBINGHAUS) {
                edited.ebbinghausDayIndex.coerceAtLeast(0)
            } else {
                0
            }
            return edited.copy(
                sourceUri = normalizedEditedUri,
                source = normalizedEditedSource,
                cursorIndex = nextCursor,
                positionMs = 0L,
                ebbinghausDayIndex = nextEbbDay,
                windowPlayedDays = 0,
                lastPlayedDate = null,
                updatedAt = System.currentTimeMillis()
            )
        }
        val seqMapping = if (selectionChanged && seqGroupBoth) {
            resolveSequentialCursorAfterSelectionChange(old, edited, oldSelectedTrackIds, newSelectedTrackIds)
        } else {
            null
        }
        val seqSelectionPreserved = seqMapping?.second == true
        val effectiveCursorIndex = when {
            seqMapping != null -> seqMapping.first
            selectionChanged -> 0
            else -> edited.cursorIndex
        }
        val progressChanged = effectiveCursorIndex != old.cursorIndex ||
            edited.ebbinghausDayIndex != old.ebbinghausDayIndex
        val involvesSlidingWindow = old.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW ||
            edited.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW
        val windowStructureChanged = edited.windowSize != old.windowSize ||
            edited.stepSize != old.stepSize ||
            edited.oldTrackRepeat != old.oldTrackRepeat ||
            edited.newTrackRepeat != old.newTrackRepeat ||
            edited.windowAdvance != old.windowAdvance
        val slidingResumeTurnedOff = old.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW &&
            edited.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW &&
            com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(old.modeParamsJson) &&
            !com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(edited.modeParamsJson)
        val positionShouldReset = (if (seqSelectionPreserved) false else effectiveCursorIndex != old.cursorIndex) ||
            (selectionChanged && !seqSelectionPreserved) ||
            (involvesSlidingWindow && windowStructureChanged)
        val resetWindowDays = positionShouldReset || effectiveCursorIndex != old.cursorIndex
        return edited.copy(
            sourceUri = normalizedEditedUri,
            source = normalizedEditedSource,
            cursorIndex = effectiveCursorIndex,
            ebbinghausDayIndex = if (selectionChanged && !seqSelectionPreserved) 0 else edited.ebbinghausDayIndex,
            // 已播天数只信库内值：客户端回传一律忽略，仅游标/结构变更时按规则归零
            windowPlayedDays = if (resetWindowDays) 0 else old.windowPlayedDays,
            // 滑窗结构变更（推进方式 / 窗口 / 步长 / 新旧曲遍数）与游标变更同样清空打卡日期：
            // 否则 days=0 + 旧日期会被 advanceOnPlayDay 的 coerceAtLeast(1) 当作已播 1 天，新窗口首次到点即被跳过
            lastPlayedDate = if (
                (progressChanged && !seqSelectionPreserved) ||
                (selectionChanged && !seqSelectionPreserved) ||
                (involvesSlidingWindow && windowStructureChanged)
            ) {
                null
            } else {
                old.lastPlayedDate
            },
            positionMs = if (positionShouldReset || slidingResumeTurnedOff) 0L else old.positionMs,
            updatedAt = System.currentTimeMillis()
        )
    }

    /** 游标按可播曲目总数钳制到 [0, total-1]；曲目数为 0 时取 0 */
    fun clampCursorIndex(cursorIndex: Int, totalTracks: Int): Int =
        cursorIndex.coerceIn(0, (totalTracks - 1).coerceAtLeast(0))

    /** 槽内追加步骤时的顺序号 */
    fun nextOrderIndex(existing: List<ScheduleStepEntity>): Int =
        (existing.maxOfOrNull { it.orderIndex } ?: -1) + 1

    /**
     * 手动修改起始集数或点击「推下一步」后：清空打卡日期，确保下一场直接播调整后的结果，
     * 不被次日跨日逻辑多推一步。
     */
    fun afterManualProgress(
        plan: ListeningPlanEntity,
        newCursorIndex: Int,
        newPositionMs: Long = 0L
    ): ListeningPlanEntity = plan.copy(
        cursorIndex = newCursorIndex.coerceAtLeast(0),
        positionMs = newPositionMs.coerceAtLeast(0L),
        windowPlayedDays = 0,
        lastPlayedDate = null,
        updatedAt = System.currentTimeMillis()
    )

    /** 复制时间槽：目标模式已有同一分钟则合并追加，否则新建 */
    fun resolveSlotCopyTarget(
        targetSlots: List<ScheduleSlotEntity>,
        startTime: String
    ): SlotCopyTarget {
        val existing = targetSlots.firstOrNull { it.startTime == startTime }
        return if (existing != null) SlotCopyTarget.Existing(existing.id) else SlotCopyTarget.NewSlot
    }
}
