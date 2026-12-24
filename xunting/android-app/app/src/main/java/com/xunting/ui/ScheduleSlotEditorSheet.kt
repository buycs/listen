package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.ui.theme.LocalHearthColors
import kotlin.math.roundToInt

/**
 * 统一「添加时段」与「编辑时段与步骤」底部弹层：
 * - 新增态：配置触发时间、时段名称与本场音量
 * - 编辑态：拉高至 86% 屏高，一站式承接时间/名称/音量与串播步骤管理（新增/改参数/改计划/上移/下移/删除）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddOrEditSlotSheet(
    mode: ScheduleMode,
    customModeName: String = "自定义",
    initial: ScheduleSlotEntity? = null,
    steps: List<ScheduleStepEntity> = emptyList(),
    plans: List<ListeningPlanEntity> = emptyList(),
    slidingRoundsByPlan: Map<Long, SlidingRoundsRuntime> = emptyMap(),
    ebbinghausLastAdvanceDateByPlan: Map<Long, String> = emptyMap(),
    speakerGlobalVol: Int = 50,
    headsetGlobalVol: Int = 45,
    headsetSafetyCap: Int = 85,
    onDismiss: () -> Unit,
    onConfirm: (String, String, Int?, Int?) -> Unit,
    onAddStep: (() -> Unit)? = null,
    onEditStep: ((ScheduleStepEntity) -> Unit)? = null,
    onEditPlan: ((planId: Long, stepId: Long) -> Unit)? = null,
    onMoveStep: ((stepId: Long, moveUp: Boolean) -> Unit)? = null,
    onDeleteStep: ((ScheduleStepEntity) -> Unit)? = null
) {
    val isEditing = initial != null
    val initialTime = initial?.startTime?.split(":")
    var hour by remember(initial?.id) { mutableIntStateOf(initialTime?.getOrNull(0)?.toIntOrNull() ?: 16) }
    var minute by remember(initial?.id) { mutableIntStateOf(initialTime?.getOrNull(1)?.toIntOrNull() ?: 25) }
    var label by remember(initial?.id) { mutableStateOf(initial?.label.orEmpty()) }
    val hasVolumeOverride = initial?.speakerVolOverride != null || initial?.headsetVolOverride != null
    var customVolume by remember(initial?.id) { mutableStateOf(hasVolumeOverride) }
    var speakerVol by remember(initial?.id) {
        mutableIntStateOf(initial?.speakerVolOverride ?: speakerGlobalVol.coerceIn(0, 100))
    }
    var headsetVol by remember(initial?.id) {
        mutableIntStateOf(
            (initial?.headsetVolOverride ?: headsetGlobalVol)
                .coerceIn(0, headsetSafetyCap.coerceAtLeast(1))
        )
    }
    var volumeEditKind by remember { mutableStateOf<String?>(null) }

    HearthBottomSheet(
        title = if (isEditing) {
            "编辑时段与步骤 · ${modeLabel(mode, customModeName)}"
        } else {
            "添加时段 · ${modeLabel(mode, customModeName)}"
        },
        onDismissRequest = onDismiss,
        sheetHeightFraction = if (isEditing) 0.86f else null,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = if (isEditing) "保存" else "添加",
                onClick = {
                    onConfirm(
                        "%02d:%02d".format(hour, minute),
                        label,
                        if (customVolume) speakerVol.coerceIn(0, 100) else null,
                        if (customVolume) headsetVol.coerceIn(0, 100) else null
                    )
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isEditing) Modifier.weight(1f) else Modifier.heightIn(max = 460.dp))
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            SlotEditorTimeAndVolumeSection(
                hour = hour,
                minute = minute,
                onHourChange = { hour = it },
                onMinuteChange = { minute = it },
                label = label,
                onLabelChange = { label = it },
                customVolume = customVolume,
                onCustomVolumeChange = { customVolume = it },
                speakerVol = speakerVol,
                headsetVol = headsetVol,
                headsetSafetyCap = headsetSafetyCap,
                onOpenSpeakerVol = { volumeEditKind = "speaker" },
                onOpenHeadsetVol = { volumeEditKind = "headset" }
            )

            if (isEditing) {
                SlotEditorStepsSection(
                    steps = steps,
                    plans = plans,
                    slidingRoundsByPlan = slidingRoundsByPlan,
                    ebbinghausLastAdvanceDateByPlan = ebbinghausLastAdvanceDateByPlan,
                    onAddStep = onAddStep,
                    onEditStep = onEditStep,
                    onEditPlan = onEditPlan,
                    onMoveStep = onMoveStep,
                    onDeleteStep = onDeleteStep
                )
            }
        }
    }

    volumeEditKind?.let { kind ->
        val isHeadset = kind == "headset"
        val max = if (isHeadset) headsetSafetyCap.coerceIn(1, 100) else 100
        SlotVolumeWheelSheet(
            title = if (isHeadset) "本场耳机音量" else "本场外放音量",
            initialValue = (if (isHeadset) headsetVol else speakerVol).coerceIn(0, max),
            max = max,
            onDismiss = { volumeEditKind = null },
            onConfirm = { value ->
                if (isHeadset) headsetVol = value else speakerVol = value
                volumeEditKind = null
            }
        )
    }
}

@Composable
private fun SlotEditorTimeAndVolumeSection(
    hour: Int,
    minute: Int,
    onHourChange: (Int) -> Unit,
    onMinuteChange: (Int) -> Unit,
    label: String,
    onLabelChange: (String) -> Unit,
    customVolume: Boolean,
    onCustomVolumeChange: (Boolean) -> Unit,
    speakerVol: Int,
    headsetVol: Int,
    headsetSafetyCap: Int,
    onOpenSpeakerVol: () -> Unit,
    onOpenHeadsetVol: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = "%02d:%02d".format(hour, minute),
            modifier = Modifier.fillMaxWidth(),
            textAlign = TextAlign.Center,
            fontSize = 36.sp,
            lineHeight = 40.sp,
            fontWeight = FontWeight.Light,
            color = colors.onSurface,
            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
        )
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            WheelColumn(
                items = (0..23).toList(),
                selected = hour,
                onSelected = onHourChange,
                labelOf = { "%02d 时".format(it) },
                modifier = Modifier.weight(1f)
            )
            WheelColumn(
                items = (0..11).map { it * 5 },
                selected = minute,
                onSelected = onMinuteChange,
                labelOf = { "%02d 分".format(it) },
                modifier = Modifier.weight(1f)
            )
        }
        HearthTextField(
            value = label,
            onValueChange = onLabelChange,
            label = "时段名称（可选）",
            placeholder = "如：放学磨耳朵"
        )
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(
                text = "本场音量",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = extended.ink3
            )
            HearthSegmentedControl(
                options = listOf("跟随全局", "自定义"),
                selectedIndex = if (customVolume) 1 else 0,
                onSelect = { onCustomVolumeChange(it == 1) }
            )
            if (customVolume) {
                Row(
                    modifier = Modifier.padding(top = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    HearthPillButton(
                        text = "外放 $speakerVol%",
                        icon = HearthIcons.Speaker,
                        onClick = onOpenSpeakerVol,
                        variant = HearthButtonVariant.Secondary,
                        height = 42.dp,
                        modifier = Modifier.weight(1f)
                    )
                    HearthPillButton(
                        text = "耳机 $headsetVol%",
                        icon = HearthIcons.Headphones,
                        onClick = onOpenHeadsetVol,
                        variant = HearthButtonVariant.Secondary,
                        height = 42.dp,
                        modifier = Modifier.weight(1f)
                    )
                }
                Text(
                    text = "耳机不超过安全上限 ${headsetSafetyCap.coerceIn(0, 100)}%",
                    fontSize = 11.5.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                )
            }
        }
    }
}

@Composable
private fun SlotEditorStepsSection(
    steps: List<ScheduleStepEntity>,
    plans: List<ListeningPlanEntity>,
    slidingRoundsByPlan: Map<Long, SlidingRoundsRuntime>,
    ebbinghausLastAdvanceDateByPlan: Map<Long, String>,
    onAddStep: (() -> Unit)?,
    onEditStep: ((ScheduleStepEntity) -> Unit)?,
    onEditPlan: ((planId: Long, stepId: Long) -> Unit)?,
    onMoveStep: ((stepId: Long, moveUp: Boolean) -> Unit)?,
    onDeleteStep: ((ScheduleStepEntity) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "串播步骤（${steps.size}）",
                fontSize = 12.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = extended.ink3,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            )
            if (onAddStep != null) {
                HearthCompactPill(
                    height = 28.dp,
                    shape = CircleShape,
                    containerColor = colors.primaryContainer,
                    horizontalPadding = 10.dp,
                    contentGap = 4.dp,
                    onClick = onAddStep
                ) {
                    val accentFg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
                    Icon(
                        imageVector = HearthIcons.Plus,
                        contentDescription = null,
                        tint = accentFg,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "添加步骤",
                        fontSize = 12.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = accentFg,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(16.dp))
                .background(colors.background)
                .border(1.dp, extended.line, RoundedCornerShape(16.dp))
        ) {
            if (steps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .then(if (onAddStep != null) Modifier.clickable(onClick = onAddStep) else Modifier)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    contentAlignment = Alignment.CenterStart
                ) {
                    Text(
                        text = "暂无步骤，点右上角「+ 添加步骤」编排串播顺序",
                        fontSize = 13.sp,
                        color = extended.ink3
                    )
                }
            } else {
                steps.forEachIndexed { idx, step ->
                    if (idx > 0) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 14.dp),
                            thickness = 1.dp,
                            color = extended.line
                        )
                    }
                    val plan = plans.firstOrNull { it.id == step.planId }
                    SlotEditorStepRow(
                        index = idx,
                        total = steps.size,
                        step = step,
                        plan = plan,
                        summary = plan?.let {
                            planSummary(
                                it,
                                step,
                                slidingRoundsByPlan[it.id],
                                ebbinghausLastAdvanceDateByPlan[it.id]
                            )
                        } ?: "",
                        onEditStep = { onEditStep?.invoke(step) },
                        onEditPlan = if (plan != null && onEditPlan != null) {
                            { onEditPlan(plan.id, step.id) }
                        } else null,
                        onMoveUp = if (idx > 0 && onMoveStep != null) {
                            { onMoveStep(step.id, true) }
                        } else null,
                        onMoveDown = if (idx < steps.lastIndex && onMoveStep != null) {
                            { onMoveStep(step.id, false) }
                        } else null,
                        onDelete = if (onDeleteStep != null) {
                            { onDeleteStep(step) }
                        } else null
                    )
                }
            }
        }
    }
}

@Composable
private fun SlotEditorStepRow(
    index: Int,
    total: Int,
    step: ScheduleStepEntity,
    plan: ListeningPlanEntity?,
    summary: String,
    onEditStep: () -> Unit,
    onEditPlan: (() -> Unit)?,
    onMoveUp: (() -> Unit)?,
    onMoveDown: (() -> Unit)?,
    onDelete: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(start = 12.dp, end = 6.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(2.dp)
    ) {
        Text(
            text = "${index + 1}.",
            fontSize = 12.5.sp,
            color = extended.ink3,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            modifier = Modifier.padding(end = 6.dp)
        )
        Column(
            modifier = Modifier
                .weight(1f)
                .clickable(onClick = onEditStep)
                .padding(end = 4.dp)
        ) {
            Text(
                text = plan?.name ?: "（计划已删除）",
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (step.enabled) colors.onSurface else extended.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (summary.isNotBlank()) {
                Text(
                    text = summary,
                    fontSize = 11.5.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (onEditPlan != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onEditPlan),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Book,
                    contentDescription = "编辑计划设置",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(enabled = index > 0 && onMoveUp != null) { onMoveUp?.invoke() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.ArrowUp,
                contentDescription = "上移",
                tint = if (index > 0) extended.ink3 else extended.ink3.copy(alpha = 0.28f),
                modifier = Modifier.size(14.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(28.dp)
                .clip(CircleShape)
                .clickable(enabled = index < total - 1 && onMoveDown != null) { onMoveDown?.invoke() },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.ArrowDown,
                contentDescription = "下移",
                tint = if (index < total - 1) extended.ink3 else extended.ink3.copy(alpha = 0.28f),
                modifier = Modifier.size(14.dp)
            )
        }
        if (onDelete != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDelete),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Trash,
                    contentDescription = "删除步骤",
                    tint = colors.error.copy(alpha = 0.85f),
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SlotVolumeWheelSheet(
    title: String,
    initialValue: Int,
    max: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int) -> Unit
) {
    var value by remember(title, initialValue) { mutableIntStateOf(initialValue.coerceIn(0, max)) }
    val colors = MaterialTheme.colorScheme
    HearthBottomSheet(
        title = title,
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "确定",
                onClick = { onConfirm(value) },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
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
                text = "$value%",
                fontSize = 36.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
            )
            WebSlider(
                value = value.toFloat(),
                onValueChange = { value = it.roundToInt().coerceIn(0, max) },
                valueRange = 0f..max.toFloat(),
                step = 5f,
                allowTapToJump = false,
                containerHeight = 32.dp,
                modifier = Modifier.fillMaxWidth()
            )
            WheelColumn(
                items = (0..max).toList(),
                selected = value,
                onSelected = { value = it },
                labelOf = { "$it%" },
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
