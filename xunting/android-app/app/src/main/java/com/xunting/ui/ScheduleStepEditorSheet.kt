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
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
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
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.StepPreviewCalculator
import com.xunting.ui.theme.LocalHearthColors
import java.util.Locale
import kotlin.math.abs
import kotlin.math.round
import kotlin.math.roundToInt
import kotlinx.serialization.decodeFromString
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 步骤播放方式弹层（批次二 · 第 2 弹收口，像素级对齐 Demo `SH.stepEdit` 三段结构）：
 * - 顶栏副标统一为「放什么 · 放多久 · 怎么放」
 * - 1. 选择计划（新增/编辑态均开放切计划药丸，实时刷新预览）+ 多孩听众角色
 * - 2. 结束条件（互斥）（5 项流式轻药丸 + 主目标值 + 时长上限）
 * - 3. 倍速与预览（标题行右侧内嵌统计 + 倍速覆盖 + 默认折叠精听/跟读 + 浅暖米细描边预览卡）
 * - 三档字重错开：配置行名 15sp 深黑加粗、一级分区 13sp 中深暖灰半粗、二级子标与曲目序号 12sp 浅暖灰
 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
internal fun StepParamsSheet(
    step: ScheduleStepEntity,
    plans: List<ListeningPlanEntity> = emptyList(),
    roles: List<ChildRole> = emptyList(),
    multiRoleEnabled: Boolean = false,
    loadPreviewSource: suspend (Long) -> StepPreviewSource?,
    onDismiss: () -> Unit,
    onSave: (ScheduleStepEntity) -> Unit
) {
    val initialParams = remember(step.id) {
        step.modeParamsJson
            ?.let { runCatching { Json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()
    }
    var selectedPlanId by remember(step.id) { mutableLongStateOf(step.planId) }
    var stopType by remember(step.id) { mutableStateOf(step.stopType) }
    var rounds by remember(step.id) {
        mutableIntStateOf(
            if (step.stopType == StepStopType.BY_ROUNDS) step.repeatCount.coerceIn(1, 999) else 1
        )
    }
    var perTrack by remember(step.id) {
        mutableIntStateOf(
            if (step.stopType == StepStopType.BY_PER_TRACK) step.repeatCount.coerceIn(1, 999) else 1
        )
    }
    var totalPlays by remember(step.id) {
        mutableIntStateOf(
            if (step.stopType == StepStopType.BY_TOTAL_PLAYS) step.repeatCount.coerceIn(1, 999) else 10
        )
    }
    var softMinutes by remember(step.id) {
        mutableIntStateOf(
            if (step.stopType == StepStopType.BY_DURATION) step.durationLimitMin.coerceIn(1, 600) else 20
        )
    }
    var hardMinutes by remember(step.id) {
        mutableIntStateOf(
            if (step.stopType == StepStopType.BY_DURATION_HARD) step.durationLimitMin.coerceIn(1, 600) else 20
        )
    }
    var speed by remember(step.id) { mutableFloatStateOf(snapStepSpeed(step.speed ?: 1.0f)) }
    var maxDurationMin by remember(step.id) {
        mutableIntStateOf((step.maxDurationMin ?: 0).coerceIn(0, 600))
    }
    var stepSpeedsText by remember(step.id) { mutableStateOf(initialParams.stepSpeeds.joinToString(",")) }
    var gapSecText by remember(step.id) { mutableStateOf(formatGapMsToSecondsText(initialParams.gapMs)) }
    var selectedRoleIds by remember(step.id) {
        mutableStateOf(
            ChildRolePolicy.parseRoleIds(step.roleIdsJson)
                .filter { id -> roles.any { it.id == id } }
                .toSet()
        )
    }
    var showAdvanced by remember(step.id) { mutableStateOf(false) }

    var showStopValueWheel by remember { mutableStateOf(false) }
    var showMaxDurationWheel by remember { mutableStateOf(false) }
    var showSpeedWheel by remember { mutableStateOf(false) }
    var showGapWheel by remember { mutableStateOf(false) }

    var previewSource by remember { mutableStateOf<StepPreviewSource?>(null) }
    LaunchedEffect(selectedPlanId) {
        previewSource = null
        previewSource = loadPreviewSource(selectedPlanId)
    }

    val isDurationType = stopType == StepStopType.BY_DURATION ||
        stopType == StepStopType.BY_DURATION_HARD
    val currentStopValue = when (stopType) {
        StepStopType.BY_ROUNDS -> rounds
        StepStopType.BY_PER_TRACK -> perTrack
        StepStopType.BY_TOTAL_PLAYS -> totalPlays
        StepStopType.BY_DURATION -> softMinutes
        else -> hardMinutes
    }
    val setCurrentStopValue: (Int) -> Unit = { next ->
        when (stopType) {
            StepStopType.BY_ROUNDS -> rounds = next.coerceIn(1, 999)
            StepStopType.BY_PER_TRACK -> perTrack = next.coerceIn(1, 999)
            StepStopType.BY_TOTAL_PLAYS -> totalPlays = next.coerceIn(1, 999)
            StepStopType.BY_DURATION -> softMinutes = next.coerceIn(1, 600)
            else -> hardMinutes = next.coerceIn(1, 600)
        }
    }
    val stopValueLabel = when (stopType) {
        StepStopType.BY_ROUNDS -> "播放轮数"
        StepStopType.BY_PER_TRACK -> "每首遍数"
        StepStopType.BY_TOTAL_PLAYS -> "累计首数"
        else -> "目标时长"
    }
    val stopValueUnit = when (stopType) {
        StepStopType.BY_ROUNDS -> "轮"
        StepStopType.BY_PER_TRACK -> "遍/首"
        StepStopType.BY_TOTAL_PLAYS -> "首"
        else -> "分钟"
    }
    val stopValueStep = if (isDurationType) 5 else 1
    val stopValueMax = if (isDurationType) 600 else 999

    val parsedSpeeds = remember(stepSpeedsText) {
        stepSpeedsText.split(',', '，').mapNotNull { it.trim().toFloatOrNull() }
    }
    val gapMs = parseGapSecondsTextToMs(gapSecText)
    val gapSecDisplayValue = remember(gapMs) { (gapMs / 1000.0).coerceIn(0.0, 600.0) }
    val stepJson = remember { Json { encodeDefaults = false } }
    val paramsJson = remember(parsedSpeeds, gapMs) {
        if (parsedSpeeds.isEmpty() && gapMs == 0L) {
            null
        } else {
            stepJson.encodeToString(ModeParams(stepSpeeds = parsedSpeeds, gapMs = gapMs))
        }
    }

    val draftStep = buildStepDraft(
        original = step,
        planId = selectedPlanId,
        stopType = stopType,
        rounds = rounds,
        perTrack = perTrack,
        totalPlays = totalPlays,
        softMinutes = softMinutes,
        hardMinutes = hardMinutes,
        maxDurationMin = maxDurationMin,
        speed = speed,
        modeParamsJson = paramsJson,
        roleIdsJson = if (multiRoleEnabled) {
            ChildRolePolicy.encodeRoleIds(roles.filter { it.id in selectedRoleIds }.map { it.id })
        } else {
            step.roleIdsJson
        }
    )
    val preview = previewSource?.let {
        StepPreviewCalculator.calculate(
            it.plan,
            draftStep,
            it.tracks,
            folderDefaultSpeed = it.folderDefaultSpeed,
            ebbinghausTracks = it.ebbinghausTracks,
            pendingCrossDay = it.pendingCrossDay,
            slidingRoundsRuntime = it.slidingRoundsRuntime
        )
    }
    val previewHint = when {
        previewSource == null -> "正在加载曲目…"
        previewSource?.plan?.playMode == PlaybackMode.EBBINGHAUS &&
            previewSource?.ebbinghausTracks.isNullOrEmpty() -> "艾宾浩斯按当日复习队列生成，暂无可预览内容"
        previewSource?.tracks?.isEmpty() == true -> "该目录暂无可播曲目"
        else -> null
    }
    val advancedSummary = remember(parsedSpeeds, gapMs) {
        buildStepAdvancedSummary(hasStepSpeeds = parsedSpeeds.isNotEmpty(), gapMs = gapMs)
    }
    val chevronAngle by animateFloatAsState(
        targetValue = if (showAdvanced) 180f else 0f,
        label = "step_adv_chevron"
    )
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    val displayPlans = remember(plans, previewSource?.plan) {
        plans.ifEmpty { listOfNotNull(previewSource?.plan) }
    }

    HearthBottomSheet(
        title = "步骤播放方式",
        subtitle = "放什么 · 放多久 · 怎么放",
        onDismissRequest = onDismiss,
        sheetHeightFraction = 0.90f,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "保存步骤",
                onClick = { onSave(draftStep) },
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
                .padding(bottom = 16.dp)
        ) {
            // 1. 选择计划（新增与编辑态均开放切换，点击立即刷新底部预览）
            StepSectionHeading("1. 选择计划", isFirst = true)
            if (displayPlans.isNotEmpty()) {
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    displayPlans.forEach { plan ->
                        StepProtoChip(
                            selected = plan.id == selectedPlanId,
                            label = plan.name,
                            onClick = { selectedPlanId = plan.id }
                        )
                    }
                }
            } else {
                Text(
                    text = "暂无可选共享计划",
                    fontSize = 12.5.sp,
                    color = extended.ink3
                )
            }

            // 二级子标：听众角色（多孩模式紧跟计划药丸下方，选中沿用薄荷绿底色，去掉勾选图标）
            if (multiRoleEnabled && roles.isNotEmpty()) {
                StepSubLabel("听众角色（可多选）")
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    roles.forEach { role ->
                        val selected = role.id in selectedRoleIds
                        val fg = if (selected) {
                            if (extended.isDark) colors.primary else colors.onPrimaryContainer
                        } else {
                            colors.onSurfaceVariant
                        }
                        StepProtoChip(
                            selected = selected,
                            onClick = {
                                selectedRoleIds = if (selected) {
                                    selectedRoleIds - role.id
                                } else {
                                    selectedRoleIds + role.id
                                }
                            }
                        ) {
                            RoleColorDot(colorHex = role.colorHex, size = 9.dp)
                            Text(
                                text = role.name,
                                fontSize = 12.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = fg,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
                Text(
                    text = "一起听时按设备实际时长只计一次，分角色各自完整计入。",
                    fontSize = 11.5.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(top = 8.dp)
                )
            }

            // 2. 结束条件（互斥）（5 项流式全圆轻药丸，自然排成 4 + 1）
            StepSectionHeading("2. 结束条件（互斥）")
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                StepProtoChip(
                    selected = stopType == StepStopType.BY_ROUNDS,
                    label = "整体轮数",
                    onClick = { stopType = StepStopType.BY_ROUNDS }
                )
                StepProtoChip(
                    selected = stopType == StepStopType.BY_PER_TRACK,
                    label = "每首遍数",
                    onClick = { stopType = StepStopType.BY_PER_TRACK }
                )
                StepProtoChip(
                    selected = stopType == StepStopType.BY_TOTAL_PLAYS,
                    label = "累计首数",
                    onClick = { stopType = StepStopType.BY_TOTAL_PLAYS }
                )
                StepProtoChip(
                    selected = stopType == StepStopType.BY_DURATION,
                    label = "到点播完",
                    onClick = { stopType = StepStopType.BY_DURATION }
                )
                StepProtoChip(
                    selected = stopType == StepStopType.BY_DURATION_HARD,
                    label = "到点即停",
                    onClick = { stopType = StepStopType.BY_DURATION_HARD }
                )
            }

            // 无框白底直排行：主目标值 + 可选时长上限（清除隐性 padding，严格按 14.dp 净距排布）
            StepKvStepperRow(
                title = stopValueLabel,
                desc = "单位：$stopValueUnit",
                valueText = currentStopValue.toString(),
                canDecrease = currentStopValue > 1,
                canIncrease = currentStopValue < stopValueMax,
                onDecrease = {
                    setCurrentStopValue(stepIntValue(currentStopValue, -stopValueStep, 1, stopValueMax))
                },
                onIncrease = {
                    setCurrentStopValue(stepIntValue(currentStopValue, stopValueStep, 1, stopValueMax))
                },
                onOpenWheel = { showStopValueWheel = true },
                modifier = Modifier.padding(top = 14.dp)
            )
            if (!isDurationType) {
                StepKvStepperRow(
                    title = "时长上限",
                    desc = "不限则播完为止",
                    valueText = if (maxDurationMin > 0) "${maxDurationMin}分" else "不限",
                    canDecrease = maxDurationMin > 0,
                    canIncrease = maxDurationMin < 600,
                    onDecrease = {
                        maxDurationMin = stepIntValue(maxDurationMin, -5, 0, 600)
                    },
                    onIncrease = {
                        maxDurationMin = stepIntValue(maxDurationMin, 5, 0, 600)
                    },
                    onOpenWheel = { showMaxDurationWheel = true },
                    modifier = Modifier.padding(top = 14.dp)
                )
            }

            // 3. 倍速与预览（统计信息直接右对齐放入标题行，不再另起独立「播放预览」行）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 24.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = "3. 倍速与预览",
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.4.sp,
                    color = colors.onSurfaceVariant
                )
                if (preview != null) {
                    Text(
                        text = "共 ${preview.totalCount} 首 · 约 ${((preview.totalWallMs + 59_999) / 60_000).coerceAtLeast(1)} 分钟",
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = extended.ink3,
                        textAlign = TextAlign.End,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (preview.pendingCrossDay) {
                        HearthChip(
                            text = "跨日待推进",
                            tone = HearthChipTone.AccentSoft,
                            height = 20.dp,
                            horizontalPadding = 7.dp,
                            fontSize = 10.5f
                        )
                    }
                } else {
                    Text(
                        text = previewHint ?: "",
                        modifier = Modifier.weight(1f),
                        fontSize = 12.sp,
                        color = extended.ink3,
                        textAlign = TextAlign.End,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            StepKvStepperRow(
                title = "步骤倍速覆盖",
                desc = "默认 1.00x",
                valueText = String.format(Locale.US, "%.2fx", speed),
                canDecrease = speed > 0.501f,
                canIncrease = speed < 1.999f,
                onDecrease = { speed = snapStepSpeed(speed - 0.05f) },
                onIncrease = { speed = snapStepSpeed(speed + 0.05f) },
                onOpenWheel = { showSpeedWheel = true }
            )
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 14.dp)
                    .clickable { showAdvanced = !showAdvanced },
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "精听 / 跟读高级设置",
                        fontSize = 15.sp,
                        lineHeight = 20.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (advancedSummary.isNotBlank()) advancedSummary else "跟读停顿 · 阶梯变速",
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        color = if (advancedSummary.isNotBlank()) colors.primary else extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = HearthIcons.ChevronDown,
                    contentDescription = if (showAdvanced) "收起" else "展开",
                    tint = extended.ink3,
                    modifier = Modifier
                        .size(16.dp)
                        .rotate(chevronAngle)
                )
            }
            AnimatedVisibility(
                visible = showAdvanced,
                enter = expandVertically() + fadeIn(),
                exit = shrinkVertically() + fadeOut()
            ) {
                Column(modifier = Modifier.fillMaxWidth()) {
                    StepKvStepperRow(
                        title = "跟读停顿",
                        desc = "单位：秒（0 不停顿）",
                        valueText = formatCompactGapLabel(gapSecDisplayValue),
                        canDecrease = gapSecDisplayValue > 0.01,
                        canIncrease = gapSecDisplayValue < 599.99,
                        onDecrease = {
                            gapSecText = formatGapStepSec(gapSecDisplayValue - 0.5)
                        },
                        onIncrease = {
                            gapSecText = formatGapStepSec(gapSecDisplayValue + 0.5)
                        },
                        onOpenWheel = { showGapWheel = true },
                        modifier = Modifier.padding(top = 14.dp)
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Text(
                                text = "阶梯变速",
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface
                            )
                            Text(
                                text = "逗号分隔",
                                fontSize = 12.sp,
                                color = extended.ink3
                            )
                        }
                        StepSoftTextInput(
                            value = stepSpeedsText,
                            onValueChange = { raw ->
                                stepSpeedsText = raw.filter {
                                    it.isDigit() || it == '.' || it == ',' || it == '，'
                                }
                            },
                            placeholder = "如 0.85, 1.0, 1.1"
                        )
                    }
                }
            }

            // 实时播放预览卡片（浅暖米底 + 极细 1dp 浅暖描边）
            if (preview != null) {
                preview.note?.let {
                    Text(
                        text = it,
                        fontSize = 11.5.sp,
                        color = extended.ink3,
                        modifier = Modifier.padding(top = 14.dp)
                    )
                }
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = if (preview.note != null) 8.dp else 14.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .background(colors.background)
                        .border(1.dp, extended.line, RoundedCornerShape(14.dp))
                        .padding(vertical = 4.dp)
                ) {
                    preview.items.forEachIndexed { index, item ->
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 13.dp, vertical = 7.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Text(
                                text = "${index + 1}",
                                modifier = Modifier.width(18.dp),
                                textAlign = TextAlign.End,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Normal,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                            )
                            Text(
                                text = item.title,
                                modifier = Modifier.weight(1f),
                                fontSize = 13.5.sp,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = formatMs(item.durationMs),
                                fontSize = 12.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                            )
                        }
                    }
                    if (preview.truncated) {
                        Text(
                            text = "… 仅显示前 ${preview.items.size} 首",
                            fontSize = 11.5.sp,
                            color = extended.ink3,
                            modifier = Modifier.padding(horizontal = 13.dp, vertical = 5.dp)
                        )
                    }
                }
            }
        }
    }

    if (showStopValueWheel) {
        val options = remember(stopType, currentStopValue) {
            buildStepStopWheelOptions(stopType, currentStopValue)
        }
        StepIntWheelSheet(
            title = stopValueLabel,
            items = options,
            initialValue = currentStopValue,
            labelOf = { "$it $stopValueUnit" },
            onDismiss = { showStopValueWheel = false },
            onConfirm = { picked ->
                setCurrentStopValue(picked)
                showStopValueWheel = false
            }
        )
    }

    if (showMaxDurationWheel) {
        val options = remember(maxDurationMin) {
            buildList {
                add(0)
                var m = 5
                while (m <= 240) {
                    add(m)
                    m += 5
                }
                if (maxDurationMin > 0 && maxDurationMin !in this) {
                    add(maxDurationMin)
                    sort()
                }
            }
        }
        StepIntWheelSheet(
            title = "时长上限",
            items = options,
            initialValue = maxDurationMin,
            labelOf = { if (it <= 0) "不限" else "${it}分" },
            onDismiss = { showMaxDurationWheel = false },
            onConfirm = { picked ->
                maxDurationMin = picked.coerceIn(0, 600)
                showMaxDurationWheel = false
            }
        )
    }

    if (showSpeedWheel) {
        val options = remember {
            (0..30).map { (10 + it) * 5 }
        }
        val initialPct = (speed * 100f).roundToInt().coerceIn(50, 200)
        StepIntWheelSheet(
            title = "步骤倍速覆盖",
            items = options,
            initialValue = initialPct,
            labelOf = { String.format(Locale.US, "%.2fx", it / 100f) },
            onDismiss = { showSpeedWheel = false },
            onConfirm = { pct ->
                speed = snapStepSpeed(pct / 100f)
                showSpeedWheel = false
            }
        )
    }

    if (showGapWheel) {
        val initialHalfSec = (gapSecDisplayValue * 2.0).roundToInt().coerceIn(0, 1200)
        val options = remember(initialHalfSec) {
            buildList {
                add(0)
                for (i in 1..60) add(i)
                var s = 35
                while (s <= 120) {
                    add(s * 2)
                    s += 5
                }
                if (initialHalfSec > 0 && initialHalfSec !in this) {
                    add(initialHalfSec)
                    sort()
                }
            }
        }
        StepIntWheelSheet(
            title = "跟读停顿",
            items = options,
            initialValue = initialHalfSec,
            labelOf = { formatGapDisplayLabel(it / 2.0) },
            onDismiss = { showGapWheel = false },
            onConfirm = { halfSec ->
                gapSecText = formatGapStepSec(halfSec / 2.0)
                showGapWheel = false
            }
        )
    }
}

/** 一级分区标题：13sp 中深暖灰半粗，上间距 24dp 形成模块锚点，下间距 10dp 紧贴内容 */
@Composable
private fun StepSectionHeading(text: String, isFirst: Boolean = false) {
    Text(
        text = text,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.SemiBold,
        letterSpacing = 0.4.sp,
        color = MaterialTheme.colorScheme.onSurfaceVariant,
        modifier = Modifier.padding(top = if (isFirst) 2.dp else 24.dp, bottom = 10.dp)
    )
}

/** 二级子标：12sp 浅暖灰，上间距 14dp 与计划区隔开，下间距 10dp 紧贴角色药丸 */
@Composable
private fun StepSubLabel(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium,
        letterSpacing = 0.4.sp,
        color = LocalHearthColors.current.ink3,
        modifier = Modifier.padding(top = 14.dp, bottom = 10.dp)
    )
}

@Composable
private fun StepProtoChip(
    selected: Boolean,
    label: String,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val fg = if (selected) {
        if (extended.isDark) colors.primary else colors.onPrimaryContainer
    } else {
        colors.onSurfaceVariant
    }
    StepProtoChip(selected = selected, onClick = onClick) {
        Text(
            text = label,
            fontSize = 12.5.sp,
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false
        )
    }
}

/** 对齐 Demo `.chip`：高 32.dp、全圆角、无边框、水平内边距 12.dp、自适应内容宽度 */
@Composable
private fun StepProtoChip(
    selected: Boolean,
    onClick: () -> Unit,
    content: @Composable () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    Row(
        modifier = Modifier
            .height(32.dp)
            .clip(CircleShape)
            .background(if (selected) colors.primaryContainer else colors.surfaceVariant)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        content()
    }
}

/** 对齐 Demo `.kv-row` + `.mini`：纯白底无边框直排行，去除多余上下 padding 与虚高 min-height */
@Composable
private fun StepKvStepperRow(
    title: String,
    desc: String,
    valueText: String,
    canDecrease: Boolean,
    canIncrease: Boolean,
    onDecrease: () -> Unit,
    onIncrease: () -> Unit,
    onOpenWheel: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = desc,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        // 对齐 Demo `.mini`：height 36.dp, padding 0 2.dp, radius pill, surface-2, 无边框
        Row(
            modifier = Modifier
                .height(36.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canDecrease, onClick = onDecrease),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Minus,
                    contentDescription = "减小$title",
                    tint = if (canDecrease) colors.onSurface else extended.ink3.copy(alpha = 0.38f),
                    modifier = Modifier.size(15.dp)
                )
            }
            Text(
                text = valueText,
                modifier = Modifier
                    .widthIn(min = 42.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onOpenWheel)
                    .padding(horizontal = 4.dp, vertical = 6.dp),
                textAlign = TextAlign.Center,
                fontSize = 13.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Box(
                modifier = Modifier
                    .size(32.dp)
                    .clip(CircleShape)
                    .clickable(enabled = canIncrease, onClick = onIncrease),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Plus,
                    contentDescription = "增大$title",
                    tint = if (canIncrease) colors.onSurface else extended.ink3.copy(alpha = 0.38f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

@Composable
private fun StepSoftTextInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(11.dp)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .height(40.dp)
            .clip(shape)
            .background(colors.background)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) colors.primary else Color.Transparent,
                shape = shape
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                fontSize = 13.5.sp,
                color = extended.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
            singleLine = true,
            textStyle = TextStyle(
                fontSize = 13.5.sp,
                color = colors.onSurface
            ),
            cursorBrush = SolidColor(colors.primary)
        )
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun StepIntWheelSheet(
    title: String,
    items: List<Int>,
    initialValue: Int,
    labelOf: (Int) -> String,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    val safeInitial = remember(items, initialValue) {
        if (initialValue in items) initialValue
        else items.minByOrNull { abs(it - initialValue) } ?: items.firstOrNull() ?: 0
    }
    var selected by remember(title, safeInitial) { mutableIntStateOf(safeInitial) }
    val colors = MaterialTheme.colorScheme

    HearthBottomSheet(
        title = title,
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "确定",
                onClick = { onConfirm(selected) },
                variant = HearthButtonVariant.Primary,
                height = 42.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = labelOf(selected),
                fontSize = 34.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
            )
            WheelColumn(
                items = items,
                selected = selected,
                onSelected = { selected = it },
                labelOf = labelOf,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}

internal fun buildStepDraft(
    original: ScheduleStepEntity,
    planId: Long,
    stopType: String,
    rounds: Int,
    perTrack: Int,
    totalPlays: Int,
    softMinutes: Int,
    hardMinutes: Int,
    maxDurationMin: Int,
    speed: Float,
    modeParamsJson: String?,
    roleIdsJson: String
): ScheduleStepEntity {
    val isDurationType = stopType == StepStopType.BY_DURATION ||
        stopType == StepStopType.BY_DURATION_HARD
    return original.copy(
        planId = planId,
        stopType = stopType,
        repeatCount = when (stopType) {
            StepStopType.BY_ROUNDS -> rounds.coerceAtLeast(1)
            StepStopType.BY_PER_TRACK -> perTrack.coerceAtLeast(1)
            StepStopType.BY_TOTAL_PLAYS -> totalPlays.coerceAtLeast(1)
            else -> 1
        },
        durationLimitMin = when (stopType) {
            StepStopType.BY_DURATION -> softMinutes.coerceAtLeast(1)
            StepStopType.BY_DURATION_HARD -> hardMinutes.coerceAtLeast(1)
            else -> 0
        },
        maxDurationMin = if (isDurationType) null else maxDurationMin.takeIf { it > 0 },
        speed = resolveEffectiveStepSpeed(speed),
        modeParamsJson = modeParamsJson,
        roleIdsJson = roleIdsJson
    )
}

internal fun stepIntValue(current: Int, delta: Int, min: Int, max: Int): Int {
    return (current + delta).coerceIn(min, max)
}

internal fun snapStepSpeed(raw: Float): Float {
    return (round(raw * 20f) / 20f).coerceIn(0.5f, 2.0f)
}

/** 调到 1.00x 等同默认跟随（返回 null），调离即生效自定义倍速 */
internal fun resolveEffectiveStepSpeed(speed: Float): Float? {
    val snapped = snapStepSpeed(speed)
    return if (abs(snapped - 1.0f) < 0.001f) null else snapped
}

internal fun formatGapStepSec(sec: Double): String {
    val clamped = (round(sec * 2.0) / 2.0).coerceIn(0.0, 600.0)
    if (clamped <= 0.0) return ""
    return if (clamped % 1.0 == 0.0) clamped.toLong().toString()
    else String.format(Locale.US, "%.1f", clamped)
}

internal fun formatGapDisplayLabel(sec: Double): String {
    val clamped = sec.coerceIn(0.0, 600.0)
    if (clamped <= 0.0) return "不停顿"
    return if (clamped % 1.0 == 0.0) "${clamped.toLong()} 秒"
    else String.format(Locale.US, "%.1f 秒", clamped)
}

internal fun formatCompactGapLabel(sec: Double): String {
    val clamped = sec.coerceIn(0.0, 600.0)
    if (clamped <= 0.0) return "不停顿"
    return if (clamped % 1.0 == 0.0) "${clamped.toLong()}秒"
    else String.format(Locale.US, "%.1f秒", clamped)
}

internal fun buildStepAdvancedSummary(hasStepSpeeds: Boolean, gapMs: Long): String {
    val parts = mutableListOf<String>()
    if (hasStepSpeeds) parts.add("阶梯变速")
    if (gapMs > 0L) parts.add("停顿 ${formatGapDisplayLabel(gapMs / 1000.0)}")
    return parts.joinToString(" · ")
}

private fun buildStepStopWheelOptions(stopType: String, currentValue: Int): List<Int> {
    val base = when (stopType) {
        StepStopType.BY_ROUNDS, StepStopType.BY_PER_TRACK -> (1..30).toList()
        StepStopType.BY_TOTAL_PLAYS -> (1..100).toList()
        else -> buildList {
            for (m in 1..60) add(m)
            var m = 65
            while (m <= 240) {
                add(m)
                m += 5
            }
        }
    }
    return if (currentValue in base) base else (base + currentValue).sorted()
}
