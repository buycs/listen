package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.db.BackupExportOptions
import com.xunting.data.db.BackupModule
import com.xunting.data.db.BackupRestoreMode
import com.xunting.data.db.BackupRestoreOptions
import com.xunting.data.db.BackupSelectionPolicy
import com.xunting.data.db.BackupSourceType
import com.xunting.data.db.LocalBackupModuleCounts
import com.xunting.data.db.ModularBackupPreview
import com.xunting.ui.theme.LocalHearthColors
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatModularBackupTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

private fun moduleLocalDesc(module: BackupModule, counts: LocalBackupModuleCounts?): String {
    if (counts == null) {
        return when (module) {
            BackupModule.PLANS -> "学习计划与播放进度"
            BackupModule.SCHEDULES -> "排课时段、步骤与星期安排"
            BackupModule.PLAY_LOGS -> "历史熏听时长与角色记录"
            BackupModule.PREFERENCES -> "音量、每日目标与孩子角色"
            BackupModule.CREDENTIALS -> "网盘与远控密码、居家 Wi-Fi"
        }
    }
    return when (module) {
        BackupModule.PLANS -> "当前 ${counts.planCount} 个计划及播放进度"
        BackupModule.SCHEDULES -> "当前 ${counts.slotCount} 个时段 · ${counts.stepCount} 个步骤"
        BackupModule.PLAY_LOGS -> "当前 ${counts.playLogCount} 条熏听记录"
        BackupModule.PREFERENCES -> "音量、目标与 ${counts.roleCount} 个孩子角色"
        BackupModule.CREDENTIALS -> if (counts.hasCredentials) "网盘与远控密码、居家 Wi-Fi" else "当前未保存额外密码"
    }
}

private fun modulePreviewDesc(module: BackupModule, preview: ModularBackupPreview): String {
    if (module !in preview.availableModules) return "此备份中不包含该项"
    return when (module) {
        BackupModule.PLANS -> "计划 ${preview.planCount} 个 · 目录 ${preview.folderCount} · 音频 ${preview.trackCount}"
        BackupModule.SCHEDULES -> "时段 ${preview.slotCount} 个 · 步骤 ${preview.stepCount} 个"
        BackupModule.PLAY_LOGS -> "熏听记录 ${preview.playLogCount} 条"
        BackupModule.PREFERENCES -> "音量、每日目标 · ${preview.roleCount} 个角色"
        BackupModule.CREDENTIALS -> "网盘与远控密码、居家 Wi-Fi"
    }
}

/** 统一 Hearth 复选模块行（支持灰显禁用、附加说明与右侧微标） */
@Composable
private fun BackupModuleCheckRow(
    title: String,
    desc: String,
    checked: Boolean,
    enabled: Boolean = true,
    note: String? = null,
    isSensitive: Boolean = false,
    onToggle: (Boolean) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val activeAccent = if (isSensitive) colors.tertiary else colors.primary
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(enabled = enabled) { onToggle(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Box(
            modifier = Modifier
                .size(22.dp)
                .clip(RoundedCornerShape(7.dp))
                .background(
                    when {
                        !enabled && checked -> activeAccent.copy(alpha = 0.35f)
                        checked -> activeAccent
                        else -> colors.surfaceVariant
                    }
                )
                .border(
                    width = 1.dp,
                    color = when {
                        checked -> activeAccent.copy(alpha = if (enabled) 1f else 0.35f)
                        else -> extended.lineStrong
                    },
                    shape = RoundedCornerShape(7.dp)
                ),
            contentAlignment = Alignment.Center
        ) {
            if (checked) {
                Icon(
                    imageVector = HearthIcons.Check,
                    contentDescription = null,
                    tint = if (isSensitive) colors.onTertiary else colors.onPrimary,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 14.5.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.45f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = desc,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = if (enabled) extended.ink3 else extended.ink3.copy(alpha = 0.6f),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            if (!note.isNullOrBlank()) {
                Text(
                    text = note,
                    fontSize = 11.5.sp,
                    lineHeight = 15.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isSensitive || !enabled) colors.tertiary else colors.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 本地备份弹层：
 * - 默认勾选全部 4 个非敏感模块；
 * - 提供「包含敏感凭据」开关（默认关闭，开启前强制二次确认）；
 * - 底部仅 1 个按钮「选择保存位置」，直接走原有 SAF 保存文件流程。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun LocalBackupSheet(
    counts: LocalBackupModuleCounts?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onSave: (BackupExportOptions) -> Unit
) {
    var selectedModules by remember { mutableStateOf(BackupModule.DEFAULT_LOCAL_MODULES) }
    var includeCredentials by remember { mutableStateOf(false) }
    var showCredentialConfirm by remember { mutableStateOf(false) }
    val canExport = !busy && (selectedModules.isNotEmpty() || includeCredentials)

    HearthBottomSheet(
        title = "本地备份",
        subtitle = "选择要保存的内容，存为手机本地文件",
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = if (busy) "正在保存…" else "选择保存位置",
                icon = HearthIcons.Download,
                variant = HearthButtonVariant.Primary,
                enabled = canExport,
                onClick = {
                    onSave(
                        BackupExportOptions.forLocal(
                            modules = selectedModules,
                            includeCredentials = includeCredentials
                        )
                    )
                },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SettingsGroupCard {
                BackupModule.NON_SENSITIVE_MODULES.forEachIndexed { index, module ->
                    if (index > 0) SettingsDivider(start = 48.dp)
                    val checked = module in selectedModules
                    BackupModuleCheckRow(
                        title = module.label,
                        desc = moduleLocalDesc(module, counts),
                        checked = checked,
                        onToggle = { nextChecked ->
                            selectedModules = if (nextChecked) {
                                selectedModules + module
                            } else {
                                selectedModules - module
                            }
                        }
                    )
                }
            }

            SettingsGroupCard {
                SettingsSwitchRow(
                    title = "包含网盘与远控密码",
                    desc = "默认关闭，开启后写入登录密码与配置",
                    checked = includeCredentials,
                    onCheckedChange = { wantEnable ->
                        if (wantEnable) {
                            showCredentialConfirm = true
                        } else {
                            includeCredentials = false
                        }
                    }
                )
            }

            if (includeCredentials) {
                HearthNoticeBanner(
                    text = "已包含登录密码与隐私，请仅个人留存，切勿分享给他人。",
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.AlertCircle
                )
            } else {
                SettingsCalmNote(
                    text = "默认自动隐去网盘与远控密码及居家 Wi-Fi，可放心留存。"
                )
            }
        }
    }

    if (showCredentialConfirm) {
        HearthConfirmDialog(
            title = "确认包含网盘与远控密码？",
            message = "保存的文件将包含网盘与远控密码、访问 PIN 码与居家 Wi-Fi 信息。\n\n仅建议自己留存，请勿发送给他人或上传到公开网络。",
            confirmLabel = "确认开启",
            dismissLabel = "保持关闭",
            isDestructive = true,
            onConfirm = {
                includeCredentials = true
                showCredentialConfirm = false
            },
            onDismiss = {
                includeCredentials = false
                showCredentialConfirm = false
            }
        )
    }
}

/**
 * 分享配置弹层（强制脱敏）：
 * - 仅提供 4 个非敏感模块勾选，默认仅勾选「计划库与进度」与「排课日程」；
 * - 绝不提供敏感凭据开关；
 * - 底部仅保留 1 个「分享配置」按钮，直接复用现有系统分享交互（绝不添加另存本地）。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun ShareConfigSheet(
    counts: LocalBackupModuleCounts?,
    busy: Boolean,
    onDismiss: () -> Unit,
    onShare: (BackupExportOptions) -> Unit
) {
    var selectedModules by remember { mutableStateOf(BackupModule.DEFAULT_SHARE_MODULES) }
    val canShare = !busy && selectedModules.isNotEmpty()

    HearthBottomSheet(
        title = "分享配置",
        subtitle = "选择要分享的内容，自动隐去所有密码与隐私",
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = if (busy) "正在准备…" else "分享配置",
                icon = HearthIcons.Share,
                variant = HearthButtonVariant.Primary,
                enabled = canShare,
                onClick = { onShare(BackupExportOptions.forShare(selectedModules)) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SettingsGroupCard {
                BackupModule.NON_SENSITIVE_MODULES.forEachIndexed { index, module ->
                    if (index > 0) SettingsDivider(start = 48.dp)
                    val checked = module in selectedModules
                    BackupModuleCheckRow(
                        title = module.label,
                        desc = moduleLocalDesc(module, counts),
                        checked = checked,
                        onToggle = { nextChecked ->
                            selectedModules = if (nextChecked) {
                                selectedModules + module
                            } else {
                                selectedModules - module
                            }
                        }
                    )
                }
            }

            SettingsCalmNote(
                text = "已自动隐去网盘与远控密码、居家 Wi-Fi 与本机隐私，可放心发给好友。"
            )
        }
    }
}

/**
 * 网络恢复 URL 输入弹层：
 * 输入 http:// 或 https:// JSON 链接（如 Gist / Raw / 静态托管），拉取校验后进入统一恢复预览弹层。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RemoteBackupUrlSheet(
    loading: Boolean,
    errorMessage: String?,
    onClearError: () -> Unit,
    onDismiss: () -> Unit,
    onFetch: (String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var urlDraft by remember { mutableStateOf("") }

    HearthBottomSheet(
        title = "网络恢复",
        subtitle = "粘贴备份或分享链接（上限 5MB）",
        onDismissRequest = { if (!loading) onDismiss() },
        footer = {
            HearthPillButton(
                text = if (loading) "正在获取…" else "获取并预览",
                icon = HearthIcons.Cloud,
                variant = HearthButtonVariant.Primary,
                enabled = !loading && urlDraft.isNotBlank(),
                onClick = { onFetch(urlDraft) },
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HearthTextField(
                value = urlDraft,
                onValueChange = {
                    urlDraft = it
                    if (errorMessage != null) onClearError()
                },
                label = "配置链接",
                placeholder = "请粘贴 http:// 或 https:// 开头的链接",
                supportingText = errorMessage ?: "支持好友分享或网盘直链，获取后先预览再决定",
                isError = !errorMessage.isNullOrBlank(),
                enabled = !loading,
                singleLine = true,
                keyboardOptions = KeyboardOptions(
                    keyboardType = KeyboardType.Uri,
                    imeAction = ImeAction.Go
                ),
                keyboardActions = KeyboardActions(
                    onGo = { if (!loading && urlDraft.isNotBlank()) onFetch(urlDraft) }
                ),
                trailingContent = {
                    HearthChip(
                        text = "粘贴",
                        tone = HearthChipTone.Surface,
                        height = 28.dp,
                        horizontalPadding = 10.dp,
                        onClick = {
                            if (!loading) {
                                val pasted = clipboard.getText()?.text?.trim().orEmpty()
                                if (pasted.isNotEmpty()) {
                                    urlDraft = pasted
                                    if (errorMessage != null) onClearError()
                                }
                            }
                        }
                    )
                }
            )

            SettingsCalmNote(
                text = "获取后仅预览内容，经您确认前不会修改本机任何数据。"
            )
        }
    }
}

/**
 * 统一恢复预览弹层（本地恢复与网络恢复 100% 共用）：
 * - 展示备份来源、导出时间与各条目数；
 * - 二选一恢复模式：追加合并 / 全量覆盖；
 * - 勾选要恢复的模块（含防孤儿排课联动与无计划旧包兜底禁用）；
 * - 明确提示全量覆盖时的凭据保护红线。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun BackupRestorePreviewSheet(
    preview: ModularBackupPreview,
    busy: Boolean,
    onDismiss: () -> Unit,
    onConfirm: (BackupRestoreOptions) -> Unit
) {
    var mode by remember(preview) { mutableStateOf(BackupRestoreMode.APPEND_MERGE) }
    var selectedModules by remember(preview) {
        mutableStateOf(BackupSelectionPolicy.defaultSelection(preview, BackupRestoreMode.APPEND_MERGE))
    }

    val sourceText = when (preview.sourceType) {
        BackupSourceType.LOCAL_FILE -> "本地文件：${preview.sourceLabel}"
        BackupSourceType.REMOTE_URL -> "网络链接：${preview.sourceLabel}"
    }
    val subtitle = "$sourceText\n备份时间：${formatModularBackupTime(preview.exportedAtMs)}"
    val credsWillBePreserved = BackupModule.CREDENTIALS !in selectedModules || !preview.hasCredentials
    val confirmEnabled = !busy && selectedModules.isNotEmpty()

    HearthBottomSheet(
        title = "恢复预览",
        subtitle = subtitle,
        onDismissRequest = { if (!busy) onDismiss() },
        sheetHeightFraction = 0.86f,
        footer = {
            HearthPillButton(
                text = "取消",
                variant = HearthButtonVariant.Secondary,
                enabled = !busy,
                onClick = onDismiss,
                modifier = Modifier.weight(1f)
            )
            HearthPillButton(
                text = when {
                    busy -> "恢复中…"
                    mode == BackupRestoreMode.APPEND_MERGE -> "确认追加合并"
                    else -> "确认覆盖恢复"
                },
                variant = if (mode == BackupRestoreMode.OVERWRITE) {
                    HearthButtonVariant.Danger
                } else {
                    HearthButtonVariant.Primary
                },
                enabled = confirmEnabled,
                onClick = {
                    onConfirm(
                        BackupRestoreOptions(
                            mode = mode,
                            selectedModules = selectedModules
                        )
                    )
                },
                modifier = Modifier.weight(1.4f)
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HearthSegmentedControl(
                options = listOf("追加合并", "全量覆盖"),
                selectedIndex = if (mode == BackupRestoreMode.APPEND_MERGE) 0 else 1,
                onSelect = { index ->
                    val nextMode = if (index == 0) BackupRestoreMode.APPEND_MERGE else BackupRestoreMode.OVERWRITE
                    if (nextMode != mode) {
                        mode = nextMode
                        selectedModules = BackupSelectionPolicy.defaultSelection(preview, nextMode)
                    }
                }
            )

            Text(
                text = if (mode == BackupRestoreMode.APPEND_MERGE) {
                    "保留本机原有数据并追加新内容；同名计划自动加「(导入)」后缀，撞时间排课顺延并默认关闭，不改本机星期安排。"
                } else {
                    "清空所选项目对应的本机数据并替换为导入内容，覆盖后不可撤销。"
                },
                fontSize = 12.sp,
                lineHeight = 17.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )

            SettingsGroupCard {
                BackupModule.entries.forEachIndexed { index, module ->
                    if (index > 0) SettingsDivider(start = 48.dp)
                    val available = module in preview.availableModules
                    val isScheduleBlocked = mode == BackupRestoreMode.APPEND_MERGE &&
                        module == BackupModule.SCHEDULES &&
                        available &&
                        !preview.canAppendSchedules
                    val enabled = available && !isScheduleBlocked && !busy
                    val note = when {
                        isScheduleBlocked -> "此备份不含计划库，追加合并时无法单独导入排课"
                        mode == BackupRestoreMode.APPEND_MERGE &&
                            module == BackupModule.SCHEDULES &&
                            BackupModule.SCHEDULES in selectedModules ->
                            "已自动勾选关联计划库，避免空排课"
                        mode == BackupRestoreMode.APPEND_MERGE &&
                            module == BackupModule.PREFERENCES &&
                            available ->
                            "默认不勾选；勾选时会保留已有角色并合并"
                        module == BackupModule.CREDENTIALS && available ->
                            "默认不勾选；勾选后仅补充已填写的登录密码与配置"
                        else -> null
                    }
                    BackupModuleCheckRow(
                        title = module.label,
                        desc = modulePreviewDesc(module, preview),
                        checked = module in selectedModules,
                        enabled = enabled,
                        note = note,
                        isSensitive = module.isSensitive,
                        onToggle = { wantChecked ->
                            selectedModules = BackupSelectionPolicy.toggleModule(
                                current = selectedModules,
                                target = module,
                                checked = wantChecked,
                                preview = preview,
                                mode = mode
                            )
                        }
                    )
                }
            }

            if (mode == BackupRestoreMode.OVERWRITE) {
                if (credsWillBePreserved) {
                    SettingsCalmNote(
                        text = "本机现有的网盘与远控密码、居家 Wi-Fi 将完整保留，不会被清空。"
                    )
                } else {
                    HearthNoticeBanner(
                        text = "已勾选网盘与远控密码：文件中已填写的登录密码与配置将替换本机对应项。",
                        tone = HearthChipTone.AmberSoft,
                        icon = HearthIcons.AlertCircle
                    )
                }
            } else if (!preview.canAppendSchedules && BackupModule.SCHEDULES in preview.availableModules) {
                HearthNoticeBanner(
                    text = "此备份未包含计划库，追加合并已自动停用排课导入。",
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.AlertCircle
                )
            }
        }
    }
}
