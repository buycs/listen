package com.xunting.ui

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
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
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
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
import com.xunting.update.UpdateCheckResult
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
    KEEP_ALIVE_DIAGNOSTICS("安全诊断报告", parent = KEEP_ALIVE)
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
    openRemoteRouteSignal: Int = 0,
    onConsumeRemoteRoute: () -> Unit = {},
    openStorageRouteSignal: Int = 0,
    onConsumeStorageRoute: () -> Unit = {},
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
    val availableUpdate by viewModel.availableUpdate.collectAsState()

    var currentRoute by rememberSaveable { mutableStateOf<SettingsRoute?>(null) }
    // 提升设置首页滚动状态到路由分支之外，确保从二/三级子页返回（含系统侧滑返回）保留原位置
    val overviewScrollState = rememberScrollState()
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
    LaunchedEffect(openRemoteRouteSignal) {
        if (openRemoteRouteSignal > 0) {
            currentRoute = SettingsRoute.REMOTE
            onConsumeRemoteRoute()
        }
    }
    LaunchedEffect(openStorageRouteSignal) {
        if (openStorageRouteSignal > 0) {
            currentRoute = SettingsRoute.STORAGE
            onConsumeStorageRoute()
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
                    scrollState = overviewScrollState,
                    settings = settings,
                    keepAlive = keepAlive,
                    deviceHealth = deviceHealth,
                    todayListenSec = todayListenSec,
                    mqttState = mqttState,
                    openListState = openListState,
                    cloudMounts = cloudMounts,
                    cacheStats = cacheStats,
                    availableUpdate = availableUpdate,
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
    scrollState: ScrollState,
    settings: AppSettings,
    keepAlive: KeepAliveStatus,
    deviceHealth: DeviceHealthUiState,
    todayListenSec: Int,
    mqttState: MqttBridgeState,
    openListState: OpenListProcessState,
    cloudMounts: List<OpenListStorageItem>,
    cacheStats: CacheStatsSnapshot,
    availableUpdate: UpdateCheckResult.UpdateAvailable?,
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
    val permissionSubtitle = "$passedPermissions/${permissionItems.size} 项通过 · 安全诊断报告"

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(scrollState)
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(bottom = XuntingDimens.FloatingNavBottomSpace),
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
                value = availableUpdate?.let { "有新版 v${it.latestVersionName}" },
                valueColor = if (availableUpdate != null) MaterialTheme.colorScheme.tertiary else null,
                valueDotColor = if (availableUpdate != null) MaterialTheme.colorScheme.error else null,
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

    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .clip(RoundedCornerShape(12.dp))
                .clickable(onClick = onOpenHealth)
                .padding(bottom = 2.dp),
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
        SettingsRefreshIconButton(
            contentDescription = "刷新本机状态",
            onClick = onRefresh,
            size = 32.dp,
            iconSize = 15.5.dp
        )
    }
}

/** 硬件体检条第 1 列（电量 · 温度）展示模型，抽离纯逻辑便于 JVM 单测 */
internal data class HardwareBatteryDisplay(
    val pctText: String,
    val chargingLabel: String,
    val tempText: String?,
    val isLowBattery: Boolean,
    val isHighTemp: Boolean
)

internal fun formatHardwareBatteryDisplay(
    batteryPct: Int,
    charging: Boolean,
    batteryTempC: Double
): HardwareBatteryDisplay {
    val pctText = if (batteryPct > 0) "${batteryPct}%" else "--%"
    val chargingLabel = when {
        charging && batteryPct >= 100 -> "已充满"
        charging -> "充电中"
        else -> "未充电"
    }
    val tempText = if (batteryTempC > 0.0) {
        String.format(Locale.US, "%.0f°C", batteryTempC)
    } else {
        null
    }
    return HardwareBatteryDisplay(
        pctText = pctText,
        chargingLabel = chargingLabel,
        tempText = tempText,
        isLowBattery = batteryPct in 1..15 && !charging,
        isHighTemp = batteryTempC >= 42.0
    )
}

/** 硬件条「网盘服务」第三行副文案（对齐 Web health-grid 固定口径） */
internal const val HARDWARE_OPEN_LIST_SUB_TEXT: String = "OpenList 5244"

/** 总容量 GB 格式化，严格对齐 Web formatStorageTotalGb：四舍五入到 1 位小数，整数不带小数位 */
internal fun formatHardwareStorageTotalGb(gb: Double): String {
    val rounded = Math.round(gb * 10.0) / 10.0
    if (rounded <= 0.0) return "0"
    return if (rounded == Math.floor(rounded)) {
        rounded.toLong().toString()
    } else {
        String.format(Locale.US, "%.1f", rounded)
    }
}

/** 硬件条「剩余存储」第三行（对齐 Web health-grid）：已知总容量显示「共 X GB」，否则「本机可用」 */
internal fun hardwareStorageSubText(totalStorageGb: Double): String =
    if (totalStorageGb > 0.0) "共 ${formatHardwareStorageTotalGb(totalStorageGb)} GB" else "本机可用"

/** 3 列硬件条：三卡统一「标签 + 主值 + 第三行副文案」，第三行口径与 Web 控制台 health-grid 对齐 */
@Composable
private fun SettingsHardwareStrip(
    deviceHealth: DeviceHealthUiState,
    openListState: OpenListProcessState,
    onOpenHealth: () -> Unit,
    onOpenStorage: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val battery = formatHardwareBatteryDisplay(
        batteryPct = deviceHealth.batteryPct,
        charging = deviceHealth.charging,
        batteryTempC = deviceHealth.batteryTempC
    )
    val lowStorage = deviceHealth.freeStorageGb > 0.0 && deviceHealth.freeStorageGb < 1.0

    val batterySub = buildAnnotatedString {
        append(battery.chargingLabel)
        if (battery.tempText != null) {
            append(" · ")
            withStyle(
                SpanStyle(
                    color = if (battery.isHighTemp) colors.error else colors.onSurfaceVariant
                )
            ) {
                append(battery.tempText)
            }
        }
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
        modifier = Modifier
            .fillMaxWidth()
            .height(IntrinsicSize.Min),
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        HardwareStripCard(
            label = "电量 · 温度",
            value = battery.pctText,
            valueColor = if (battery.isLowBattery) colors.tertiary else colors.onSurface,
            subText = batterySub,
            onClick = onOpenHealth,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        HardwareStripCard(
            label = "剩余存储",
            value = storageValue,
            valueColor = if (lowStorage) colors.error else colors.onSurface,
            subText = AnnotatedString(hardwareStorageSubText(deviceHealth.totalStorageGb)),
            onClick = onOpenStorage,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
        HardwareStripCard(
            label = "网盘服务",
            value = openListText,
            valueColor = openListColor,
            subText = AnnotatedString(HARDWARE_OPEN_LIST_SUB_TEXT),
            onClick = onOpenStorage,
            modifier = Modifier
                .weight(1f)
                .fillMaxHeight()
        )
    }
}

@Composable
private fun HardwareStripCard(
    label: String,
    value: String,
    valueColor: Color,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    subText: AnnotatedString? = null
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
            if (subText != null) {
                Text(
                    text = subText,
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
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
