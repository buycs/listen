package com.xunting.ui

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.xunting.AppBrandConfig
import com.xunting.data.prefs.AppSettings
import com.xunting.media.AudioBoostLevel
import com.xunting.media.BluetoothDeviceCategory
import com.xunting.media.BluetoothPlaybackPolicy
import com.xunting.ui.theme.LocalHearthColors
import kotlin.math.roundToInt

/**
 * 系统设置 → 播放设置（L2，1:1 对齐 hearth-app-flagship.html）：
 * 1 张主卡（耳机安全音量上限 / 到点后最多续播 / 本机外放扩音 / 音量自动平衡 / 音频淡入淡出 / 锁屏快捷播控页）+ 底部「进阶」→「居家蓝牙联动」。
 */
@Composable
internal fun PlaybackSecuritySection(
    settings: AppSettings,
    viewModel: MainViewModel,
    onOpenBluetoothAdvanced: () -> Unit,
    onShowInfo: (String, String) -> Unit
) {
    val pb by viewModel.playbackState.collectAsState()
    val homeNetworkText by viewModel.homeNetworkDisplayText.collectAsState()
    var showHeadphoneSheet by remember { mutableStateOf(false) }
    var showSoftStopSheet by remember { mutableStateOf(false) }
    var showSpeakerBoostSheet by remember { mutableStateOf(false) }

    val headphoneLimit = settings.headsetMaxVolPercent.coerceIn(10, 85)
    val softStopMin = settings.softStopMaxOvertimeMin.coerceIn(0, 30)
    val boostBypassed = pb.audioOutput.speakerBoostBypassedByExternalDevice &&
        settings.speakerBoostLevel != AudioBoostLevel.OFF
    val btSubtitle = buildString {
        append(settings.homeBtSpeakerName.ifBlank { "未指定音箱" })
        if (homeNetworkText.isNotBlank()) {
            append(" · ")
            append(homeNetworkText)
        }
    }

    SettingsGroupCard {
        SettingsListRow(
            title = "耳机安全音量上限",
            desc = "仅蓝牙/有线耳机生效",
            value = "$headphoneLimit%",
            onClick = { showHeadphoneSheet = true }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "到点后最多续播",
            desc = "超时渐弱停止并保存断点",
            value = "$softStopMin 分钟",
            infoTitle = "到点后最多续播",
            infoBody = "到点时若本首剩余时长 ≤ 阈值则播完本首，超过则 2 秒渐弱停止并保存断点。",
            onShowInfo = onShowInfo,
            onClick = { showSoftStopSheet = true }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "本机外放扩音",
            desc = "仅外放生效，连耳机或蓝牙自动避让",
            value = if (boostBypassed) "已避让" else settings.speakerBoostLevel.label,
            valueColor = if (boostBypassed) MaterialTheme.colorScheme.tertiary else null,
            onClick = { showSpeakerBoostSheet = true }
        )
        SettingsDivider(start = 15.dp)
        SettingsSwitchRow(
            title = "音量自动平衡",
            desc = "拉平不同专辑音量差",
            checked = settings.loudnessNormEnabled,
            onCheckedChange = { viewModel.setLoudnessNorm(it) }
        )
        SettingsDivider(start = 15.dp)
        SettingsSwitchRow(
            title = "音频淡入淡出",
            desc = "开播渐入，定时结束渐弱",
            checked = settings.audioFadeEnabled,
            onCheckedChange = { viewModel.setAudioFadeEnabled(it) }
        )
        SettingsDivider(start = 15.dp)
        LockScreenPlayerInlineRow(
            enabled = settings.lockScreenPlayerEnabled,
            onToggle = { viewModel.setLockScreenPlayerEnabled(it) },
            onShowInfo = onShowInfo,
            onOpenPermissionFallbackToast = {
                viewModel.showToast("请在系统设置中为「${AppBrandConfig.APP_DISPLAY_NAME}」开启上层显示与锁屏显示权限")
            }
        )
    }

    SettingsGroupLabel("进阶")
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Speaker,
            iconTone = SettingsBadgeTone.Accent,
            title = "居家蓝牙联动",
            desc = btSubtitle,
            onClick = onOpenBluetoothAdvanced
        )
    }

    if (showHeadphoneSheet) {
        HeadphoneLimitSheet(
            value = headphoneLimit,
            onValueChange = { viewModel.setHeadsetMaxVol(it) },
            onDismiss = { showHeadphoneSheet = false }
        )
    }
    if (showSoftStopSheet) {
        SoftStopSheet(
            value = softStopMin,
            onValueChange = { viewModel.setSoftStopMaxOvertime(it) },
            onDismiss = { showSoftStopSheet = false }
        )
    }
    if (showSpeakerBoostSheet) {
        SpeakerBoostSheet(
            level = settings.speakerBoostLevel,
            bypassedByExternal = boostBypassed,
            onSelectLevel = { viewModel.setSpeakerBoostLevel(it) },
            onDismiss = { showSpeakerBoostSheet = false }
        )
    }
}

/**
 * 系统设置 → 播放设置 → 居家蓝牙联动（L3，合并 1 张主卡 7 行，100% 对齐 Demo）。
 */
@Composable
internal fun PlaybackBluetoothSubPage(
    settings: AppSettings,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    val context = LocalContext.current
    val homeNetworkText by viewModel.homeNetworkDisplayText.collectAsState()
    val homeTestMessage by viewModel.homeSpeakerTestMessage.collectAsState()
    val homeTestBusy by viewModel.homeSpeakerTestBusy.collectAsState()
    val btDevices by viewModel.bluetoothAudioDevices.collectAsState()

    var showSpeakerPicker by remember { mutableStateOf(false) }
    var showDeviceTypeSheet by remember { mutableStateOf(false) }
    var pendingBtPermissionAction by remember { mutableStateOf<(() -> Unit)?>(null) }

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

    LaunchedEffect(Unit) {
        viewModel.refreshBluetoothAudioDevices()
    }

    val speakerDisplay = if (settings.homeBtSpeakerMac.isBlank()) {
        "未指定"
    } else {
        settings.homeBtSpeakerName.ifBlank { "蓝牙音箱" }
    }
    val testDesc = homeTestMessage ?: "验证指定音箱蓝牙连通"

    SettingsGroupCard {
        SettingsSwitchRow(
            title = "防止音箱自动休眠",
            desc = "暂停空闲保持唤醒，连耳机不生效",
            checked = settings.btSpeakerKeepAliveEnabled,
            onCheckedChange = { viewModel.setBtSpeakerKeepAlive(it) },
            infoTitle = "防止音箱自动休眠",
            infoBody = "仅在连接蓝牙音箱且暂停空闲时生效，每 8 分钟发送 1 秒极低电平保活帧，连接耳机时自动禁用。",
            onShowInfo = onShowInfo
        )
        SettingsDivider(start = 15.dp)
        SettingsSwitchRow(
            title = "指定音箱断开续播",
            desc = "居家音箱断开切外放，耳机仍暂停",
            checked = settings.btSpeakerContinueOnDisconnect,
            onCheckedChange = { viewModel.setBtSpeakerContinueOnDisconnect(it) },
            infoTitle = "指定音箱断开续播",
            infoBody = "仅指定的居家蓝牙音箱断开时自动切回本机外放继续播放；蓝牙耳机、有线耳机或非指定设备断开一律立即暂停。",
            onShowInfo = onShowInfo
        )
        SettingsDivider(start = 15.dp)
        SettingsActionRow(
            title = "居家 Wi-Fi 指纹",
            desc = homeNetworkText
        ) {
            HearthPillButton(
                text = if (settings.isHomeNetworkConfigured) "更新" else "绑定",
                onClick = { viewModel.captureCurrentWifiAsHome() },
                variant = HearthButtonVariant.Secondary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "指定居家蓝牙音箱",
            desc = "当前：$speakerDisplay",
            value = "更换",
            onClick = {
                runWithBluetoothPermission {
                    viewModel.refreshBluetoothAudioDevices()
                    showSpeakerPicker = true
                }
            }
        )
        SettingsDivider(start = 15.dp)
        SettingsSwitchRow(
            title = "回家自动连指定音箱",
            desc = "连上居家 Wi-Fi 自动回连",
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
        SettingsDivider(start = 15.dp)
        SettingsActionRow(
            title = "测试连接音箱",
            desc = testDesc
        ) {
            HearthPillButton(
                text = if (homeTestBusy) "连接中…" else "测试",
                onClick = {
                    runWithBluetoothPermission { viewModel.testConnectHomeSpeaker() }
                },
                variant = HearthButtonVariant.Primary,
                enabled = settings.homeBtSpeakerMac.isNotBlank() && !homeTestBusy,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)
        val manualCount = btDevices.count { it.isManualOverride }
        SettingsListRow(
            title = "设备类型标记",
            desc = if (manualCount > 0) "已标记 $manualCount 台" else "区分蓝牙音箱与耳机",
            value = "管理",
            onClick = {
                runWithBluetoothPermission {
                    viewModel.refreshBluetoothAudioDevices()
                    showDeviceTypeSheet = true
                }
            }
        )
    }

    if (showSpeakerPicker) {
        BluetoothSpeakerPickerSheet(
            btDevices = btDevices,
            currentSpeakerMac = settings.homeBtSpeakerMac,
            onSelect = { mac, name ->
                viewModel.setHomeBtSpeaker(mac, name)
                showSpeakerPicker = false
            },
            onClear = {
                viewModel.setHomeBtSpeaker("", "")
                showSpeakerPicker = false
            },
            onDismiss = { showSpeakerPicker = false }
        )
    }

    if (showDeviceTypeSheet) {
        BluetoothDeviceTypeSheet(
            btDevices = btDevices,
            onRefresh = {
                runWithBluetoothPermission {
                    viewModel.refreshBluetoothAudioDevices(showFeedback = true)
                }
            },
            onSetCategory = { mac, cat -> viewModel.setBtDeviceCategory(mac, cat) },
            onDismiss = { showDeviceTypeSheet = false }
        )
    }
}

/** 耳机安全音量上限底部弹层 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun HeadphoneLimitSheet(
    value: Int,
    onValueChange: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val presets = listOf(50, 60, 75, 85)
    HearthBottomSheet(
        title = "耳机安全音量上限",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = "$value%",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = 36.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
            )
            Text(
                text = "10% ～ 85%，仅蓝牙/有线耳机生效",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = 12.5.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsStepperIconButton(
                    icon = HearthIcons.Minus,
                    contentDescription = "减小耳机安全音量上限",
                    enabled = value > 10,
                    onClick = { onValueChange((value - 5).coerceIn(10, 85)) }
                )
                WebSlider(
                    value = value.coerceIn(10, 85).toFloat(),
                    onValueChange = { raw ->
                        val snapped = ((raw - 10f) / 5f).roundToInt() * 5 + 10
                        onValueChange(snapped.coerceIn(10, 85))
                    },
                    valueRange = 10f..85f,
                    step = 5f,
                    allowTapToJump = true,
                    containerHeight = 32.dp,
                    modifier = Modifier.weight(1f)
                )
                SettingsStepperIconButton(
                    icon = HearthIcons.Plus,
                    contentDescription = "增大耳机安全音量上限",
                    enabled = value < 85,
                    onClick = { onValueChange((value + 5).coerceIn(10, 85)) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                presets.forEach { preset ->
                    val selected = value == preset
                    val fg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) colors.primaryContainer else colors.background)
                            .border(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) colors.primary else extended.line,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { onValueChange(preset) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "$preset%",
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) fg else colors.onSurface,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/** 到点后最多续播底部弹层 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoftStopSheet(
    value: Int,
    onValueChange: (Int) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val presets = listOf(0, 5, 10, 15, 30)
    HearthBottomSheet(
        title = "到点后最多续播",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(
                text = if (value <= 0) "0 分钟（准时停止）" else "$value 分钟",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = if (value <= 0) 26.sp else 36.sp,
                lineHeight = 40.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum")
            )
            Text(
                text = "0 ～ 30 分钟，超时渐弱停止并保存断点",
                modifier = Modifier.fillMaxWidth(),
                textAlign = TextAlign.Center,
                fontSize = 12.5.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                SettingsStepperIconButton(
                    icon = HearthIcons.Minus,
                    contentDescription = "减小续播上限",
                    enabled = value > 0,
                    onClick = { onValueChange((value - 1).coerceIn(0, 30)) }
                )
                WebSlider(
                    value = value.coerceIn(0, 30).toFloat(),
                    onValueChange = { raw -> onValueChange(raw.roundToInt().coerceIn(0, 30)) },
                    valueRange = 0f..30f,
                    step = 1f,
                    allowTapToJump = true,
                    containerHeight = 32.dp,
                    modifier = Modifier.weight(1f)
                )
                SettingsStepperIconButton(
                    icon = HearthIcons.Plus,
                    contentDescription = "增大续播上限",
                    enabled = value < 30,
                    onClick = { onValueChange((value + 1).coerceIn(0, 30)) }
                )
            }
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                presets.forEach { preset ->
                    val selected = value == preset
                    val fg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .heightIn(min = 38.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(if (selected) colors.primaryContainer else colors.background)
                            .border(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) colors.primary else extended.line,
                                shape = RoundedCornerShape(12.dp)
                            )
                            .clickable { onValueChange(preset) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${preset}分",
                            fontSize = 13.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) fg else colors.onSurface,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/** 本机外放扩音 4 档单选底部弹层 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SpeakerBoostSheet(
    level: AudioBoostLevel,
    bypassedByExternal: Boolean,
    onSelectLevel: (AudioBoostLevel) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val activeFg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
    HearthBottomSheet(
        title = "本机外放扩音",
        subtitle = "仅外放生效，连接耳机或蓝牙自动避让",
        onDismissRequest = onDismiss
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (bypassedByExternal) {
                HearthNoticeBanner(
                    text = "当前已连接耳机或蓝牙，扩音已自动避让",
                    tone = HearthChipTone.AmberSoft,
                    icon = HearthIcons.Info
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(16.dp))
            ) {
                AudioBoostLevel.entries.forEachIndexed { idx, opt ->
                    if (idx > 0) SettingsDivider(start = 15.dp)
                    val selected = level == opt
                    val desc = when (opt) {
                        AudioBoostLevel.OFF -> "保持系统原声输出"
                        AudioBoostLevel.MILD -> "轻度提亮人声，适合安静室内"
                        AudioBoostLevel.OUTDOOR -> "明显增强响度，适合客厅活动"
                        AudioBoostLevel.MAX -> "最大动态增益，适合嘈杂环境"
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .heightIn(min = 54.dp)
                            .background(if (selected) colors.primaryContainer else colors.background)
                            .clickable {
                                onSelectLevel(opt)
                                onDismiss()
                            }
                            .padding(horizontal = 15.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = opt.label,
                                fontSize = 15.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (selected) activeFg else colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = desc,
                                fontSize = 12.sp,
                                color = if (selected) activeFg.copy(alpha = 0.8f) else extended.ink3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = HearthIcons.Check,
                                contentDescription = "已选中",
                                tint = activeFg,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 合并为单行：锁屏快捷播控页 + 权限态副标 + （未开权限时附 32dp 开启）+ HearthSwitch */
@Composable
private fun LockScreenPlayerInlineRow(
    enabled: Boolean,
    onToggle: (Boolean) -> Unit,
    onShowInfo: (String, String) -> Unit,
    onOpenPermissionFallbackToast: () -> Unit
) {
    val context = LocalContext.current
    val lifecycleOwner = LocalLifecycleOwner.current
    var hasOverlayPermission by remember { mutableStateOf(KeepAliveHelper.canDrawOverlays(context)) }
    DisposableEffect(lifecycleOwner) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) {
                hasOverlayPermission = KeepAliveHelper.canDrawOverlays(context)
            }
        }
        lifecycleOwner.lifecycle.addObserver(observer)
        onDispose { lifecycleOwner.lifecycle.removeObserver(observer) }
    }

    val openPermission: () -> Unit = {
        val opened = KeepAliveHelper.openLockScreenAndBackgroundPopupPermissions(context)
        if (!opened) onOpenPermissionFallbackToast()
    }

    SettingsActionRow(
        title = "锁屏快捷播控页",
        desc = if (hasOverlayPermission) "上层显示权限已开启" else "未开上层权限",
        infoTitle = "锁屏快捷播控页",
        infoBody = "播放、倒计时暂停或手动暂停时，锁屏亮屏自动展示大按钮播控。真我 / OPPO 等机型请开启「显示在其他应用上层」与「锁屏显示」权限。",
        onShowInfo = onShowInfo,
        onClick = if (hasOverlayPermission) openPermission else null
    ) {
        if (!hasOverlayPermission) {
            HearthPillButton(
                text = "开启",
                onClick = openPermission,
                variant = HearthButtonVariant.Primary,
                height = 32.dp,
                fontSize = 12f,
                horizontalPadding = 11.dp
            )
        }
        HearthSwitch(
            checked = enabled,
            onCheckedChange = onToggle
        )
    }
}

/** 蓝牙设备类型标记底部弹层（顶栏自带刷新按钮） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BluetoothDeviceTypeSheet(
    btDevices: List<BluetoothAudioDeviceUiItem>,
    onRefresh: () -> Unit,
    onSetCategory: (String, BluetoothDeviceCategory) -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthBottomSheet(
        title = "设备类型标记",
        subtitle = "手动纠正音箱与耳机识别，断开策略更准确",
        onDismissRequest = onDismiss,
        trailingAction = {
            CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onRefresh),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Refresh,
                        contentDescription = "刷新蓝牙设备",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 400.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (btDevices.isEmpty()) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 20.dp),
                    horizontalAlignment = Alignment.CenterHorizontally,
                    verticalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Text(
                        text = "暂无已配对蓝牙音频设备，请先在系统蓝牙配对或点右上角刷新",
                        fontSize = 13.sp,
                        color = extended.ink3,
                        textAlign = TextAlign.Center
                    )
                    HearthPillButton(
                        text = "刷新设备列表",
                        icon = HearthIcons.Refresh,
                        onClick = onRefresh,
                        variant = HearthButtonVariant.Secondary,
                        height = 36.dp,
                        fontSize = 12.5f,
                        horizontalPadding = 14.dp
                    )
                }
            } else {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.background)
                        .border(1.dp, extended.line, RoundedCornerShape(16.dp))
                ) {
                    btDevices.forEachIndexed { idx, item ->
                        if (idx > 0) SettingsDivider(start = 14.dp)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 14.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = item.name,
                                    fontSize = 14.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${item.macAddress} · ${if (item.isManualOverride) "手动" else "自动"}",
                                    fontSize = 12.sp,
                                    color = if (item.isManualOverride) colors.primary else extended.ink3,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            HearthSegmentedControl(
                                options = listOf("音箱", "耳机"),
                                selectedIndex = if (item.effectiveCategory == BluetoothDeviceCategory.HEADPHONES) 1 else 0,
                                onSelect = { seg ->
                                    val next = if (seg == 1) BluetoothDeviceCategory.HEADPHONES else BluetoothDeviceCategory.SPEAKER
                                    if (item.effectiveCategory != next || !item.isManualOverride) {
                                        onSetCategory(item.macAddress, next)
                                    }
                                },
                                modifier = Modifier.width(120.dp),
                                height = 34.dp,
                                fontSize = 12.5f
                            )
                        }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun BluetoothSpeakerPickerSheet(
    btDevices: List<BluetoothAudioDeviceUiItem>,
    currentSpeakerMac: String,
    onSelect: (mac: String, name: String) -> Unit,
    onClear: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val normalizedCurrent = BluetoothPlaybackPolicy.normalizeMac(currentSpeakerMac)

    HearthBottomSheet(
        title = "指定居家蓝牙音箱",
        subtitle = "仅指定音箱断开时允许切外放续播",
        onDismissRequest = onDismiss,
        footer = if (currentSpeakerMac.isNotBlank()) {
            {
                HearthPillButton(
                    text = "清除指定",
                    onClick = onClear,
                    variant = HearthButtonVariant.DangerSoft,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
                HearthPillButton(
                    text = "关闭",
                    onClick = onDismiss,
                    variant = HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
            }
        } else {
            null
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = 360.dp)
                .verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (btDevices.isEmpty()) {
                Text(
                    text = "暂无已配对蓝牙音频设备",
                    fontSize = 13.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(vertical = 12.dp)
                )
            } else {
                btDevices.forEach { item ->
                    val selected = BluetoothPlaybackPolicy.normalizeMac(item.macAddress) == normalizedCurrent
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(14.dp))
                            .background(
                                if (selected) colors.primaryContainer.copy(alpha = 0.72f)
                                else colors.surfaceVariant.copy(alpha = 0.55f)
                            )
                            .clickable { onSelect(item.macAddress, item.name) }
                            .padding(horizontal = 14.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        Icon(
                            imageVector = HearthIcons.Speaker,
                            contentDescription = null,
                            tint = if (selected) colors.primary else colors.onSurfaceVariant,
                            modifier = Modifier.size(18.dp)
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = item.name,
                                fontSize = 14.5.sp,
                                fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = item.macAddress,
                                fontSize = 12.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (selected) {
                            Icon(
                                imageVector = HearthIcons.Check,
                                contentDescription = "已选中",
                                tint = colors.primary,
                                modifier = Modifier.size(18.dp)
                            )
                        }
                    }
                }
            }
        }
    }
}
