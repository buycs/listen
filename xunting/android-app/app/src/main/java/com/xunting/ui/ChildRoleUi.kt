package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy

/** 解析角色色点颜色（低饱和度预设色，非法回退鼠尾草绿） */
fun roleColorFromHex(colorHex: String): Color =
    runCatching { Color(android.graphics.Color.parseColor(colorHex)) }
        .getOrElse { Color(0xFF4E8A6E) }

@Composable
fun RoleColorDot(
    colorHex: String,
    modifier: Modifier = Modifier,
    size: Dp = 10.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(roleColorFromHex(colorHex))
    )
}

/** 多孩角色摘要文案：默认未启用；>=2 时展示已启用 + 名称列表 */
fun childRoleSummaryText(roles: List<ChildRole>): String {
    return if (!ChildRolePolicy.isMultiRoleEnabled(roles)) {
        "添加 2 个角色自动开启"
    } else {
        "已启用 · ${roles.joinToString("、") { it.name }}"
    }
}

/**
 * 多孩角色管理弹窗（设置页入口）：
 * - 列表展示角色色点、名称与独立每日目标；
 * - 支持新增 / 编辑（名称最多 8 字、6 个低饱和色圆点选择、日目标 5～600 分钟）；
 * - 删除前二次确认并明确「删除角色不会删除任何历史播放记录」。
 */
@Composable
fun ChildRoleManagerDialog(
    roles: List<ChildRole>,
    defaultTargetMinutes: Int,
    onUpsert: (ChildRole) -> Unit,
    onDelete: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var showEditor by remember { mutableStateOf(false) }
    var editingRole by remember { mutableStateOf<ChildRole?>(null) }
    var pendingDelete by remember { mutableStateOf<ChildRole?>(null) }

    pendingDelete?.let { target ->
        AlertDialog(
            onDismissRequest = { pendingDelete = null },
            title = { Text("删除角色「${target.name}」？") },
            text = {
                Text("仅删角色配置，保留历史记录")
            },
            confirmButton = {
                TextButton(onClick = {
                    pendingDelete = null
                    onDelete(target.id)
                }) { Text("删除", color = MaterialTheme.colorScheme.error) }
            },
            dismissButton = {
                TextButton(onClick = { pendingDelete = null }) { Text("取消") }
            }
        )
    }

    if (showEditor) {
        val initial = editingRole
            ?: ChildRole(
                id = "",
                name = "",
                colorHex = ChildRolePolicy.nextPresetColor(roles.size),
                dailyTargetMinutes = defaultTargetMinutes.coerceIn(
                    ChildRolePolicy.MIN_DAILY_TARGET_MINUTES,
                    ChildRolePolicy.MAX_DAILY_TARGET_MINUTES
                )
            )
        RoleEditorDialog(
            initial = initial,
            isNew = editingRole == null,
            onDismiss = {
                showEditor = false
                editingRole = null
            },
            onSave = { saved ->
                showEditor = false
                editingRole = null
                onUpsert(saved)
            }
        )
        return
    }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text("多孩角色管理") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = if (ChildRolePolicy.isMultiRoleEnabled(roles)) {
                        "已启用分角色计划与账本（共 ${roles.size} 个）"
                    } else {
                        "添加 2 个角色自动开启"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Text(
                    text = "删角色保留历史，可补标角色",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                if (roles.isEmpty()) {
                    Text(
                        text = "点击下方「添加角色」开始",
                        style = MaterialTheme.typography.bodyMedium,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(vertical = 12.dp)
                    )
                }
                roles.forEach { role ->
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        RoleColorDot(colorHex = role.colorHex, size = 14.dp)
                        Column(modifier = Modifier.weight(1f).padding(end = 4.dp)) {
                            Text(
                                text = role.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = "每日目标 ${role.dailyTargetMinutes} 分钟",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        IconButton(
                            onClick = {
                                editingRole = role
                                showEditor = true
                            },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Edit,
                                contentDescription = "编辑角色 ${role.name}",
                                modifier = Modifier.size(18.dp)
                            )
                        }
                        IconButton(
                            onClick = { pendingDelete = role },
                            modifier = Modifier.size(36.dp)
                        ) {
                            Icon(
                                imageVector = Icons.Default.Delete,
                                contentDescription = "删除角色 ${role.name}",
                                tint = MaterialTheme.colorScheme.error,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
                OutlinedButton(
                    onClick = {
                        editingRole = null
                        showEditor = true
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Icon(Icons.Default.Add, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(4.dp))
                    Text("添加角色")
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text("完成") }
        }
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun RoleEditorDialog(
    initial: ChildRole,
    isNew: Boolean,
    onDismiss: () -> Unit,
    onSave: (ChildRole) -> Unit
) {
    var name by remember(initial.id) { mutableStateOf(initial.name) }
    var colorHex by remember(initial.id, initial.colorHex) {
        mutableStateOf(ChildRolePolicy.normalizeColorHex(initial.colorHex, 0))
    }
    var targetText by remember(initial.id, initial.dailyTargetMinutes) {
        mutableStateOf(initial.dailyTargetMinutes.toString())
    }
    val trimmedName = name.trim()
    val parsedTarget = targetText.trim().toIntOrNull()
    val nameValid = trimmedName.isNotEmpty()
    val targetValid = parsedTarget != null &&
        parsedTarget in ChildRolePolicy.MIN_DAILY_TARGET_MINUTES..ChildRolePolicy.MAX_DAILY_TARGET_MINUTES
    val canSave = nameValid && targetValid && (initial.id.isNotEmpty() || isNew)

    AlertDialog(
        onDismissRequest = onDismiss,
        modifier = Modifier.imePadding(),
        title = { Text(if (isNew) "添加角色" else "编辑角色") },
        text = {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 420.dp)
                    .verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = name,
                    onValueChange = { name = it.take(ChildRolePolicy.MAX_NAME_LENGTH) },
                    label = { Text("角色名称（最多 8 个字）") },
                    singleLine = true,
                    isError = name.isNotEmpty() && !nameValid,
                    supportingText = {
                        Text("${trimmedName.length}/${ChildRolePolicy.MAX_NAME_LENGTH}")
                    },
                    modifier = Modifier.fillMaxWidth()
                )
                Text("角色色点", style = MaterialTheme.typography.labelMedium)
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    ChildRolePolicy.PRESET_COLORS.forEach { preset ->
                        val selected = colorHex.equals(preset, ignoreCase = true)
                        Box(
                            modifier = Modifier
                                .size(30.dp)
                                .clip(CircleShape)
                                .background(roleColorFromHex(preset))
                                .then(
                                    if (selected) {
                                        Modifier.border(2.dp, MaterialTheme.colorScheme.onSurface, CircleShape)
                                    } else {
                                        Modifier
                                    }
                                )
                                .clickable { colorHex = preset }
                        )
                    }
                }
                OutlinedTextField(
                    value = targetText,
                    onValueChange = { raw -> targetText = raw.filter { it.isDigit() }.take(3) },
                    label = { Text("每日目标（分钟，5～600）") },
                    singleLine = true,
                    isError = targetText.isNotEmpty() && !targetValid,
                    supportingText = if (targetText.isNotEmpty() && !targetValid) {
                        { Text("请输入 5～600 之间的整数") }
                    } else {
                        null
                    },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                    modifier = Modifier.fillMaxWidth()
                )
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    listOf(30, 45, 60, 90, 120).forEach { preset ->
                        FilterChip(
                            selected = parsedTarget == preset,
                            onClick = { targetText = preset.toString() },
                            label = { Text("${preset}分", maxLines = 1) }
                        )
                    }
                }
                HorizontalDivider()
                Text(
                    text = "保存后同步排课/账本/远端",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        },
        confirmButton = {
            Button(
                enabled = canSave,
                onClick = {
                    val target = parsedTarget ?: return@Button
                    onSave(
                        ChildRole(
                            id = initial.id.trim(),
                            name = trimmedName,
                            colorHex = colorHex,
                            dailyTargetMinutes = target
                        )
                    )
                }
            ) { Text("保存") }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("取消") }
        }
    )
}
