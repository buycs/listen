package com.xunting.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.TargetType
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.compiler.PlanTrackSelection
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingWindowCalculator
import com.xunting.ui.theme.LocalHearthColors

/**
 * 共享计划编辑弹层（批次二 · 第 3 弹精修版）：
 * - 动态标题「计划 · <名称>」（空名兜底「计划设置」）
 * - 3 处长提示统一改为单行 + 点击弹出居中轻浮层（消除页内展开跳动）
 * - 12 处数字项统一升级为混合可输入步进器（- [数字] +，支持点按 ±1 与直接键盘输入）
 * - 点选音频一步直达，空选取消自动回退原范围
 * - 切换模式时严格收起高级折叠区
 * - 续播回退保留现网 6 预设轻药丸（3秒~10分）+ 自定义秒数（3~600）
 */

/** 动态弹层标题：非空显示「计划 · <名称>」，空白兜底「计划设置」 */
internal fun planEditorSheetTitle(name: String): String {
    val trimmed = name.trim()
    return if (trimmed.isEmpty()) "计划设置" else "计划 · $trimmed"
}

/** 4 种播放模式的一句话通俗说明（统一使用「时段」，严禁出现「时间槽」） */
internal fun planEditorModeDescription(mode: String): String = when (mode) {
    PlaybackMode.ALL, PlaybackMode.SEQ_RESUME -> "按曲目顺序播放；开启断点续播后跨时段共享进度"
    PlaybackMode.SLIDING_WINDOW -> "每天新旧交替往前推进；支持跨时段断点续播"
    PlaybackMode.SHUFFLE -> "每轮基于完整目录重新洗牌，跨轮防首尾重复"
    PlaybackMode.EBBINGHAUS -> "按实际学习日安排新学与复习，支持全部 5 种停止条件"
    else -> ""
}

/** 两段式来源路径拆分：前半段（含「来源：」前缀）+ 末级目录（含前导「/」），确保窄屏始终保底显示末级目录名 */
internal fun splitSourcePathForEllipsis(rawPath: String): Pair<String, String> {
    val clean = rawPath.trim().let { p ->
        if (p.length > 1) p.trimEnd('/') else p
    }
    if (clean.isEmpty()) return "来源：" to ""
    val lastSlash = clean.lastIndexOf('/')
    return if (lastSlash > 0) {
        "来源：${clean.substring(0, lastSlash)}" to clean.substring(lastSlash)
    } else {
        "来源：" to clean
    }
}

/** 来源路径中间省略：保留首段与末尾目录名，确保末尾清晰可见 */
internal fun formatMiddleEllipsisPath(rawPath: String, maxLength: Int = 26): String {
    val clean = rawPath.trim()
    if (clean.length <= maxLength) return clean
    val segments = clean.split('/').filter { it.isNotEmpty() }
    if (segments.size >= 3) {
        val head = segments.first()
        val tail = mutableListOf(segments.last())
        for (i in segments.size - 2 downTo 1) {
            val candidate = "$head/…/${segments[i]}/${tail.joinToString("/")}"
            if (candidate.length <= maxLength) {
                tail.add(0, segments[i])
            } else {
                break
            }
        }
        val joined = "$head/…/${tail.joinToString("/")}"
        if (joined.length <= maxLength + 8) return joined
    }
    val tailKeep = (maxLength / 2).coerceAtLeast(8)
    val headKeep = (maxLength - tailKeep - 1).coerceAtLeast(4)
    return "${clean.take(headKeep)}…${clean.takeLast(tailKeep)}"
}

/** 步进器边界夹紧纯函数 */
internal fun clampStepNumber(raw: String, fallback: Int, min: Int, max: Int): Int =
    (raw.trim().toIntOrNull() ?: fallback).coerceIn(min, max)

/** 滑动窗口本次预览：旧曲/新曲首数与展开后的总首数 */
internal data class WindowPreview(
    val oldCount: Int,
    val newCount: Int,
    val totalPlays: Int
)

/** 计算滑动窗口预览统计（供 UI 与单测复用） */
internal fun computeSlidingWindowPreview(
    totalTracks: Int,
    windowSize: Int,
    stepSize: Int,
    cursorInput: String,
    oldRepeat: Int,
    newRepeat: Int
): WindowPreview? {
    if (totalTracks <= 0) return null
    val safeWin = windowSize.coerceAtLeast(1)
    val safeStep = stepSize.coerceAtLeast(1)
    val safeOldRep = oldRepeat.coerceIn(1, 10)
    val safeNewRep = newRepeat.coerceIn(1, 10)
    val cursorIndex = ((cursorInput.toIntOrNull() ?: 1) - 1).coerceIn(0, totalTracks - 1)
    val slice = SlidingWindowCalculator.calculateWindow(
        totalTracks = totalTracks,
        windowSize = safeWin,
        stepSize = safeStep,
        cursorIndex = cursorIndex
    ) ?: return null
    val indices = (slice.startIndex until slice.endExclusive).toList()
    val oldCount: Int
    val newCount: Int
    if (slice.startIndex <= 0 || safeStep >= safeWin) {
        oldCount = 0
        newCount = indices.size
    } else {
        val prevEndExclusive = maxOf(0, slice.startIndex - safeStep) + safeWin
        oldCount = indices.count { it < prevEndExclusive }
        newCount = indices.size - oldCount
    }
    return WindowPreview(
        oldCount = oldCount,
        newCount = newCount,
        totalPlays = oldCount * safeOldRep + newCount * safeNewRep
    )
}

/** 汇总编辑表单为落库实体（纯函数，便于单测验证归一化与范围边界） */
internal fun buildUpdatedPlanFromEditor(
    plan: ListeningPlanEntity,
    initialPlanParams: ModeParams,
    name: String,
    targetType: String,
    rangeStart: String,
    rangeEnd: String,
    trackIdsInOrder: List<Long>,
    selectedTrackIds: Set<Long>,
    mode: String,
    resumeEnabled: Boolean,
    slidingResumeEnabled: Boolean,
    windowSize: String,
    stepSize: String,
    advance: String,
    advanceEveryDays: String,
    oldTrackRepeat: String,
    newTrackRepeat: String,
    targetRounds: String,
    resumeRewindSec: String,
    cursor: String,
    dayIndex: String,
    ebbinghausDailyNew: String,
    ebbinghausIntervals: String,
    ebbinghausReviewRepeat: String,
    ebbinghausNewRepeat: String,
    totalTracks: Int = 0,
    originalUiMode: String = mode
): ListeningPlanEntity {
    val effectivePlayMode = if (mode == PlaybackMode.ALL) {
        if (resumeEnabled) PlaybackMode.SEQ_RESUME else PlaybackMode.ALL
    } else {
        mode
    }
    val crossGroupModeChanged = originalUiMode != mode && !(
        (originalUiMode == PlaybackMode.ALL || originalUiMode == PlaybackMode.SEQ_RESUME) &&
            (mode == PlaybackMode.ALL || mode == PlaybackMode.SEQ_RESUME)
        )
    val mergedParams = PlanModeParams.normalize(
        initialPlanParams.copy(
            targetRounds = if (mode == PlaybackMode.SLIDING_WINDOW && advance == WindowAdvance.BY_ROUNDS) {
                (targetRounds.toIntOrNull() ?: PlanModeParams.DEFAULT_UI_TARGET_ROUNDS)
                    .coerceIn(1, 99)
            } else {
                initialPlanParams.targetRounds
            },
            resumeRewindSec = (resumeRewindSec.toIntOrNull() ?: initialPlanParams.resumeRewindSec)
                .coerceIn(
                    PlanModeParams.MIN_RESUME_REWIND_SEC,
                    PlanModeParams.MAX_RESUME_REWIND_SEC
                ),
            // 维持底层兼容契约：不在 UI 暴露 loopAtEnd 开关，内部固定为 true
            loopAtEnd = true,
            resumeEnabled = when (mode) {
                PlaybackMode.ALL -> resumeEnabled
                PlaybackMode.SLIDING_WINDOW -> slidingResumeEnabled
                else -> initialPlanParams.resumeEnabled
            },
            dailyNew = if (mode == PlaybackMode.EBBINGHAUS) {
                ebbinghausDailyNew.toIntOrNull()?.coerceIn(1, 99) ?: 1
            } else {
                initialPlanParams.dailyNew
            },
            intervals = if (mode == PlaybackMode.EBBINGHAUS) {
                PlanModeParams.parseIntervals(ebbinghausIntervals)
            } else {
                initialPlanParams.intervals
            },
            reviewRepeat = if (mode == PlaybackMode.EBBINGHAUS) {
                ebbinghausReviewRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1
            } else {
                initialPlanParams.reviewRepeat
            },
            newRepeat = if (mode == PlaybackMode.EBBINGHAUS) {
                ebbinghausNewRepeat.toIntOrNull()?.coerceIn(1, 10) ?: initialPlanParams.newRepeat
            } else {
                initialPlanParams.newRepeat
            }
        )
    )
    return plan.copy(
        name = name.trim().ifBlank { plan.name },
        targetType = targetType,
        rangeStart = if (targetType == TargetType.TRACK_RANGE) {
            rangeStart.toIntOrNull()?.coerceIn(1, 9999) ?: 1
        } else {
            null
        },
        rangeEnd = if (targetType == TargetType.TRACK_RANGE) {
            rangeEnd.toIntOrNull()?.coerceIn(1, 9999)
        } else {
            null
        },
        trackIdsJson = if (targetType == TargetType.SPECIFIC_TRACKS) {
            PlanTrackSelection.encodeIds(trackIdsInOrder.filter { it in selectedTrackIds })
        } else {
            null
        },
        playMode = effectivePlayMode,
        windowSize = windowSize.toIntOrNull()?.coerceIn(1, 99) ?: plan.windowSize,
        stepSize = stepSize.toIntOrNull()?.coerceIn(1, 99) ?: plan.stepSize,
        windowAdvance = advance,
        continueDaily = false,
        advanceEveryNDays = advanceEveryDays.toIntOrNull()?.coerceIn(1, 99) ?: plan.advanceEveryNDays,
        // 已播天数为只读进度：编辑器不再手填，沿用库内值，由 PlanBinding.applyPlanEdit 按游标/结构变更规则归零
        windowPlayedDays = plan.windowPlayedDays.coerceIn(0, 99),
        oldTrackRepeat = oldTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1,
        newTrackRepeat = newTrackRepeat.toIntOrNull()?.coerceIn(1, 10) ?: 1,
        cursorIndex = when {
            mode == PlaybackMode.SLIDING_WINDOW -> {
                val fallbackCursor = if (crossGroupModeChanged) 1 else (plan.cursorIndex + 1)
                val rawCursor = ((cursor.toIntOrNull() ?: fallbackCursor) - 1).coerceIn(0, 9998)
                if (totalTracks > 0) com.xunting.domain.schedule.PlanBinding.clampCursorIndex(rawCursor, totalTracks) else rawCursor
            }
            crossGroupModeChanged -> 0
            else -> plan.cursorIndex
        },
        ebbinghausDayIndex = if (mode == PlaybackMode.EBBINGHAUS) {
            val fallbackDay = if (crossGroupModeChanged) 1 else (plan.ebbinghausDayIndex + 1)
            ((dayIndex.toIntOrNull() ?: fallbackDay) - 1).coerceIn(0, 9998)
        } else if (crossGroupModeChanged) {
            0
        } else {
            plan.ebbinghausDayIndex
        },
        modeParamsJson = PlanModeParams.encode(mergedParams)
    )
}

/** 弹窗内单个大模式的草稿快照（仅存在于弹窗内存，绝不提前写库） */
internal data class PlanModeDraftSnapshot(
    val resumeEnabled: Boolean = false,
    val slidingResumeEnabled: Boolean = true,
    val windowSize: String = "3",
    val stepSize: String = "1",
    val advance: String = WindowAdvance.DAILY,
    val cursor: String = "1",
    val dayIndex: String = "1",
    val advanceEveryDays: String = "1",
    val oldTrackRepeat: String = "1",
    val newTrackRepeat: String = "1",
    val targetRounds: String = PlanModeParams.DEFAULT_UI_TARGET_ROUNDS.toString(),
    val resumeRewindSec: String = PlanModeParams.DEFAULT_RESUME_REWIND_SEC.toString(),
    val ebbinghausDailyNew: String = "1",
    val ebbinghausIntervals: String = PlanModeParams.DEFAULT_INTERVALS.joinToString(","),
    val ebbinghausReviewRepeat: String = "1",
    val ebbinghausNewRepeat: String = "1"
) {
    companion object {
        /** 首次切到非原大模式时的干净默认草稿（起始集数第 1 集，不带入旧模式游标） */
        fun cleanDefaultFor(targetMode: String): PlanModeDraftSnapshot = PlanModeDraftSnapshot(
            resumeEnabled = targetMode == PlaybackMode.ALL,
            slidingResumeEnabled = true,
            windowSize = "3",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            cursor = "1",
            dayIndex = "1",
            advanceEveryDays = "1",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = PlanModeParams.DEFAULT_UI_TARGET_ROUNDS.toString(),
            resumeRewindSec = PlanModeParams.DEFAULT_RESUME_REWIND_SEC.toString(),
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = PlanModeParams.DEFAULT_INTERVALS.joinToString(","),
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1"
        )
    }
}

/** 判断滑窗当前草稿是否触发第 1 档（跨大模式）或第 2 档（改结构/推进方式/游标）重置 */
internal fun willResetSlidingOnSave(
    originalPlan: ListeningPlanEntity,
    currentMode: String,
    advance: String,
    windowSizeValue: Int,
    stepSizeValue: Int,
    oldRepeatValue: Int,
    newRepeatValue: Int,
    cursorValue: Int
): Boolean {
    if (currentMode != PlaybackMode.SLIDING_WINDOW) return false
    if (originalPlan.playMode != PlaybackMode.SLIDING_WINDOW) return true
    return advance != originalPlan.windowAdvance ||
        windowSizeValue != originalPlan.windowSize.coerceIn(1, 99) ||
        stepSizeValue != originalPlan.stepSize.coerceIn(1, 99) ||
        oldRepeatValue != originalPlan.oldTrackRepeat.coerceIn(1, 10) ||
        newRepeatValue != originalPlan.newTrackRepeat.coerceIn(1, 10) ||
        (cursorValue - 1) != originalPlan.cursorIndex
}

/** 计算 BY_ROUNDS 编辑页展示的「第 X/Y 遍」（严格校验 windowCursorIndex 归属与待重置态） */
internal fun resolveDisplayedByRounds(
    plan: ListeningPlanEntity,
    roundsRuntime: SlidingRoundsRuntime?,
    targetRounds: Int,
    willReset: Boolean
): Int {
    if (willReset) return 1
    val matchesWindow = roundsRuntime != null &&
        (roundsRuntime.windowCursorIndex == null || roundsRuntime.windowCursorIndex == plan.cursorIndex)
    val rawRound = if (matchesWindow) roundsRuntime?.currentRound ?: 0 else 0
    return rawRound.coerceIn(0, (targetRounds - 1).coerceAtLeast(0)) + 1
}

/** 计划编辑表单版本键：除计划 ID 与时间戳外，显式纳入来源与目录以防同时间戳换源漏重置 */
internal data class PlanEditorVersionKey(
    val planId: Long,
    val sourceUri: String,
    val source: String,
    val updatedAt: Long
)

internal fun planEditorVersionKey(plan: ListeningPlanEntity): PlanEditorVersionKey =
    PlanEditorVersionKey(
        planId = plan.id,
        sourceUri = plan.sourceUri,
        source = plan.source,
        updatedAt = plan.updatedAt
    )

/** 轻浮层详情类型 */
private enum class PlanDetailKind {
    SOURCE,
    SHARED,
    EBBINGHAUS
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun PlanEditorSheet(
    plan: ListeningPlanEntity,
    roundsRuntime: SlidingRoundsRuntime? = null,
    loadTracks: suspend (Long) -> List<PlanTrackItem>,
    sharedSlots: List<String> = emptyList(),
    sharedHint: String? = null,
    onChangeSource: () -> Unit,
    onResetEbbinghaus: () -> Unit,
    onResetSlidingProgress: (advanceHint: String) -> Unit = {},
    onDismiss: () -> Unit,
    onSave: (ListeningPlanEntity) -> Unit
) {
    // 表单草稿键不包含 updatedAt，避免弹窗内点击「重置本窗进度」触发刷新时丢掉其他未保存草稿
    val versionKey = Triple(plan.id, plan.sourceUri, plan.source)
    val originalUiMode = remember(versionKey) {
        if (plan.playMode == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else plan.playMode
    }
    val modeDraftSnapshots = remember(versionKey) {
        mutableMapOf<String, PlanModeDraftSnapshot>()
    }
    var name by remember(versionKey) { mutableStateOf(plan.name) }
    var targetType by remember(versionKey) { mutableStateOf(plan.targetType) }
    var prevTargetBeforePicker by remember(versionKey) { mutableStateOf(plan.targetType) }
    var rangeStart by remember(versionKey) { mutableStateOf((plan.rangeStart ?: 1).toString()) }
    var rangeEnd by remember(versionKey) { mutableStateOf(plan.rangeEnd?.toString() ?: "") }
    var selectedIds by remember(versionKey) {
        mutableStateOf(PlanTrackSelection.parseIds(plan.trackIdsJson).toSet())
    }
    var tracks by remember { mutableStateOf<List<PlanTrackItem>>(emptyList()) }
    var showTrackPicker by remember { mutableStateOf(false) }
    var showResetWindowConfirm by remember(versionKey) { mutableStateOf(false) }
    LaunchedEffect(plan.id, plan.sourceUri, plan.source) {
        tracks = loadTracks(plan.id)
        if (rangeEnd.isBlank() || rangeEnd.toIntOrNull() == 0) {
            rangeEnd = tracks.size.coerceAtLeast(1).toString()
        }
    }
    var mode by remember(versionKey) {
        mutableStateOf(if (plan.playMode == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else plan.playMode)
    }
    var resumeEnabled by remember(versionKey) {
        mutableStateOf(plan.playMode == PlaybackMode.SEQ_RESUME)
    }
    val initialPlanParams = remember(versionKey) {
        PlanModeParams.parse(plan.modeParamsJson)
    }
    var slidingResumeEnabled by remember(versionKey) {
        mutableStateOf(
            if (plan.playMode == PlaybackMode.SLIDING_WINDOW) {
                PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
            } else {
                true
            }
        )
    }
    var windowSize by remember(versionKey) { mutableStateOf(plan.windowSize.coerceIn(1, 99).toString()) }
    var stepSize by remember(versionKey) { mutableStateOf(plan.stepSize.coerceIn(1, 99).toString()) }
    var advance by remember(versionKey) { mutableStateOf(plan.windowAdvance) }
    var cursor by remember(versionKey) { mutableStateOf((plan.cursorIndex + 1).coerceIn(1, 9999).toString()) }
    var dayIndex by remember(versionKey) { mutableStateOf((plan.ebbinghausDayIndex + 1).coerceIn(1, 9999).toString()) }
    var advanceEveryDays by remember(versionKey) {
        mutableStateOf(plan.advanceEveryNDays.coerceIn(1, 99).toString())
    }
    var oldTrackRepeat by remember(versionKey) {
        mutableStateOf(plan.oldTrackRepeat.coerceIn(1, 10).toString())
    }
    var newTrackRepeat by remember(versionKey) {
        mutableStateOf(plan.newTrackRepeat.coerceIn(1, 10).toString())
    }
    var targetRounds by remember(versionKey) {
        val initVal = if (plan.windowAdvance == WindowAdvance.BY_ROUNDS) {
            initialPlanParams.targetRounds.coerceIn(1, 99)
        } else {
            initialPlanParams.targetRounds.takeIf { it > 1 }
                ?: PlanModeParams.DEFAULT_UI_TARGET_ROUNDS
        }
        mutableStateOf(initVal.toString())
    }
    var resumeRewindSec by remember(versionKey) {
        mutableStateOf(
            initialPlanParams.resumeRewindSec.coerceIn(
                PlanModeParams.MIN_RESUME_REWIND_SEC,
                PlanModeParams.MAX_RESUME_REWIND_SEC
            ).toString()
        )
    }
    var ebbinghausDailyNew by remember(versionKey) {
        mutableStateOf(initialPlanParams.dailyNew.coerceIn(1, 99).toString())
    }
    var ebbinghausIntervals by remember(versionKey) {
        mutableStateOf(initialPlanParams.intervals.joinToString(","))
    }
    var ebbinghausReviewRepeat by remember(versionKey) {
        mutableStateOf(initialPlanParams.reviewRepeat.coerceIn(1, 10).toString())
    }
    var ebbinghausNewRepeat by remember(versionKey) {
        mutableStateOf((initialPlanParams.newRepeat ?: initialPlanParams.reviewRepeat).coerceIn(1, 10).toString())
    }
    var showSlidingAdvanced by remember(versionKey) { mutableStateOf(false) }
    var showEbbinghausAdvanced by remember(versionKey) { mutableStateOf(false) }
    var activeDetail by remember(versionKey) { mutableStateOf<PlanDetailKind?>(null) }

    val windowSizeValue = clampStepNumber(windowSize, 1, 1, 99)
    val stepSizeValue = clampStepNumber(stepSize, 1, 1, 99)
    val oldRepeatValue = clampStepNumber(oldTrackRepeat, 1, 1, 10)
    val newRepeatValue = clampStepNumber(newTrackRepeat, 1, 1, 10)
    val totalTracks = tracks.size
    val maxCursorInput = if (totalTracks > 0) totalTracks else 9999
    val windowPreview = remember(
        versionKey, tracks, windowSizeValue, stepSizeValue, cursor, oldRepeatValue, newRepeatValue
    ) {
        if (mode != PlaybackMode.SLIDING_WINDOW) {
            null
        } else {
            computeSlidingWindowPreview(
                totalTracks = tracks.size,
                windowSize = windowSizeValue,
                stepSize = stepSizeValue,
                cursorInput = cursor,
                oldRepeat = oldRepeatValue,
                newRepeat = newRepeatValue
            )
        }
    }
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val isSequentialGroup = mode == PlaybackMode.ALL
    val hasSharedInfo = sharedSlots.isNotEmpty() || !sharedHint.isNullOrBlank()
    val sharedSummaryText = if (sharedSlots.isNotEmpty()) {
        "与 ${sharedSlots.size} 处时段共用进度 · 详情 ›"
    } else {
        "共用进度说明 · 详情 ›"
    }

    HearthBottomSheet(
        title = planEditorSheetTitle(name),
        onDismissRequest = onDismiss,
        sheetHeightFraction = 0.92f,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "保存计划",
                onClick = {
                    onSave(
                        buildUpdatedPlanFromEditor(
                            plan = plan,
                            initialPlanParams = initialPlanParams,
                            name = name,
                            targetType = targetType,
                            rangeStart = rangeStart,
                            rangeEnd = rangeEnd,
                            trackIdsInOrder = tracks.map { it.id },
                            selectedTrackIds = selectedIds,
                            mode = mode,
                            resumeEnabled = resumeEnabled,
                            slidingResumeEnabled = slidingResumeEnabled,
                            windowSize = windowSize,
                            stepSize = stepSize,
                            advance = advance,
                            advanceEveryDays = advanceEveryDays,
                            oldTrackRepeat = oldTrackRepeat,
                            newTrackRepeat = newTrackRepeat,
                            targetRounds = targetRounds,
                            resumeRewindSec = resumeRewindSec,
                            cursor = cursor,
                            dayIndex = dayIndex,
                            ebbinghausDailyNew = ebbinghausDailyNew,
                            ebbinghausIntervals = ebbinghausIntervals,
                            ebbinghausReviewRepeat = ebbinghausReviewRepeat,
                            ebbinghausNewRepeat = ebbinghausNewRepeat,
                            totalTracks = totalTracks,
                            originalUiMode = originalUiMode
                        )
                    )
                },
                variant = HearthButtonVariant.Primary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 12.dp)
        ) {
            // 1. 计划名称
            PlanSectionLabel("计划名称", topPadding = 0.dp)
            PlanFieldInput(
                value = name,
                onValueChange = { name = it },
                placeholder = "输入计划名称"
            )

            // 来源路径（两段式弹性中间省略：彻底保底末级目录名 + 点击弹轻浮层看全文）
            val (sourcePrefix, sourceTail) = remember(plan.sourceUri) {
                splitSourcePathForEllipsis(plan.sourceUri)
            }
            Row(
                modifier = Modifier
                    .padding(top = 10.dp)
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(11.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(11.dp))
                    .padding(start = 12.dp, end = 8.dp, top = 7.dp, bottom = 7.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                BoxWithConstraints(
                    modifier = Modifier
                        .weight(1f)
                        .clickable { activeDetail = PlanDetailKind.SOURCE }
                ) {
                    val tailMaxWidth = maxWidth * 0.55f
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = sourcePrefix,
                            modifier = Modifier.weight(1f, fill = false),
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3
                        )
                        if (sourceTail.isNotEmpty()) {
                            Text(
                                text = sourceTail,
                                modifier = Modifier.widthIn(max = tailMaxWidth),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis,
                                fontSize = 12.5.sp,
                                lineHeight = 17.sp,
                                color = extended.ink3
                            )
                        }
                    }
                }
                HearthChip(
                    text = "更换目录",
                    tone = HearthChipTone.AccentSoft,
                    height = 28.dp,
                    horizontalPadding = 10.dp,
                    fontSize = 12f,
                    onClick = onChangeSource
                )
            }

            // 共用进度提示（单行 + 点击弹轻浮层）
            if (hasSharedInfo) {
                PlanSingleLineInfoPill(
                    text = sharedSummaryText,
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.Info,
                    modifier = Modifier.padding(top = 10.dp),
                    onClick = { activeDetail = PlanDetailKind.SHARED }
                )
            }

            // 2. 内容范围
            PlanSectionLabel("内容范围")
            val targetIndex = when (targetType) {
                TargetType.TRACK_RANGE -> 1
                TargetType.SPECIFIC_TRACKS -> 2
                else -> 0
            }
            HearthSegmentedControl(
                options = listOf("整个目录", "区间选择", "点选音频"),
                selectedIndex = targetIndex,
                onSelect = { idx ->
                    when (idx) {
                        1 -> targetType = TargetType.TRACK_RANGE
                        2 -> {
                            prevTargetBeforePicker = targetType
                            targetType = TargetType.SPECIFIC_TRACKS
                            showTrackPicker = true
                        }
                        else -> targetType = TargetType.FOLDER
                    }
                },
                height = 38.dp,
                fontSize = 13f
            )
            when (targetType) {
                TargetType.TRACK_RANGE -> {
                    Column(modifier = Modifier.padding(top = 10.dp)) {
                        PlanParamCard {
                            PlanStepperRow(
                                title = "起始序号",
                                subtitle = "含首尾 · 从 1 开始",
                                value = rangeStart,
                                min = 1,
                                max = 9999,
                                fallback = 1,
                                onValueChange = { rangeStart = it }
                            )
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "结束序号",
                                subtitle = "共 ${tracks.size} 首可选",
                                value = rangeEnd,
                                min = 1,
                                max = 9999,
                                fallback = tracks.size.coerceAtLeast(1),
                                onValueChange = { rangeEnd = it }
                            )
                        }
                    }
                }
                TargetType.SPECIFIC_TRACKS -> {
                    Row(
                        modifier = Modifier
                            .padding(top = 10.dp)
                            .fillMaxWidth()
                            .heightIn(min = 44.dp)
                            .clip(RoundedCornerShape(11.dp))
                            .background(colors.background)
                            .border(1.dp, extended.line, RoundedCornerShape(11.dp))
                            .clickable {
                                prevTargetBeforePicker = TargetType.SPECIFIC_TRACKS
                                showTrackPicker = true
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(
                            text = "已选 ${selectedIds.size} / 共 ${tracks.size} 首",
                            fontSize = 13.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = "调整 ›",
                            fontSize = 12.5.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.primary
                        )
                    }
                }
                else -> {
                    Text(
                        text = "整个目录：共 ${tracks.size} 首",
                        modifier = Modifier.padding(top = 6.dp, start = 2.dp),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                    )
                }
            }

            // 3. 播放模式（1×4 单行，无损草稿切换：切至新大模式预览干净默认值，切回原模式完整还原）
            PlanSectionLabel("播放模式")
            ModeChoiceRow(
                selected = mode,
                onSelect = { next ->
                    if (next == mode) return@ModeChoiceRow
                    modeDraftSnapshots[mode] = PlanModeDraftSnapshot(
                        resumeEnabled = resumeEnabled,
                        slidingResumeEnabled = slidingResumeEnabled,
                        windowSize = windowSize,
                        stepSize = stepSize,
                        advance = advance,
                        cursor = cursor,
                        dayIndex = dayIndex,
                        advanceEveryDays = advanceEveryDays,
                        oldTrackRepeat = oldTrackRepeat,
                        newTrackRepeat = newTrackRepeat,
                        targetRounds = targetRounds,
                        resumeRewindSec = resumeRewindSec,
                        ebbinghausDailyNew = ebbinghausDailyNew,
                        ebbinghausIntervals = ebbinghausIntervals,
                        ebbinghausReviewRepeat = ebbinghausReviewRepeat,
                        ebbinghausNewRepeat = ebbinghausNewRepeat
                    )
                    val targetDraft = modeDraftSnapshots[next] ?: PlanModeDraftSnapshot.cleanDefaultFor(next)
                    resumeEnabled = targetDraft.resumeEnabled
                    slidingResumeEnabled = targetDraft.slidingResumeEnabled
                    windowSize = targetDraft.windowSize
                    stepSize = targetDraft.stepSize
                    advance = targetDraft.advance
                    cursor = targetDraft.cursor
                    dayIndex = targetDraft.dayIndex
                    advanceEveryDays = targetDraft.advanceEveryDays
                    oldTrackRepeat = targetDraft.oldTrackRepeat
                    newTrackRepeat = targetDraft.newTrackRepeat
                    targetRounds = targetDraft.targetRounds
                    resumeRewindSec = targetDraft.resumeRewindSec
                    ebbinghausDailyNew = targetDraft.ebbinghausDailyNew
                    ebbinghausIntervals = targetDraft.ebbinghausIntervals
                    ebbinghausReviewRepeat = targetDraft.ebbinghausReviewRepeat
                    ebbinghausNewRepeat = targetDraft.ebbinghausNewRepeat
                    mode = next
                    showSlidingAdvanced = false
                    showEbbinghausAdvanced = false
                }
            )
            Text(
                text = planEditorModeDescription(mode),
                modifier = Modifier.padding(top = 6.dp, start = 2.dp),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3
            )

            // 4. 模式联动参数区（单一暖底圆角卡 + 1dp 行间分隔）
            if (isSequentialGroup) {
                PlanSectionLabel("断点续播与模式参数")
                PlanParamCard {
                    PlanSwitchRow(
                        title = "断点续播",
                        subtitle = "跨时段共享进度，接着上次停下的位置听",
                        checked = resumeEnabled,
                        onCheckedChange = { resumeEnabled = it }
                    )
                    if (resumeEnabled) {
                        PlanCardDivider()
                        PlanRewindRow(
                            value = resumeRewindSec,
                            onValueChange = { resumeRewindSec = it }
                        )
                    }
                }
            }

            if (mode == PlaybackMode.SLIDING_WINDOW) {
                PlanSectionLabel("断点续播与模式参数")
                PlanParamCard {
                    PlanStepperRow(
                        title = "窗口大小",
                        subtitle = "每次循环的曲目数",
                        value = windowSize,
                        min = 1,
                        max = 99,
                        fallback = 1,
                        onValueChange = { windowSize = it }
                    )
                    PlanCardDivider()
                    PlanStepperRow(
                        title = "每次步进",
                        subtitle = "每次推进的曲目数",
                        value = stepSize,
                        min = 1,
                        max = 99,
                        fallback = 1,
                        onValueChange = { stepSize = it }
                    )
                    if (windowPreview != null) {
                        Text(
                            text = "本次窗口：旧曲 ${windowPreview.oldCount} 首、新曲 ${windowPreview.newCount} 首，共 ${windowPreview.totalPlays} 首",
                            modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 10.dp),
                            fontSize = 12.sp,
                            lineHeight = 16.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                    PlanCardDivider()
                    PlanStepperRow(
                        title = "起始集数",
                        subtitle = if (totalTracks > 0) "从 1 开始，共 $totalTracks 集" else "从 1 开始",
                        value = cursor,
                        min = 1,
                        max = maxCursorInput,
                        fallback = 1,
                        onValueChange = { cursor = it }
                    )
                    PlanCardDivider()
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 15.dp, vertical = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Text(
                            text = "推进方式",
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface
                        )
                        val advanceOptions = listOf(
                            WindowAdvance.DAILY to "按日",
                            WindowAdvance.PER_TRIGGER to "按场",
                            WindowAdvance.BY_ROUNDS to "遍数",
                            WindowAdvance.MANUAL to "手动"
                        )
                        HearthSegmentedControl(
                            options = advanceOptions.map { it.second },
                            selectedIndex = advanceOptions.indexOfFirst { it.first == advance }.coerceAtLeast(0),
                            onSelect = { idx ->
                                val value = advanceOptions[idx].first
                                advance = value
                                if (value == WindowAdvance.BY_ROUNDS &&
                                    (targetRounds.toIntOrNull() ?: 0) <= 1 &&
                                    plan.windowAdvance != WindowAdvance.BY_ROUNDS
                                ) {
                                    targetRounds = PlanModeParams.DEFAULT_UI_TARGET_ROUNDS.toString()
                                }
                            },
                            height = 36.dp,
                            fontSize = 12.5f
                        )
                    }
                    // 跨大模式切换（第 1 档）或滑窗改结构/推进/起始集数（第 2 档）才触发保存后归零；第 3 档仅调目标不归零
                    val cursorValue = clampStepNumber(cursor, (plan.cursorIndex + 1).coerceAtLeast(1), 1, maxCursorInput)
                    val willResetWindowDays = willResetSlidingOnSave(
                        originalPlan = plan,
                        currentMode = mode,
                        advance = advance,
                        windowSizeValue = windowSizeValue,
                        stepSizeValue = stepSizeValue,
                        oldRepeatValue = oldRepeatValue,
                        newRepeatValue = newRepeatValue,
                        cursorValue = cursorValue
                    )
                    val canResetCurrentWindow = plan.playMode == PlaybackMode.SLIDING_WINDOW &&
                        mode == PlaybackMode.SLIDING_WINDOW &&
                        advance == plan.windowAdvance &&
                        (advance == WindowAdvance.DAILY || advance == WindowAdvance.BY_ROUNDS)
                    if ((advance == WindowAdvance.DAILY || (plan.playMode == PlaybackMode.SLIDING_WINDOW && plan.windowAdvance == WindowAdvance.DAILY)) && willResetWindowDays) {
                        Text(
                            text = "调整后当前窗口将重新计天",
                            modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 8.dp),
                            fontSize = 12.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall
                        )
                    }
                    if (advance == WindowAdvance.DAILY) {
                        val everyDaysValue = clampStepNumber(advanceEveryDays, 1, 1, 99)
                        PlanCardDivider()
                        PlanStepperRow(
                            title = "按日推进天数",
                            subtitle = "每 N 天推进一次窗口",
                            value = advanceEveryDays,
                            min = 1,
                            max = 99,
                            fallback = 1,
                            onValueChange = { advanceEveryDays = it }
                        )
                        PlanCardDivider()
                        PlanReadonlyRow(
                            title = "本窗已播天数",
                            subtitle = "当前窗口累计的播放日，满 $everyDaysValue 天推进一次；进度仅作展示，不可修改",
                            value = if (willResetWindowDays) {
                                "保存后 0 / $everyDaysValue 天"
                            } else {
                                "${plan.windowPlayedDays.coerceIn(0, 99)} / $everyDaysValue 天"
                            }
                        )
                        if (canResetCurrentWindow) {
                            PlanCardDivider()
                            PlanResetWindowRow(
                                subtitle = "保留起始集数，从第 1 天重新计次",
                                onClick = { showResetWindowConfirm = true }
                            )
                        }
                    }
                    if (advance == WindowAdvance.BY_ROUNDS) {
                        val currentRoundsInt = clampStepNumber(targetRounds, 3, 1, 99)
                        val doneRoundDisplay = resolveDisplayedByRounds(
                            plan = plan,
                            roundsRuntime = roundsRuntime,
                            targetRounds = currentRoundsInt,
                            willReset = willResetWindowDays
                        )
                        PlanCardDivider()
                        PlanStepperRow(
                            title = "每组遍数",
                            subtitle = "第 $doneRoundDisplay/$currentRoundsInt 遍 · 跨天不清零",
                            value = targetRounds,
                            min = 1,
                            max = 99,
                            fallback = 3,
                            onValueChange = { targetRounds = it }
                        )
                        if (willResetWindowDays) {
                            Text(
                                text = "保存后将从第 1 遍重新计次",
                                modifier = Modifier.padding(start = 15.dp, end = 15.dp, bottom = 8.dp),
                                fontSize = 12.sp,
                                lineHeight = 17.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall
                            )
                        } else if (canResetCurrentWindow) {
                            PlanCardDivider()
                            PlanResetWindowRow(
                                subtitle = "保留起始集数，从第 1 遍重头播放",
                                onClick = { showResetWindowConfirm = true }
                            )
                        }
                    }
                    PlanCardDivider()
                    PlanFoldRow(
                        title = "高级重复设置",
                        subtitle = "旧曲 $oldRepeatValue 遍 / 新曲 $newRepeatValue 遍",
                        expanded = showSlidingAdvanced,
                        onToggle = { showSlidingAdvanced = !showSlidingAdvanced }
                    )
                    AnimatedVisibility(
                        visible = showSlidingAdvanced,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column {
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "旧曲复习遍数",
                                subtitle = "1~10 遍",
                                value = oldTrackRepeat,
                                min = 1,
                                max = 10,
                                fallback = 1,
                                onValueChange = { oldTrackRepeat = it }
                            )
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "新曲重点遍数",
                                subtitle = "1~10 遍",
                                value = newTrackRepeat,
                                min = 1,
                                max = 10,
                                fallback = 1,
                                onValueChange = { newTrackRepeat = it }
                            )
                        }
                    }
                    PlanCardDivider()
                    PlanSwitchRow(
                        title = "断点续播",
                        subtitle = "跨时段共享进度，接着上次停下的位置听",
                        checked = slidingResumeEnabled,
                        onCheckedChange = { slidingResumeEnabled = it }
                    )
                    if (slidingResumeEnabled) {
                        PlanCardDivider()
                        PlanRewindRow(
                            value = resumeRewindSec,
                            onValueChange = { resumeRewindSec = it }
                        )
                    }
                }

                if (stepSizeValue > windowSizeValue) {
                    HearthNoticeBanner(
                        text = "推进步进大于窗口大小，每次推进将跳过中间部分音频",
                        modifier = Modifier.padding(top = 12.dp),
                        tone = HearthChipTone.AmberSoft,
                        icon = HearthIcons.AlertCircle
                    )
                }
            }

            if (mode == PlaybackMode.EBBINGHAUS) {
                PlanSingleLineInfoPill(
                    text = "按实际学习日推进，自动安排复习 · 详情 ›",
                    tone = HearthChipTone.AccentSoft,
                    icon = HearthIcons.Info,
                    modifier = Modifier.padding(top = 12.dp),
                    onClick = { activeDetail = PlanDetailKind.EBBINGHAUS }
                )
                PlanSectionLabel("学习日与记忆曲线参数")
                PlanParamCard {
                    PlanStepperRow(
                        title = "学习日",
                        subtitle = "从 1 开始",
                        value = dayIndex,
                        min = 1,
                        max = 9999,
                        fallback = 1,
                        onValueChange = { dayIndex = it }
                    )
                    PlanCardDivider()
                    PlanFoldRow(
                        title = "记忆曲线高级参数",
                        subtitle = "新学 ${ebbinghausDailyNew.ifBlank { "1" }} 集 / 复习 ${ebbinghausReviewRepeat.ifBlank { "1" }} 遍",
                        expanded = showEbbinghausAdvanced,
                        onToggle = { showEbbinghausAdvanced = !showEbbinghausAdvanced }
                    )
                    AnimatedVisibility(
                        visible = showEbbinghausAdvanced,
                        enter = expandVertically() + fadeIn(),
                        exit = shrinkVertically() + fadeOut()
                    ) {
                        Column {
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "新学集数",
                                subtitle = "每个学习日新学数量",
                                value = ebbinghausDailyNew,
                                min = 1,
                                max = 99,
                                fallback = 1,
                                onValueChange = { ebbinghausDailyNew = it }
                            )
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "旧复习遍数",
                                subtitle = "1~10 遍",
                                value = ebbinghausReviewRepeat,
                                min = 1,
                                max = 10,
                                fallback = 1,
                                onValueChange = { ebbinghausReviewRepeat = it }
                            )
                            PlanCardDivider()
                            PlanStepperRow(
                                title = "新学习遍数",
                                subtitle = "1~10 遍",
                                value = ebbinghausNewRepeat,
                                min = 1,
                                max = 10,
                                fallback = 1,
                                onValueChange = { ebbinghausNewRepeat = it }
                            )
                            PlanCardDivider()
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 15.dp, vertical = 12.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = "复习间隔天数",
                                    fontSize = 15.sp,
                                    lineHeight = 21.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface
                                )
                                Text(
                                    text = "逗号分隔，例如 1,2,4,7,15",
                                    fontSize = 12.sp,
                                    lineHeight = 17.sp,
                                    color = extended.ink3
                                )
                                PlanFieldInput(
                                    value = ebbinghausIntervals,
                                    onValueChange = { ebbinghausIntervals = it },
                                    placeholder = "1,2,4,7,15",
                                    filledSurface = true
                                )
                            }
                        }
                    }
                }
                HearthPillButton(
                    text = "重置学习进度",
                    onClick = onResetEbbinghaus,
                    variant = HearthButtonVariant.DangerSoft,
                    height = 42.dp,
                    modifier = Modifier
                        .padding(top = 12.dp)
                        .fillMaxWidth()
                )
            }

            // 5. 底部当前进度单行摘要
            Text(
                text = "当前进度：${planProgressText(plan, roundsRuntime)}",
                modifier = Modifier.padding(top = 14.dp, start = 2.dp, bottom = 4.dp),
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
    }

    // 3 处长提示居中轻浮层（点遮罩或「知道了」关闭，底层表单完全不动）
    activeDetail?.let { kind ->
        when (kind) {
            PlanDetailKind.SOURCE -> {
                HearthDialog(
                    title = "来源路径",
                    onDismissRequest = { activeDetail = null },
                    confirmLabel = "知道了",
                    dismissLabel = null,
                    onConfirm = { activeDetail = null }
                ) {
                    Text(
                        text = plan.sourceUri,
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
            PlanDetailKind.SHARED -> {
                HearthDialog(
                    title = "共用进度说明",
                    onDismissRequest = { activeDetail = null },
                    confirmLabel = "知道了",
                    dismissLabel = null,
                    onConfirm = { activeDetail = null }
                ) {
                    if (sharedSlots.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(12.dp))
                                .background(colors.background)
                                .border(1.dp, extended.line, RoundedCornerShape(12.dp))
                                .padding(horizontal = 12.dp, vertical = 10.dp),
                            verticalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            sharedSlots.forEach { slotLabel ->
                                Text(
                                    text = slotLabel,
                                    fontSize = 13.5.sp,
                                    lineHeight = 19.sp,
                                    color = colors.onSurface,
                                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                                )
                            }
                        }
                    } else if (!sharedHint.isNullOrBlank()) {
                        Text(
                            text = sharedHint,
                            fontSize = 13.5.sp,
                            lineHeight = 20.sp,
                            color = colors.onSurfaceVariant
                        )
                    }
                    Text(
                        text = "修改窗口与起始集数将同步生效；更换目录将自动独立拆分。",
                        fontSize = 12.5.sp,
                        lineHeight = 18.sp,
                        color = extended.ink3
                    )
                }
            }
            PlanDetailKind.EBBINGHAUS -> {
                HearthDialog(
                    title = "艾宾浩斯记忆曲线说明",
                    onDismissRequest = { activeDetail = null },
                    confirmLabel = "知道了",
                    dismissLabel = null,
                    onConfirm = { activeDetail = null }
                ) {
                    Text(
                        text = "系统按实际学习日连续推进（第 1 天、第 2 天……）。中途停听数日后恢复，不会跳过或丢失未完成的复习节点。每日自动组合待复习旧曲与新学曲目，可在高级参数中调整新学集数、重复遍数与复习间隔天数。",
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = colors.onSurfaceVariant
                    )
                }
            }
        }
    }

    if (showResetWindowConfirm) {
        HearthConfirmDialog(
            title = "重置本窗进度？",
            message = "将清零当前窗口的已播遍数、已播天数与曲目断点，起始集数保持不变。",
            confirmLabel = "重置",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = {
                showResetWindowConfirm = false
                onResetSlidingProgress(advance)
            },
            onDismiss = { showResetWindowConfirm = false }
        )
    }

    if (showTrackPicker) {
        TrackPickerSheet(
            tracks = tracks,
            initialSelected = selectedIds,
            onDismiss = {
                showTrackPicker = false
                if (prevTargetBeforePicker != TargetType.SPECIFIC_TRACKS && selectedIds.isEmpty()) {
                    targetType = prevTargetBeforePicker
                }
            },
            onConfirm = { picked ->
                selectedIds = picked
                showTrackPicker = false
            }
        )
    }
}

/** 1×4 单行播放模式栏（确保 360dp 窄屏「艾宾浩斯」绝不折行裁切） */
@Composable
internal fun ModeChoiceRow(selected: String, onSelect: (String) -> Unit) {
    val options = listOf(
        PlaybackMode.ALL to "顺序",
        PlaybackMode.SLIDING_WINDOW to "滑窗",
        PlaybackMode.SHUFFLE to "随机",
        PlaybackMode.EBBINGHAUS to "艾宾浩斯"
    )
    val effectiveSelected = if (selected == PlaybackMode.SEQ_RESUME) PlaybackMode.ALL else selected
    val selectedIdx = options.indexOfFirst { it.first == effectiveSelected }.coerceAtLeast(0)
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .height(36.dp)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, (modeValue, label) ->
            val isSelected = index == selectedIdx
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (isSelected) {
                            Modifier
                                .shadow(
                                    elevation = if (extended.isDark) 2.dp else 1.5.dp,
                                    shape = CircleShape,
                                    clip = false,
                                    ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.35f else 0.08f),
                                    spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.35f else 0.08f)
                                )
                                .clip(CircleShape)
                                .background(colors.surface)
                        } else {
                            Modifier.clip(CircleShape)
                        }
                    )
                    .clickable { onSelect(modeValue) }
                    .padding(horizontal = 2.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

// ==================== 文件私有原子控件（不污染 HearthComponents.kt） ====================

@Composable
private fun PlanSectionLabel(
    text: String,
    topPadding: androidx.compose.ui.unit.Dp = 18.dp
) {
    Text(
        text = text,
        modifier = Modifier.padding(top = topPadding, bottom = 8.dp, start = 2.dp),
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.8.sp,
        color = LocalHearthColors.current.ink3
    )
}

@Composable
private fun PlanParamCard(content: @Composable ColumnScope.() -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(18.dp))
            .background(colors.background)
            .border(1.dp, extended.line, RoundedCornerShape(18.dp)),
        content = content
    )
}

@Composable
private fun PlanCardDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(start = 15.dp),
        thickness = 1.dp,
        color = LocalHearthColors.current.line
    )
}

@Composable
private fun PlanSingleLineInfoPill(
    text: String,
    tone: HearthChipTone,
    icon: androidx.compose.ui.graphics.vector.ImageVector,
    modifier: Modifier = Modifier,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (bg, fg) = when (tone) {
        HearthChipTone.AmberSoft -> extended.amberSoft to colors.tertiary
        HearthChipTone.AccentSoft -> colors.primaryContainer to colors.onPrimaryContainer
        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(12.dp))
            .background(bg)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(15.dp)
        )
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun PlanSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = extended.ink3
            )
        }
        HearthSwitch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

/** 滑窗当前窗口进度轻量重置行（左说明 + 右侧轻量次按钮） */
@Composable
private fun PlanResetWindowRow(
    subtitle: String,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(horizontal = 15.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = "当前窗口进度",
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = extended.ink3
            )
        }
        HearthChip(
            text = "重置本窗进度",
            tone = HearthChipTone.SurfaceVariant,
            height = 30.dp,
            horizontalPadding = 11.dp,
            fontSize = 12f,
            onClick = onClick
        )
    }
}

/** 标准混合可输入步进器行（左主/副标 + 右侧 - [数字] +） */
@Composable
private fun PlanStepperRow(
    title: String,
    subtitle: String,
    value: String,
    min: Int,
    max: Int,
    fallback: Int,
    onValueChange: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
        PlanHybridStepper(
            value = value,
            min = min,
            max = max,
            fallback = fallback,
            onValueChange = onValueChange
        )
    }
}

/** 只读进度行（左主/副标 + 右侧只读数值），用于「本窗已播天数」等不可手填的运行态展示 */
@Composable
private fun PlanReadonlyRow(
    title: String,
    subtitle: String,
    value: String
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(horizontal = 15.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
        Text(
            text = value,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurfaceVariant,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 原型 .mini 风格混合可输入步进器：点 -/+ 步进 ±1，点中间数字直接唤起数字键盘 */
@Composable
private fun PlanHybridStepper(
    value: String,
    min: Int,
    max: Int,
    fallback: Int,
    onValueChange: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val currentNum = clampStepNumber(value, fallback, min, max)
    var wasFocused by remember { mutableStateOf(false) }

    Row(
        modifier = Modifier
            .height(36.dp)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .padding(horizontal = 2.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(1.dp)
    ) {
        val canDec = currentNum > min
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(enabled = canDec) {
                    onValueChange((currentNum - 1).coerceAtLeast(min).toString())
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Minus,
                contentDescription = "减小",
                tint = if (canDec) colors.onSurface else extended.ink3.copy(alpha = 0.42f),
                modifier = Modifier.size(15.dp)
            )
        }
        BasicTextField(
            value = value,
            onValueChange = { raw ->
                val digits = raw.filter { it.isDigit() }.take(4)
                onValueChange(digits)
            },
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
            textStyle = TextStyle(
                color = colors.onSurface,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                fontFeatureSettings = "tnum"
            ),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier
                .widthIn(min = 38.dp, max = 52.dp)
                .onFocusChanged { state ->
                    if (wasFocused && !state.isFocused) {
                        onValueChange(clampStepNumber(value, fallback, min, max).toString())
                    }
                    wasFocused = state.isFocused
                },
            decorationBox = { inner ->
                Box(
                    modifier = Modifier.fillMaxWidth(),
                    contentAlignment = Alignment.Center
                ) {
                    inner()
                }
            }
        )
        val canInc = currentNum < max
        Box(
            modifier = Modifier
                .size(32.dp)
                .clip(CircleShape)
                .clickable(enabled = canInc) {
                    onValueChange((currentNum + 1).coerceAtMost(max).toString())
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Plus,
                contentDescription = "增大",
                tint = if (canInc) colors.onSurface else extended.ink3.copy(alpha = 0.42f),
                modifier = Modifier.size(15.dp)
            )
        }
    }
}

@Composable
private fun PlanFoldRow(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val rotation by animateFloatAsState(
        targetValue = if (expanded) 180f else 0f,
        label = "planFoldChevron"
    )
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onToggle)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface
            )
            Text(
                text = subtitle,
                modifier = Modifier.padding(top = 2.dp),
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
        }
        Icon(
            imageVector = HearthIcons.ChevronDown,
            contentDescription = if (expanded) "收起" else "展开",
            tint = extended.ink3,
            modifier = Modifier
                .size(18.dp)
                .rotate(rotation)
        )
    }
}

/** 续播衔接回退（保留现网 6 预设轻药丸 3秒~10分 + 自定义 3~600 秒输入） */
@Composable
private fun PlanRewindRow(
    value: String,
    onValueChange: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val rewindSecInt = (value.toIntOrNull() ?: 3).coerceIn(3, 600)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 15.dp, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = "续播衔接回退",
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = colors.onSurface
                )
                Text(
                    text = "自定义 3~600 秒，续播时往前多回听",
                    modifier = Modifier.padding(top = 2.dp),
                    fontSize = 12.sp,
                    lineHeight = 17.sp,
                    color = extended.ink3
                )
            }
            PlanCompactNumberInput(
                value = value,
                onValueChange = { onValueChange(it.filter { c -> c.isDigit() }.take(3)) },
                width = 68.dp
            )
        }
        listOf(
            listOf(3 to "3秒", 30 to "30秒", 60 to "1分"),
            listOf(180 to "3分", 300 to "5分", 600 to "10分")
        ).forEach { rowPresets ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                rowPresets.forEach { (sec, label) ->
                    val selected = rewindSecInt == sec
                    HearthChip(
                        text = label,
                        tone = if (selected) HearthChipTone.AccentSoft else HearthChipTone.Surface,
                        height = 30.dp,
                        horizontalPadding = 8.dp,
                        fontSize = 12f,
                        modifier = Modifier.weight(1f),
                        onClick = { onValueChange(sec.toString()) }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlanFieldInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String = "",
    keyboardType: KeyboardType = KeyboardType.Text,
    filledSurface: Boolean = false,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(11.dp)
    val bg = if (filledSurface) colors.surface else colors.background
    val borderColor = if (focused) colors.primary else extended.line
    val borderWidth = if (focused) 1.5.dp else 1.dp

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = keyboardType),
        textStyle = TextStyle(
            color = colors.onSurface,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            fontWeight = FontWeight.Normal,
            fontFeatureSettings = "tnum"
        ),
        cursorBrush = SolidColor(colors.primary),
        modifier = modifier
            .fillMaxWidth()
            .onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(44.dp)
                    .clip(shape)
                    .background(bg)
                    .border(borderWidth, borderColor, shape)
                    .padding(horizontal = 12.dp),
                contentAlignment = Alignment.CenterStart
            ) {
                if (value.isEmpty() && placeholder.isNotEmpty()) {
                    Text(
                        text = placeholder,
                        fontSize = 15.sp,
                        color = extended.ink3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                inner()
            }
        }
    )
}

@Composable
private fun PlanCompactNumberInput(
    value: String,
    onValueChange: (String) -> Unit,
    width: androidx.compose.ui.unit.Dp
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(11.dp)
    val borderColor = if (focused) colors.primary else extended.line
    val borderWidth = if (focused) 1.5.dp else 1.dp

    BasicTextField(
        value = value,
        onValueChange = onValueChange,
        singleLine = true,
        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
        textStyle = TextStyle(
            color = colors.onSurface,
            fontSize = 14.5.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            fontFeatureSettings = "tnum"
        ),
        cursorBrush = SolidColor(colors.primary),
        modifier = Modifier
            .width(width)
            .onFocusChanged { focused = it.isFocused },
        decorationBox = { inner ->
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(36.dp)
                    .clip(shape)
                    .background(colors.surface)
                    .border(borderWidth, borderColor, shape)
                    .padding(horizontal = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                inner()
            }
        }
    )
}
