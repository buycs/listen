package com.xunting

import android.content.Intent
import android.os.Bundle
import android.view.KeyEvent
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.activity.viewModels
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Snackbar
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.xunting.media.HardwareKeyHandler
import com.xunting.media.XuntingPlaybackService
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.ui.CloudLoginWebViewDialog
import com.xunting.ui.HearthButtonVariant
import com.xunting.ui.HearthDialog
import com.xunting.ui.HearthFloatingBottomNav
import com.xunting.ui.HomeScreen
import com.xunting.ui.LedgerScreen
import com.xunting.ui.LibraryScreen
import com.xunting.ui.MainViewModel
import com.xunting.ui.PermissionWizardDialog
import com.xunting.ui.ScheduleScreen
import com.xunting.ui.SettingsScreen
import com.xunting.ui.rememberPermissionChecklistActionHandler
import com.xunting.ui.theme.HearthThemeStore
import com.xunting.ui.theme.XuntingTheme
import com.xunting.ui.toPermissionSnapshot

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
        val initialDark = HearthThemeStore.readDarkMode(this)
        setContent {
            var isDarkTheme by remember { mutableStateOf(initialDark) }
            XuntingTheme(darkTheme = isDarkTheme) {
                val view = LocalView.current
                val bgArgb = MaterialTheme.colorScheme.background.toArgb()
                SideEffect {
                    val controller = WindowCompat.getInsetsController(window, view)
                    @Suppress("DEPRECATION")
                    window.statusBarColor = bgArgb
                    @Suppress("DEPRECATION")
                    window.navigationBarColor = bgArgb
                    controller.isAppearanceLightStatusBars = !isDarkTheme
                    controller.isAppearanceLightNavigationBars = !isDarkTheme
                }
                XuntingMainApp(
                    viewModel = viewModel,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = {
                        val next = !isDarkTheme
                        isDarkTheme = next
                        HearthThemeStore.writeDarkMode(this, next)
                    }
                )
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
private fun XuntingMainApp(
    viewModel: MainViewModel,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit
) {
    var selectedTab by rememberSaveable { mutableIntStateOf(0) }
    var scheduleSelectionActive by remember { mutableStateOf(false) }
    var settingsSubPageActive by remember { mutableStateOf(false) }
    var ledgerOpen by rememberSaveable { mutableStateOf(false) }
    var ledgerInitialRoleId by rememberSaveable { mutableStateOf<String?>(null) }
    var openAudioRouteSignal by rememberSaveable { mutableIntStateOf(0) }
    var openRemoteRouteSignal by rememberSaveable { mutableIntStateOf(0) }
    var openStorageRouteSignal by rememberSaveable { mutableIntStateOf(0) }
    // 二级设置页时再次点击「设置」Tab，回到分组入口
    var settingsResetSignal by rememberSaveable { mutableIntStateOf(0) }
    val openLedger: (String?) -> Unit = { roleId ->
        ledgerInitialRoleId = roleId
        ledgerOpen = true
    }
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

    // 一级 Tab 返回键：非播控首页先回首页；设置二级页与计划选择态的 BackHandler 在子页面中后注册，优先处理
    BackHandler(enabled = selectedTab != 0) { selectedTab = 0 }
    LaunchedEffect(selectedTab) {
        if (selectedTab != 1) scheduleSelectionActive = false
        if (selectedTab != 3) settingsSubPageActive = false
    }

    val colors = MaterialTheme.colorScheme
    val showBottomNav = !ledgerOpen &&
        !(selectedTab == 1 && scheduleSelectionActive) &&
        !(selectedTab == 3 && settingsSubPageActive)

    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
            .imePadding()
    ) {
        // 4 个 Tab 均由各自固定不透明 HearthTopBar 承接 statusBarsPadding() 与正文底部安全区
        Box(modifier = Modifier.fillMaxSize()) {
            when (selectedTab) {
                0 -> HomeScreen(
                    viewModel = viewModel,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    onOpenSchedules = { selectedTab = 1 },
                    onOpenLibrary = { selectedTab = 2 },
                    onNavigateToSettings = { selectedTab = 3 },
                    onNavigateToAudioSettings = {
                        openAudioRouteSignal++
                        selectedTab = 3
                    },
                    onNavigateToRemoteSettings = {
                        openRemoteRouteSignal++
                        selectedTab = 3
                    },
                    onOpenLedger = { openLedger(null) },
                    onOpenRoleLedger = { role -> openLedger(role.id) }
                )
                1 -> ScheduleScreen(
                    viewModel = viewModel,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    onSelectionModeChange = { scheduleSelectionActive = it }
                )
                2 -> LibraryScreen(
                    viewModel = viewModel,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    onNavigateToCloudSettings = {
                        openStorageRouteSignal++
                        selectedTab = 3
                    }
                )
                else -> SettingsScreen(
                    viewModel = viewModel,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = onToggleTheme,
                    resetToRootSignal = settingsResetSignal,
                    openAudioRouteSignal = openAudioRouteSignal,
                    onConsumeAudioRoute = { openAudioRouteSignal = 0 },
                    openRemoteRouteSignal = openRemoteRouteSignal,
                    onConsumeRemoteRoute = { openRemoteRouteSignal = 0 },
                    openStorageRouteSignal = openStorageRouteSignal,
                    onConsumeStorageRoute = { openStorageRouteSignal = 0 },
                    onSubPageChange = { settingsSubPageActive = it },
                    onOpenLedger = { openLedger(null) }
                )
            }
        }

        // 悬浮 4-Tab 底部导航栏（计划批量选择态、设置二级页、独立熏听账本页自动隐藏）
        if (showBottomNav) {
            HearthFloatingBottomNav(
                selectedIndex = selectedTab,
                onSelect = { index ->
                    if (index == 3 && selectedTab == 3) settingsResetSignal++
                    selectedTab = index
                },
                modifier = Modifier.align(Alignment.BottomCenter)
            )
        }

        // 独立全屏「熏听账本」二级页（覆盖在顶层，按返回键精准回到来源 Tab）
        if (ledgerOpen) {
            LedgerScreen(
                viewModel = viewModel,
                initialRoleId = ledgerInitialRoleId,
                isDarkTheme = isDarkTheme,
                onToggleTheme = onToggleTheme,
                onBack = { ledgerOpen = false }
            )
        }

        SnackbarHost(
            hostState = snackbarHostState,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(bottom = if (showBottomNav) 86.dp else 20.dp, start = 16.dp, end = 16.dp)
        ) { data ->
            Snackbar(
                snackbarData = data,
                containerColor = colors.inverseSurface,
                contentColor = colors.inverseOnSurface,
                shape = RoundedCornerShape(14.dp)
            )
        }
    }

    pendingCloudLogin?.let { provider ->
        CloudLoginWebViewDialog(
            provider = provider,
            onDismiss = { viewModel.dismissCloudLogin() },
            onCredentialCaptured = { viewModel.onCloudCredentialCaptured(provider, it) },
            onQuarkMountRequested = { cookie, onResult -> viewModel.mountQuarkFromLogin(cookie, onResult) }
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
        HearthDialog(
            title = "发现外置进度备份",
            onDismissRequest = { if (!restoreBusy) viewModel.dismissPendingRestore() },
            confirmLabel = if (restoreBusy) "恢复中…" else "立即恢复进度",
            dismissLabel = "暂不恢复",
            confirmVariant = HearthButtonVariant.Primary,
            confirmEnabled = !restoreBusy,
            onConfirm = { viewModel.confirmRestoreFromAutoBackup() }
        ) {
            Text(
                text = buildString {
                    append("检测到共享目录中的自动备份")
                    if (timeText.isNotBlank()) append("（$timeText）")
                    append("：\n")
                    append("• 播放计划：${summary.planCount} 个，时间槽：${summary.slotCount} 个\n")
                    append("• 曲目/目录进度：${summary.progressFolderCount} 个目录，${summary.progressTrackCount} 首曲目\n")
                    append("• 熏听账本：${summary.playLogCount} 条（今日 ${summary.todayMinutes} 分钟）\n\n")
                    append("是否立即按路径与文件名还原全部进度、计划与账本？")
                },
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = colors.onSurfaceVariant
            )
        }
    }
}
