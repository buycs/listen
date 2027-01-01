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
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.xunting.data.db.BackupExportOptions
import com.xunting.data.db.BackupModule
import com.xunting.permissions.PermissionChecklistPolicy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 系统设置 → 数据备份与恢复（2×2 入口：本地备份 / 分享配置 + 本地恢复 / 网络恢复）。
 */
@Composable
internal fun BackupRestoreSection(viewModel: MainViewModel) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    val busy by viewModel.backupBusy.collectAsState()
    val moduleCounts by viewModel.localBackupModuleCounts.collectAsState()
    val pendingRestore by viewModel.pendingBackupRestore.collectAsState()
    val remoteLoading by viewModel.remoteBackupLoading.collectAsState()
    val remoteError by viewModel.remoteBackupError.collectAsState()

    var showLocalBackupSheet by remember { mutableStateOf(false) }
    var showShareConfigSheet by remember { mutableStateOf(false) }
    var showRemoteUrlSheet by remember { mutableStateOf(false) }
    var pendingLocalExportOptions by remember { mutableStateOf<BackupExportOptions?>(null) }

    val saveBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.CreateDocument(BackupTransferPolicy.CREATE_DOCUMENT_MIME_TYPE)
    ) { uri ->
        val options = pendingLocalExportOptions
        pendingLocalExportOptions = null
        if (uri != null) {
            if (options != null) {
                viewModel.saveModularBackupTo(uri, options)
            } else {
                viewModel.saveBackupTo(uri)
            }
        }
    }
    val pickBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.parseBackupFrom(uri)
    }

    SettingsGroupLabel("备份与分享")
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Download,
            iconTone = SettingsBadgeTone.Accent,
            title = "本地备份",
            desc = "保存数据到手机，默认不含密码",
            enabled = !busy,
            onClick = {
                viewModel.refreshLocalBackupModuleCounts()
                showLocalBackupSheet = true
            }
        )
        SettingsDivider(start = 58.dp)
        SettingsListRow(
            icon = HearthIcons.Share,
            iconTone = SettingsBadgeTone.Neutral,
            title = "分享配置",
            desc = "自动隐去密码，放心分享给好友",
            enabled = !busy,
            onClick = {
                viewModel.refreshLocalBackupModuleCounts()
                showShareConfigSheet = true
            }
        )
    }

    SettingsGroupLabel("恢复配置")
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Restore,
            iconTone = SettingsBadgeTone.Amber,
            title = "本地恢复",
            desc = "从手机文件导入，可追加或覆盖",
            enabled = !busy,
            onClick = { pickBackupLauncher.launch(arrayOf("*/*")) }
        )
        SettingsDivider(start = 58.dp)
        SettingsListRow(
            icon = HearthIcons.Cloud,
            iconTone = SettingsBadgeTone.Accent,
            title = "网络恢复",
            desc = "填配置链接导入，可追加或覆盖",
            enabled = !busy,
            onClick = {
                viewModel.clearRemoteBackupError()
                showRemoteUrlSheet = true
            }
        )
    }

    if (busy) {
        HearthNoticeBanner(
            text = "正在处理备份，请稍候…",
            tone = HearthChipTone.AccentSoft,
            icon = HearthIcons.Refresh
        )
    }

    SettingsCalmNote(
        text = "恢复前均可先预览并自选内容，默认保留本机网盘与远控密码。"
    )

    if (showLocalBackupSheet) {
        LocalBackupSheet(
            counts = moduleCounts,
            busy = busy,
            onDismiss = { showLocalBackupSheet = false },
            onSave = { options ->
                showLocalBackupSheet = false
                pendingLocalExportOptions = options
                saveBackupLauncher.launch(viewModel.defaultBackupFileName())
            }
        )
    }

    if (showShareConfigSheet) {
        ShareConfigSheet(
            counts = moduleCounts,
            busy = busy,
            onDismiss = { showShareConfigSheet = false },
            onShare = { options ->
                showShareConfigSheet = false
                val safeOptions = BackupExportOptions.forShare(options.modules)
                scope.launch {
                    val file = runCatching { viewModel.exportShareBackupFileToCache(safeOptions) }
                        .getOrElse {
                            viewModel.showToast("分享配置失败，请稍后重试")
                            return@launch
                        }
                    withContext(Dispatchers.Main.immediate) {
                        val activity = context.findForegroundActivity()
                        if (!BackupShareIntentFactory.isUsableForegroundActivity(activity)) {
                            viewModel.showToast("分享配置失败：请返回设置页重试")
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
                        }.onFailure {
                            viewModel.showToast("分享配置失败，请稍后重试")
                        }
                    }
                }
            }
        )
    }

    if (showRemoteUrlSheet) {
        RemoteBackupUrlSheet(
            loading = remoteLoading,
            errorMessage = remoteError,
            onClearError = viewModel::clearRemoteBackupError,
            onDismiss = {
                showRemoteUrlSheet = false
                viewModel.clearRemoteBackupError()
            },
            onFetch = { url ->
                viewModel.fetchRemoteBackupFrom(url) {
                    showRemoteUrlSheet = false
                }
            }
        )
    }

    pendingRestore?.let { preview ->
        BackupRestorePreviewSheet(
            preview = preview,
            busy = busy,
            onDismiss = viewModel::dismissPendingBackupRestore,
            onConfirm = viewModel::confirmModularBackupRestore
        )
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
            title = "安全诊断报告",
            desc = "排错反馈专用，不含密码与音频名",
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
        text = "已自动隐藏隐私信息：不含网盘 Cookie、远控密码、PIN、密钥、Wi-Fi 名称与真实音频文件名。"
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
                    viewModel.showToast("已复制安全诊断报告")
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
