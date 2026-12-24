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
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.data.prefs.AppSettings
import com.xunting.ui.theme.LocalHearthColors

/**
 * 系统设置 → 多孩与排课（L2，1:1 对齐 hearth-app-flagship.html）：
 * - 角色列表行精简为色点 + 名称 + 副标 + >（点行进 HearthRoleEditorSheet，删除收进弹层 + 二次确认）；
 * - 删去无故的 SettingsCalmNote 说明框；
 * - 自定义排课模式名称改为卡内直编（输入 ≤8 字 + 4 颗模式预览胶囊 + 主色「保存模式名称」）。
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun FamilyScheduleSection(
    settings: AppSettings,
    viewModel: MainViewModel
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var showRoleEditor by remember { mutableStateOf(false) }
    var editingRole by remember { mutableStateOf<ChildRole?>(null) }
    var pendingDeleteRole by remember { mutableStateOf<ChildRole?>(null) }
    var customModeDraft by remember(settings.customModeName) { mutableStateOf(settings.customModeName) }
    val previewCustomName = customModeDraft.trim().ifEmpty { "自定义" }

    SettingsGroupLabel(
        text = "孩子角色（≥2 个自动开启多孩）",
        trailing = {
            HearthCompactPill(
                height = 28.dp,
                containerColor = Color.Transparent,
                horizontalPadding = 8.dp,
                contentGap = 3.dp,
                onClick = {
                    editingRole = null
                    showRoleEditor = true
                }
            ) {
                Icon(
                    imageVector = HearthIcons.Plus,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(14.dp)
                )
                Text(
                    text = "添加",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    )

    SettingsGroupCard {
        if (settings.childRoles.isEmpty()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 56.dp)
                    .clickable {
                        editingRole = null
                        showRoleEditor = true
                    }
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "单孩模式 · 点此添加第一个角色",
                    fontSize = 14.sp,
                    color = extended.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            settings.childRoles.forEachIndexed { idx, role ->
                if (idx > 0) SettingsDivider(start = 15.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 54.dp)
                        .clickable {
                            editingRole = role
                            showRoleEditor = true
                        }
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    RoleColorDot(colorHex = role.colorHex, size = 10.dp)
                    Column(
                        modifier = Modifier.weight(1f),
                        verticalArrangement = Arrangement.spacedBy(1.dp)
                    ) {
                        Text(
                            text = role.name,
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "每日目标 ${role.dailyTargetMinutes} 分钟 · 点此改名、换色或删除",
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Icon(
                        imageVector = HearthIcons.ChevronRight,
                        contentDescription = null,
                        tint = extended.ink3,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }

    SettingsGroupLabel("自定义排课模式名称")
    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HearthTextField(
                value = customModeDraft,
                onValueChange = { customModeDraft = it.take(8) },
                placeholder = "例如：补习日、寒暑假",
                trailingContent = {
                    Text(
                        text = "≤ 8 字",
                        fontSize = 11.5.sp,
                        color = extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HearthChip(text = "上学日", tone = HearthChipTone.SurfaceVariant, height = 28.dp)
                HearthChip(text = "休息日", tone = HearthChipTone.SurfaceVariant, height = 28.dp)
                HearthChip(text = previewCustomName, tone = HearthChipTone.AccentSoft, height = 28.dp)
                HearthChip(text = "长假期", tone = HearthChipTone.SurfaceVariant, height = 28.dp)
            }
            HearthPillButton(
                text = "保存模式名称",
                onClick = { viewModel.setCustomModeName(customModeDraft.trim()) },
                variant = HearthButtonVariant.Primary,
                height = 42.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    }

    if (showRoleEditor) {
        val currentEditing = editingRole
        val initial = currentEditing ?: ChildRole(
            id = "",
            name = "",
            colorHex = ChildRolePolicy.nextPresetColor(settings.childRoles.size),
            dailyTargetMinutes = settings.dailyTargetMinutes.coerceIn(
                ChildRolePolicy.MIN_DAILY_TARGET_MINUTES,
                ChildRolePolicy.MAX_DAILY_TARGET_MINUTES
            )
        )
        HearthRoleEditorSheet(
            initial = initial,
            isNew = currentEditing == null,
            onDismiss = {
                showRoleEditor = false
                editingRole = null
            },
            onSave = { saved ->
                showRoleEditor = false
                editingRole = null
                viewModel.upsertChildRole(saved)
            },
            onRequestDelete = if (currentEditing != null) ({
                showRoleEditor = false
                editingRole = null
                pendingDeleteRole = currentEditing
            }) else null
        )
    }

    pendingDeleteRole?.let { target ->
        HearthConfirmDialog(
            title = "删除角色「${target.name}」？",
            message = "将从新排课选项移除，但历史收听记录完整保留。",
            confirmLabel = "确认删除",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = {
                pendingDeleteRole = null
                viewModel.deleteChildRole(target.id)
            },
            onDismiss = { pendingDeleteRole = null }
        )
    }
}

/** 对齐 Demo SH.roleEdit 底部弹层 */
@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
private fun HearthRoleEditorSheet(
    initial: ChildRole,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (ChildRole) -> Unit,
    onRequestDelete: (() -> Unit)?
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var colorHex by remember(initial.id, initial.colorHex) {
        mutableStateOf(ChildRolePolicy.normalizeColorHex(initial.colorHex, 0))
    }
    var targetMinutes by remember(initial.id, initial.dailyTargetMinutes) {
        mutableIntStateOf(
            initial.dailyTargetMinutes.coerceIn(
                ChildRolePolicy.MIN_DAILY_TARGET_MINUTES,
                ChildRolePolicy.MAX_DAILY_TARGET_MINUTES
            )
        )
    }
    val trimmedName = name.trim()
    val nameValid = trimmedName.isNotEmpty()
    val canSave = nameValid && (initial.id.isNotEmpty() || isNew)

    HearthBottomSheet(
        title = if (isNew) "添加孩子角色" else "编辑孩子角色",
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
                text = "保存",
                onClick = {
                    onSave(
                        ChildRole(
                            id = initial.id.trim(),
                            name = trimmedName,
                            colorHex = colorHex,
                            dailyTargetMinutes = targetMinutes
                        )
                    )
                },
                variant = HearthButtonVariant.Primary,
                enabled = canSave,
                height = 44.dp,
                modifier = Modifier.weight(1f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            HearthTextField(
                value = name,
                onValueChange = { name = it.take(ChildRolePolicy.MAX_NAME_LENGTH) },
                label = "昵称（最多 ${ChildRolePolicy.MAX_NAME_LENGTH} 字）",
                placeholder = "例如：大宝、妹妹",
                isError = name.isNotEmpty() && !nameValid,
                supportingText = "${trimmedName.length}/${ChildRolePolicy.MAX_NAME_LENGTH}"
            )

            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = "角色色点",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3
                )
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ChildRolePolicy.PRESET_COLORS.forEach { preset ->
                        val selected = colorHex.equals(preset, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(38.dp)
                                .clip(CircleShape)
                                .border(
                                    width = if (selected) 2.dp else 0.dp,
                                    color = if (selected) colors.onSurface else Color.Transparent,
                                    shape = CircleShape
                                )
                                .padding(if (selected) 3.dp else 0.dp)
                                .clip(CircleShape)
                                .background(roleColorFromHex(preset))
                                .clickable { colorHex = preset },
                            contentAlignment = Alignment.Center
                        ) {
                            if (selected) {
                                Icon(
                                    imageVector = HearthIcons.Check,
                                    contentDescription = "已选颜色",
                                    tint = Color.White,
                                    modifier = Modifier.size(16.dp)
                                )
                            }
                        }
                    }
                }
            }

            Column(
                modifier = Modifier.fillMaxWidth(),
                horizontalAlignment = Alignment.CenterHorizontally,
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(
                    text = "每日目标（5～600 分钟）",
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = extended.ink3,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(22.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceVariant)
                            .clickable(enabled = targetMinutes > ChildRolePolicy.MIN_DAILY_TARGET_MINUTES) {
                                targetMinutes = (targetMinutes - 5).coerceAtLeast(ChildRolePolicy.MIN_DAILY_TARGET_MINUTES)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = HearthIcons.Minus,
                            contentDescription = "减少 5 分钟",
                            tint = colors.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Row(verticalAlignment = Alignment.Bottom) {
                        Text(
                            text = targetMinutes.toString(),
                            fontSize = 36.sp,
                            lineHeight = 40.sp,
                            fontWeight = FontWeight.Light,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
                        )
                        Text(
                            text = " 分钟",
                            fontSize = 14.sp,
                            color = extended.ink3,
                            modifier = Modifier.padding(bottom = 5.dp)
                        )
                    }
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceVariant)
                            .clickable(enabled = targetMinutes < ChildRolePolicy.MAX_DAILY_TARGET_MINUTES) {
                                targetMinutes = (targetMinutes + 5).coerceAtMost(ChildRolePolicy.MAX_DAILY_TARGET_MINUTES)
                            },
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = HearthIcons.Plus,
                            contentDescription = "增加 5 分钟",
                            tint = colors.onSurface,
                            modifier = Modifier.size(20.dp)
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    listOf(30, 45, 60, 90, 120).forEach { preset ->
                        HearthChip(
                            text = "${preset}分",
                            tone = if (targetMinutes == preset) HearthChipTone.AccentSoft else HearthChipTone.SurfaceVariant,
                            height = 30.dp,
                            horizontalPadding = 12.dp,
                            fontSize = 12.5f,
                            onClick = { targetMinutes = preset }
                        )
                    }
                }
            }

            if (onRequestDelete != null) {
                HearthPillButton(
                    text = "删除此角色",
                    icon = HearthIcons.Trash,
                    onClick = onRequestDelete,
                    variant = HearthButtonVariant.DangerSoft,
                    height = 42.dp,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 4.dp)
                )
            }
        }
    }
}
