package com.xunting

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.core.content.ContextCompat
import com.xunting.media.XuntingPlaybackService
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.PlayCircle
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xunting.media.HardwareKeyHandler
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.ui.CloudLoginWebViewDialog
import com.xunting.ui.HomeScreen
import com.xunting.ui.LibraryScreen
import com.xunting.ui.MainViewModel
import com.xunting.ui.PermissionWizardDialog
import com.xunting.ui.ScheduleScreen
import com.xunting.ui.ScheduleSelectionBarState
import com.xunting.ui.SettingsScreen
import com.xunting.ui.rememberPermissionChecklistActionHandler
import com.xunting.ui.toPermissionSnapshot
import com.xunting.ui.theme.XuntingTheme

class MainActivity : ComponentActivity() {

    private val viewModel: MainViewModel by viewModels()

    // 前台音量键长按盲操：长按音量键 >= 600ms 触发回退 8 秒复读
    private val hardwareKeyHandler by lazy {
        HardwareKeyHandler(onRewindRepeat8s = { viewModel.rewind8s() })
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // 启动时自动拉起常驻前台守护服务，确保通知栏常驻状态与后台保活
        runCatching {
            val daemonIntent = Intent(this, XuntingPlaybackService::class.java).apply {
                action = XuntingPlaybackService.ACTION_START_DAEMON
            }
            ContextCompat.startForegroundService(this, daemonIntent)
        }
        setContent {
            XuntingTheme {
                XuntingMainApp(viewModel = viewModel)
            }
        }
    }

    override fun onResume() {
        super.onResume()
        viewModel.onAppForegrounded()
    }

    override fun dispatchKeyEvent(event: KeyEvent): Boolean {
        if (hardwareKeyHandler.handleActivityVolumeKey(event)) {
            return true
        }
        return super.dispatchKeyEvent(event)
    }
}

@Composable
private fun XuntingMainApp(viewModel: MainViewModel) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    // 二级设置页时再次点击「系统设置」Tab，回到分组入口
    var settingsResetSignal by rememberSaveable { mutableIntStateOf(0) }
    // 排课页批量选择态：非空时底部主导航临时替换为「复制到其他模式 / 删除」操作栏
    var scheduleSelectionBar by remember { mutableStateOf<ScheduleSelectionBarState?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }
    val toastMsg by viewModel.toastMessage.collectAsState()
    val pendingRestore by viewModel.pendingRestoreDialog.collectAsState()
    val restoreBusy by viewModel.restoreBusy.collectAsState()
    val pendingCloudLogin by viewModel.pendingCloudLoginProvider.collectAsState()
    val permissionWizardVisible by viewModel.permissionWizardVisible.collectAsState()
    val keepAlive by viewModel.keepAliveStatus.collectAsState()
    val permissionItems = remember(keepAlive) {
        PermissionChecklistPolicy.evaluate(keepAlive.toPermissionSnapshot())
    }
    val onPermissionAction = rememberPermissionChecklistActionHandler(viewModel)

    LaunchedEffect(toastMsg) {
        val msg = toastMsg
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearToast()
        }
    }

    // 一级 Tab 返回键：非播控首页先回首页；设置二级页的 BackHandler 在子页面中后注册，优先处理
    BackHandler(enabled = selectedTab != 0) { selectedTab = 0 }
    // 离开排课 Tab 时确保选择操作栏状态不残留
    LaunchedEffect(selectedTab) {
        if (selectedTab != 1) scheduleSelectionBar = null
    }

    Scaffold(
        modifier = Modifier.imePadding(),
        snackbarHost = { SnackbarHost(snackbarHostState) },
        bottomBar = {
            val selectionBar = scheduleSelectionBar
            if (selectionBar != null) {
                ScheduleSelectionBottomBar(selectionBar)
            } else {
                NavigationBar {
                    NavigationBarItem(
                        selected = selectedTab == 0,
                        onClick = { selectedTab = 0 },
                        icon = { Icon(Icons.Default.PlayCircle, contentDescription = "播控") },
                        label = { Text("播控首页") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 1,
                        onClick = { selectedTab = 1 },
                        icon = { Icon(Icons.Default.DateRange, contentDescription = "播放计划") },
                        label = { Text("播放计划") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 2,
                        onClick = { selectedTab = 2 },
                        icon = { Icon(Icons.Default.Folder, contentDescription = "资源库") },
                        label = { Text("资源库") }
                    )
                    NavigationBarItem(
                        selected = selectedTab == 3,
                        onClick = {
                            if (selectedTab == 3) settingsResetSignal++
                            selectedTab = 3
                        },
                        icon = { Icon(Icons.Default.Settings, contentDescription = "系统设置") },
                        label = { Text("系统设置") }
                    )
                }
            }
        }
    ) { innerPadding ->
        Box(modifier = Modifier.padding(innerPadding)) {
            when (selectedTab) {
                0 -> HomeScreen(
                    viewModel,
                    onOpenSchedules = { selectedTab = 1 },
                    onNavigateToSettings = { selectedTab = 3 }
                )
                1 -> ScheduleScreen(
                    viewModel = viewModel,
                    onSelectionBarChange = { scheduleSelectionBar = it }
                )
                2 -> LibraryScreen(viewModel)
                else -> SettingsScreen(
                    viewModel = viewModel,
                    resetToRootSignal = settingsResetSignal
                )
            }
        }
    }

    pendingCloudLogin?.let { provider ->
        CloudLoginWebViewDialog(
            provider = provider,
            onDismiss = { viewModel.dismissCloudLogin() },
            onCredentialCaptured = { viewModel.onCloudCredentialCaptured(provider, it) }
        )
    }

    // 首次全新安装且关键权限缺失时的轻量权限向导：可一键跳过，不强锁阻塞（外置备份恢复弹窗优先）
    if (permissionWizardVisible && pendingRestore == null) {
        PermissionWizardDialog(
            items = permissionItems,
            onAction = onPermissionAction,
            onRefresh = { viewModel.refreshKeepAliveStatus() },
            onDismiss = { viewModel.dismissPermissionWizard() }
        )
    }

    pendingRestore?.let { summary ->
        val timeText = remember(summary.exportedAtMs) {
            runCatching {
                val dt = java.time.Instant.ofEpochMilli(summary.exportedAtMs)
                    .atZone(java.time.ZoneId.systemDefault())
                java.time.format.DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm").format(dt)
            }.getOrDefault("")
        }
        AlertDialog(
            onDismissRequest = { if (!restoreBusy) viewModel.dismissPendingRestore() },
            title = { Text("发现外置进度备份") },
            text = {
                Text(
                    buildString {
                        append("检测到共享目录中的自动备份")
                        if (timeText.isNotBlank()) append("（$timeText）")
                        append("：\n")
                        append("• 播放计划：${summary.planCount} 个，时间槽：${summary.slotCount} 个\n")
                        append("• 曲目/目录进度：${summary.progressFolderCount} 个目录，${summary.progressTrackCount} 首曲目\n")
                        append("• 熏听账本：${summary.playLogCount} 条（今日 ${summary.todayMinutes} 分钟）\n\n")
                        append("是否立即按路径与文件名还原全部进度、计划与账本？")
                    }
                )
            },
            confirmButton = {
                Button(
                    onClick = { viewModel.confirmRestoreFromAutoBackup() },
                    enabled = !restoreBusy
                ) {
                    Text(if (restoreBusy) "恢复中…" else "立即恢复进度")
                }
            },
            dismissButton = {
                TextButton(
                    onClick = { viewModel.dismissPendingRestore() },
                    enabled = !restoreBusy
                ) {
                    Text("暂不恢复")
                }
            }
        )
    }
}

/** 排课批量选择态底部操作栏：隐藏主导航栏，单行双按钮「复制到其他模式 (N)」「删除 (N)」 */
@Composable
private fun ScheduleSelectionBottomBar(state: ScheduleSelectionBarState) {
    val enabled = state.selectedCount > 0
    Surface(
        modifier = Modifier.fillMaxWidth(),
        tonalElevation = 3.dp,
        shadowElevation = 6.dp
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .navigationBarsPadding()
                .padding(horizontal = 12.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Button(
                onClick = state.onCopyToOther,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp)
            ) {
                Text(
                    text = "复制到其他模式 (${state.selectedCount})",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Button(
                onClick = state.onDelete,
                enabled = enabled,
                modifier = Modifier
                    .weight(1f)
                    .height(44.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 0.dp),
                colors = ButtonDefaults.buttonColors(
                    containerColor = MaterialTheme.colorScheme.error,
                    contentColor = MaterialTheme.colorScheme.onError
                )
            ) {
                Text(
                    text = "删除 (${state.selectedCount})",
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}
