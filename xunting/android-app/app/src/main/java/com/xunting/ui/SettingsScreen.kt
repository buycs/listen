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
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Info
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Switch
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
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.xunting.AppBrandConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.media.BluetoothDeviceCategory
import com.xunting.media.BluetoothPlaybackPolicy
import com.xunting.remote.LocalWebState
import com.xunting.remote.MqttBridgeState
import com.xunting.remote.MqttConnPhase
import com.xunting.remote.QrCodeGenerator
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.CacheStatsSnapshot
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessManager
import com.xunting.sync.OpenListProcessState
import com.xunting.sync.OpenListStorageItem
import com.xunting.ui.theme.XuntingDimens
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

private enum class SettingsSection(val title: String, val summary: String) {
    PLAYBACK("播放设置", "音量、防拖堂、蓝牙、锁屏"),
    FAMILY_SCHEDULE("角色管理", "多孩角色与排课命名"),
    REMOTE("远程控制", "配对、MQTT、局域网"),
    STORAGE("网盘缓存", "网盘登录与缓存清理"),
    KEEP_ALIVE("后台保活", "权限自检与系统保活"),
    BACKUP("数据备份与恢复", "导出、分享与导入恢复")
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

    Column(modifier = Modifier.fillMaxSize()) {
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
                    .padding(horizontal = XuntingDimens.PageHorizontal)
                    .padding(bottom = 16.dp),
                verticalArrangement = Arrangement.spacedBy(XuntingDimens.CardGap)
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

@Composable
private fun SettingsOverview(
    settings: AppSettings,
    keepAlive: KeepAliveStatus,
    mqttState: MqttBridgeState,
    localWebState: LocalWebState,
    openListState: OpenListProcessState,
    onOpen: (SettingsSection) -> Unit
) {
    val passedCount = listOf(
        keepAlive.hasAllFilesAccess,
        keepAlive.canScheduleExactAlarms,
        keepAlive.ignoringBatteryOptimizations,
        keepAlive.notificationsEnabled
    ).count { it }
    val mqttSummary = when (mqttState.phase) {
        MqttConnPhase.CONNECTED -> "远程已连"
        MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> "远程连接中"
        MqttConnPhase.AUTH_FAILED -> "节点认证失败"
        MqttConnPhase.ERROR -> "远程异常"
        else -> "远程未连"
    }
    val lanSummary = if (localWebState.running) "局域网开" else "局域网关"
    val openListSummary = when (openListState.phase) {
        OpenListPhase.RUNNING -> "OpenList 运行中"
        OpenListPhase.STARTING -> "OpenList 启动中"
        OpenListPhase.ERROR -> "OpenList 异常"
        else -> "OpenList 未运行"
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = XuntingDimens.PageHorizontal, vertical = 12.dp),
        verticalArrangement = Arrangement.spacedBy(XuntingDimens.CardGap)
    ) {
        Text(
            text = "系统设置",
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.SemiBold
        )
        Spacer(modifier = Modifier.height(2.dp))

        SettingsEntryCard(
            title = SettingsSection.PLAYBACK.title,
            summary = "上限 ${settings.headsetMaxVolPercent}% · 拖堂 ${settings.softStopMaxOvertimeMin} 分",
            status = if (settings.loudnessNormEnabled) "响度均衡开" else null,
            onClick = { onOpen(SettingsSection.PLAYBACK) }
        )
        SettingsEntryCard(
            title = SettingsSection.FAMILY_SCHEDULE.title,
            summary = "${if (settings.isMultiRoleEnabled) "已启 ${settings.childRoles.size} 角色" else "单孩模式"} · ${settings.customModeName}",
            status = if (settings.isMultiRoleEnabled) "多孩" else null,
            onClick = { onOpen(SettingsSection.FAMILY_SCHEDULE) }
        )
        SettingsEntryCard(
            title = SettingsSection.REMOTE.title,
            summary = "$mqttSummary · $lanSummary",
            status = when (mqttState.phase) {
                MqttConnPhase.CONNECTED -> "已连接"
                MqttConnPhase.AUTH_FAILED -> "认证失败"
                MqttConnPhase.ERROR -> "异常"
                else -> null
            },
            onClick = { onOpen(SettingsSection.REMOTE) }
        )
        SettingsEntryCard(
            title = SettingsSection.STORAGE.title,
            summary = openListSummary,
            status = when (openListState.phase) {
                OpenListPhase.RUNNING -> "运行中"
                OpenListPhase.ERROR -> "异常"
                else -> null
            },
            onClick = { onOpen(SettingsSection.STORAGE) }
        )
        SettingsEntryCard(
            title = SettingsSection.KEEP_ALIVE.title,
            summary = "$passedCount/4 项已就绪",
            status = if (passedCount == 4) "已完成" else "待处理",
            onClick = { onOpen(SettingsSection.KEEP_ALIVE) }
        )
        SettingsEntryCard(
            title = SettingsSection.BACKUP.title,
            summary = "本地导出 · 分享 · 导入恢复",
            status = null,
            onClick = { onOpen(SettingsSection.BACKUP) }
        )
    }
}

@Composable
private fun SettingsEntryCard(
    title: String,
    summary: String,
    status: String?,
    onClick: () -> Unit
) {
    Card(onClick = onClick, modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 62.dp)
                .padding(horizontal = XuntingDimens.CardPadding, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = title,
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (status != null) {
                        Spacer(modifier = Modifier.width(8.dp))
                        Text(
                            text = status,
                            modifier = Modifier
                                .background(
                                    MaterialTheme.colorScheme.primary.copy(alpha = 0.10f),
                                    RoundedCornerShape(6.dp)
                                )
                                .padding(horizontal = 6.dp, vertical = 2.dp),
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Spacer(modifier = Modifier.height(2.dp))
                Text(
                    text = summary,
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(20.dp)
            )
        }
    }
}

@Composable
private fun SettingsDetailHeader(section: SettingsSection, onBack: () -> Unit) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = 6.dp, end = XuntingDimens.PageHorizontal, top = 4.dp, bottom = 4.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        IconButton(onClick = onBack, modifier = Modifier.size(38.dp)) {
            Icon(
                imageVector = Icons.AutoMirrored.Filled.ArrowBack,
                contentDescription = "返回设置分组",
                modifier = Modifier.size(20.dp)
            )
        }
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(start = 2.dp, end = 12.dp)
        ) {
            Text(
                text = section.title,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = section.summary,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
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
    var dragHeadsetVol by remember { mutableStateOf<Int?>(null) }
    val shownHeadsetVol = dragHeadsetVol ?: settings.headsetMaxVolPercent
    var dragSoftStopMin by remember { mutableStateOf<Int?>(null) }
    val shownSoftStopMin = dragSoftStopMin ?: settings.softStopMaxOvertimeMin
    var showSpeakerPicker by remember { mutableStateOf(false) }
    var pendingBtPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }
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

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "蓝牙耳机安全音量上限",
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "$shownHeadsetVol%",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            WebSlider(
                value = shownHeadsetVol.toFloat(),
                onValueChange = { raw ->
                    dragHeadsetVol = kotlin.math.round(raw).toInt().coerceIn(10, 85)
                },
                valueRange = 10f..85f,
                onValueChangeFinished = {
                    dragHeadsetVol?.let { viewModel.setHeadsetMaxVol(it) }
                    dragHeadsetVol = null
                }
            )
            Text(
                text = "仅耳机生效",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 4.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "软停止最大拖堂阈值",
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.width(4.dp))
                    InfoHelpButton(onClick = {
                        onShowInfo(
                            "软停止最大拖堂阈值",
                            "到点时若本首剩余时长 ≤ 阈值则播完本首，超过则 2 秒渐弱停止并保存断点。"
                        )
                    })
                }
                Text(
                    text = "$shownSoftStopMin 分钟",
                    style = MaterialTheme.typography.titleSmall,
                    color = MaterialTheme.colorScheme.primary,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            WebSlider(
                value = shownSoftStopMin.toFloat(),
                onValueChange = { raw ->
                    dragSoftStopMin = kotlin.math.round(raw).toInt().coerceIn(0, 30)
                },
                valueRange = 0f..30f,
                onValueChangeFinished = {
                    dragSoftStopMin?.let { viewModel.setSoftStopMaxOvertime(it) }
                    dragSoftStopMin = null
                }
            )
            Text(
                text = "超时 2 秒渐弱存断点",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(modifier = Modifier.padding(horizontal = XuntingDimens.CardPadding)) {
            SwitchRow(
                title = "实时响度均衡",
                desc = "平衡音量，防爆音",
                checked = settings.loudnessNormEnabled,
                onCheckedChange = { viewModel.setLoudnessNorm(it) }
            )
            HorizontalDivider()
            SwitchRow(
                title = "蓝牙音箱防自动关机保活",
                desc = "暂停时防音箱休眠",
                checked = settings.btSpeakerKeepAliveEnabled,
                onCheckedChange = { viewModel.setBtSpeakerKeepAlive(it) },
                infoTitle = "蓝牙音箱防自动关机保活",
                infoBody = "仅在连接蓝牙音箱且暂停空闲时生效，每 8 分钟发送 1 秒极低电平保活帧，连接耳机时自动禁用。",
                onShowInfo = onShowInfo
            )
        }
    }

    val btDevices by viewModel.bluetoothAudioDevices.collectAsState()
    LaunchedEffect(Unit) {
        viewModel.refreshBluetoothAudioDevices()
    }
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "蓝牙设备播放状态控制",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold
            )
            SwitchRow(
                title = "蓝牙音箱断开时继续播放",
                desc = "仅指定音箱断开续播",
                checked = settings.btSpeakerContinueOnDisconnect,
                onCheckedChange = { viewModel.setBtSpeakerContinueOnDisconnect(it) },
                infoTitle = "蓝牙音箱断开时继续播放",
                infoBody = "仅指定的居家蓝牙音箱断开时自动切回本机外放继续播放；蓝牙耳机、有线耳机或非指定设备断开一律立即暂停。",
                onShowInfo = onShowInfo
            )
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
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
                    modifier = Modifier.heightIn(min = 36.dp),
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
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable {
                        runWithBluetoothPermission {
                            viewModel.refreshBluetoothAudioDevices()
                            showSpeakerPicker = true
                        }
                    }
                    .padding(vertical = 2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "指定居家蓝牙音箱",
                        style = MaterialTheme.typography.bodyMedium,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    val speakerDisplay = if (settings.homeBtSpeakerMac.isBlank()) {
                        "未指定"
                    } else {
                        val mac = BluetoothPlaybackPolicy.normalizeMac(settings.homeBtSpeakerMac)
                        val tail = if (mac.length >= 5) mac.takeLast(5) else mac
                        "${settings.homeBtSpeakerName.ifBlank { "蓝牙音箱" }}（尾号 $tail）"
                    }
                    Text(
                        text = speakerDisplay,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Icon(
                    imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                    contentDescription = "选择指定居家蓝牙音箱",
                    tint = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            if (showSpeakerPicker) {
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
            HorizontalDivider()
            SwitchRow(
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
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedButton(
                    onClick = { runWithBluetoothPermission { viewModel.testConnectHomeSpeaker() } },
                    enabled = settings.homeBtSpeakerMac.isNotBlank() && !homeTestBusy,
                    modifier = Modifier.heightIn(min = 36.dp),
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
            }
            if (!homeTestMessage.isNullOrBlank()) {
                Text(
                    text = homeTestMessage.orEmpty(),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
            }
            HorizontalDivider()
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "蓝牙音频设备类型标记",
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedButton(
                    onClick = {
                        runWithBluetoothPermission {
                            viewModel.refreshBluetoothAudioDevices(showFeedback = true)
                        }
                    },
                    modifier = Modifier.heightIn(min = 36.dp),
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
            if (btDevices.isEmpty()) {
                Text(
                    text = "连接后自动显示，可手标",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            } else {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    btDevices.forEachIndexed { idx, item ->
                        if (idx > 0) HorizontalDivider()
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
    }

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
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SwitchRow(
                title = "锁屏快捷播控页",
                desc = "播控期亮屏显示",
                checked = settings.lockScreenPlayerEnabled,
                onCheckedChange = { viewModel.setLockScreenPlayerEnabled(it) },
                infoTitle = "锁屏快捷播控页",
                infoBody = "播放、倒计时暂停或手动暂停时，锁屏亮屏自动展示大按钮播控，播完待机不打扰。真我 / OPPO 等机型请开启「显示在其他应用上层」与「锁屏显示」权限。",
                onShowInfo = onShowInfo
            )
            Text(
                text = if (hasOverlayPermission) "上层权限已开启" else "未开上层权限",
                style = MaterialTheme.typography.labelSmall,
                color = if (hasOverlayPermission) MaterialTheme.colorScheme.primary else androidx.compose.ui.graphics.Color(0xFFB26A00),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = {
                        val opened = KeepAliveHelper.openLockScreenAndBackgroundPopupPermissions(context)
                        if (!opened) {
                            viewModel.showToast("无法打开权限设置页，请在系统设置中查找「家庭熏听机」开启相关权限")
                        }
                    },
                    modifier = Modifier.heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        if (hasOverlayPermission) "核对系统权限" else "去开启锁屏弹出权限",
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

// ==================== 多孩与排课设置 ====================

@Composable
private fun FamilyScheduleSection(settings: AppSettings, viewModel: MainViewModel) {
    var showChildRoleManager by remember { mutableStateOf(false) }
    var showRenameCustomModeDialog by remember { mutableStateOf(false) }

    // 多孩角色管理入口：默认（0 或 1 个角色）低打扰展示未启用文案，>=2 个角色自动启用
    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showChildRoleManager = true }
                .padding(XuntingDimens.CardPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "多孩角色管理",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    if (settings.isMultiRoleEnabled) {
                        settings.childRoles.forEach { role ->
                            RoleColorDot(colorHex = role.colorHex, size = 8.dp)
                        }
                        Spacer(modifier = Modifier.width(2.dp))
                    }
                    Text(
                        text = childRoleSummaryText(settings.childRoles),
                        modifier = Modifier.weight(1f, fill = false),
                        style = MaterialTheme.typography.labelSmall,
                        color = if (settings.isMultiRoleEnabled) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "管理多孩角色",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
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

    Card(modifier = Modifier.fillMaxWidth()) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .clickable { showRenameCustomModeDialog = true }
                .padding(XuntingDimens.CardPadding),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(end = 12.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = "自定义排课模式名称",
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "三端同步，最多 8 字",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Text(
                text = settings.customModeName,
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.primary,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = Icons.AutoMirrored.Filled.KeyboardArrowRight,
                contentDescription = "修改自定义排课模式名称",
                tint = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
    }
    if (showRenameCustomModeDialog) {
        var draft by remember(settings.customModeName) { mutableStateOf(settings.customModeName) }
        AlertDialog(
            onDismissRequest = { showRenameCustomModeDialog = false },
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

// ==================== 后台保活 ====================

@Composable
private fun KeepAliveSection(
    status: KeepAliveStatus,
    context: android.content.Context,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val clipboard = LocalClipboardManager.current
    val scope = rememberCoroutineScope()
    val checklistBody = "① 允许完全后台行为 & 允许自启动，关闭睡眠待机优化；\n" +
        "② 多任务界面下滑锁定本应用卡片；\n" +
        "③ 开启系统勿扰模式并静音通知音，避免打断熏听。\n\n" +
        "部分机型路径：设置 → 电池 → 应用耗电管理 / 自启动管理。"

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "权限自检",
                    modifier = Modifier.weight(1f).padding(end = 12.dp),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedButton(
                    onClick = { viewModel.refreshKeepAliveStatus() },
                    modifier = Modifier.heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "重新检测",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            CheckItemRow(
                title = "1. 所有文件访问权限",
                passed = status.hasAllFilesAccess,
                desc = "扫描本地曲库必需",
                actionLabel = "去授权",
                onClick = { KeepAliveHelper.openAllFilesPermission(context) }
            )
            CheckItemRow(
                title = "2. 精准闹钟权限",
                passed = status.canScheduleExactAlarms,
                desc = "熄屏准点唤醒",
                actionLabel = "去授权",
                onClick = { KeepAliveHelper.openExactAlarmPermission(context) }
            )
            CheckItemRow(
                title = "3. 电池优化白名单",
                passed = status.ignoringBatteryOptimizations,
                desc = "防夜间休眠杀后台",
                actionLabel = "去豁免",
                onClick = { KeepAliveHelper.requestIgnoreBatteryOptimizations(context) }
            )
            CheckItemRow(
                title = "4. 通知栏常驻权限",
                passed = status.notificationsEnabled,
                desc = "常驻状态强化保活",
                actionLabel = "去开启",
                onClick = { KeepAliveHelper.openNotificationSettings(context) }
            )

            HorizontalDivider(modifier = Modifier.padding(vertical = 6.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { KeepAliveHelper.openRealmeAutoStartAndBattery(context) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "自启动与后台",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { KeepAliveHelper.openDoNotDisturbSettings(context) },
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 36.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "开启勿扰模式",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp)
                    .clickable { onShowInfo("机型保活必做清单", checklistBody) },
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(
                    modifier = Modifier
                        .weight(1f)
                        .padding(end = 12.dp)
                ) {
                    Text(
                        text = "机型保活必做清单",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "后台、锁卡与勿扰",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                InfoHelpButton(onClick = { onShowInfo("机型保活必做清单", checklistBody) })
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "排错与诊断报告",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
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
                        .heightIn(min = 40.dp),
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
                        .heightIn(min = 40.dp),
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
        contract = ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) viewModel.saveBackupTo(uri)
    }
    val pickBackupLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) viewModel.parseBackupFrom(uri)
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导出备份",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "备份含课表、进度与账本，不含任何密码与网盘凭据",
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
                    onClick = { saveBackupLauncher.launch(viewModel.defaultBackupFileName()) },
                    enabled = !busy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "保存到本地",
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
                                val file = viewModel.exportBackupFileToCache()
                                val uri = FileProvider.getUriForFile(
                                    context,
                                    "${context.packageName}.fileprovider",
                                    file
                                )
                                val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                    type = "application/json"
                                    putExtra(Intent.EXTRA_STREAM, uri)
                                    putExtra(Intent.EXTRA_SUBJECT, file.name)
                                    addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
                                }
                                context.startActivity(Intent.createChooser(sendIntent, "分享备份文件"))
                            }.onFailure { err ->
                                viewModel.showToast("分享备份失败：${err.message ?: "未知错误"}")
                            }
                        }
                    },
                    enabled = !busy,
                    modifier = Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                ) {
                    Text(
                        "分享备份文件",
                        style = MaterialTheme.typography.labelMedium,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Text(
                text = "导入恢复备份",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = "先校验并预览摘要，确认后才会覆盖当前排课与进度",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )
            OutlinedButton(
                onClick = { pickBackupLauncher.launch(arrayOf("*/*")) },
                enabled = !busy,
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 40.dp),
                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Text(
                    "选择备份文件",
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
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

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            SwitchRow(
                title = "公网远程控制（端到端加密）",
                desc = if (settings.mqttMode == "private") "当前：自建节点" else "当前：公共池",
                checked = settings.remoteEnabled,
                onCheckedChange = { viewModel.setRemoteEnabled(it) }
            )

            HorizontalDivider()

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 52.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "设备 ID",
                    modifier = Modifier.padding(end = 12.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = settings.deviceId.ifBlank { "生成中" },
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End
                )
            }

            HorizontalDivider()

            // 当前 4 位随机 PIN 直接展示在远程控制页，支持查看与修改
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = pinCode,
                    onValueChange = onPinCodeChange,
                    label = { Text("远程控制 PIN 码") },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { viewModel.setPinCode(pinCode) },
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "保存",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            HorizontalDivider()

            val statusDot = when (mqttState.phase) {
                MqttConnPhase.CONNECTED -> "🟢"
                MqttConnPhase.CONNECTING, MqttConnPhase.RECONNECTING -> "🟡"
                MqttConnPhase.AUTH_FAILED, MqttConnPhase.ERROR -> "🔴"
                else -> "⚪"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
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
                        val nodeLabel = com.xunting.remote.ConnectionNodeLabels.forAppState(
                            mqttMode = settings.mqttMode,
                            activeNodeId = mqttState.activeNodeId,
                            remoteEnabled = settings.remoteEnabled
                        )
                        Text(
                            text = nodeLabel,
                            modifier = Modifier
                                // 窄屏时优先保证标题完整，节点标签按剩余空间收缩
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

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                OutlinedTextField(
                    value = publicWebUrl,
                    onValueChange = onPublicWebUrlChange,
                    label = { Text("公网遥控页网址") },
                    placeholder = { Text(AppBrandConfig.PUBLIC_WEB_URL_PLACEHOLDER, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                    singleLine = true,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { viewModel.setPublicWebBaseUrl(publicWebUrl) },
                    modifier = Modifier.heightIn(min = 40.dp),
                    contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                ) {
                    Text(
                        "保存",
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Text(
                text = "留空使用内置默认地址 ${AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL}，可填自建公网控制页地址",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis
            )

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
                            // 配对码默认直达内置公网地址（或用户自建地址）；仅开发期两者皆空时才退化为局域网配对码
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

            HorizontalDivider()

            SwitchRow(
                title = "局域网直连服务 (8080)",
                desc = if (localWebState.running) "已运行，见下方地址" else "断外网局域网可控",
                checked = settings.localWebEnabled,
                onCheckedChange = { viewModel.setLocalWebEnabled(it) }
            )
            if (localWebState.running && localWebState.url.isNotBlank()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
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
                        modifier = Modifier.heightIn(min = 36.dp),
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
            SwitchRow(
                title = "在首页隐藏局域网 IP / 入口",
                desc = "仅在设置页显示地址",
                checked = settings.hideLocalWebOnHome,
                onCheckedChange = { viewModel.setHideLocalWebOnHome(it) }
            )
        }
    }

    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val isPool = settings.mqttMode != "private"
            ExpandableHeader(
                title = "远程高级设置",
                subtitle = "节点与 AES 密钥",
                expanded = showAdvanced,
                onToggle = { showAdvanced = !showAdvanced }
            )
            if (showAdvanced) {
                Text(
                    text = "公网 MQTT 节点模式",
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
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

                if (isPool) {
                    HorizontalDivider()
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 52.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "内置公共节点（自动容灾）",
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        TextButton(
                            onClick = { viewModel.switchNextPublicMqttNode() },
                            enabled = settings.remoteEnabled,
                            contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                            modifier = Modifier.heightIn(min = 36.dp)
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
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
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
                    HorizontalDivider()
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f).padding(end = 12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "私有 EMQX 参数",
                                modifier = Modifier.weight(1f, fill = false),
                                style = MaterialTheme.typography.titleSmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Spacer(Modifier.width(4.dp))
                            InfoHelpButton(onClick = {
                                onShowInfo(
                                    "私有 EMQX 格式",
                                    "App 填 ssl://域名:8883，网页端填 wss://域名:8084/mqtt，强制启用 AES-256 加密"
                                )
                            })
                        }
                        OutlinedButton(
                            onClick = {
                                val clip = clipboard.getText()?.text
                                if (!clip.isNullOrBlank()) {
                                    viewModel.importEmqxJson(clip)
                                }
                            },
                            modifier = Modifier.heightIn(min = 36.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                "粘贴 JSON 导入",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    OutlinedTextField(
                        value = tlsUrl,
                        onValueChange = onTlsUrlChange,
                        label = { Text("EMQX TLS 地址 (8883)") },
                        placeholder = { Text("ssl://xxx.emqxsl.com:8883", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = wssUrl,
                        onValueChange = onWssUrlChange,
                        label = { Text("EMQX WSS 地址 (8084)") },
                        placeholder = { Text("wss://xxx.emqxsl.com:8084/mqtt", maxLines = 1, overflow = TextOverflow.Ellipsis) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        OutlinedTextField(
                            value = mqttUser,
                            onValueChange = onMqttUserChange,
                            label = { Text("用户名") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                        OutlinedTextField(
                            value = mqttPass,
                            onValueChange = onMqttPassChange,
                            label = { Text("密码") },
                            singleLine = true,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    Button(
                        onClick = {
                            viewModel.saveEmqxManual(tlsUrl, wssUrl, mqttUser, mqttPass, pinCode)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "保存私有 EMQX 参数并建连",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                HorizontalDivider()

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    val maskedKey = settings.remoteAesKey.let { k ->
                        if (k.length >= 10) "${k.take(4)}••••${k.takeLast(4)} (AES-256)" else "初始化中"
                    }
                    Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                        Text(
                            text = "端到端加密密钥",
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = maskedKey,
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = { showResetKeyConfirm = true },
                        modifier = Modifier.heightIn(min = 36.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "重置密钥",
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
}

// ==================== 网盘与缓存 ====================

@OptIn(ExperimentalLayoutApi::class)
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

    // 主入口：傻瓜式内置 WebView 登录与静默挂载（不绑网盘时纯本地曲库完全可用）
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        text = "网盘一键登录",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "登录即挂载，不绑也能用",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.refreshCloudMounts(silent = false) },
                    enabled = !cloudMountBusy,
                    modifier = Modifier.heightIn(min = 36.dp),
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

            HorizontalDivider()

            CloudDriveMountRow(
                name = "夸克网盘",
                mount = quarkMount,
                busy = cloudMountBusy,
                loginButtonLabel = if (quarkMount != null) "更新夸克登录" else "一键登录夸克网盘",
                onLogin = { viewModel.requestCloudRelogin(CloudLoginProvider.QUARK) },
                onUnmount = { m -> viewModel.unmountCloudStorage(m.id, "夸克网盘") }
            )

            HorizontalDivider()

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

    // 阶段 4：落盘网盘缓存 LRU 上限管理
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            val limitLabel = if (settings.cacheLimitMb <= 0) "不限" else "${settings.cacheLimitMb / 1024} GB"
            val usedLabel = if (cacheStats.usedMb >= 1024) {
                String.format("%.2f GB", cacheStats.usedMb / 1024.0)
            } else {
                "${cacheStats.usedMb} MB"
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "缓存自动清理",
                            modifier = Modifier.weight(1f, fill = false),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(Modifier.width(4.dp))
                        InfoHelpButton(onClick = {
                            onShowInfo(
                                "缓存自动清理",
                                "缓存超限时，自动清理最久没听的本地副本，不会删除网盘原文件。"
                            )
                        })
                    }
                    Text(
                        text = "超限自动清理副本",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                OutlinedButton(
                    onClick = { viewModel.evictCacheLruNow() },
                    enabled = !cacheEvicting,
                    modifier = Modifier.heightIn(min = 36.dp),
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
            Text(
                text = "已用 $usedLabel / 上限 $limitLabel",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CacheLruEvictor.SUPPORTED_LIMIT_OPTIONS_MB.forEach { optMb ->
                    val label = if (optMb <= 0) "不限" else "${optMb / 1024}G"
                    FilterChip(
                        selected = settings.cacheLimitMb == optMb,
                        onClick = { viewModel.setCacheLimitMb(optMb) },
                        label = {
                            Text(
                                label,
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

    // 兜底入口：高级网盘管理（折叠，保留原有 5244 管理后台与手动 WebDAV 表单）
    Card(modifier = Modifier.fillMaxWidth()) {
        Column(
            modifier = Modifier.padding(XuntingDimens.CardPadding),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            ExpandableHeader(
                title = "高级网盘管理",
                subtitle = "OpenList $olStatusLabel",
                expanded = showAdvancedFallback,
                onToggle = { showAdvancedFallback = !showAdvancedFallback }
            )
            if (showAdvancedFallback) {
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
                        modifier = Modifier.heightIn(min = 36.dp),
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
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            runCatching {
                                context.startActivity(
                                    Intent(Intent.ACTION_VIEW, Uri.parse(OpenListProcessManager.ADMIN_URL))
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.onFailure {
                                viewModel.showToast("未找到可用浏览器，请手动访问 ${OpenListProcessManager.ADMIN_URL}")
                            }
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "打开管理页 (5244)",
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
                        modifier = Modifier.heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "复制入口",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                HorizontalDivider()

                Text(
                    text = "手动 WebDAV",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                OutlinedTextField(
                    value = openListUrl,
                    onValueChange = onOpenListUrlChange,
                    label = { Text("WebDAV 地址") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = openListUser,
                        onValueChange = onOpenListUserChange,
                        label = { Text("账号") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    OutlinedTextField(
                        value = openListPass,
                        onValueChange = onOpenListPassChange,
                        label = { Text("密码") },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Button(
                        onClick = {
                            viewModel.saveOpenListSource(openListUrl, openListUser, openListPass)
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "保存配置",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    OutlinedButton(
                        onClick = {
                            viewModel.saveOpenListSource(openListUrl, openListUser, openListPass)
                            viewModel.testOpenListConnection()
                        },
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Text(
                            "测试连通性",
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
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
                modifier = Modifier.weight(1f).heightIn(min = 40.dp),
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
                    modifier = Modifier.heightIn(min = 40.dp),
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

// ==================== 共用行组件 ====================

@Composable
private fun InfoHelpButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    Box(
        modifier = modifier
            .size(28.dp)
            .clip(RoundedCornerShape(14.dp))
            .clickable(onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = Icons.Outlined.Info,
            contentDescription = "查看说明",
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(16.dp)
        )
    }
}

@Composable
private fun CheckItemRow(
    title: String,
    passed: Boolean,
    desc: String,
    actionLabel: String,
    onClick: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp, top = 4.dp, bottom = 4.dp)
        ) {
            Text(
                text = (if (passed) "✅ " else "⚠️ ") + title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (!passed) {
            Button(
                onClick = onClick,
                modifier = Modifier.heightIn(min = 36.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Text(
                text = "已就绪",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

@Composable
private fun SwitchRow(
    title: String,
    desc: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    infoTitle: String? = null,
    infoBody: String? = null,
    onShowInfo: ((String, String) -> Unit)? = null
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp, top = 6.dp, bottom = 6.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    style = MaterialTheme.typography.bodyMedium,
                    fontWeight = FontWeight.Medium,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (infoTitle != null && infoBody != null && onShowInfo != null) {
                    Spacer(Modifier.width(4.dp))
                    InfoHelpButton(onClick = { onShowInfo(infoTitle, infoBody) })
                }
            }
            Text(
                text = desc,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun ExpandableHeader(
    title: String,
    subtitle: String,
    expanded: Boolean,
    onToggle: () -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 52.dp)
            .clickable(onClick = onToggle),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp)
        ) {
            Text(
                text = title,
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Icon(
            imageVector = if (expanded) Icons.Default.KeyboardArrowUp else Icons.Default.KeyboardArrowDown,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp)
        )
    }
}
