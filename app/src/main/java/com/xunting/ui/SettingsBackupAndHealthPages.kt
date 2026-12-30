package com.xunting.ui

import android.content.Context
import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.FileProvider
import com.xunting.permissions.PermissionChecklistPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private fun formatBackupTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

/**
 * 系统设置 → 数据备份与恢复（L2，1:1 对齐 hearth-app-flagship.html）。
 */
@Composable
internal fun BackupRestoreSection(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val busy by viewModel.backupBusy.collectAsState()
    val pendingRestore by viewModel.pendingBackupRestore.collectAsState()

    val saveBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BackupTransferPolicy.CREATE_DOCUMENT_MIME_TYPE)
    ) { uri ->
        if (uri != null) viewModel.saveBackupTo(uri)
    }
    val pickBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.parseBackupFrom(uri)
    }

    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Download,
            iconTone = SettingsBadgeTone.Accent,
            title = "另存到本地（推荐）",
            desc = "导出脱敏 JSON 备份文件到本地存储",
            enabled = !busy,
            onClick = { saveBackupLauncher.launch(viewModel.defaultBackupFileName()) }
        )
        SettingsDivider(start = 58.dp)
        SettingsListRow(
            icon = HearthIcons.Share,
            iconTone = SettingsBadgeTone.Neutral,
            title = "分享给微信 / 其他应用",
            desc = "发送到文件传输助手或网盘留存",
            enabled = !busy,
            onClick = {
                scope.launch {
                    val file = runCatching { viewModel.exportBackupFileToCache() }
                        .getOrElse { err ->
                            viewModel.showToast("分享备份失败：${err.message ?: "未知错误"}")
                            return@launch
                        }
                    withContext(Dispatchers.Main.immediate) {
                        val activity = context.findForegroundActivity()
                        if (!BackupShareIntentFactory.isUsableForegroundActivity(activity)) {
                            viewModel.showToast("分享备份失败：请返回设置页重试")
                            return@withContext
                        }
                        runCatching {
                            val host = activity!!
                            val uri = FileProvider.getUriForFile(
                                host,
                                "${host.packageName}.fileprovider",
                                file
                            )
                            host.startActivity(BackupShareIntentFactory.createChooser(host, uri, file.name))
                        }.onFailure { err ->
                            viewModel.showToast("分享备份失败：${err.message ?: "未知错误"}")
                        }
                    }
                }
            }
        )
        SettingsDivider(start = 58.dp)
        SettingsListRow(
            icon = HearthIcons.Restore,
            iconTone = SettingsBadgeTone.Amber,
            title = "从备份文件恢复",
            desc = "校验并预览摘要，二次确认后才覆盖",
            enabled = !busy,
            onClick = { pickBackupLauncher.launch(arrayOf("*/*")) }
        )
    }

    if (busy) {
        HearthNoticeBanner(
            text = "正在处理备份文件，请稍候…",
            tone = HearthChipTone.AccentSoft,
            icon = HearthIcons.Refresh
        )
    }

    SettingsCalmNote(
        text = "备份含排课、进度、角色与账本记录；不含网盘 Cookie、MQTT 密码与加密密钥。"
    )

    pendingRestore?.let { preview ->
        val colors = MaterialTheme.colorScheme
        val restoreEnabled = !busy
        HearthDialog(
            title = "确认覆盖恢复备份？",
            onDismissRequest = { if (restoreEnabled) viewModel.dismissPendingBackupRestore() },
            confirmLabel = if (busy) "恢复中…" else "继续恢复",
            dismissLabel = "取消",
            confirmVariant = HearthButtonVariant.Danger,
            confirmEnabled = restoreEnabled,
            onConfirm = viewModel::confirmBackupRestore
        ) {
            Column(verticalArrangement = Arrangement.spacedBy(5.dp)) {
                Text(
                    text = "备份时间：${formatBackupTime(preview.exportedAtMs)}",
                    fontSize = 13.5.sp,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "计划 ${preview.planCount} 个 · 时间槽 ${preview.slotCount} 个 · 角色 ${preview.roleCount} 个 · 账本 ${preview.playLogCount} 条",
                    fontSize = 12.5.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "音频目录 ${preview.folderCount} 个 · 曲目 ${preview.trackCount} 首",
                    fontSize = 12.5.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                Text(
                    text = "覆盖后不可撤销。",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.error,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }
    }
}

/**
 * 系统设置 → 权限与保活体检（L2，1:1 对齐 hearth-app-flagship.html）。
 */
@Composable
internal fun KeepAliveSection(
    status: KeepAliveStatus,
    context: Context,
    viewModel: MainViewModel,
    onOpenDiagnostics: () -> Unit,
    onShowInfo: (String, String) -> Unit
) {
    val checklistBody = "① 电池管理中允许完全后台行为与自启动；\n② 多任务卡片下拉加锁；\n③ 开启系统勿扰避免通知打断。"

    val permissionItems = remember(status) {
        PermissionChecklistPolicy.evaluate(status.toPermissionSnapshot())
    }
    val onPermissionAction = rememberPermissionChecklistActionHandler(viewModel)

    PermissionChecklistCard(
        items = permissionItems,
        onAction = onPermissionAction,
        onRefresh = { viewModel.refreshKeepAliveStatus() }
    )

    SettingsGroupLabel("后台维护")
    SettingsGroupCard {
        SettingsListRow(
            title = "自启动与后台",
            desc = "开机自启并在多任务锁定应用",
            onClick = { KeepAliveHelper.openRealmeAutoStartAndBattery(context) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "系统勿扰模式",
            desc = "播放时减少来电与通知打断",
            onClick = { KeepAliveHelper.openDoNotDisturbSettings(context) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "机型设置指南",
            desc = "ColorOS / OriginOS / 澎湃OS 等保活三步",
            onClick = { onShowInfo("机型保活必做三步", checklistBody) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "脱敏诊断报告",
            desc = "排错反馈专用，不含密码与曲名",
            onClick = onOpenDiagnostics
        )
    }
}

/**
 * 系统设置 → 权限与保活体检 → 脱敏诊断报告（L3，1:1 对齐 Demo：柔绿脱敏条 + 2 行摘要卡 + 双 44dp 按钮）。
 */
@Composable
internal fun KeepAliveDiagnosticsSubPage(
    context: Context,
    viewModel: MainViewModel
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()

    SettingsCalmNote(
        text = "已自动脱敏：不含网盘 Cookie、MQTT 密码、PIN、密钥、Wi-Fi 名称与真实音频文件名。"
    )

    SettingsGroupCard {
        SettingsListRow(
            title = "权限与唤醒摘要",
            desc = "系统版本、机型与 4 项保活体检状态",
            showChevron = false
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "远控与网盘摘要",
            desc = "EMQX 连通、OpenList 5244 与最近异常",
            showChevron = false
        )
    }

    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HearthPillButton(
            text = "复制报告",
            icon = HearthIcons.Copy,
            onClick = {
                scope.launch {
                    val report = runCatching { viewModel.buildSanitizedDiagnosticsReport() }
                        .getOrElse {
                            viewModel.showToast("生成诊断报告失败")
                            return@launch
                        }
                    clipboard.setText(AnnotatedString(report))
                    viewModel.showToast("已复制脱敏诊断报告")
                }
            },
            variant = HearthButtonVariant.Secondary,
            height = 44.dp,
            fontSize = 14f,
            modifier = Modifier.weight(1f)
        )
        HearthPillButton(
            text = "分享文件",
            icon = HearthIcons.Share,
            onClick = {
                scope.launch {
                    runCatching {
                        val file = viewModel.exportSanitizedDiagnosticsFile()
                        val uri = FileProvider.getUriForFile(
                            context,
                            "${context.packageName}.fileprovider",
                            file
                        )
                        val sendIntent = Intent(Intent.ACTION_SEND).apply {
                            type = "text/plain"
                            putExtra(Intent.EXTRA_STREAM, uri)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                        }
                        context.startActivity(Intent.createChooser(sendIntent, "分享诊断报告"))
                    }.onFailure { err ->
                        viewModel.showToast("分享诊断报告失败：${err.message ?: "未知错误"}")
                    }
                }
            },
            variant = HearthButtonVariant.Primary,
            height = 44.dp,
            fontSize = 14f,
            modifier = Modifier.weight(1f)
        )
    }
}
