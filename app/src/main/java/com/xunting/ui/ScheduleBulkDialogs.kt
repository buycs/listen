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
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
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

internal enum class BulkCopyResultTone {
    CALM,
    DANGER
}

internal enum class BulkCopyBadgeKind {
    ADD,
    REPLACE,
    APPEND,
    KEEP
}

internal data class BulkCopyResultItem(
    val time: String,
    val sortKey: String,
    val title: String,
    val subtitle: String,
    val badgeText: String,
    val badgeKind: BulkCopyBadgeKind
)

internal data class BulkCopyResultPlan(
    val summaryText: String,
    val summaryTone: BulkCopyResultTone,
    val isDestructiveOverwrite: Boolean,
    val addedCount: Int,
    val replacedCount: Int,
    val appendedCount: Int,
    val keptCount: Int,
    val targetOriginalCount: Int,
    val selectedCount: Int,
    val items: List<BulkCopyResultItem>
)

private fun bulkModeLabel(mode: ScheduleMode, customModeName: String): String =
    ScheduleModeResolver.displayName(mode, customModeName)

/** 模式时段计数文案（双端同口径，单时段复制沿用） */
internal fun copySlotCountText(count: Int): String =
    if (count <= 0) "当前为空" else "已有 $count 个时段"

/** 单时段复制时间冲突判断（规范化比较，兼容 8:05 与 08:05） */
internal fun hasSingleSlotTimeConflict(
    sourceSlot: ScheduleSlotEntity,
    targetMode: ScheduleMode,
    allSlots: List<ScheduleSlotEntity>
): Boolean {
    val sourceKey = normalizeSlotTimeKey(sourceSlot.startTime)
    return allSlots.any {
        it.mode == targetMode && normalizeSlotTimeKey(it.startTime) == sourceKey
    }
}

/** 单时段复制弹层副标题 */
internal fun buildSingleSlotCopySubtitle(slot: ScheduleSlotEntity, stepCount: Int): String =
    "复制 ${slot.startTime}${if (slot.label.isNotBlank()) " · ${slot.label}" else ""}（共 $stepCount 个步骤），共用原计划学习进度。"

/** 单时段复制目标模式行副标题 */
internal fun buildSingleSlotTargetSubtitle(targetCount: Int, hasConflict: Boolean): String =
    if (hasConflict) "已有 $targetCount 个时段 · 同时间将覆盖" else copySlotCountText(targetCount)

/** 单时段复制覆盖确认文案 */
internal fun buildSingleSlotOverwriteMessage(targetModeLabel: String, startTime: String): String =
    "目标模式「$targetModeLabel」已有 $startTime 时段，确认覆盖其原有步骤？"

/** 三等分模式胶囊文案：<模式名>(<数量或空>) */
internal fun formatBulkModePillLabel(modeLabel: String, slotCount: Int): String =
    "$modeLabel(${if (slotCount > 0) slotCount.toString() else "空"})"

/** 计算实际写入策略：显式手动选择优先，空目标或全选时默认覆盖，其余默认合并 */
internal fun resolveBulkEffectiveStrategy(
    manualStrategy: CopyStrategy?,
    targetEmpty: Boolean,
    allSourceSelected: Boolean
): CopyStrategy = manualStrategy ?: if (targetEmpty || allSourceSelected) {
    CopyStrategy.OVERWRITE
} else {
    CopyStrategy.MERGE
}

/** 推演第 3 步纯结果预览清单与顶部汇总条（与 Web 端 100% 同口径） */
internal fun computeBulkCopyResultPlan(
    targetModeLabel: String,
    selectedSlots: List<ScheduleSlotEntity>,
    targetSlots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    strategy: CopyStrategy,
    conflictPolicy: ConflictPolicy
): BulkCopyResultPlan {
    if (strategy == CopyStrategy.OVERWRITE) {
        val items = selectedSlots
            .sortedBy { normalizeSlotTimeKey(it.startTime) }
            .map { slot ->
                val stepCount = stepsBySlot[slot.id].orEmpty().size
                BulkCopyResultItem(
                    time = slot.startTime,
                    sortKey = normalizeSlotTimeKey(slot.startTime),
                    title = slot.label.ifBlank { "串播" },
                    subtitle = "$stepCount 步",
                    badgeText = "写入",
                    badgeKind = BulkCopyBadgeKind.ADD
                )
            }
        val isDestructive = targetSlots.isNotEmpty()
        val summaryText = if (isDestructive) {
            "清空「$targetModeLabel」原有 ${targetSlots.size} 个时段，写入 ${selectedSlots.size} 个"
        } else {
            "将写入 ${selectedSlots.size} 个时段到「$targetModeLabel」"
        }
        return BulkCopyResultPlan(
            summaryText = summaryText,
            summaryTone = if (isDestructive) BulkCopyResultTone.DANGER else BulkCopyResultTone.CALM,
            isDestructiveOverwrite = isDestructive,
            addedCount = selectedSlots.size,
            replacedCount = 0,
            appendedCount = 0,
            keptCount = 0,
            targetOriginalCount = targetSlots.size,
            selectedCount = selectedSlots.size,
            items = items
        )
    }

    val sourceByKey = selectedSlots.associateBy { normalizeSlotTimeKey(it.startTime) }
    val targetByKey = targetSlots.associateBy { normalizeSlotTimeKey(it.startTime) }
    val allKeys = (sourceByKey.keys + targetByKey.keys).sorted()

    var addedCount = 0
    var replacedCount = 0
    var appendedCount = 0
    var keptCount = 0
    val items = mutableListOf<BulkCopyResultItem>()

    allKeys.forEach { key ->
        val src = sourceByKey[key]
        val tgt = targetByKey[key]
        when {
            src != null && tgt == null -> {
                val srcSteps = stepsBySlot[src.id].orEmpty().size
                addedCount++
                items += BulkCopyResultItem(
                    time = src.startTime,
                    sortKey = key,
                    title = src.label.ifBlank { "串播" },
                    subtitle = "$srcSteps 步",
                    badgeText = "新增",
                    badgeKind = BulkCopyBadgeKind.ADD
                )
            }
            src == null && tgt != null -> {
                keptCount++
                items += BulkCopyResultItem(
                    time = tgt.startTime,
                    sortKey = key,
                    title = tgt.label.ifBlank { "串播" },
                    subtitle = "保留原时段",
                    badgeText = "保留",
                    badgeKind = BulkCopyBadgeKind.KEEP
                )
            }
            src != null && tgt != null -> {
                val srcSteps = stepsBySlot[src.id].orEmpty().size
                val tgtSteps = stepsBySlot[tgt.id].orEmpty().size
                when (conflictPolicy) {
                    ConflictPolicy.SKIP -> {
                        keptCount++
                        items += BulkCopyResultItem(
                            time = tgt.startTime,
                            sortKey = key,
                            title = tgt.label.ifBlank { "串播" },
                            subtitle = "保留原时段",
                            badgeText = "保留",
                            badgeKind = BulkCopyBadgeKind.KEEP
                        )
                    }
                    ConflictPolicy.REPLACE -> {
                        replacedCount++
                        val oldName = tgt.label.ifBlank { "串播" }
                        items += BulkCopyResultItem(
                            time = src.startTime,
                            sortKey = key,
                            title = src.label.ifBlank { "串播" },
                            subtitle = "替换原「$oldName」",
                            badgeText = "替换",
                            badgeKind = BulkCopyBadgeKind.REPLACE
                        )
                    }
                    ConflictPolicy.APPEND_STEPS -> {
                        appendedCount++
                        items += BulkCopyResultItem(
                            time = tgt.startTime,
                            sortKey = key,
                            title = tgt.label.ifBlank { "串播" },
                            subtitle = "原 $tgtSteps 步 + 新 $srcSteps 步",
                            badgeText = "追加",
                            badgeKind = BulkCopyBadgeKind.APPEND
                        )
                    }
                }
            }
        }
    }

    val parts = buildList {
        if (addedCount > 0) add("新增 $addedCount")
        if (replacedCount > 0) add("替换 $replacedCount")
        if (appendedCount > 0) add("追加 $appendedCount")
        if (keptCount > 0) add("保留 $keptCount")
    }
    val summaryText = "合入「$targetModeLabel」：${parts.joinToString(" · ")}"
    return BulkCopyResultPlan(
        summaryText = summaryText,
        summaryTone = BulkCopyResultTone.CALM,
        isDestructiveOverwrite = false,
        addedCount = addedCount,
        replacedCount = replacedCount,
        appendedCount = appendedCount,
        keptCount = keptCount,
        targetOriginalCount = targetSlots.size,
        selectedCount = selectedSlots.size,
        items = items
    )
}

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
        title = "清空当前课表",
        onDismissRequest = onDismiss,
        confirmLabel = "清空",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Danger,
        confirmEnabled = slotCount > 0,
        onConfirm = onConfirm
    ) {
        Text(
            text = if (slotCount > 0) {
                "确认清空「$modeLabel」的全部 $slotCount 个时段（共 $stepCount 个步骤）？清空后不可恢复。"
            } else {
                "「$modeLabel」当前没有时段。"
            },
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

/** 批量删除已选时段二次确认（HearthDialog 饱满实心按钮） */
@Composable
fun BatchDeleteSlotsConfirmDialog(
    selectedCount: Int,
    stepCount: Int,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = "批量删除时段",
        onDismissRequest = onDismiss,
        confirmLabel = "删除",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Danger,
        confirmEnabled = selectedCount > 0,
        onConfirm = onConfirm
    ) {
        Text(
            text = "确认删除已选的 $selectedCount 个时段（共 $stepCount 个步骤）？删除后不可恢复。",
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

@Composable
private fun BulkCopyStepProgressBar(currentStep: Int) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 2.dp, bottom = 6.dp),
        horizontalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        for (idx in 1..3) {
            Box(
                modifier = Modifier
                    .weight(1f)
                    .height(4.dp)
                    .clip(CircleShape)
                    .background(if (idx <= currentStep) colors.primary else extended.surface3)
            )
        }
    }
}

@Composable
private fun BulkCopySummaryBanner(
    text: String,
    tone: BulkCopyResultTone
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val isDanger = tone == BulkCopyResultTone.DANGER
    val bg = if (isDanger) extended.dangerSoft else colors.primaryContainer
    val fg = when {
        isDanger -> colors.error
        extended.isDark -> colors.primary
        else -> colors.onPrimaryContainer
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 13.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (isDanger) {
            Icon(
                imageVector = HearthIcons.AlertCircle,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            fontSize = 13.sp,
            lineHeight = 18.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun BulkCopyResultRow(item: BulkCopyResultItem) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (badgeBg, badgeFg, badgeBorder) = when (item.badgeKind) {
        BulkCopyBadgeKind.ADD -> Triple(
            colors.primaryContainer,
            if (extended.isDark) colors.primary else colors.onPrimaryContainer,
            Color.Transparent
        )
        BulkCopyBadgeKind.REPLACE -> Triple(
            extended.amberSoft,
            colors.tertiary,
            Color.Transparent
        )
        BulkCopyBadgeKind.APPEND -> Triple(
            colors.surface,
            colors.primary,
            colors.primary.copy(alpha = if (extended.isDark) 0.45f else 0.35f)
        )
        BulkCopyBadgeKind.KEEP -> Triple(
            colors.surfaceVariant,
            extended.ink3,
            Color.Transparent
        )
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .padding(horizontal = 14.dp, vertical = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Text(
            text = item.time,
            modifier = Modifier.width(46.dp),
            fontSize = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = if (item.badgeKind == BulkCopyBadgeKind.KEEP) extended.ink3 else colors.onSurface,
            style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false
        )
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                fontSize = 14.sp,
                lineHeight = 19.sp,
                fontWeight = if (item.badgeKind == BulkCopyBadgeKind.KEEP) FontWeight.Normal else FontWeight.Medium,
                color = if (item.badgeKind == BulkCopyBadgeKind.KEEP) colors.onSurfaceVariant else colors.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.subtitle,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        Box(
            modifier = Modifier
                .clip(CircleShape)
                .background(badgeBg)
                .then(
                    if (badgeBorder != Color.Transparent) {
                        Modifier.border(1.dp, badgeBorder, CircleShape)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = 8.dp, vertical = 3.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = item.badgeText,
                fontSize = 11.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = badgeFg,
                maxLines = 1,
                softWrap = false
            )
        }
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
                color = colors.onSurface,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = desc,
                fontSize = 12.sp,
                color = extended.ink3,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 极简双课表复制/导入勾选弹窗（彻底移除源/目标模式选择区，单屏直达）：
 * - 默认全选源课表全部时段，支持全选 / 取消全选；
 * - 每行展示 HH:mm、名称、星期徽章与步骤数，**原样保留 daysOfWeek，不加改星期选项**；
 * - 仅目标表非空时展示写入策略（合并 / 覆盖目标课表）与按需冲突策略（跳过 / 覆盖替换重叠星期）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun DualTableCopySheet(
    title: String,
    sourceTable: com.xunting.domain.schedule.ScheduleTable,
    targetTable: com.xunting.domain.schedule.ScheduleTable,
    sourceSlots: List<ScheduleSlotEntity>,
    targetSlots: List<ScheduleSlotEntity>,
    stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    onDismiss: () -> Unit,
    onConfirm: (
        slotIds: List<Long>,
        strategy: com.xunting.domain.schedule.ScheduleWriteStrategy,
        conflictPolicy: com.xunting.domain.schedule.ScheduleMergeConflictPolicy
    ) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val sortedSource = remember(sourceSlots) {
        com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(sourceSlots)
    }
    var selectedIds by remember(sourceSlots, sourceTable, targetTable) {
        mutableStateOf(sortedSource.map { it.id }.toSet())
    }
    var strategy by remember(sourceTable, targetTable) {
        mutableStateOf(com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE)
    }
    var conflictPolicy by remember(sourceTable, targetTable) {
        mutableStateOf(com.xunting.domain.schedule.ScheduleMergeConflictPolicy.SKIP)
    }

    val allSelected = sortedSource.isNotEmpty() && selectedIds.size == sortedSource.size
    val selectedSlots = sortedSource.filter { it.id in selectedIds }
    val precheck = remember(selectedSlots, targetSlots, sourceTable, targetTable) {
        ScheduleV2UiStatePolicy.precheckDirectCopy(
            sourceTable = sourceTable,
            targetTable = targetTable,
            selectedSlots = selectedSlots,
            allSlots = targetSlots
        )
    }
    val showStrategy = targetSlots.isNotEmpty()
    val showConflictPolicy = showStrategy &&
        strategy == com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE &&
        precheck.hasConflicts

    HearthBottomSheet(
        title = title,
        subtitle = "已选 ${selectedSlots.size}/${sortedSource.size} 条 · 原样保留每条时段的星期",
        onDismissRequest = onDismiss,
        sheetHeightFraction = 0.8f,
        footer = {
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.weight(0.85f)
            )
            HearthPillButton(
                text = "确认 (${selectedSlots.size})",
                enabled = selectedSlots.isNotEmpty(),
                onClick = {
                    val effectiveStrategy = if (showStrategy) {
                        strategy
                    } else {
                        com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE
                    }
                    onConfirm(selectedSlots.map { it.id }, effectiveStrategy, conflictPolicy)
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.weight(1.35f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .weight(1f)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = "${ScheduleV2UiStatePolicy.tableFullLabel(sourceTable)}时段",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                HearthCompactPill(
                    height = 28.dp,
                    containerColor = colors.surfaceVariant,
                    horizontalPadding = 10.dp,
                    onClick = {
                        selectedIds = if (allSelected) emptySet() else sortedSource.map { it.id }.toSet()
                    }
                ) {
                    Text(
                        text = if (allSelected) "取消全选" else "全选",
                        fontSize = 12.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }

            HearthSurfaceCard {
                sortedSource.forEachIndexed { idx, slot ->
                    if (idx > 0) SettingsDivider(start = 48.dp)
                    val checked = slot.id in selectedIds
                    val stepCount = stepsBySlot[slot.id].orEmpty().size
                    val daysBadge = com.xunting.domain.schedule.ScheduleDaysOfWeek.formatBadge(slot.daysOfWeek)
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                selectedIds = if (checked) selectedIds - slot.id else selectedIds + slot.id
                            }
                            .padding(horizontal = 14.dp, vertical = 11.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HearthCheckCircle(checked = checked)
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp)
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = slot.startTime,
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = if (slot.enabled) colors.onSurface else extended.ink3,
                                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    softWrap = false
                                )
                                Text(
                                    text = slot.label.ifBlank { "串播" },
                                    modifier = Modifier.weight(1f, fill = false),
                                    fontSize = 14.sp,
                                    color = if (slot.enabled) colors.onSurface else extended.ink3,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Text(
                                text = "$daysBadge · $stepCount 个步骤" + if (!slot.enabled) " · 已停用" else "",
                                fontSize = 12.sp,
                                color = extended.ink3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }

            if (showStrategy) {
                Text(
                    text = "写入方式",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                HearthSurfaceCard {
                    StrategyOptionRow(
                        title = "合并到${ScheduleV2UiStatePolicy.tableFullLabel(targetTable)}",
                        desc = "保留对方已有不冲突排课",
                        selected = strategy == com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE,
                        onClick = { strategy = com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE }
                    )
                    SettingsDivider(start = 42.dp)
                    StrategyOptionRow(
                        title = "覆盖目标课表",
                        desc = "清空${ScheduleV2UiStatePolicy.tableFullLabel(targetTable)}原有全部时段后写入",
                        selected = strategy == com.xunting.domain.schedule.ScheduleWriteStrategy.OVERWRITE_TARGET,
                        onClick = { strategy = com.xunting.domain.schedule.ScheduleWriteStrategy.OVERWRITE_TARGET }
                    )
                }
            }

            if (showConflictPolicy) {
                Text(
                    text = "检测到 ${precheck.conflicts.size} 处时间重叠",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.tertiary
                )
                HearthSurfaceCard {
                    StrategyOptionRow(
                        title = "跳过冲突",
                        desc = "保留对方原有排课不动，仅写入不冲突部分",
                        selected = conflictPolicy == com.xunting.domain.schedule.ScheduleMergeConflictPolicy.SKIP,
                        onClick = { conflictPolicy = com.xunting.domain.schedule.ScheduleMergeConflictPolicy.SKIP }
                    )
                    SettingsDivider(start = 42.dp)
                    StrategyOptionRow(
                        title = "覆盖替换（仅替换重叠星期）",
                        desc = "按重叠星期精准替换，保留未冲突星期",
                        selected = conflictPolicy == com.xunting.domain.schedule.ScheduleMergeConflictPolicy.REPLACE,
                        onClick = { conflictPolicy = com.xunting.domain.schedule.ScheduleMergeConflictPolicy.REPLACE }
                    )
                }
            }
        }
    }
}

/**
 * 轻量按需冲突确认框（供单条时段 & 批量底栏零弹窗直达遇冲突时弹出）。
 */
@Composable
internal fun DirectCopyConflictDialog(
    precheck: DirectCopyPrecheckResult,
    onDismiss: () -> Unit,
    onSkipConflicts: () -> Unit,
    onReplaceOverlaps: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val targetName = ScheduleV2UiStatePolicy.tableFullLabel(precheck.targetTable)
    HearthDialog(
        title = "与${targetName}有时间重叠",
        onDismissRequest = onDismiss,
        dismissLabel = null,
        onConfirm = null
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
            precheck.conflicts.take(6).forEach { conflict ->
                Text(
                    text = "• ${ScheduleV2UiStatePolicy.formatConflictLine(precheck.targetTable, conflict)}",
                    style = MaterialTheme.typography.bodyMedium.copy(fontFeatureSettings = "tnum"),
                    color = colors.onSurfaceVariant
                )
            }
            if (precheck.conflicts.size > 6) {
                Text(
                    text = "等共 ${precheck.conflicts.size} 处冲突",
                    style = MaterialTheme.typography.labelSmall,
                    color = extended.ink3
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 6.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            HearthPillButton(
                text = "覆盖替换（仅替换重叠星期）",
                onClick = onReplaceOverlaps,
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
            HearthPillButton(
                text = "跳过冲突",
                onClick = onSkipConflicts,
                variant = HearthButtonVariant.Tonal,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
            HearthPillButton(
                text = "取消",
                onClick = onDismiss,
                variant = HearthButtonVariant.Secondary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }
}
