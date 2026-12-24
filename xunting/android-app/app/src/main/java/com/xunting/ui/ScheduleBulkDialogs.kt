package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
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
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyStrategy
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.domain.schedule.normalizeSlotTimeKey
import com.xunting.ui.theme.LocalHearthColors

/** 播放计划页内部批量选择底部操作栏状态（不再上抛到全局 MainActivity / Scaffold） */
data class ScheduleSelectionBarState(
    val selectedCount: Int,
    val onCopyToOther: () -> Unit,
    val onDelete: () -> Unit
)

enum class BulkCopyDialogEntry {
    /** ⋮「复制到其他模式…」或模式标签长按：锁定源模式 */
    COPY_FROM_CURRENT,
    /** 批量选择后「复制到其他模式」：锁定源模式并预选已勾选槽 */
    COPY_SELECTED,
    /** ⋮「从其他模式导入…」或空态复制入口：锁定目标模式为当前模式 */
    IMPORT_TO_CURRENT
}

data class BulkCopyDialogRequest(
    val entry: BulkCopyDialogEntry,
    val currentMode: ScheduleMode,
    val preselectedSlotIds: Set<Long> = emptySet(),
    val exitSelectionOnConfirm: Boolean = false
)

private fun bulkModeLabel(mode: ScheduleMode, customModeName: String): String =
    ScheduleModeResolver.displayName(mode, customModeName)

private fun slotCountText(count: Int): String =
    if (count <= 0) "空" else "已有 $count 个时段"

/** 选择态顶栏（对齐 Web .select-banner）：[取消] | 已选 N 个时段 | [全选 / 取消全选] */
@Composable
fun ScheduleSelectionTopBar(
    selectedCount: Int,
    totalCount: Int,
    onCancel: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    val allSelected = totalCount > 0 && selectedCount == totalCount
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .shadow(
                elevation = if (extended.isDark) 4.dp else 2.dp,
                shape = CircleShape,
                clip = false,
                ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.30f else 0.06f),
                spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.30f else 0.06f)
            )
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, extended.lineStrong, CircleShape)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        HearthCompactPill(
            height = 30.dp,
            containerColor = Color.Transparent,
            horizontalPadding = 8.dp,
            onClick = onCancel
        ) {
            Text(
                text = "取消",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.primary,
                maxLines = 1,
                softWrap = false
            )
        }
        Text(
            text = "已选 $selectedCount 个时段",
            modifier = Modifier.weight(1f),
            fontSize = 13.5.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            textAlign = TextAlign.Center,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        HearthCompactPill(
            height = 30.dp,
            containerColor = Color.Transparent,
            horizontalPadding = 8.dp,
            enabled = totalCount > 0,
            onClick = onToggleSelectAll
        ) {
            Text(
                text = if (allSelected) "取消全选" else "全选",
                fontSize = 13.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (totalCount > 0) colors.primary else extended.ink3.copy(alpha = 0.45f),
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

/** 清空当前模式二次确认（HearthDialog 饱满实心按钮） */
@Composable
fun ClearModeConfirmDialog(
    modeLabel: String,
    slotCount: Int,
    stepCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = "清空当前模式",
        onDismissRequest = onDismiss,
        confirmLabel = "清空",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Danger,
        confirmEnabled = slotCount > 0,
        onConfirm = onConfirm
    ) {
        Text(
            text = if (slotCount > 0) {
                "确认清空「$modeLabel」的全部 $slotCount 个时间槽（共 $stepCount 个步骤）？清空后不可恢复。"
            } else {
                "「$modeLabel」当前没有时间槽。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

/** 批量删除已选时间槽二次确认（HearthDialog 饱满实心按钮） */
@Composable
fun BatchDeleteSlotsConfirmDialog(
    selectedCount: Int,
    stepCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = "批量删除时间槽",
        onDismissRequest = onDismiss,
        confirmLabel = "删除",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Danger,
        confirmEnabled = selectedCount > 0,
        onConfirm = onConfirm
    ) {
        Text(
            text = "确认删除已选的 $selectedCount 个时间槽（共 $stepCount 个步骤）？删除后不可恢复。",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

/**
 * 统一跨模式复制排课底部弹层（HearthBottomSheet）：
 * 1) 模式菜单「复制到其他模式…」/ 长按模式标签（锁定源模式，默认全选源槽）
 * 2) 批量选择后「复制到其他模式」（锁定源模式，预选已勾选槽）
 * 3) 模式菜单「从其他模式导入…」/ 空态复制（锁定目标模式为当前模式，默认第一个非空源模式）
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
fun UnifiedCopySlotsDialog(
    request: BulkCopyDialogRequest,
    allSlots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    customModeName: String,
    onDismiss: () -> Unit,
    onConfirm: (
        sourceMode: ScheduleMode,
        targetMode: ScheduleMode,
        slotIds: List<Long>,
        strategy: CopyStrategy,
        conflictPolicy: ConflictPolicy
    ) -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    val allModes = ScheduleMode.entries
    val sourceLocked = request.entry != BulkCopyDialogEntry.IMPORT_TO_CURRENT
    val targetLocked = request.entry == BulkCopyDialogEntry.IMPORT_TO_CURRENT

    val initialSource = if (targetLocked) {
        val otherModes = allModes.filter { it != request.currentMode }
        otherModes.firstOrNull { mode -> allSlots.any { it.mode == mode } } ?: otherModes.first()
    } else {
        request.currentMode
    }
    val initialTarget = if (targetLocked) {
        request.currentMode
    } else {
        allModes.first { it != request.currentMode }
    }

    var sourceMode by remember(request) { mutableStateOf(initialSource) }
    var targetMode by remember(request) { mutableStateOf(initialTarget) }
    var selectedSlotIds by remember(request) {
        mutableStateOf(
            when (request.entry) {
                BulkCopyDialogEntry.COPY_SELECTED -> {
                    val sourceIds = allSlots.filter { it.mode == request.currentMode }.map { it.id }.toSet()
                    request.preselectedSlotIds.intersect(sourceIds)
                }
                else -> allSlots.filter { it.mode == initialSource }.map { it.id }.toSet()
            }
        )
    }
    var slotsExpanded by remember(request) { mutableStateOf(false) }
    var manualStrategy by remember(request) { mutableStateOf<CopyStrategy?>(null) }
    var conflictPolicy by remember(request) { mutableStateOf(ConflictPolicy.SKIP) }

    val sourceSlots = allSlots.filter { it.mode == sourceMode }.sortedBy { it.startTime }
    val targetSlots = allSlots.filter { it.mode == targetMode }.sortedBy { it.startTime }
    val sourceIds = sourceSlots.map { it.id }.toSet()
    val selectedValidIds = selectedSlotIds.intersect(sourceIds)
    val selectedSlots = sourceSlots.filter { it.id in selectedValidIds }
    val selectedCount = selectedSlots.size

    LaunchedEffect(sourceIds) {
        if (selectedSlotIds != selectedSlotIds.intersect(sourceIds)) {
            selectedSlotIds = selectedSlotIds.intersect(sourceIds)
        }
    }

    val targetEmpty = targetSlots.isEmpty()
    val allSourceSelected = sourceSlots.isNotEmpty() && selectedValidIds.size == sourceSlots.size
    val effectiveStrategy = if (targetEmpty) {
        CopyStrategy.OVERWRITE
    } else {
        manualStrategy ?: if (allSourceSelected) CopyStrategy.OVERWRITE else CopyStrategy.MERGE
    }
    val targetTimeKeys = targetSlots.map { normalizeSlotTimeKey(it.startTime) }.toSet()
    val conflictTimes = selectedSlots
        .map { normalizeSlotTimeKey(it.startTime) }
        .filter { it in targetTimeKeys }
        .distinct()
        .sorted()
    val showConflictBlock = !targetEmpty &&
        effectiveStrategy == CopyStrategy.MERGE &&
        conflictTimes.isNotEmpty()
    val effectiveConflictPolicy = if (showConflictBlock) conflictPolicy else ConflictPolicy.SKIP
    val willOverwrite = !targetEmpty && effectiveStrategy == CopyStrategy.OVERWRITE
    val willReplace = showConflictBlock && conflictPolicy == ConflictPolicy.REPLACE
    val warningHint = when {
        willOverwrite -> "将覆盖目标模式现有排课"
        willReplace -> "将替换目标模式同时段原排课"
        else -> null
    }
    val canConfirm = selectedCount > 0 && sourceMode != targetMode

    val selectedTimesPreview = selectedSlots
        .take(4)
        .joinToString("、") { it.startTime } +
        if (selectedSlots.size > 4) "…" else ""
    val selectionSummary = buildString {
        append("已选 ")
        append(selectedCount)
        append(" / ")
        append(sourceSlots.size)
        append(" 个时段")
        if (selectedTimesPreview.isNotEmpty()) {
            append("（")
            append(selectedTimesPreview)
            append("）")
        }
    }

    HearthBottomSheet(
        title = "跨模式复制排课",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = "确认复制 ($selectedCount)",
                onClick = {
                    if (canConfirm) {
                        onConfirm(
                            sourceMode,
                            targetMode,
                            selectedSlots.map { it.id },
                            effectiveStrategy,
                            effectiveConflictPolicy
                        )
                    }
                },
                variant = if (warningHint != null) HearthButtonVariant.Danger else HearthButtonVariant.Primary,
                height = 44.dp,
                enabled = canConfirm,
                modifier = Modifier.weight(1.3f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 500.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // 1. 来源模式
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "来源模式${if (sourceLocked) "（锁定）" else ""}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                    color = extended.ink3
                )
                if (sourceLocked) {
                    ModeSummaryPill(
                        text = bulkModeLabel(sourceMode, customModeName),
                        count = sourceSlots.size
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        allModes.filter { it != targetMode }.forEach { mode ->
                            val count = allSlots.count { it.mode == mode }
                            HearthChip(
                                text = "${bulkModeLabel(mode, customModeName)}（${slotCountText(count)}）",
                                tone = if (sourceMode == mode) {
                                    HearthChipTone.AccentSoft
                                } else {
                                    HearthChipTone.SurfaceVariant
                                },
                                height = 32.dp,
                                horizontalPadding = 12.dp,
                                fontSize = 12f,
                                onClick = {
                                    sourceMode = mode
                                    selectedSlotIds = allSlots.filter { it.mode == mode }.map { it.id }.toSet()
                                    conflictPolicy = ConflictPolicy.SKIP
                                }
                            )
                        }
                    }
                }
            }

            // 2. 目标模式
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "目标模式${if (targetLocked) "（锁定）" else ""}",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                    color = extended.ink3
                )
                if (targetLocked) {
                    ModeSummaryPill(
                        text = bulkModeLabel(targetMode, customModeName),
                        count = targetSlots.size
                    )
                } else {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        allModes.filter { it != sourceMode }.forEach { mode ->
                            val count = allSlots.count { it.mode == mode }
                            HearthChip(
                                text = "${bulkModeLabel(mode, customModeName)}（${slotCountText(count)}）",
                                tone = if (targetMode == mode) {
                                    HearthChipTone.AccentSoft
                                } else {
                                    HearthChipTone.SurfaceVariant
                                },
                                height = 32.dp,
                                horizontalPadding = 12.dp,
                                fontSize = 12f,
                                onClick = {
                                    targetMode = mode
                                    conflictPolicy = ConflictPolicy.SKIP
                                }
                            )
                        }
                    }
                }
            }

            // 3. 要复制的时间槽
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(
                    text = "要复制的时间槽",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    letterSpacing = 0.5.sp,
                    color = extended.ink3
                )
                Text(
                    text = selectionSummary,
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                if (sourceSlots.isEmpty()) {
                    Text(
                        text = "源模式暂无可复制时间槽",
                        fontSize = 12.5.sp,
                        color = extended.ink3
                    )
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        HearthChip(
                            text = if (slotsExpanded) "收起列表" else "展开选择",
                            tone = HearthChipTone.SurfaceVariant,
                            height = 30.dp,
                            horizontalPadding = 11.dp,
                            fontSize = 12f,
                            onClick = { slotsExpanded = !slotsExpanded }
                        )
                        Spacer(modifier = Modifier.weight(1f))
                        if (slotsExpanded) {
                            HearthChip(
                                text = "全选",
                                tone = HearthChipTone.AccentSoft,
                                height = 28.dp,
                                horizontalPadding = 10.dp,
                                fontSize = 11.5f,
                                onClick = { selectedSlotIds = sourceIds }
                            )
                            HearthChip(
                                text = "清空",
                                tone = HearthChipTone.SurfaceVariant,
                                height = 28.dp,
                                horizontalPadding = 10.dp,
                                fontSize = 11.5f,
                                onClick = { selectedSlotIds = emptySet() }
                            )
                        }
                    }
                    if (slotsExpanded) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(16.dp))
                                .background(colors.background)
                                .border(1.dp, extended.line, RoundedCornerShape(16.dp))
                        ) {
                            sourceSlots.forEachIndexed { idx, slot ->
                                if (idx > 0) {
                                    HorizontalDivider(
                                        modifier = Modifier.padding(start = 44.dp),
                                        thickness = 1.dp,
                                        color = extended.line
                                    )
                                }
                                val checked = slot.id in selectedValidIds
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .heightIn(min = 46.dp)
                                        .clickable {
                                            selectedSlotIds = if (checked) {
                                                selectedValidIds - slot.id
                                            } else {
                                                selectedValidIds + slot.id
                                            }
                                        }
                                        .padding(horizontal = 14.dp, vertical = 10.dp),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    HearthCheckCircle(checked = checked)
                                    Text(
                                        text = buildString {
                                            append(slot.startTime)
                                            if (slot.label.isNotBlank()) append(" · ").append(slot.label)
                                        },
                                        modifier = Modifier.weight(1f),
                                        fontSize = 14.sp,
                                        fontWeight = if (checked) FontWeight.SemiBold else FontWeight.Normal,
                                        color = colors.onSurface,
                                        style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${stepsBySlot[slot.id].orEmpty().size} 步",
                                        fontSize = 12.sp,
                                        color = extended.ink3,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // 4. 写入方式（目标为空时隐藏）
            if (!targetEmpty) {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "写入方式",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        letterSpacing = 0.5.sp,
                        color = extended.ink3
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.background)
                            .border(1.dp, extended.line, RoundedCornerShape(16.dp))
                    ) {
                        StrategyOptionRow(
                            title = "合并到目标模式",
                            desc = "保留目标原有排课，仅按冲突策略合入",
                            selected = effectiveStrategy == CopyStrategy.MERGE,
                            onClick = { manualStrategy = CopyStrategy.MERGE }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 44.dp),
                            thickness = 1.dp,
                            color = extended.line
                        )
                        StrategyOptionRow(
                            title = "覆盖目标模式",
                            desc = "清空目标原有排课后写入",
                            selected = effectiveStrategy == CopyStrategy.OVERWRITE,
                            onClick = { manualStrategy = CopyStrategy.OVERWRITE }
                        )
                    }
                }
            }

            // 5. 同时段冲突处理（仅目标非空 + 合并 + 实际冲突时显示）
            if (showConflictBlock) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    HearthNoticeBanner(
                        text = "检测到 ${conflictTimes.size} 个同时段冲突：${conflictTimes.joinToString("、")}",
                        tone = HearthChipTone.DangerSoft,
                        icon = HearthIcons.AlertCircle
                    )
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(16.dp))
                            .background(colors.background)
                            .border(1.dp, extended.line, RoundedCornerShape(16.dp))
                    ) {
                        ConflictPolicyChoice(
                            title = "跳过同时段",
                            desc = "保留目标原时段不动",
                            selected = conflictPolicy == ConflictPolicy.SKIP,
                            onClick = { conflictPolicy = ConflictPolicy.SKIP }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 44.dp),
                            thickness = 1.dp,
                            color = extended.line
                        )
                        ConflictPolicyChoice(
                            title = "替换同时段",
                            desc = "用源时段覆盖目标同时段",
                            selected = conflictPolicy == ConflictPolicy.REPLACE,
                            onClick = { conflictPolicy = ConflictPolicy.REPLACE }
                        )
                        HorizontalDivider(
                            modifier = Modifier.padding(start = 44.dp),
                            thickness = 1.dp,
                            color = extended.line
                        )
                        ConflictPolicyChoice(
                            title = "追加步骤",
                            desc = "将源步骤追加到目标同时段末尾",
                            selected = conflictPolicy == ConflictPolicy.APPEND_STEPS,
                            onClick = { conflictPolicy = ConflictPolicy.APPEND_STEPS }
                        )
                    }
                }
            }

            if (warningHint != null) {
                HearthNoticeBanner(
                    text = warningHint,
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.AlertCircle
                )
            }
        }
    }
}

@Composable
private fun ModeSummaryPill(text: String, count: Int) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val fg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(colors.primaryContainer)
            .padding(horizontal = 14.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$text（${slotCountText(count)}）",
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun HearthCheckCircle(checked: Boolean) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .background(if (checked) colors.primary else Color.Transparent)
            .border(
                width = if (checked) 0.dp else 1.5.dp,
                color = if (checked) Color.Transparent else extended.lineStrong,
                shape = CircleShape
            ),
        contentAlignment = Alignment.Center
    ) {
        if (checked) {
            Icon(
                imageVector = HearthIcons.Check,
                contentDescription = null,
                tint = colors.onPrimary,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

@Composable
private fun HearthRadioCircle(selected: Boolean) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Box(
        modifier = Modifier
            .size(20.dp)
            .clip(CircleShape)
            .border(
                width = if (selected) 6.dp else 1.5.dp,
                color = if (selected) colors.primary else extended.lineStrong,
                shape = CircleShape
            )
    )
}

@Composable
private fun StrategyOptionRow(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 14.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HearthRadioCircle(selected = selected)
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Text(
                text = desc,
                fontSize = 12.sp,
                color = extended.ink3
            )
        }
    }
}

@Composable
private fun ConflictPolicyChoice(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    StrategyOptionRow(
        title = title,
        desc = desc,
        selected = selected,
        onClick = onClick
    )
}
