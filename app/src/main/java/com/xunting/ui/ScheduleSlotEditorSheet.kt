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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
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
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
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
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleSlotTemplate
import com.xunting.domain.schedule.ScheduleTable
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.ui.theme.LocalHearthColors
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

/**
 * 统一「添加时段」与「编辑时段与步骤」底部弹层（严格回归原设计极简骨架，零套娃、保功能）：
 * - 纯白弹层底 + 扁平暖米 12.dp 圆角控件，无冗余副标与外包大卡片
 * - 主弹层点击时间框弹出子 BottomSheet 选时/分；本场音量分段不套外框，自定义时展开紧凑步进卡
 * - 底栏单全宽深绿主胶囊（新增「添加」/ 编辑「保存时段」）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AddOrEditSlotSheet(
    table: ScheduleTable,
    initial: ScheduleSlotEntity? = null,
    prefillTemplate: ScheduleSlotTemplate? = null,
    steps: List<ScheduleStepEntity> = emptyList(),
    plans: List<ListeningPlanEntity> = emptyList(),
    slidingRoundsByPlan: Map<Long, SlidingRoundsRuntime> = emptyMap(),
    ebbinghausLastAdvanceDateByPlan: Map<Long, String> = emptyMap(),
    speakerGlobalVol: Int = 50,
    headsetGlobalVol: Int = 45,
    headsetSafetyCap: Int = 85,
    onDismiss: () -> Unit,
    onConfirm: suspend (
        startTime: String,
        label: String,
        daysOfWeek: List<Int>,
        speakerVol: Int?,
        headsetVol: Int?
    ) -> Result<Long>,
    onAddStep: (() -> Unit)? = null,
    onEditStep: ((ScheduleStepEntity) -> Unit)? = null,
    onMoveStep: ((stepId: Long, moveUp: Boolean) -> Unit)? = null,
    onDeleteStep: ((ScheduleStepEntity) -> Unit)? = null
) {
    val isEditing = initial != null
    val scope = rememberCoroutineScope()
    val formKey = Triple(initial?.id, prefillTemplate?.id, table)
    val initialTime = (initial?.startTime ?: prefillTemplate?.startTime)?.split(":")
    var hour by remember(formKey) { mutableIntStateOf(initialTime?.getOrNull(0)?.toIntOrNull() ?: 16) }
    var minute by remember(formKey) { mutableIntStateOf(initialTime?.getOrNull(1)?.toIntOrNull() ?: 25) }
    var label by remember(formKey) { mutableStateOf(initial?.label ?: prefillTemplate?.name.orEmpty()) }
    // 新建规则：常规课表默认空（强制手动勾选），假期课表默认全选；编辑回填原 daysOfWeek
    var selectedDays by remember(formKey) {
        mutableStateOf(
            ScheduleV2UiStatePolicy.defaultDaysForEditor(table, initial, prefillTemplate).toSet()
        )
    }
    var inlineError by remember(formKey) { mutableStateOf<String?>(null) }
    var saving by remember(formKey) { mutableStateOf(false) }
    val hasVolumeOverride = initial?.speakerVolOverride != null || initial?.headsetVolOverride != null
    var customVolume by remember(formKey) { mutableStateOf(hasVolumeOverride) }
    var speakerVol by remember(formKey) {
        mutableIntStateOf(initial?.speakerVolOverride ?: speakerGlobalVol.coerceIn(0, 100))
    }
    var headsetVol by remember(formKey) {
        mutableIntStateOf(
            (initial?.headsetVolOverride ?: headsetGlobalVol)
                .coerceIn(0, headsetSafetyCap.coerceAtLeast(1))
        )
    }
    var showTimePicker by remember { mutableStateOf(false) }
    var volumeEditKind by remember { mutableStateOf<String?>(null) }

    val formattedTime = "%02d:%02d".format(hour, minute)
    val sheetTitle = if (isEditing) {
        "$formattedTime · ${label.trim().ifBlank { "编辑时段" }}"
    } else {
        "添加时段 · ${ScheduleV2UiStatePolicy.tableShortLabel(table)}"
    }

    HearthBottomSheet(
        title = sheetTitle,
        onDismissRequest = { if (!saving) onDismiss() },
        sheetHeightFraction = if (isEditing) 0.86f else null,
        footer = {
            HearthPillButton(
                text = if (saving) (if (isEditing) "保存中…" else "添加中…") else if (isEditing) "保存时段" else "添加",
                enabled = !saving,
                onClick = {
                    val orderedDays = selectedDays.sorted()
                    val daysErr = ScheduleV2UiStatePolicy.validateDaysForSave(orderedDays)
                    if (daysErr != null) {
                        inlineError = daysErr
                        return@HearthPillButton
                    }
                    saving = true
                    inlineError = null
                    scope.launch {
                        val res = onConfirm(
                            formattedTime,
                            label,
                            orderedDays,
                            if (customVolume) speakerVol.coerceIn(0, 100) else null,
                            if (customVolume) headsetVol.coerceIn(0, 100) else null
                        )
                        saving = false
                        if (res.isSuccess) {
                            onDismiss()
                        } else {
                            inlineError = res.exceptionOrNull()?.message ?: "保存失败，请检查时间和星期"
                        }
                    }
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (isEditing) Modifier.weight(1f) else Modifier.heightIn(max = 520.dp))
                .verticalScroll(rememberScrollState())
                .padding(bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (!isEditing && prefillTemplate != null) {
                HearthNoticeBanner(
                    text = "已套用样板 · 建议 ${prefillTemplate.timeRangeText}（${prefillTemplate.daysBadgeText}，添加后生效）",
                    tone = HearthChipTone.AccentSoft,
                    icon = HearthIcons.Timer
                )
            }
            inlineError?.let { errText ->
                HearthNoticeBanner(
                    text = errText,
                    tone = HearthChipTone.DangerSoft,
                    icon = HearthIcons.AlertCircle
                )
            }
            SlotEditorTimeAndVolumeSection(
                isEditing = isEditing,
                formattedTime = formattedTime,
                onOpenTimePicker = { showTimePicker = true },
                label = label,
                onLabelChange = { if (it.length <= 16) label = it },
                selectedDays = selectedDays,
                onToggleDay = { day ->
                    selectedDays = if (day in selectedDays) selectedDays - day else selectedDays + day
                    inlineError = null
                },
                onSelectPresetDays = { preset ->
                    selectedDays = preset.toSet()
                    inlineError = null
                },
                customVolume = customVolume,
                onCustomVolumeChange = { customVolume = it },
                speakerVol = speakerVol,
                headsetVol = headsetVol,
                headsetSafetyCap = headsetSafetyCap,
                onStepSpeakerVol = { delta -> speakerVol = (speakerVol + delta).coerceIn(0, 100) },
                onStepHeadsetVol = { delta ->
                    headsetVol = (headsetVol + delta).coerceIn(0, headsetSafetyCap.coerceIn(1, 100))
                },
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
                    onMoveStep = onMoveStep,
                    onDeleteStep = onDeleteStep
                )
            }
        }
    }

    if (showTimePicker) {
        SlotTimeWheelSheet(
            initialHour = hour,
            initialMinute = minute,
            onDismiss = { showTimePicker = false },
            onConfirm = { h, m ->
                hour = h
                minute = m
                inlineError = null
                showTimePicker = false
            }
        )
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
    isEditing: Boolean,
    formattedTime: String,
    onOpenTimePicker: () -> Unit,
    label: String,
    onLabelChange: (String) -> Unit,
    selectedDays: Set<Int>,
    onToggleDay: (Int) -> Unit,
    onSelectPresetDays: (List<Int>) -> Unit,
    customVolume: Boolean,
    onCustomVolumeChange: (Boolean) -> Unit,
    speakerVol: Int,
    headsetVol: Int,
    headsetSafetyCap: Int,
    onStepSpeakerVol: (Int) -> Unit,
    onStepHeadsetVol: (Int) -> Unit,
    onOpenSpeakerVol: () -> Unit,
    onOpenHeadsetVol: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val safeHeadsetCap = headsetSafetyCap.coerceIn(1, 100)

    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        if (isEditing) {
            SlotSectionLabel("时间与名称")
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                SlotFlatTimeBox(
                    timeText = formattedTime,
                    onClick = onOpenTimePicker,
                    modifier = Modifier.width(114.dp)
                )
                SlotFlatNameInput(
                    value = label,
                    onValueChange = onLabelChange,
                    placeholder = "名称（可选）",
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            SlotSectionLabel("触发时间")
            SlotFlatTimeBox(
                timeText = formattedTime,
                onClick = onOpenTimePicker,
                modifier = Modifier.fillMaxWidth()
            )
            SlotSectionLabel("时段名称")
            SlotFlatNameInput(
                value = label,
                onValueChange = onLabelChange,
                placeholder = "如：放学磨耳朵",
                modifier = Modifier.fillMaxWidth()
            )
        }

        // 选择星期：精准位于「时间与名称」下方、「本场音量」上方
        SlotWeekdayPickerSection(
            selectedDays = selectedDays,
            onToggleDay = onToggleDay,
            onSelectPresetDays = onSelectPresetDays
        )

        // 本场音量：直接放分段控件，不套外包大卡片；仅自定义时展开紧凑暖米步进卡
        SlotSectionLabel("本场音量")
        HearthSegmentedControl(
            options = listOf("跟随全局", "自定义"),
            selectedIndex = if (customVolume) 1 else 0,
            onSelect = { onCustomVolumeChange(it == 1) },
            height = 36.dp,
            fontSize = 13f
        )
        if (customVolume) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(12.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(12.dp))
            ) {
                SlotVolumeStepperRow(
                    title = "外放音量",
                    desc = "点击数字也可滑选",
                    value = speakerVol.coerceIn(0, 100),
                    max = 100,
                    onStep = onStepSpeakerVol,
                    onOpenWheel = onOpenSpeakerVol
                )
                HorizontalDivider(
                    modifier = Modifier.padding(start = 12.dp),
                    thickness = 1.dp,
                    color = extended.line
                )
                SlotVolumeStepperRow(
                    title = "耳机音量",
                    desc = "不超过 ${headsetSafetyCap.coerceIn(0, 100)}% 安全上限",
                    value = headsetVol.coerceIn(0, safeHeadsetCap),
                    max = safeHeadsetCap,
                    onStep = onStepHeadsetVol,
                    onOpenWheel = onOpenHeadsetVol
                )
            }
        }
    }
}

@Composable
private fun SlotWeekdayPickerSection(
    selectedDays: Set<Int>,
    onToggleDay: (Int) -> Unit,
    onSelectPresetDays: (List<Int>) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val normalized = selectedDays.sorted()
    Column(
        modifier = Modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    text = "选择星期",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3,
                    maxLines = 1,
                    softWrap = false
                )
                if (selectedDays.isEmpty()) {
                    Text(
                        text = "请至少选择一天",
                        fontSize = 11.sp,
                        lineHeight = 14.sp,
                        color = colors.error,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
            Row(
                horizontalArrangement = Arrangement.spacedBy(5.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                WeekdayQuickPresetChip(
                    text = "每天",
                    active = normalized == ScheduleDaysOfWeek.ALL_DAYS,
                    onClick = { onSelectPresetDays(ScheduleDaysOfWeek.ALL_DAYS) }
                )
                WeekdayQuickPresetChip(
                    text = "工作日",
                    active = normalized == ScheduleDaysOfWeek.WEEKDAYS,
                    onClick = { onSelectPresetDays(ScheduleDaysOfWeek.WEEKDAYS) }
                )
                WeekdayQuickPresetChip(
                    text = "周末",
                    active = normalized == ScheduleDaysOfWeek.WEEKEND,
                    onClick = { onSelectPresetDays(ScheduleDaysOfWeek.WEEKEND) }
                )
            }
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            (1..7).forEach { day ->
                val isOn = day in selectedDays
                Box(
                    modifier = Modifier
                        .weight(1f)
                        .height(36.dp)
                        .clip(RoundedCornerShape(10.dp))
                        .background(if (isOn) colors.primary else colors.background)
                        .border(
                            width = 1.dp,
                            color = if (isOn) Color.Transparent else extended.lineStrong,
                            shape = RoundedCornerShape(10.dp)
                        )
                        .clickable { onToggleDay(day) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = ScheduleV2UiStatePolicy.weekdayShortName(day),
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = if (isOn) FontWeight.SemiBold else FontWeight.Medium,
                        color = if (isOn) colors.onPrimary else colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

@Composable
private fun WeekdayQuickPresetChip(
    text: String,
    active: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Box(
        modifier = Modifier
            .height(24.dp)
            .clip(CircleShape)
            .background(if (active) colors.primaryContainer else colors.background)
            .border(
                width = 1.dp,
                color = if (active) Color.Transparent else extended.line,
                shape = CircleShape
            )
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = text,
            fontSize = 11.sp,
            lineHeight = 13.sp,
            fontWeight = FontWeight.Medium,
            color = if (active) colors.onPrimaryContainer else colors.onSurfaceVariant,
            maxLines = 1,
            softWrap = false
        )
    }
}

@Composable
private fun SlotSectionLabel(text: String) {
    Text(
        text = text,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.SemiBold,
        color = LocalHearthColors.current.ink3,
        modifier = Modifier.padding(top = 4.dp)
    )
}

@Composable
private fun SlotFlatTimeBox(
    timeText: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val shape = RoundedCornerShape(12.dp)
    Row(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(colors.background)
            .border(1.dp, extended.lineStrong, shape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = timeText,
            fontSize = 15.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onSurface,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        Icon(
            imageVector = HearthIcons.Timer,
            contentDescription = "选择时间",
            tint = extended.ink3,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun SlotFlatNameInput(
    value: String,
    onValueChange: (String) -> Unit,
    placeholder: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    val shape = RoundedCornerShape(12.dp)
    Box(
        modifier = modifier
            .height(44.dp)
            .clip(shape)
            .background(colors.background)
            .border(
                width = if (focused) 1.5.dp else 1.dp,
                color = if (focused) colors.primary else extended.lineStrong,
                shape = shape
            )
            .padding(horizontal = 12.dp),
        contentAlignment = Alignment.CenterStart
    ) {
        if (value.isEmpty()) {
            Text(
                text = placeholder,
                fontSize = 15.sp,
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
                fontSize = 15.sp,
                color = colors.onSurface
            ),
            cursorBrush = SolidColor(colors.primary)
        )
    }
}

@Composable
private fun SlotVolumeStepperRow(
    title: String,
    desc: String,
    value: Int,
    max: Int,
    onStep: (Int) -> Unit,
    onOpenWheel: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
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
        Row(
            modifier = Modifier
                .height(36.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant)
                .padding(horizontal = 2.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            SettingsStepperIconButton(
                icon = HearthIcons.Minus,
                contentDescription = "减小$title",
                enabled = value > 0,
                onClick = { onStep(-5) }
            )
            Text(
                text = "$value%",
                modifier = Modifier
                    .widthIn(min = 46.dp)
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
            SettingsStepperIconButton(
                icon = HearthIcons.Plus,
                contentDescription = "增大$title",
                enabled = value < max,
                onClick = { onStep(5) }
            )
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
    onMoveStep: ((stepId: Long, moveUp: Boolean) -> Unit)?,
    onDeleteStep: ((ScheduleStepEntity) -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(
                text = "串播步骤（${steps.size}）",
                fontSize = 12.sp,
                fontWeight = FontWeight.SemiBold,
                color = extended.ink3,
                style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
            )
            if (onAddStep != null) {
                Row(
                    modifier = Modifier
                        .height(28.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onAddStep)
                        .padding(horizontal = 6.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(3.dp)
                ) {
                    Icon(
                        imageVector = HearthIcons.Plus,
                        contentDescription = null,
                        tint = colors.primary,
                        modifier = Modifier.size(13.dp)
                    )
                    Text(
                        text = "添加步骤",
                        fontSize = 12.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .background(colors.background)
                .border(1.dp, extended.line, RoundedCornerShape(12.dp))
        ) {
            if (steps.isEmpty()) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 48.dp)
                        .then(if (onAddStep != null) Modifier.clickable(onClick = onAddStep) else Modifier)
                        .padding(horizontal = 12.dp, vertical = 12.dp),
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
                            modifier = Modifier.padding(start = 12.dp),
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
private fun SlotTimeWheelSheet(
    initialHour: Int,
    initialMinute: Int,
    onDismiss: () -> Unit,
    onConfirm: (Int, Int) -> Unit
) {
    var hour by remember(initialHour) { mutableIntStateOf(initialHour.coerceIn(0, 23)) }
    var minute by remember(initialMinute) {
        mutableIntStateOf((initialMinute.coerceIn(0, 59) / 5 * 5).coerceIn(0, 55))
    }
    val colors = MaterialTheme.colorScheme
    HearthBottomSheet(
        title = "选择触发时间",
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
                onClick = { onConfirm(hour, minute) },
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
                text = "%02d:%02d".format(hour, minute),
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
                    onSelected = { hour = it },
                    labelOf = { "%02d 时".format(it) },
                    modifier = Modifier.weight(1f)
                )
                WheelColumn(
                    items = (0..11).map { it * 5 },
                    selected = minute,
                    onSelected = { minute = it },
                    labelOf = { "%02d 分".format(it) },
                    modifier = Modifier.weight(1f)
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
