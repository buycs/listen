package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.key
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.AppBrandConfig
import com.xunting.BuildConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.remote.ConnectionNodeLabels
import com.xunting.remote.LocalWebState
import com.xunting.remote.MqttBridgeState
import com.xunting.sync.CacheStatsSnapshot
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessState
import com.xunting.sync.OpenListStorageItem
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import java.util.Locale

private enum class SettingsRoute(
    val title: String,
    val parent: SettingsRoute? = null
) {
    // 二级主设置页（命名 100% 对齐 hearth-app-flagship.html）
    PLAYBACK("播放设置"),
    FAMILY_SCHEDULE("多孩与排课"),
    REMOTE("远程控制"),
    STORAGE("网盘与缓存"),
    BACKUP("数据备份与恢复"),
    KEEP_ALIVE("权限与保活体检"),
    ABOUT("关于"),

    // 三级进阶子页（Level 3）
    PLAYBACK_BLUETOOTH("居家蓝牙联动", parent = PLAYBACK),
    REMOTE_ADVANCED("远程高级设置", parent = REMOTE),
    STORAGE_OPENLIST("OpenList 与 WebDAV", parent = STORAGE),
    KEEP_ALIVE_DIAGNOSTICS("脱敏诊断报告", parent = KEEP_ALIVE)
}

/**
 * Tab 4 · 系统设置（1:1 对齐 hearth-app-flagship.html 三级架构）：
 * - 总览：无框 .set-hero（「一切正常」/「N 项需要处理」）+ 3 列 .hw-strip + 熏听账本入口 + 3 大分组 7 入口；
 * - L2/L3 均隐藏底部悬浮 4-Tab 栏，系统与顶栏返回键严格逐级回退。
 */
@Composable
fun SettingsScreen(
    viewModel: MainViewModel,
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    resetToRootSignal: Int = 0,
    openAudioRouteSignal: Int = 0,
    onConsumeAudioRoute: () -> Unit = {},
    onSubPageChange: (Boolean) -> Unit = {},
    onOpenLedger: () -> Unit = {}
) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val keepAlive by viewModel.keepAliveStatus.collectAsState()
    val deviceHealth by viewModel.deviceHealthUi.collectAsState()
    val todayListenSec by viewModel.todayListenSeconds.collectAsState()
    val mqttState by viewModel.mqttState.collectAsState()
    val localWebState by viewModel.localWebState.collectAsState()
    val openListState by viewModel.openListState.collectAsState()
    val cloudMounts by viewModel.cloudStorageMounts.collectAsState()
    val cloudMountBusy by viewModel.cloudMountBusy.collectAsState()
    val cacheStats by viewModel.cacheStats.collectAsState()
    val cacheEvicting by viewModel.cacheEvicting.collectAsState()

    var currentRoute by rememberSaveable { mutableStateOf<SettingsRoute?>(null) }
    var showQrCode by remember { mutableStateOf(false) }
    var infoDialogTitle by remember { mutableStateOf<String?>(null) }
    var infoDialogBody by remember { mutableStateOf("") }
    val showInfo: (String, String) -> Unit = { title, body ->
        infoDialogTitle = title
        infoDialogBody = body
    }
    val navigateBack: () -> Unit = { currentRoute = currentRoute?.parent }

    LaunchedEffect(Unit) {
        viewModel.refreshKeepAliveStatus()
        viewModel.refreshDeviceHealth()
        viewModel.refreshCacheStats()
    }
    LaunchedEffect(resetToRootSignal) {
        if (resetToRootSignal > 0) currentRoute = null
    }
    LaunchedEffect(openAudioRouteSignal) {
        if (openAudioRouteSignal > 0) {
            currentRoute = SettingsRoute.PLAYBACK
            onConsumeAudioRoute()
        }
    }
    LaunchedEffect(currentRoute) {
        onSubPageChange(currentRoute != null)
    }
    DisposableEffect(Unit) {
        onDispose { onSubPageChange(false) }
    }
    BackHandler(enabled = currentRoute != null) { navigateBack() }

    var tlsUrl by remember(settings.mqttTlsUrl) { mutableStateOf(settings.mqttTlsUrl) }
    var wssUrl by remember(settings.mqttWssUrl) { mutableStateOf(settings.mqttWssUrl) }
    var mqttUser by remember(settings.mqttUsername) { mutableStateOf(settings.mqttUsername) }
    var mqttPass by remember(settings.mqttPassword) { mutableStateOf(settings.mqttPassword) }
    var pinCode by remember(settings.pin) { mutableStateOf(settings.pin) }
    var publicWebUrl by remember(settings.publicWebBaseUrl) { mutableStateOf(settings.publicWebBaseUrl) }

    val colors = MaterialTheme.colorScheme
    val route = currentRoute

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        HearthTopBar(
            title = route?.title ?: "系统设置",
            onBack = if (route != null) navigateBack else null,
            isDarkTheme = isDarkTheme,
            onToggleTheme = if (route == null) onToggleTheme else null,
            containerColor = colors.background,
            includeStatusBarsPadding = true
        )

        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
        ) {
            if (route == null) {
                SettingsOverviewPage(
                    settings = settings,
                    keepAlive = keepAlive,
                    deviceHealth = deviceHealth,
                    todayListenSec = todayListenSec,
                    mqttState = mqttState,
                    openListState = openListState,
                    cloudMounts = cloudMounts,
                    cacheStats = cacheStats,
                    onRefreshHealth = {
                        viewModel.refreshDeviceHealth()
                        viewModel.refreshKeepAliveStatus()
                        viewModel.showToast("已刷新本机状态")
                    },
                    onOpenLedger = onOpenLedger,
                    onOpen = { currentRoute = it }
                )
            } else {
                key(route) {
                    Column(
                        modifier = Modifier
                            .fillMaxSize()
                            .verticalScroll(rememberScrollState())
                            .navigationBarsPadding()
                            .padding(horizontal = XuntingDimens.PageHorizontal)
                            .padding(top = 8.dp, bottom = 28.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)
                    ) {
                        SettingsRouteBody(
                            route = route,
                            settings = settings,
                            keepAlive = keepAlive,
                            mqttState = mqttState,
                            localWebState = localWebState,
                            openListState = openListState,
                            cloudMounts = cloudMounts,
                            cloudMountBusy = cloudMountBusy,
                            cacheStats = cacheStats,
                            cacheEvicting = cacheEvicting,
                            showQrCode = showQrCode,
                            onToggleQrCode = { showQrCode = !showQrCode },
                            publicWebUrl = publicWebUrl,
                            onPublicWebUrlChange = { publicWebUrl = it },
                            tlsUrl = tlsUrl,
                            onTlsUrlChange = { tlsUrl = it },
                            wssUrl = wssUrl,
                            onWssUrlChange = { wssUrl = it },
                            mqttUser = mqttUser,
                            onMqttUserChange = { mqttUser = it },
                            mqttPass = mqttPass,
                            onMqttPassChange = { mqttPass = it },
                            pinCode = pinCode,
                            onPinCodeChange = { pinCode = it },
                            viewModel = viewModel,
                            context = context,
                            onNavigate = { currentRoute = it },
                            onShowInfo = showInfo
                        )
                    }
                }
            }
        }
    }

    infoDialogTitle?.let { title ->
        HearthDialog(
            title = title,
            onDismissRequest = { infoDialogTitle = null },
            confirmLabel = "知道了",
            dismissLabel = null,
            confirmVariant = HearthButtonVariant.Primary,
            onConfirm = { infoDialogTitle = null }
        ) {
            Text(
                text = infoDialogBody,
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = colors.onSurfaceVariant
            )
        }
    }
}

@Composable
private fun SettingsRouteBody(
    route: SettingsRoute,
    settings: AppSettings,
    keepAlive: KeepAliveStatus,
    mqttState: MqttBridgeState,
    localWebState: LocalWebState,
    openListState: OpenListProcessState,
    cloudMounts: List<OpenListStorageItem>,
    cloudMountBusy: Boolean,
    cacheStats: CacheStatsSnapshot,
    cacheEvicting: Boolean,
    showQrCode: Boolean,
    onToggleQrCode: () -> Unit,
    publicWebUrl: String,
    onPublicWebUrlChange: (String) -> Unit,
    tlsUrl: String,
    onTlsUrlChange: (String) -> Unit,
    wssUrl: String,
    onWssUrlChange: (String) -> Unit,
    mqttUser: String,
    onMqttUserChange: (String) -> Unit,
    mqttPass: String,
    onMqttPassChange: (String) -> Unit,
    pinCode: String,
    onPinCodeChange: (String) -> Unit,
    viewModel: MainViewModel,
    context: android.content.Context,
    onNavigate: (SettingsRoute) -> Unit,
    onShowInfo: (String, String) -> Unit
) {
    when (route) {
        SettingsRoute.PLAYBACK -> PlaybackSecuritySection(
            settings = settings,
            viewModel = viewModel,
            onOpenBluetoothAdvanced = { onNavigate(SettingsRoute.PLAYBACK_BLUETOOTH) },
            onShowInfo = onShowInfo
        )
        SettingsRoute.PLAYBACK_BLUETOOTH -> PlaybackBluetoothSubPage(
            settings = settings,
            viewModel = viewModel,
            onShowInfo = onShowInfo
        )
        SettingsRoute.FAMILY_SCHEDULE -> FamilyScheduleSection(settings, viewModel)
        SettingsRoute.REMOTE -> RemoteSection(
            settings = settings,
            mqttState = mqttState,
            localWebState = localWebState,
            showQrCode = showQrCode,
            onToggleQrCode = onToggleQrCode,
            onOpenAdvanced = { onNavigate(SettingsRoute.REMOTE_ADVANCED) },
            viewModel = viewModel
        )
        SettingsRoute.REMOTE_ADVANCED -> RemoteAdvancedSubPage(
            settings = settings,
            mqttState = mqttState,
            publicWebUrl = publicWebUrl,
            onPublicWebUrlChange = onPublicWebUrlChange,
            tlsUrl = tlsUrl,
            onTlsUrlChange = onTlsUrlChange,
            wssUrl = wssUrl,
            onWssUrlChange = onWssUrlChange,
            mqttUser = mqttUser,
            onMqttUserChange = onMqttUserChange,
            mqttPass = mqttPass,
            onMqttPassChange = onMqttPassChange,
            pinCode = pinCode,
            onPinCodeChange = onPinCodeChange,
            viewModel = viewModel,
            onShowInfo = onShowInfo
        )
        SettingsRoute.STORAGE -> StorageSection(
            settings = settings,
            openListState = openListState,
            cloudMounts = cloudMounts,
            cloudMountBusy = cloudMountBusy,
            cacheStats = cacheStats,
            cacheEvicting = cacheEvicting,
            onOpenOpenListAdvanced = { onNavigate(SettingsRoute.STORAGE_OPENLIST) },
            viewModel = viewModel,
            onShowInfo = onShowInfo
        )
        SettingsRoute.STORAGE_OPENLIST -> StorageOpenListSubPage(
            settings = settings,
            openListState = openListState,
            viewModel = viewModel
        )
        SettingsRoute.BACKUP -> BackupRestoreSection(viewModel)
        SettingsRoute.KEEP_ALIVE -> KeepAliveSection(
            status = keepAlive,
            context = context,
            viewModel = viewModel,
            onOpenDiagnostics = { onNavigate(SettingsRoute.KEEP_ALIVE_DIAGNOSTICS) },
            onShowInfo = onShowInfo
        )
        SettingsRoute.KEEP_ALIVE_DIAGNOSTICS -> KeepAliveDiagnosticsSubPage(
            context = context,
            viewModel = viewModel
        )
        SettingsRoute.ABOUT -> AboutSection(viewModel)
    }
}

@Composable
private fun SettingsOverviewPage(
    settings: AppSettings,
    keepAlive: KeepAliveStatus,
    deviceHealth: DeviceHealthUiState,
    todayListenSec: Int,
    mqttState: MqttBridgeState,
    openListState: OpenListProcessState,
    cloudMounts: List<OpenListStorageItem>,
    cacheStats: CacheStatsSnapshot,
    onRefreshHealth: () -> Unit,
    onOpenLedger: () -> Unit,
    onOpen: (SettingsRoute) -> Unit
) {
    val permissionItems = remember(keepAlive) {
        PermissionChecklistPolicy.evaluate(keepAlive.toPermissionSnapshot())
    }
    val missingPermissions = PermissionChecklistPolicy.missingRequiredCount(permissionItems)
    val passedPermissions = permissionItems.count { it.passed }

    val playbackSubtitle = "耳机上限 ${settings.headsetMaxVolPercent}% · 续播 ${settings.softStopMaxOvertimeMin} 分 · 蓝牙联动"
    val roleSubtitle = if (settings.isMultiRoleEnabled) {
        "${settings.childRoles.size} 个角色 · 自定义「${settings.customModeName}」"
    } else {
        "单孩模式 · 自定义「${settings.customModeName}」"
    }
    val remoteSubtitle = if (!settings.remoteEnabled) {
        "已关闭公网远控 · 局域网 8080"
    } else {
        val nodeLabel = ConnectionNodeLabels.forAppState(
            mqttMode = settings.mqttMode,
            activeNodeId = mqttState.activeNodeId,
            remoteEnabled = settings.remoteEnabled
        )
        "$nodeLabel · 局域网 8080"
    }
    val cloudSubtitle = buildCloudOverviewSubtitle(cloudMounts, cacheStats, settings.cacheLimitMb)
    val permissionSubtitle = "$passedPermissions/${permissionItems.size} 项通过 · 脱敏诊断报告"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 6.dp, bottom = XuntingDimens.FloatingNavBottomSpace),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        SettingsHeroHeader(
            deviceHealth = deviceHealth,
            openListState = openListState,
            missingPermissions = missingPermissions,
            onRefresh = onRefreshHealth,
            onOpenHealth = { onOpen(SettingsRoute.KEEP_ALIVE) }
        )

        SettingsHardwareStrip(
            deviceHealth = deviceHealth,
            openListState = openListState,
            onOpenHealth = { onOpen(SettingsRoute.KEEP_ALIVE) },
            onOpenStorage = { onOpen(SettingsRoute.STORAGE) }
        )

        LedgerEntryCard(
            todayListenSec = todayListenSec,
            dailyTargetMinutes = settings.dailyTargetMinutes,
            onClick = onOpenLedger
        )

        SettingsGroupLabel("播放与排课")
        SettingsGroupCard {
            SettingsListRow(
                icon = HearthIcons.Headphones,
                iconTone = SettingsBadgeTone.Accent,
                title = SettingsRoute.PLAYBACK.title,
                desc = playbackSubtitle,
                onClick = { onOpen(SettingsRoute.PLAYBACK) }
            )
            SettingsDivider(start = 58.dp)
            SettingsListRow(
                icon = HearthIcons.Calendar,
                iconTone = SettingsBadgeTone.Amber,
                title = SettingsRoute.FAMILY_SCHEDULE.title,
                desc = roleSubtitle,
                onClick = { onOpen(SettingsRoute.FAMILY_SCHEDULE) }
            )
        }

        SettingsGroupLabel("连接与数据")
        SettingsGroupCard {
            SettingsListRow(
                icon = HearthIcons.Wifi,
                iconTone = SettingsBadgeTone.Accent,
                title = SettingsRoute.REMOTE.title,
                desc = remoteSubtitle,
                onClick = { onOpen(SettingsRoute.REMOTE) }
            )
            SettingsDivider(start = 58.dp)
            SettingsListRow(
                icon = HearthIcons.Folder,
                iconTone = SettingsBadgeTone.Accent,
                title = SettingsRoute.STORAGE.title,
                desc = cloudSubtitle,
                onClick = { onOpen(SettingsRoute.STORAGE) }
            )
            SettingsDivider(start = 58.dp)
            SettingsListRow(
                icon = HearthIcons.Download,
                iconTone = SettingsBadgeTone.Neutral,
                title = SettingsRoute.BACKUP.title,
                desc = "导出、分享与恢复",
                onClick = { onOpen(SettingsRoute.BACKUP) }
            )
        }

        SettingsGroupLabel("系统")
        SettingsGroupCard {
            SettingsListRow(
                icon = HearthIcons.CheckCircle,
                iconTone = if (missingPermissions == 0) SettingsBadgeTone.Accent else SettingsBadgeTone.Amber,
                title = SettingsRoute.KEEP_ALIVE.title,
                desc = permissionSubtitle,
                onClick = { onOpen(SettingsRoute.KEEP_ALIVE) }
            )
            SettingsDivider(start = 58.dp)
            SettingsListRow(
                icon = HearthIcons.Info,
                iconTone = SettingsBadgeTone.Neutral,
                title = SettingsRoute.ABOUT.title,
                desc = "v${BuildConfig.VERSION_NAME} · ${AppBrandConfig.APP_LICENSE_NAME}",
                onClick = { onOpen(SettingsRoute.ABOUT) }
            )
        }
    }
}

/** 对齐 Demo .set-hero 无框硬件体检 Hero */
@Composable
private fun SettingsHeroHeader(
    deviceHealth: DeviceHealthUiState,
    openListState: OpenListProcessState,
    missingPermissions: Int,
    onRefresh: () -> Unit,
    onOpenHealth: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    val lowBattery = deviceHealth.batteryPct in 1..15 && !deviceHealth.charging
    val highTemp = deviceHealth.batteryTempC >= 42.0
    val lowStorage = deviceHealth.freeStorageGb > 0.0 && deviceHealth.freeStorageGb < 1.0
    val openListError = openListState.phase == OpenListPhase.ERROR

    val hasDanger = openListError || lowStorage || highTemp
    val hasWarn = lowBattery || missingPermissions > 0
    val statusDotColor = when {
        hasDanger -> colors.error
        hasWarn -> colors.tertiary
        else -> colors.primary
    }
    val headline = when {
        openListError -> "网盘服务异常"
        lowStorage -> "本机存储紧张"
        highTemp -> "本机温度偏高"
        lowBattery -> "本机电量偏低"
        missingPermissions > 0 -> "$missingPermissions 项需要处理"
        else -> "一切正常"
    }
    val subline = when {
        missingPermissions > 0 -> "$missingPermissions 项待处理 · 点击一键处理"
        hasDanger || hasWarn -> "点击查看权限与保活体检详情"
        else -> "权限与后台保活全部就绪 · 点击复检"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                SettingsStatusDot(color = statusDotColor, size = 7.dp)
                Text(
                    text = "${AppBrandConfig.APP_DISPLAY_NAME} · 版本 v${BuildConfig.VERSION_NAME}",
                    fontSize = 12.5.sp,
                    lineHeight = 16.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(CircleShape)
                    .background(colors.surface)
                    .border(1.dp, extended.line, CircleShape)
                    .clickable(onClick = onRefresh),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Refresh,
                    contentDescription = "刷新本机状态",
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(15.dp)
                )
            }
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenHealth)
                .padding(vertical = 4.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = headline,
                fontSize = 32.sp,
                lineHeight = 38.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = (-0.3).sp,
                color = when {
                    hasDanger -> colors.error
                    hasWarn -> colors.tertiary
                    else -> colors.onSurface
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(3.dp)
            ) {
                Text(
                    text = subline,
                    fontSize = 13.sp,
                    lineHeight = 18.sp,
                    color = colors.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Icon(
                    imageVector = HearthIcons.ChevronRight,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(14.dp)
                )
            }
        }
    }
}

/** 对齐 Demo .hw-strip 3 列硬件条 */
@Composable
private fun SettingsHardwareStrip(
    deviceHealth: DeviceHealthUiState,
    openListState: OpenListProcessState,
    onOpenHealth: () -> Unit,
    onOpenStorage: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val lowBattery = deviceHealth.batteryPct in 1..15 && !deviceHealth.charging
    val highTemp = deviceHealth.batteryTempC >= 42.0
    val lowStorage = deviceHealth.freeStorageGb > 0.0 && deviceHealth.freeStorageGb < 1.0

    val batteryValue = buildString {
        if (deviceHealth.batteryPct > 0) append("${deviceHealth.batteryPct}%") else append("--%")
        if (deviceHealth.charging) append(" 充")
        else if (deviceHealth.batteryTempC > 0.0) append(String.format(Locale.US, " · %.0f°C", deviceHealth.batteryTempC))
    }
    val storageValue = if (deviceHealth.freeStorageGb > 0.0) {
        String.format(Locale.US, "%.1f GB", deviceHealth.freeStorageGb)
    } else {
        "-- GB"
    }
    val openListText = when (openListState.phase) {
        OpenListPhase.RUNNING -> "运行中"
        OpenListPhase.STARTING -> "启动中"
        OpenListPhase.ERROR -> "异常"
        OpenListPhase.MISSING_BINARY -> "未内置"
        OpenListPhase.STOPPED -> "未运行"
    }
    val openListColor = when (openListState.phase) {
        OpenListPhase.RUNNING -> colors.primary
        OpenListPhase.STARTING -> colors.tertiary
        OpenListPhase.ERROR -> colors.error
        else -> colors.onSurfaceVariant
    }

    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HardwareStripCard(
            label = if (deviceHealth.charging) "电量 / 充电" else "电量 / 温度",
            value = batteryValue,
            valueColor = if (lowBattery || highTemp) colors.tertiary else colors.onSurface,
            onClick = onOpenHealth,
            modifier = Modifier.weight(1f)
        )
        HardwareStripCard(
            label = "剩余存储",
            value = storageValue,
            valueColor = if (lowStorage) colors.error else colors.onSurface,
            onClick = onOpenStorage,
            modifier = Modifier.weight(1f)
        )
        HardwareStripCard(
            label = "网盘服务",
            value = openListText,
            valueColor = openListColor,
            onClick = onOpenStorage,
            modifier = Modifier.weight(1f)
        )
    }
}

@Composable
private fun HardwareStripCard(
    label: String,
    value: String,
    valueColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extended = LocalHearthColors.current
    HearthSurfaceCard(
        modifier = modifier,
        cornerRadius = 14.dp,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 11.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = label,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                color = extended.ink3,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = value,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.SemiBold,
                color = valueColor,
                style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun LedgerEntryCard(
    todayListenSec: Int,
    dailyTargetMinutes: Int,
    onClick: () -> Unit
) {
    val todayMin = (todayListenSec / 60).coerceAtLeast(0)
    val targetMin = dailyTargetMinutes.coerceIn(5, 600)
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Book,
            iconTone = SettingsBadgeTone.Accent,
            title = "熏听账本",
            desc = "今日 $todayMin 分钟 · 目标 $targetMin 分钟",
            value = "$todayMin 分",
            valueColor = MaterialTheme.colorScheme.primary,
            onClick = onClick
        )
    }
}

private fun buildCloudOverviewSubtitle(
    cloudMounts: List<OpenListStorageItem>,
    cacheStats: CacheStatsSnapshot,
    cacheLimitMb: Int
): String {
    val quarkOk = cloudMounts.any {
        it.driver.equals(OpenListLocalApiClient.DRIVER_QUARK, ignoreCase = true) && !it.disabled
    }
    val baiduOk = cloudMounts.any {
        it.driver.equals(OpenListLocalApiClient.DRIVER_BAIDU, ignoreCase = true) && !it.disabled
    }
    val mountText = when {
        quarkOk && baiduOk -> "夸克/百度已挂载"
        quarkOk -> "夸克已挂载"
        baiduOk -> "百度已挂载"
        else -> "网盘未登录"
    }
    val used = formatCacheUsedLabel(cacheStats.usedMb)
    val cap = if (cacheLimitMb <= 0) "不限" else "${cacheLimitMb / 1024}GB"
    return "$mountText · 缓存 $used/$cap"
}
