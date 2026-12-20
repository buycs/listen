package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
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
import androidx.compose.ui.window.Dialog
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyStrategy
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.domain.schedule.normalizeSlotTimeKey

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

/** 选择态顶栏：[取消] | 已选 N 个时段 | [全选 / 取消全选] */
@Composable
fun ScheduleSelectionTopBar(
    selectedCount: Int,
    totalCount: Int,
    onCancel: () -> Unit,
    onToggleSelectAll: () -> Unit
) {
    val allSelected = totalCount > 0 && selectedCount == totalCount
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 42.dp)
            .clip(RoundedCornerShape(10.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        TextButton(
            onClick = onCancel,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
        ) {
            Text("取消", maxLines = 1)
        }
        Text(
            text = "已选 $selectedCount 个时段",
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        TextButton(
            onClick = onToggleSelectAll,
            enabled = totalCount > 0,
            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
        ) {
            Text(if (allSelected) "取消全选" else "全选", maxLines = 1)
        }
    }
}

/** 清空当前模式二次确认 */
@Composable
fun ClearModeConfirmDialog(
    modeLabel: String,
    slotCount: Int,
    stepCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("清空当前模式") },
        text = {
            Text(
                if (slotCount > 0) {
                    "确认清空「$modeLabel」的全部 $slotCount 个时间槽（共 $stepCount 个步骤）？清空后不可恢复。"
                } else {
                    "「$modeLabel」当前没有时间槽。"
                }
            )
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = slotCount > 0) {
                Text("清空", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/** 批量删除已选时间槽二次确认 */
@Composable
fun BatchDeleteSlotsConfirmDialog(
    selectedCount: Int,
    stepCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("批量删除时间槽") },
        text = {
            Text("确认删除已选的 $selectedCount 个时间槽（共 $stepCount 个步骤）？删除后不可恢复。")
        },
        confirmButton = {
            TextButton(onClick = onConfirm, enabled = selectedCount > 0) {
                Text("删除", color = MaterialTheme.colorScheme.error)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}

/**
 * 统一复制配置弹窗：承接
 * 1) 模式菜单「复制到其他模式…」/ 长按模式标签（锁定源模式，默认全选源槽）
 * 2) 批量选择后「复制到其他模式」（锁定源模式，预选已勾选槽）
 * 3) 模式菜单「从其他模式导入…」/ 空态复制（锁定目标模式，默认第一个非空源模式）
 */
@OptIn(ExperimentalLayoutApi::class)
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
        willOverwrite -> "将覆盖目标现有排课"
        willReplace -> "将替换同时段原排课"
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

    Dialog(onDismissRequest = onDismiss) {
        Surface(
            modifier = Modifier.fillMaxWidth(),
            shape = RoundedCornerShape(20.dp),
            tonalElevation = 6.dp,
            color = MaterialTheme.colorScheme.surface
        ) {
            Column(modifier = Modifier.fillMaxWidth()) {
                Text(
                    text = "复制排课",
                    modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 16.dp, bottom = 6.dp),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                Column(
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 20.dp)
                        .padding(bottom = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    // 1. 来源与目标
                    Text(
                        text = "来源与目标",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("来源模式${if (sourceLocked) "（锁定）" else ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (sourceLocked) {
                            ModeSummaryPill(
                                text = bulkModeLabel(sourceMode, customModeName),
                                count = sourceSlots.size
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                allModes.filter { it != targetMode }.forEach { mode ->
                                    val count = allSlots.count { it.mode == mode }
                                    FilterChip(
                                        selected = sourceMode == mode,
                                        onClick = {
                                            sourceMode = mode
                                            selectedSlotIds = allSlots.filter { it.mode == mode }.map { it.id }.toSet()
                                            conflictPolicy = ConflictPolicy.SKIP
                                        },
                                        label = {
                                            Text(
                                                "${bulkModeLabel(mode, customModeName)}（${slotCountText(count)}）",
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("目标模式${if (targetLocked) "（锁定）" else ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        if (targetLocked) {
                            ModeSummaryPill(
                                text = bulkModeLabel(targetMode, customModeName),
                                count = targetSlots.size
                            )
                        } else {
                            FlowRow(
                                horizontalArrangement = Arrangement.spacedBy(6.dp),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                allModes.filter { it != sourceMode }.forEach { mode ->
                                    val count = allSlots.count { it.mode == mode }
                                    FilterChip(
                                        selected = targetMode == mode,
                                        onClick = {
                                            targetMode = mode
                                            conflictPolicy = ConflictPolicy.SKIP
                                        },
                                        label = {
                                            Text(
                                                "${bulkModeLabel(mode, customModeName)}（${slotCountText(count)}）",
                                                fontSize = 12.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                        }
                                    )
                                }
                            }
                        }
                    }

                    HorizontalDivider()

                    // 2. 要复制的时间槽
                    Text(
                        text = "要复制的时间槽",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                    Text(
                        text = selectionSummary,
                        fontSize = 13.sp,
                        color = MaterialTheme.colorScheme.onSurface,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (sourceSlots.isEmpty()) {
                        Text(
                            text = "源模式暂无可复制时间槽",
                            fontSize = 12.sp,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            TextButton(
                                onClick = { slotsExpanded = !slotsExpanded },
                                contentPadding = PaddingValues(horizontal = 0.dp, vertical = 0.dp),
                                modifier = Modifier.height(30.dp)
                            ) {
                                Text(if (slotsExpanded) "收起列表" else "展开选择", fontSize = 12.sp)
                            }
                            Spacer(modifier = Modifier.weight(1f))
                            if (slotsExpanded) {
                                TextButton(
                                    onClick = { selectedSlotIds = sourceIds },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp)
                                ) { Text("全选", fontSize = 12.sp) }
                                TextButton(
                                    onClick = { selectedSlotIds = emptySet() },
                                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 0.dp),
                                    modifier = Modifier.height(30.dp)
                                ) { Text("清空", fontSize = 12.sp) }
                            }
                        }
                        if (slotsExpanded) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .heightIn(max = 180.dp)
                                    .verticalScroll(rememberScrollState()),
                                verticalArrangement = Arrangement.spacedBy(2.dp)
                            ) {
                                sourceSlots.forEach { slot ->
                                    val checked = slot.id in selectedValidIds
                                    Row(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .clip(RoundedCornerShape(8.dp))
                                            .clickable {
                                                selectedSlotIds = if (checked) {
                                                    selectedValidIds - slot.id
                                                } else {
                                                    selectedValidIds + slot.id
                                                }
                                            }
                                            .padding(vertical = 2.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Checkbox(checked = checked, onCheckedChange = null)
                                        Text(
                                            text = buildString {
                                                append(slot.startTime)
                                                if (slot.label.isNotBlank()) append(" ").append(slot.label)
                                            },
                                            modifier = Modifier.weight(1f),
                                            fontSize = 13.sp,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = "${stepsBySlot[slot.id].orEmpty().size} 步",
                                            fontSize = 11.sp,
                                            color = MaterialTheme.colorScheme.onSurfaceVariant
                                        )
                                    }
                                }
                            }
                        }
                    }

                    // 3. 写入方式（目标为空时隐藏）
                    if (!targetEmpty) {
                        HorizontalDivider()
                        Text(
                            text = "写入方式",
                            fontSize = 13.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        StrategyOptionRow(
                            title = "合并到目标模式",
                            desc = "保留目标原有排课，仅按冲突策略合入",
                            selected = effectiveStrategy == CopyStrategy.MERGE,
                            onClick = { manualStrategy = CopyStrategy.MERGE }
                        )
                        StrategyOptionRow(
                            title = "覆盖目标模式",
                            desc = "清空目标原有排课后写入",
                            selected = effectiveStrategy == CopyStrategy.OVERWRITE,
                            onClick = { manualStrategy = CopyStrategy.OVERWRITE }
                        )
                    }

                    // 4. 同时段冲突处理（仅目标非空 + 合并 + 实际冲突时显示）
                    if (showConflictBlock) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .background(MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f))
                                .padding(10.dp),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            Text(
                                text = "检测到 ${conflictTimes.size} 个同时段冲突：${conflictTimes.joinToString("、")}",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = MaterialTheme.colorScheme.error
                            )
                            ConflictPolicyChoice(
                                title = "跳过同时段",
                                desc = "保留目标原时段不动",
                                selected = conflictPolicy == ConflictPolicy.SKIP,
                                onClick = { conflictPolicy = ConflictPolicy.SKIP }
                            )
                            ConflictPolicyChoice(
                                title = "替换同时段",
                                desc = "用源时段覆盖目标同时段",
                                selected = conflictPolicy == ConflictPolicy.REPLACE,
                                onClick = { conflictPolicy = ConflictPolicy.REPLACE }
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

                HorizontalDivider()
                if (warningHint != null) {
                    Text(
                        text = warningHint,
                        modifier = Modifier.padding(start = 20.dp, end = 20.dp, top = 6.dp),
                        fontSize = 11.sp,
                        color = MaterialTheme.colorScheme.error,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 16.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    TextButton(onClick = onDismiss) { Text("取消") }
                    Spacer(modifier = Modifier.width(6.dp))
                    Button(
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
                        enabled = canConfirm,
                        colors = if (warningHint != null) {
                            ButtonDefaults.buttonColors(
                                containerColor = MaterialTheme.colorScheme.error,
                                contentColor = MaterialTheme.colorScheme.onError
                            )
                        } else {
                            ButtonDefaults.buttonColors()
                        }
                    ) {
                        Text("确认复制 ($selectedCount)", maxLines = 1, softWrap = false)
                    }
                }
            }
        }
    }
}

@Composable
private fun ModeSummaryPill(text: String, count: Int) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.6f))
            .padding(horizontal = 10.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "$text（${slotCountText(count)}）",
            fontSize = 13.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun StrategyOptionRow(
    title: String,
    desc: String,
    selected: Boolean,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(8.dp))
            .clickable(onClick = onClick)
            .padding(vertical = 1.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        RadioButton(selected = selected, onClick = onClick)
        Column(modifier = Modifier.weight(1f)) {
            Text(title, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            Text(desc, fontSize = 11.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}
