package com.xunting.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.CloudDownload
import androidx.compose.material.icons.filled.DateRange
import androidx.compose.material.icons.filled.Folder
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Tune
import androidx.compose.material.icons.filled.VerifiedUser
import androidx.compose.material.icons.filled.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.xunting.AppBrandConfig
import com.xunting.BuildConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.media.BluetoothDeviceCategory
import com.xunting.media.BluetoothPlaybackPolicy
import com.xunting.remote.ConnectionNodeLabels
import com.xunting.remote.LocalWebState
import com.xunting.remote.MqttBridgeState
import com.xunting.remote.MqttConnPhase
import com.xunting.remote.QrCodeGenerator
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.CacheStatsSnapshot
import com.xunting.sync.OpenListBootstrapPolicy
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessManager
import com.xunting.sync.OpenListProcessState
import com.xunting.sync.OpenListStorageItem
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSection(val title: String, val summary: String) {
    PLAYBACK("播放设置", "音量、防拖堂、蓝牙、锁屏"),
    FAMILY_SCHEDULE("多孩与排课", "角色、排课命名"),
    REMOTE("远程控制", "配对、局域网与远程节点"),
    STORAGE("网盘与缓存", "网盘登录与缓存清理"),
    KEEP_ALIVE("权限与保活体检", "权限自检与系统保活"),
    BACKUP("数据备份与恢复", "导出、分享与导入恢复"),
    ABOUT("关于", "版本、开源协议与更新")
}

@Composable
fun SettingsScreen(viewModel: MainViewModel, resetToRootSignal: Int = 0) {
    val context = LocalContext.current
    val settings by viewModel.settings.collectAsState()
    val keepAlive by viewModel.keepAliveStatus.collectAsState()
    val mqttState by viewModel.mqttState.collectAsState()
    val localWebState by viewModel.localWebState.collectAsState()
    val openListState by viewModel.openListState.collectAsState()
    val cloudSources by viewModel.cloudSources.collectAsState()
    val cloudMounts by viewModel.cloudStorageMounts.collectAsState()
    val cloudMountBusy by viewModel.cloudMountBusy.collectAsState()
    val cacheStats by viewModel.cacheStats.collectAsState()
    val cacheEvicting by viewModel.cacheEvicting.collectAsState()

    var section by rememberSaveable { mutableStateOf<SettingsSection?>(null) }
    var showQrCode by remember { mutableStateOf(false) }
    var infoDialogTitle by remember { mutableStateOf<String?>(null) }
    var infoDialogBody by remember { mutableStateOf("") }
    val showInfo: (String, String) -> Unit = { title, body ->
        infoDialogTitle = title
        infoDialogBody = body
    }

    LaunchedEffect(Unit) {
        viewModel.refreshKeepAliveStatus()
    }
    // 二级页再次点击底部「系统设置」Tab 时回到分组入口
    LaunchedEffect(resetToRootSignal) {
        if (resetToRootSignal > 0) section = null
    }
    BackHandler(enabled = section != null) { section = null }

    val primarySource = cloudSources.firstOrNull()
    var openListUrl by remember(primarySource?.baseUrl) {
        mutableStateOf(primarySource?.baseUrl ?: "http://127.0.0.1:5244/dav")
    }
    var openListUser by remember(primarySource?.username) { mutableStateOf(primarySource?.username ?: "") }
    var openListPass by remember(primarySource?.password) { mutableStateOf(primarySource?.password ?: "") }

    var tlsUrl by remember(settings.mqttTlsUrl) { mutableStateOf(settings.mqttTlsUrl) }
    var wssUrl by remember(settings.mqttWssUrl) { mutableStateOf(settings.mqttWssUrl) }
    var mqttUser by remember(settings.mqttUsername) { mutableStateOf(settings.mqttUsername) }
    var mqttPass by remember(settings.mqttPassword) { mutableStateOf(settings.mqttPassword) }
    var pinCode by remember(settings.pin) { mutableStateOf(settings.pin) }
    var publicWebUrl by remember(settings.publicWebBaseUrl) { mutableStateOf(settings.publicWebBaseUrl) }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(SettingsPageBackground)
    ) {
        val current = section
        if (current == null) {
            SettingsOverview(
                settings = settings,
                keepAlive = keepAlive,
                mqttState = mqttState,
                localWebState = localWebState,
                openListState = openListState,
                onOpen = { section = it }
            )
        } else {
            SettingsDetailHeader(section = current, onBack = { section = null })
            Column(
                modifier = Modifier
                    .weight(1f)
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 24.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                when (current) {
                    SettingsSection.PLAYBACK -> PlaybackSecuritySection(settings, viewModel, showInfo)
                    SettingsSection.FAMILY_SCHEDULE -> FamilyScheduleSection(settings, viewModel)
                    SettingsSection.REMOTE -> RemoteSection(
                        settings = settings,
                        mqttState = mqttState,
                        localWebState = localWebState,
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
                        onShowInfo = showInfo
                    )
                    SettingsSection.STORAGE -> StorageSection(
                        settings = settings,
                        openListState = openListState,
                        cloudMounts = cloudMounts,
                        cloudMountBusy = cloudMountBusy,
                        cacheStats = cacheStats,
                        cacheEvicting = cacheEvicting,
                        openListUrl = openListUrl,
                        onOpenListUrlChange = { openListUrl = it },
                        openListUser = openListUser,
                        onOpenListUserChange = { openListUser = it },
                        openListPass = openListPass,
                        onOpenListPassChange = { openListPass = it },
                        viewModel = viewModel,
                        onShowInfo = showInfo
                    )
                    SettingsSection.KEEP_ALIVE -> KeepAliveSection(keepAlive, context, viewModel, showInfo)
                    SettingsSection.BACKUP -> BackupRestoreSection(viewModel)
                    SettingsSection.ABOUT -> AboutSection(viewModel)
                }
            }
        }
    }

    infoDialogTitle?.let { title ->
        AlertDialog(
            onDismissRequest = { infoDialogTitle = null },
            title = { Text(title) },
            text = { Text(infoDialogBody) },
            confirmButton = {
                TextButton(onClick = { infoDialogTitle = null }) { Text("知道了") }
            }
        )
    }
}

// ==================== 一级设置页：分组跳转行 ====================

@Composable
private fun SettingsOverview(
    settings: AppSettings,
    keepAlive: KeepAliveStatus,
    mqttState: MqttBridgeState,
    localWebState: LocalWebState,
    openListState: OpenListProcessState,
    onOpen: (SettingsSection) -> Unit
) {
    val permissionItems = remember(keepAlive) {
        com.xunting.permissions.PermissionChecklistPolicy.evaluate(keepAlive.toPermissionSnapshot())
    }
    val permissionSummary = com.xunting.permissions.PermissionChecklistPolicy.summaryText(permissionItems)
    val remoteNodeLabel = ConnectionNodeLabels.forAppState(
        mqttMode = settings.mqttMode,
        activeNodeId = mqttState.activeNodeId,
        remoteEnabled = settings.remoteEnabled
    )
    val remoteStateText = when (mqttState.phase) {
        MqttConnPhase.CONNECTED -> "已连"
        MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> "连接中"
        MqttConnPhase.AUTH_FAILED -> "认证失败"
        MqttConnPhase.ERROR -> "异常"
        else -> "未连"
    }
    val openListSummary = when (openListState.phase) {
        OpenListPhase.RUNNING -> "运行中"
        OpenListPhase.STARTING -> "启动中"
        OpenListPhase.ERROR -> "异常"
        else -> "未运行"
    }
    val roleSummary = if (settings.isMultiRoleEnabled) {
        "${settings.childRoles.size} 角色 · ${settings.customModeName}"
    } else {
        "单孩 · ${settings.customModeName}"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp)
            .padding(top = 10.dp, bottom = 24.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Text(
            text = "系统设置",
            modifier = Modifier.padding(start = 6.dp, bottom = 2.dp),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.SemiBold
        )

        SettingsGroupLabel("播放与排课")
        SettingsGroupCard {
            SettingsListRow(
                icon = Icons.Default.Tune,
                title = SettingsSection.PLAYBACK.title,
                value = "${settings.headsetMaxVolPercent}% · 均衡${if (settings.loudnessNormEnabled) "开" else "关"}",
                onClick = { onOpen(SettingsSection.PLAYBACK) }
            )
            SettingsDivider()
            SettingsListRow(
                icon = Icons.Default.DateRange,
                title = SettingsSection.FAMILY_SCHEDULE.title,
                value = roleSummary,
                onClick = { onOpen(SettingsSection.FAMILY_SCHEDULE) }
            )
        }

        SettingsGroupLabel("连接与数据")
        SettingsGroupCard {
            SettingsListRow(
                icon = Icons.Default.Wifi,
                title = SettingsSection.REMOTE.title,
                value = "$remoteNodeLabel · $remoteStateText",
                onClick = { onOpen(SettingsSection.REMOTE) }
            )
            SettingsDivider()
            SettingsListRow(
                icon = Icons.Default.Folder,
                title = SettingsSection.STORAGE.title,
                value = "OpenList $openListSummary",
                onClick = { onOpen(SettingsSection.STORAGE) }
            )
            SettingsDivider()
            SettingsListRow(
                icon = Icons.Default.CloudDownload,
                title = SettingsSection.BACKUP.title,
                value = "导出 / 恢复",
                onClick = { onOpen(SettingsSection.BACKUP) }
            )
        }

        SettingsGroupLabel("系统")
        SettingsGroupCard {
            SettingsListRow(
                icon = Icons.Default.VerifiedUser,
                title = SettingsSection.KEEP_ALIVE.title,
                value = permissionSummary,
                onClick = { onOpen(SettingsSection.KEEP_ALIVE) }
            )
            SettingsDivider()
            SettingsListRow(
                icon = Icons.Default.Info,
                title = SettingsSection.ABOUT.title,
                value = "v${BuildConfig.VERSION_NAME}",
                onClick = { onOpen(SettingsSection.ABOUT) }
            )
        }
    }
}

@Composable
private fun SettingsDetailHeader(section: SettingsSection, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 4.dp, end = 14.dp, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(40.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回设置分组",
                modifier = Modifier.size(20.dp)
            )
        }
        Text(
            text = section.title,
            modifier = Modifier.padding(start = 2.dp),
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

// ==================== 播放与声音安全 ====================

@Composable
private fun PlaybackSecuritySection(
    settings: AppSettings,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val context = LocalContext.current
    var showHeadsetDialog by remember { mutableStateOf(false) }
    var showSoftStopDialog by remember { mutableStateOf(false) }
    var showSpeakerPicker by remember { mutableStateOf(false) }
    var pendingBtPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    val homeNetworkText by viewModel.homeNetworkDisplayText.collectAsState()
    val homeTestMessage by viewModel.homeSpeakerTestMessage.collectAsState()
    val homeTestBusy by viewModel.homeSpeakerTestBusy.collectAsState()

    val btPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { granted ->
        if (granted) {
            viewModel.onBluetoothPermissionGranted()
            val action = pendingBtPermissionAction
            pendingBtPermissionAction = null
            action?.invoke()
        } else {
            pendingBtPermissionAction = null
            viewModel.showToast("未授予蓝牙权限，无法选择或连接蓝牙音箱")
        }
    }

    fun runWithBluetoothPermission(action: () -> Unit) {
        val missingPermission = Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        if (missingPermission) {
            pendingBtPermissionAction = action
            btPermissionLauncher.launch(Manifest.permission.BLUETOOTH_CONNECT)
        } else {
            action()
        }
    }

    // 核心卡片：最高频的播放与声音设置（4 项）
    SettingsGroupCard {
        SettingsListRow(
            title = "蓝牙耳机安全音量上限",
            desc = "仅耳机生效",
            value = "${settings.headsetMaxVolPercent}%",
            onClick = { showHeadsetDialog = true }
        )
        SettingsDivider()
        SettingsListRow(
            title = "软停止最大拖堂阈值",
            desc = "超时 2 秒渐弱存断点",
            value = "${settings.softStopMaxOvertimeMin} 分钟",
            onClick = { showSoftStopDialog = true },
            infoTitle = "软停止最大拖堂阈值",
            infoBody = "到点时若本首剩余时长 ≤ 阈值则播完本首，超过则 2 秒渐弱停止并保存断点。",
            onShowInfo = onShowInfo
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "实时响度均衡",
            desc = "平衡音量，防爆音",
            checked = settings.loudnessNormEnabled,
            onCheckedChange = { viewModel.setLoudnessNorm(it) }
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "播放淡入淡出",
            desc = "开播柔和渐入，定时结束平缓渐弱",
            checked = settings.audioFadeEnabled,
            onCheckedChange = { viewModel.setAudioFadeEnabled(it) }
        )
        SettingsDivider()
        val lifecycleOwner = androidx.lifecycle.compose.LocalLifecycleOwner.current
        var hasOverlayPermission by remember { mutableStateOf(KeepAliveHelper.canDrawOverlays(context)) }
        androidx.compose.runtime.DisposableEffect(lifecycleOwner) {
            val observer = androidx.lifecycle.LifecycleEventObserver { _, event ->
                if (event == androidx.lifecycle.Lifecycle.Event.ON_RESUME) {
                    hasOverlayPermission = KeepAliveHelper.canDrawOverlays(context)
                }
            }
            lifecycleOwner.lifecycle.addObserver(observer)
            onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
        }
        SettingsSwitchRow(
            title = "锁屏快捷播控页",
            desc = "播控期亮屏显示",
            checked = settings.lockScreenPlayerEnabled,
            onCheckedChange = { viewModel.setLockScreenPlayerEnabled(it) },
            infoTitle = "锁屏快捷播控页",
            infoBody = "播放、倒计时暂停或手动暂停时，锁屏亮屏自动展示大按钮播控，播完待机不打扰。真我 / OPPO 等机型请开启「显示在其他应用上层」与「锁屏显示」权限。",
            onShowInfo = onShowInfo
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 14.dp, bottom = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = if (hasOverlayPermission) "上层权限已开启" else "未开上层权限",
                style = MaterialTheme.typography.labelSmall,
                color = if (hasOverlayPermission) {
                    MaterialTheme.colorScheme.primary
                } else {
                    androidx.compose.ui.graphics.Color(0xFFB26A00)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.weight(1f)
            )
            OutlinedButton(
                onClick = {
                    val opened = KeepAliveHelper.openLockScreenAndBackgroundPopupPermissions(context)
                    if (!opened) {
                        viewModel.showToast("无法打开权限设置页，请在系统设置中查找「家庭熏听机」开启相关权限")
                    }
                },
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (hasOverlayPermission) "核对系统权限" else "去开启锁屏弹出权限",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    // 低频 / 专家配置折叠进「高级设置」
    SettingsAdvancedCard(
        expanded = showAdvanced,
        onToggle = { showAdvanced = !showAdvanced },
        subtitle = "蓝牙设备、居家网络与指定音箱"
    ) {
        val btDevices by viewModel.bluetoothAudioDevices.collectAsState()
        LaunchedEffect(Unit) {
            viewModel.refreshBluetoothAudioDevices()
        }
        SettingsSwitchRow(
            title = "蓝牙音箱防自动关机保活",
            desc = "暂停时防音箱休眠",
            checked = settings.btSpeakerKeepAliveEnabled,
            onCheckedChange = { viewModel.setBtSpeakerKeepAlive(it) },
            infoTitle = "蓝牙音箱防自动关机保活",
            infoBody = "仅在连接蓝牙音箱且暂停空闲时生效，每 8 分钟发送 1 秒极低电平保活帧，连接耳机时自动禁用。",
            onShowInfo = onShowInfo
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "蓝牙音箱断开时继续播放",
            desc = "仅指定音箱断开续播",
            checked = settings.btSpeakerContinueOnDisconnect,
            onCheckedChange = { viewModel.setBtSpeakerContinueOnDisconnect(it) },
            infoTitle = "蓝牙音箱断开时继续播放",
            infoBody = "仅指定的居家蓝牙音箱断开时自动切回本机外放继续播放；蓝牙耳机、有线耳机或非指定设备断开一律立即暂停。",
            onShowInfo = onShowInfo
        )
        SettingsDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = 14.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "居家 Wi-Fi",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = homeNetworkText,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { viewModel.captureCurrentWifiAsHome() },
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (settings.isHomeNetworkConfigured) "更新网络" else "设为居家网络",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SettingsDivider()
        val speakerDisplay = if (settings.homeBtSpeakerMac.isBlank()) {
            "未指定"
        } else {
            val mac = BluetoothPlaybackPolicy.normalizeMac(settings.homeBtSpeakerMac)
            val tail = if (mac.length >= 5) mac.takeLast(5) else mac
            "${settings.homeBtSpeakerName.ifBlank { "蓝牙音箱" }}（尾号 $tail）"
        }
        SettingsListRow(
            title = "指定居家蓝牙音箱",
            value = speakerDisplay,
            onClick = {
                runWithBluetoothPermission {
                    viewModel.refreshBluetoothAudioDevices()
                    showSpeakerPicker = true
                }
            }
        )
        SettingsDivider()
        SettingsSwitchRow(
            title = "回家自动连指定音箱",
            desc = "连居家 Wi-Fi 自动回连",
            checked = settings.homeBtAutoConnectEnabled,
            onCheckedChange = { checked ->
                if (!checked) {
                    viewModel.setHomeBtAutoConnectEnabled(false)
                } else {
                    runWithBluetoothPermission { viewModel.setHomeBtAutoConnectEnabled(true) }
                }
            },
            infoTitle = "回家自动连指定音箱",
            infoBody = "连上居家 Wi-Fi 时自动尝试连接指定蓝牙音箱；原本正在外放则无缝切到音箱，原本暂停或临时暂停绝不开播。",
            onShowInfo = onShowInfo
        )
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            OutlinedButton(
                onClick = { runWithBluetoothPermission { viewModel.testConnectHomeSpeaker() } },
                enabled = settings.homeBtSpeakerMac.isNotBlank() && !homeTestBusy,
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = if (homeTestBusy) "正在连接..." else "测试连接音箱",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (!homeTestMessage.isNullOrBlank()) {
                Spacer(modifier = Modifier.width(10.dp))
                Text(
                    text = homeTestMessage.orEmpty(),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SettingsDivider()
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 10.dp)) {
                Text(
                    text = "蓝牙音频设备类型标记",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (btDevices.isEmpty()) "连接后自动显示，可手标" else "手动纠正音箱 / 耳机分类",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = {
                    runWithBluetoothPermission {
                        viewModel.refreshBluetoothAudioDevices(showFeedback = true)
                    }
                },
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = "刷新",
                    style = MaterialTheme.typography.labelSmall,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        if (btDevices.isNotEmpty()) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp)
                    .padding(bottom = 10.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                btDevices.forEachIndexed { idx, item ->
                    if (idx > 0) HorizontalDivider(color = SettingsDividerColor)
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.name,
                                style = MaterialTheme.typography.bodyMedium,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            )
                            Text(
                                text = if (item.isManualOverride) "手动标记" else "自动识别",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (item.isManualOverride) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurfaceVariant
                                },
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = item.macAddress,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f).padding(end = 12.dp)
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                FilterChip(
                                    selected = item.effectiveCategory == BluetoothDeviceCategory.SPEAKER,
                                    onClick = {
                                        if (item.effectiveCategory != BluetoothDeviceCategory.SPEAKER || !item.isManualOverride) {
                                            viewModel.setBtDeviceCategory(item.macAddress, BluetoothDeviceCategory.SPEAKER)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "蓝牙音箱",
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 32.dp)
                                )
                                FilterChip(
                                    selected = item.effectiveCategory == BluetoothDeviceCategory.HEADPHONES,
                                    onClick = {
                                        if (item.effectiveCategory != BluetoothDeviceCategory.HEADPHONES || !item.isManualOverride) {
                                            viewModel.setBtDeviceCategory(item.macAddress, BluetoothDeviceCategory.HEADPHONES)
                                        }
                                    },
                                    label = {
                                        Text(
                                            text = "蓝牙耳机",
                                            style = MaterialTheme.typography.labelSmall,
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    },
                                    modifier = Modifier.heightIn(min = 32.dp)
                                )
                            }
                        }
                    }
                }
            }
        }
    }

    if (showHeadsetDialog) {
        var draft by remember(settings.headsetMaxVolPercent) { mutableStateOf(settings.headsetMaxVolPercent) }
        AlertDialog(
            onDismissRequest = { showHeadsetDialog = false },
            title = { Text("蓝牙耳机安全音量上限") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "$draft%",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    WebSlider(
                        value = draft.toFloat(),
                        onValueChange = { raw -> draft = kotlin.math.round(raw).toInt().coerceIn(10, 85) },
                        valueRange = 10f..85f
                    )
                    Text(
                        text = "仅耳机生效",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showHeadsetDialog = false
                    viewModel.setHeadsetMaxVol(draft)
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showHeadsetDialog = false }) { Text("取消") }
            }
        )
    }

    if (showSoftStopDialog) {
        var draft by remember(settings.softStopMaxOvertimeMin) {
            mutableStateOf(settings.softStopMaxOvertimeMin)
        }
        AlertDialog(
            onDismissRequest = { showSoftStopDialog = false },
            title = { Text("软停止最大拖堂阈值") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "$draft 分钟",
                        style = MaterialTheme.typography.titleMedium,
                        color = MaterialTheme.colorScheme.primary,
                        fontWeight = FontWeight.SemiBold
                    )
                    WebSlider(
                        value = draft.toFloat(),
                        onValueChange = { raw -> draft = kotlin.math.round(raw).toInt().coerceIn(0, 30) },
                        valueRange = 0f..30f
                    )
                    Text(
                        text = "到点时若本首剩余时长 ≤ 阈值则播完本首，超过则 2 秒渐弱停止并保存断点。",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showSoftStopDialog = false
                    viewModel.setSoftStopMaxOvertime(draft)
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showSoftStopDialog = false }) { Text("取消") }
            }
        )
    }

    if (showSpeakerPicker) {
        val btDevices by viewModel.bluetoothAudioDevices.collectAsState()
        AlertDialog(
            onDismissRequest = { showSpeakerPicker = false },
            title = { Text("选择指定居家蓝牙音箱") },
            text = {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(max = 320.dp)
                        .verticalScroll(rememberScrollState()),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (btDevices.isEmpty()) {
                        Text(
                            text = "暂无设备，请先系统配对",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    } else {
                        btDevices.forEach { item ->
                            val selected = BluetoothPlaybackPolicy.normalizeMac(item.macAddress) ==
                                BluetoothPlaybackPolicy.normalizeMac(settings.homeBtSpeakerMac)
                            Text(
                                text = if (selected) {
                                    "✓ ${item.name}（${item.macAddress}）"
                                } else {
                                    "${item.name}（${item.macAddress}）"
                                },
                                style = MaterialTheme.typography.bodyMedium,
                                color = if (selected) {
                                    MaterialTheme.colorScheme.primary
                                } else {
                                    MaterialTheme.colorScheme.onSurface
                                },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .clickable {
                                        viewModel.setHomeBtSpeaker(item.macAddress, item.name)
                                        showSpeakerPicker = false
                                    }
                                    .padding(vertical = 8.dp)
                            )
                        }
                    }
                }
            },
            confirmButton = {
                if (settings.homeBtSpeakerMac.isNotBlank()) {
                    TextButton(onClick = {
                        viewModel.setHomeBtSpeaker("", "")
                        showSpeakerPicker = false
                    }) { Text("清除指定") }
                }
            },
            dismissButton = {
                TextButton(onClick = { showSpeakerPicker = false }) { Text("关闭") }
            }
        )
    }
}

// ==================== 多孩与排课设置 ====================

@Composable
private fun FamilyScheduleSection(settings: AppSettings, viewModel: MainViewModel) {
    var showChildRoleManager by remember { mutableStateOf(false) }
    var showRenameCustomModeDialog by remember { mutableStateOf(false) }

    SettingsGroupLabel("角色与排课")
    SettingsGroupCard {
        SettingsListRow(
            title = "多孩角色管理",
            desc = childRoleSummaryText(settings.childRoles),
            value = if (settings.isMultiRoleEnabled) "${settings.childRoles.size} 个" else "未启用",
            onClick = { showChildRoleManager = true }
        )
        SettingsDivider()
        SettingsListRow(
            title = "自定义排课模式名称",
            desc = "三端同步，最多 8 字",
            value = settings.customModeName,
            onClick = { showRenameCustomModeDialog = true }
        )
    }

    if (showChildRoleManager) {
        ChildRoleManagerDialog(
            roles = settings.childRoles,
            defaultTargetMinutes = settings.dailyTargetMinutes,
            onUpsert = { viewModel.upsertChildRole(it) },
            onDelete = { viewModel.deleteChildRole(it) },
            onDismiss = { showChildRoleManager = false }
        )
    }

    if (showRenameCustomModeDialog) {
        var draft by remember(settings.customModeName) { mutableStateOf(settings.customModeName) }
        AlertDialog(
            onDismissRequest = { showRenameCustomModeDialog = false },
            modifier = Modifier.imePadding(),
            title = { Text("自定义排课模式名称") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    OutlinedTextField(
                        value = draft,
                        onValueChange = { draft = it.take(8) },
                        label = { Text("名称（最多 8 个字）") },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Text(
                        text = "留空恢复“自定义”",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    showRenameCustomModeDialog = false
                    viewModel.setCustomModeName(draft)
                }) { Text("保存") }
            },
            dismissButton = {
                TextButton(onClick = { showRenameCustomModeDialog = false }) { Text("取消") }
            }
        )
    }
}

// ==================== 权限与保活体检 ====================

@Composable
private fun KeepAliveSection(
    status: KeepAliveStatus,
    context: android.content.Context,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    val checklistBody = "① 允许完全后台行为 & 允许自启动，关闭睡眠待机优化；\n" +
        "② 多任务界面下滑锁定本应用卡片；\n" +
        "③ 开启系统勿扰模式并静音通知音，避免打断熏听。\n\n" +
        "部分机型路径：设置 → 电池 → 应用耗电管理 / 自启动管理。"

    val permissionItems = remember(status) {
        com.xunting.permissions.PermissionChecklistPolicy.evaluate(status.toPermissionSnapshot())
    }
    val onPermissionAction = rememberPermissionChecklistActionHandler(viewModel)

    // 统一「权限与保活体检」清单卡片：状态点 + 简短文案 + 右侧操作按钮，随系统授权结果实时回刷
    PermissionChecklistCard(
        items = permissionItems,
        onAction = onPermissionAction,
        onRefresh = { viewModel.refreshKeepAliveStatus() }
    )

    SettingsGroupLabel("保活与维护")
    SettingsGroupCard {
        SettingsListRow(
            title = "自启动与后台",
            desc = "不同品牌机型开启自启动 / 后台锁定",
            onClick = { KeepAliveHelper.openRealmeAutoStartAndBattery(context) }
        )
        SettingsDivider()
        SettingsListRow(
            title = "开启勿扰模式",
            desc = "避免通知音打断熏听",
            onClick = { KeepAliveHelper.openDoNotDisturbSettings(context) }
        )
        SettingsDivider()
        SettingsListRow(
            title = "机型保活必做清单",
            desc = "后台、锁卡与勿扰",
            onClick = { onShowInfo("机型保活必做清单", checklistBody) }
        )
    }

    SettingsAdvancedCard(
        expanded = showAdvanced,
        onToggle = { showAdvanced = !showAdvanced },
        subtitle = "排错与诊断报告"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "已自动脱敏：不含密码、PIN、密钥、Wi-Fi 与真实曲名",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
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
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "复制诊断报告",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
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
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "分享报告文件",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

// ==================== 数据备份与恢复 ====================

private fun formatBackupTime(epochMs: Long): String =
    SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.getDefault()).format(Date(epochMs))

@Composable
private fun BackupRestoreSection(viewModel: MainViewModel) {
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

    SettingsGroupLabel("备份与恢复")
    SettingsGroupCard {
        SettingsListRow(
            icon = Icons.Default.CloudDownload,
            title = BackupTransferPolicy.SAVE_LOCAL_LABEL,
            desc = "通过系统文件管理器选择保存位置（JSON，最稳妥）",
            enabled = !busy,
            onClick = { saveBackupLauncher.launch(viewModel.defaultBackupFileName()) }
        )
        SettingsDivider()
        SettingsListRow(
            icon = Icons.Default.CloudDownload,
            title = BackupTransferPolicy.SHARE_LABEL,
            desc = BackupTransferPolicy.SHARE_DESC,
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
                            viewModel.showToast("分享备份失败：当前页面已不可用，请返回设置页重试")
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
        SettingsDivider()
        SettingsListRow(
            icon = Icons.Default.Folder,
            title = "从备份文件恢复",
            desc = "先校验并预览摘要，确认后才会覆盖当前排课与进度",
            enabled = !busy,
            onClick = { pickBackupLauncher.launch(arrayOf("*/*")) }
        )
    }

    if (busy) {
        Text(
            text = "正在处理备份文件…",
            modifier = Modifier.padding(start = 8.dp),
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
    }

    pendingRestore?.let { preview ->
        val restoreEnabled = !busy
        AlertDialog(
            onDismissRequest = { if (restoreEnabled) viewModel.dismissPendingBackupRestore() },
            title = { Text("恢复此备份？") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text("备份时间：${formatBackupTime(preview.exportedAtMs)}")
                    Text("计划 ${preview.planCount} 个 · 时间槽 ${preview.slotCount} 个 · 步骤 ${preview.stepCount} 个")
                    Text("音频目录 ${preview.folderCount} 个 · 曲目 ${preview.trackCount} 首 · 角色 ${preview.roleCount} 个")
                    Text("账本记录 ${preview.playLogCount} 条")
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = "恢复将覆盖当前排课与进度，是否继续？",
                        fontWeight = FontWeight.SemiBold
                    )
                }
            },
            confirmButton = {
                TextButton(onClick = viewModel::confirmBackupRestore, enabled = restoreEnabled) {
                    Text("继续恢复", color = MaterialTheme.colorScheme.error)
                }
            },
            dismissButton = {
                TextButton(onClick = viewModel::dismissPendingBackupRestore, enabled = restoreEnabled) {
                    Text("取消")
                }
            }
        )
    }
}

// ==================== 远程控制 ====================

@Composable
private fun RemoteSection(
    settings: AppSettings,
    mqttState: MqttBridgeState,
    localWebState: LocalWebState,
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
    onShowInfo: (String, String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    var showAdvanced by rememberSaveable { mutableStateOf(false) }
    var showResetKeyConfirm by rememberSaveable { mutableStateOf(false) }
    var editField by remember { mutableStateOf<String?>(null) }
    val pairingUrl = remember(
        settings.mqttMode,
        settings.remoteAesKey,
        settings.publicWebBaseUrl,
        settings.mqttWssUrl,
        settings.mqttUsername,
        settings.mqttPassword,
        settings.deviceId,
        settings.pin,
        localWebState.url
    ) { viewModel.buildPairingUrl() }

    if (showResetKeyConfirm) {
        AlertDialog(
            onDismissRequest = { showResetKeyConfirm = false },
            title = { Text("重置 AES-256 加密密钥？") },
            text = { Text("重置后需重新扫码绑定") },
            confirmButton = {
                TextButton(onClick = {
                    showResetKeyConfirm = false
                    viewModel.regenerateRemoteAesKey()
                }) { Text("确认重置") }
            },
            dismissButton = {
                TextButton(onClick = { showResetKeyConfirm = false }) { Text("取消") }
            }
        )
    }

    // 核心卡片：首屏只保留高频开关、当前连接状态与节点摘要、扫码配对
    SettingsGroupCard {
        SettingsSwitchRow(
            title = "公网远程控制（端到端加密）",
            desc = if (settings.mqttMode == "private") "当前：自建节点" else "当前：公共池",
            checked = settings.remoteEnabled,
            onCheckedChange = { viewModel.setRemoteEnabled(it) }
        )
        SettingsDivider()
        val statusDot = when (mqttState.phase) {
            MqttConnPhase.CONNECTED -> "🟢"
            MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> "🟡"
            MqttConnPhase.AUTH_FAILED, MqttConnPhase.ERROR -> "🔴"
            else -> "⚪"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 12.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = "$statusDot 远程控制状态",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        softWrap = false
                    )
                    // 当前通信节点短标签：随公共池故障切换实时更新，与 Web 顶栏保持一致
                    val nodeLabel = ConnectionNodeLabels.forAppState(
                        mqttMode = settings.mqttMode,
                        activeNodeId = mqttState.activeNodeId,
                        remoteEnabled = settings.remoteEnabled
                    )
                    Text(
                        text = nodeLabel,
                        modifier = Modifier
                            .weight(1f, fill = false)
                            .clip(RoundedCornerShape(999.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant)
                            .padding(horizontal = 6.dp, vertical = 1.dp),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = mqttState.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { viewModel.reconnectMqtt() },
                modifier = Modifier.heightIn(min = 36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    "重连",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SettingsDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = onToggleQrCode,
                    enabled = pairingUrl != null,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (showQrCode) "收起配对码" else "展示配对码",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                if (pairingUrl != null) {
                    OutlinedButton(
                        onClick = {
                            clipboard.setText(AnnotatedString(pairingUrl))
                            viewModel.showToast("配对链接已复制到剪贴板")
                        },
                        modifier = Modifier.heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "复制链接",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
            if (pairingUrl == null) {
                Text(
                    text = if (settings.mqttMode == "private") {
                        "请在高级设置填 WSS"
                    } else {
                        "正在初始化，请稍候…"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else if (showQrCode) {
                val qrBmp = remember(pairingUrl) { QrCodeGenerator.generateBitmap(pairingUrl, 560) }
                if (qrBmp != null) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Image(
                            bitmap = qrBmp.asImageBitmap(),
                            contentDescription = "家人扫码配对二维码",
                            modifier = Modifier.size(200.dp)
                        )
                        Text(
                            text = if (pairingUrl.startsWith("https://")) {
                                "扫码直达自动配对"
                            } else {
                                "局域网配对码，建议在「公网遥控页网址」填写 HTTPS 地址"
                            },
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            textAlign = TextAlign.Center,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
        SettingsDivider()
        SettingsSwitchRow(
            title = "局域网直连服务 (8080)",
            desc = if (localWebState.running) "已运行，见下方地址" else "断外网局域网可控",
            checked = settings.localWebEnabled,
            onCheckedChange = { viewModel.setLocalWebEnabled(it) }
        )
        if (localWebState.running && localWebState.url.isNotBlank()) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "局域网地址：${localWebState.url}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                )
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(localWebState.url))
                        viewModel.showToast("局域网地址已复制")
                    },
                    modifier = Modifier.heightIn(min = 34.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "复制地址",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    // 低频 / 专家配置：节点、端口、PIN 与公网地址全部折叠到底部「高级设置」
    SettingsAdvancedCard(
        expanded = showAdvanced,
        onToggle = { showAdvanced = !showAdvanced },
        subtitle = "节点、端口、PIN 与公网地址"
    ) {
        SettingsListRow(
            title = "设备 ID",
            value = settings.deviceId.ifBlank { "生成中" },
            onClick = null,
            showChevron = false
        )
        SettingsDivider()
        SettingsListRow(
            title = "远程控制 PIN 码",
            desc = "4 位数字，用于配对与切回外出校验",
            value = pinCode.ifBlank { "未设置" },
            onClick = { editField = "pin" }
        )
        SettingsDivider()
        SettingsListRow(
            title = "公网遥控页网址",
            desc = "留空使用内置默认地址",
            value = settings.publicWebBaseUrl.ifBlank { AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL },
            onClick = { editField = "publicUrl" }
        )
        SettingsDivider()
        val isPool = settings.mqttMode != "private"
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = "公网 MQTT 节点模式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f)
                )
                InfoHelpButton(onClick = {
                    onShowInfo(
                        "私有 EMQX 格式",
                        "App 填 ssl://域名:8883，网页端填 wss://域名:8084/mqtt，强制启用 AES-256 加密"
                    )
                })
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                FilterChip(
                    selected = isPool,
                    onClick = { viewModel.setMqttMode("pool") },
                    label = { Text("免配置公共池", maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
                FilterChip(
                    selected = !isPool,
                    onClick = { viewModel.setMqttMode("private") },
                    label = { Text("自建私有 EMQX", maxLines = 1) },
                    modifier = Modifier.weight(1f)
                )
            }
        }
        SettingsDivider()
        if (isPool) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "内置公共节点（自动容灾）",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    TextButton(
                        onClick = { viewModel.switchNextPublicMqttNode() },
                        enabled = settings.remoteEnabled,
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            text = "切下一节点",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                com.xunting.remote.MqttNodePool.DEFAULT_NODES.forEach { node ->
                    val isActive = mqttState.activeNodeId == node.id
                    val (statusText, isHighlight) = when {
                        isActive && mqttState.phase == MqttConnPhase.CONNECTED -> "当前已连" to true
                        isActive && (mqttState.phase == MqttConnPhase.CONNECTING || mqttState.phase == MqttConnPhase.RECONNECTING) -> "连接中" to true
                        else -> "备用" to false
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .background(
                                color = if (isHighlight) {
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.08f)
                                } else {
                                    MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.4f)
                                },
                                shape = RoundedCornerShape(8.dp)
                            )
                            .padding(horizontal = 10.dp, vertical = 7.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 12.dp)
                        ) {
                            Text(
                                text = node.label,
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = if (isHighlight) FontWeight.SemiBold else FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = node.host,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        Text(
                            text = statusText,
                            modifier = Modifier
                                .background(
                                    color = if (isHighlight) {
                                        MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                    } else {
                                        MaterialTheme.colorScheme.outline.copy(alpha = 0.12f)
                                    },
                                    shape = RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 7.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = if (isHighlight) {
                                MaterialTheme.colorScheme.primary
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            },
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        } else {
            SettingsListRow(
                title = "EMQX TLS 地址 (8883)",
                value = tlsUrl.ifBlank { "未设置" },
                onClick = { editField = "tlsUrl" }
            )
            SettingsDivider()
            SettingsListRow(
                title = "EMQX WSS 地址 (8084)",
                value = wssUrl.ifBlank { "未设置" },
                onClick = { editField = "wssUrl" }
            )
            SettingsDivider()
            SettingsListRow(
                title = "MQTT 用户名",
                value = mqttUser.ifBlank { "未设置" },
                onClick = { editField = "mqttUser" }
            )
            SettingsDivider()
            SettingsListRow(
                title = "MQTT 密码",
                value = SettingsFormValidators.maskSecret(mqttPass),
                onClick = { editField = "mqttPass" }
            )
            SettingsDivider()
            SettingsListRow(
                title = "粘贴 JSON 导入",
                desc = "从剪贴板导入 EMQX 配置",
                onClick = {
                    val clip = clipboard.getText()?.text
                    if (!clip.isNullOrBlank()) {
                        viewModel.importEmqxJson(clip)
                    }
                }
            )
        }
        SettingsDivider()
        SettingsListRow(
            title = "端到端加密密钥",
            desc = "点击可重置（重置后需重新扫码绑定）",
            value = settings.remoteAesKey.let { k ->
                if (k.length >= 10) "${k.take(4)}••••${k.takeLast(4)}" else "初始化中"
            },
            onClick = { showResetKeyConfirm = true }
        )
    }

    // 公共服务边界说明（极简淡色副文本）
    Text(
        text = "居家局域网直连优先；公共免费远程节点仅供个人家用轻量远控，不保证 100% 永久可用（SLA）。如需长期高可用，可在上方「高级设置」中切换为自建 MQTT 节点。",
        style = MaterialTheme.typography.labelSmall,
        color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
        modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
    )

    when (editField) {
        "pin" -> SettingsEditDialog(
            title = "远程控制 PIN 码",
            label = "4 位数字 PIN",
            initialValue = pinCode,
            placeholder = "例如 2468",
            hint = "用于扫码配对与切回外出校验",
            keyboardType = KeyboardType.NumberPassword,
            maxLength = 4,
            validate = SettingsFormValidators::validatePin,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                onPinCodeChange(value.trim())
                viewModel.setPinCode(value.trim())
            }
        )
        "publicUrl" -> SettingsEditDialog(
            title = "公网遥控页网址",
            label = "https://...",
            initialValue = publicWebUrl,
            placeholder = AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL,
            hint = "留空使用内置默认地址 ${AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL}",
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validatePublicWebUrl,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                onPublicWebUrlChange(value.trim())
                viewModel.setPublicWebBaseUrl(value.trim())
            }
        )
        "tlsUrl" -> SettingsEditDialog(
            title = "EMQX TLS 地址",
            label = "TLS 地址 (8883)",
            initialValue = tlsUrl,
            placeholder = "ssl://xxx.emqxsl.com:8883",
            hint = "App 端填 ssl://域名:8883",
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validateTlsUrl,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                val clean = value.trim()
                onTlsUrlChange(clean)
                viewModel.saveEmqxManual(clean, wssUrl, mqttUser, mqttPass, pinCode)
            }
        )
        "wssUrl" -> SettingsEditDialog(
            title = "EMQX WSS 地址",
            label = "WSS 地址 (8084)",
            initialValue = wssUrl,
            placeholder = "wss://xxx.emqxsl.com:8084/mqtt",
            hint = "网页端填 wss://域名:8084/mqtt",
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validateWssUrl,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                val clean = value.trim()
                onWssUrlChange(clean)
                viewModel.saveEmqxManual(tlsUrl, clean, mqttUser, mqttPass, pinCode)
            }
        )
        "mqttUser" -> SettingsEditDialog(
            title = "MQTT 用户名",
            label = "用户名",
            initialValue = mqttUser,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                val clean = value.trim()
                onMqttUserChange(clean)
                viewModel.saveEmqxManual(tlsUrl, wssUrl, clean, mqttPass, pinCode)
            }
        )
        "mqttPass" -> SettingsEditDialog(
            title = "MQTT 密码",
            label = "密码",
            initialValue = mqttPass,
            onDismiss = { editField = null },
            onSave = { value ->
                editField = null
                onMqttPassChange(value)
                viewModel.saveEmqxManual(tlsUrl, wssUrl, mqttUser, value, pinCode)
            }
        )
    }
}

// ==================== 网盘与缓存 ====================

@Composable
private fun StorageSection(
    settings: AppSettings,
    openListState: OpenListProcessState,
    cloudMounts: List<OpenListStorageItem>,
    cloudMountBusy: Boolean,
    cacheStats: CacheStatsSnapshot,
    cacheEvicting: Boolean,
    openListUrl: String,
    onOpenListUrlChange: (String) -> Unit,
    openListUser: String,
    onOpenListUserChange: (String) -> Unit,
    openListPass: String,
    onOpenListPassChange: (String) -> Unit,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    var showAdvancedFallback by rememberSaveable { mutableStateOf(false) }
    var showCacheLimitDialog by remember { mutableStateOf(false) }
    var showOpenListAdminDialog by rememberSaveable { mutableStateOf(false) }
    var editWebDavField by remember { mutableStateOf<String?>(null) }

    LaunchedEffect(Unit) {
        viewModel.refreshCacheStats()
    }
    LaunchedEffect(openListState.alive) {
        if (openListState.alive) {
            viewModel.refreshCloudMounts(silent = true)
        }
    }

    val quarkMount = cloudMounts.firstOrNull { it.driver.equals(OpenListLocalApiClient.DRIVER_QUARK, ignoreCase = true) }
    val baiduMount = cloudMounts.firstOrNull { it.driver.equals(OpenListLocalApiClient.DRIVER_BAIDU, ignoreCase = true) }

    SettingsGroupLabel("网盘挂载")
    SettingsGroupCard {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Text(
                    text = "网盘一键登录",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "登录即挂载，不绑也能用",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { viewModel.refreshCloudMounts(silent = false) },
                enabled = !cloudMountBusy,
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    "刷新",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SettingsDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            CloudDriveMountRow(
                name = "夸克网盘",
                mount = quarkMount,
                busy = cloudMountBusy,
                loginButtonLabel = if (quarkMount != null) "更新夸克登录" else "一键登录夸克网盘",
                onLogin = { viewModel.requestCloudRelogin(CloudLoginProvider.QUARK) },
                onUnmount = { m -> viewModel.unmountCloudStorage(m.id, "夸克网盘") }
            )
        }
        SettingsDivider()
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            CloudDriveMountRow(
                name = "百度网盘",
                mount = baiduMount,
                busy = cloudMountBusy,
                loginButtonLabel = if (baiduMount != null) "更新百度登录" else "一键登录百度网盘",
                onLogin = { viewModel.requestCloudRelogin(CloudLoginProvider.BAIDU) },
                onUnmount = { m -> viewModel.unmountCloudStorage(m.id, "百度网盘") }
            )
        }
    }

    SettingsGroupLabel("缓存")
    SettingsGroupCard {
        val limitLabel = SettingsFormValidators.formatCacheLimit(settings.cacheLimitMb)
        val usedLabel = if (cacheStats.usedMb >= 1024) {
            String.format("%.2f GB", cacheStats.usedMb / 1024.0)
        } else {
            "${cacheStats.usedMb} MB"
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = "缓存自动清理",
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(2.dp))
                    InfoHelpButton(onClick = {
                        onShowInfo(
                            "缓存自动清理",
                            "缓存超限时，自动清理最久没听的本地副本，不会删除网盘原文件。"
                        )
                    })
                }
                Text(
                    text = "已用 $usedLabel / 上限 $limitLabel",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            OutlinedButton(
                onClick = { viewModel.evictCacheLruNow() },
                enabled = !cacheEvicting,
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    if (cacheEvicting) "清理中…" else "立即清理",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
        SettingsDivider()
        SettingsListRow(
            title = "缓存上限",
            desc = "超限自动清理最久未听副本，不删网盘原文件",
            value = limitLabel,
            onClick = { showCacheLimitDialog = true }
        )
    }

    if (showCacheLimitDialog) {
        AlertDialog(
            onDismissRequest = { showCacheLimitDialog = false },
            title = { Text("缓存上限") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    CacheLruEvictor.SUPPORTED_LIMIT_OPTIONS_MB.forEach { optMb ->
                        val label = if (optMb <= 0) "不限" else "${optMb / 1024} GB"
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clickable {
                                    viewModel.setCacheLimitMb(optMb)
                                    showCacheLimitDialog = false
                                }
                                .padding(vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = settings.cacheLimitMb == optMb,
                                onClick = {
                                    viewModel.setCacheLimitMb(optMb)
                                    showCacheLimitDialog = false
                                }
                            )
                            Text(text = label, style = MaterialTheme.typography.bodyMedium)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { showCacheLimitDialog = false }) { Text("关闭") }
            }
        )
    }

    val olDot = when (openListState.phase) {
        OpenListPhase.RUNNING -> "🟢"
        OpenListPhase.STARTING -> "🟡"
        OpenListPhase.ERROR -> "🔴"
        else -> "⚪"
    }
    val olStatusLabel = when (openListState.phase) {
        OpenListPhase.RUNNING -> "运行中"
        OpenListPhase.STARTING -> "启动中"
        OpenListPhase.MISSING_BINARY -> "未内置二进制"
        OpenListPhase.ERROR -> "异常已停止"
        OpenListPhase.STOPPED -> "已停止"
    }

    SettingsAdvancedCard(
        expanded = showAdvancedFallback,
        onToggle = { showAdvancedFallback = !showAdvancedFallback },
        subtitle = "OpenList $olStatusLabel · 手动 WebDAV"
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 10.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "$olDot 进程状态：$olStatusLabel",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = openListState.message,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.restartOpenList() },
                    modifier = Modifier.heightIn(min = 34.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "一键重启",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Button(
                    onClick = {
                        viewModel.ensureOpenListStartedForAdmin()
                        showOpenListAdminDialog = true
                    },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 6.dp, vertical = 4.dp)
                ) {
                    Text(
                        "打开管理页 (5244)",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = {
                        if (openListPass.isNotBlank()) {
                            clipboard.setText(AnnotatedString(openListPass))
                            viewModel.showToast("已复制本机 OpenList 管理密码")
                        } else {
                            viewModel.showToast("管理密码尚未初始化完成，请稍候重试")
                        }
                    },
                    modifier = Modifier.heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        "复制管理密码",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = {
                        clipboard.setText(AnnotatedString(OpenListProcessManager.ADMIN_URL))
                        viewModel.showToast("已复制 ${OpenListProcessManager.ADMIN_URL}")
                    },
                    modifier = Modifier.heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 7.dp, vertical = 4.dp)
                ) {
                    Text(
                        "复制入口",
                        style = MaterialTheme.typography.labelSmall,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
        SettingsDivider()
        val localOpenListMode = OpenListBootstrapPolicy.isLocalOpenListUrl(
            openListUrl.ifBlank { OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL }
        )
        SettingsListRow(
            title = "手动 WebDAV 地址",
            value = openListUrl.ifBlank { OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL },
            onClick = { editWebDavField = "url" }
        )
        SettingsDivider()
        SettingsListRow(
            title = "手动 WebDAV 账号",
            value = openListUser.ifBlank { "未设置" },
            onClick = { editWebDavField = "user" }
        )
        SettingsDivider()
        SettingsListRow(
            title = "手动 WebDAV 密码",
            value = when {
                openListPass.isBlank() -> "未设置"
                localOpenListMode -> "已自动托管"
                else -> SettingsFormValidators.maskSecret(openListPass)
            },
            onClick = { editWebDavField = "pass" }
        )
        SettingsDivider()
        SettingsListRow(
            title = "重置本机 OpenList 管理密码",
            desc = "自动生成新密码并同步到 OpenList 与本地 WebDAV 源",
            onClick = { viewModel.resetOpenListPassword() }
        )
        SettingsDivider()
        SettingsListRow(
            title = "测试 WebDAV 连通性",
            desc = "使用当前配置测试连接（本机 OpenList 自动使用已托管凭据）",
            onClick = { viewModel.testOpenListConnection() }
        )
    }

    when (editWebDavField) {
        "url" -> SettingsEditDialog(
            title = "手动 WebDAV 地址",
            label = "WebDAV 地址",
            initialValue = openListUrl,
            placeholder = "http://127.0.0.1:5244/dav",
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validateWebDavUrl,
            onDismiss = { editWebDavField = null },
            onSave = { value ->
                editWebDavField = null
                val clean = value.trim()
                onOpenListUrlChange(clean)
                viewModel.saveOpenListSource(clean, openListUser, openListPass)
            }
        )
        "user" -> SettingsEditDialog(
            title = "手动 WebDAV 账号",
            label = "账号",
            initialValue = openListUser,
            onDismiss = { editWebDavField = null },
            onSave = { value ->
                editWebDavField = null
                val clean = value.trim()
                onOpenListUserChange(clean)
                viewModel.saveOpenListSource(openListUrl, clean, openListPass)
            }
        )
        "pass" -> SettingsEditDialog(
            title = "手动 WebDAV 密码",
            label = "密码",
            initialValue = openListPass,
            onDismiss = { editWebDavField = null },
            onSave = { value ->
                editWebDavField = null
                onOpenListPassChange(value)
                viewModel.saveOpenListSource(openListUrl, openListUser, value)
            }
        )
    }

    if (showOpenListAdminDialog) {
        OpenListAdminWebViewDialog(
            managedPassword = settings.openListAdminPassword.ifBlank { openListPass },
            onDismiss = { showOpenListAdminDialog = false },
            onEnsureOpenListStarted = { viewModel.ensureOpenListStartedForAdmin() },
            awaitOpenListReady = { viewModel.awaitOpenListReadyForAdmin() }
        )
    }
}

@Composable
private fun CloudDriveMountRow(
    name: String,
    mount: OpenListStorageItem?,
    busy: Boolean,
    loginButtonLabel: String,
    onLogin: () -> Unit,
    onUnmount: (OpenListStorageItem) -> Unit
) {
    val isHealthy = mount != null && !mount.disabled &&
        (mount.status.equals("work", ignoreCase = true) || mount.status.isBlank())
    val statusText = when {
        mount == null -> "未挂载"
        mount.disabled -> "已停用（${mount.mountPath}）"
        isHealthy -> "🟢 已挂载（${mount.mountPath}）"
        else -> "🔴 凭证失效：${mount.status.take(24)}"
    }
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = name,
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = statusText,
                style = MaterialTheme.typography.labelSmall,
                color = if (isHealthy) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Button(
                onClick = onLogin,
                enabled = !busy,
                modifier = Modifier.weight(1f).heightIn(min = 38.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    if (busy) "处理中…" else loginButtonLabel,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (mount != null && mount.id > 0L) {
                OutlinedButton(
                    onClick = { onUnmount(mount) },
                    enabled = !busy,
                    modifier = Modifier.heightIn(min = 38.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "解绑",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}
