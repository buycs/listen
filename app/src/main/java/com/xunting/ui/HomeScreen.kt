package com.xunting.ui

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearOutSlowInEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.StartOffset
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.expandVertically
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.shrinkVertically
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.AppBrandConfig
import com.xunting.data.db.ScheduleMode
import com.xunting.data.model.ChildRole
import com.xunting.domain.onboarding.HomeOnboardingStep
import com.xunting.domain.schedule.ScheduleSlotTemplatePolicy
import com.xunting.data.prefs.AppSettings
import com.xunting.domain.schedule.ScheduleModeResolver
import com.xunting.media.AudioBoostLevel
import com.xunting.media.AudioOutputState
import com.xunting.media.AudioOutputType
import com.xunting.media.PlaybackUiState
import com.xunting.media.QueueItemUi
import com.xunting.remote.ConnectionNodeLabels
import com.xunting.remote.DeviceEnv
import com.xunting.remote.MqttConnPhase
import com.xunting.sync.CloudAuthAlertItem
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import java.time.LocalDate
import java.time.LocalDateTime
import kotlin.math.abs
import kotlin.math.roundToInt

/**
 * 首页顶栏状态副标精简规则（统一压至 3 个字以内，避免窄屏或大字体挤压标题）。
 */
internal fun resolveHomeTopBarStatusSubtitle(
    schedulePaused: Boolean,
    isLongHoliday: Boolean,
    hasTodayMode: Boolean
): String = when {
    schedulePaused -> "暂停中"
    isLongHoliday -> "假期中"
    hasTodayMode -> "排课中"
    else -> "无排课"
}

private fun homeModeLabel(mode: ScheduleMode, customModeName: String): String =
    ScheduleModeResolver.displayName(mode, customModeName)

/** 对齐 Web v230 audioOutputDetailText()：组合输出通道类型与真实设备名 */
private fun formatAudioOutputDetail(output: AudioOutputState): String {
    val name = output.deviceName.trim()
    val withName = { base: String -> if (name.isNotEmpty() && name != base) "$base · $name" else base }
    return when (output.outputType) {
        AudioOutputType.BT_SPEAKER -> withName("蓝牙音箱")
        AudioOutputType.BT_HEADSET -> withName("蓝牙耳机")
        AudioOutputType.WIRED_HEADSET -> withName("有线耳机")
        AudioOutputType.SPEAKER -> if (name.isNotEmpty()) name else "手机外放"
    }
}

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    onOpenSchedules: () -> Unit = {},
    onOpenLibrary: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {},
    onNavigateToAudioSettings: () -> Unit = {},
    onNavigateToRemoteSettings: () -> Unit = {},
    onOpenLedger: () -> Unit = {},
    onOpenRoleLedger: (ChildRole) -> Unit = {}
) {
    val pb by viewModel.playbackState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val todaySec by viewModel.todayListenSeconds.collectAsState()
    val todayRoleMinutes by viewModel.todayRoleMinutes.collectAsState()
    val localWebState by viewModel.localWebState.collectAsState()
    val mqttState by viewModel.mqttState.collectAsState()
    val deviceEnv by viewModel.deviceEnvironment.collectAsState()
    val scheduleUi by viewModel.scheduleUi.collectAsState()
    val keepAliveStatus by viewModel.keepAliveStatus.collectAsState()
    val cloudAuthAlerts by viewModel.cloudAuthAlerts.collectAsState()
    val onboardingDecision by viewModel.homeOnboardingDecision.collectAsState()
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    LaunchedEffect(Unit) {
        viewModel.refreshScheduleUi()
    }

    // 分钟级刷新时钟（下一场倒计时精准到分钟，绝不每秒触发网络/MQTT）
    var nowMinute by remember { mutableStateOf(LocalDateTime.now()) }
    LaunchedEffect(Unit) {
        while (true) {
            delay(30_000L)
            nowMinute = LocalDateTime.now()
        }
    }

    // 临时暂停 / 定时停止倒计时本地每秒刷新（仅激活时运行）
    val sleepTimerEndAt = pb.sleepTimerEndAtMs
    val tempPauseResumeAtMs = pb.tempPauseResumeAtMs
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleepTimerEndAt, tempPauseResumeAtMs) {
        if (sleepTimerEndAt <= 0L && tempPauseResumeAtMs == null) return@LaunchedEffect
        nowMs = System.currentTimeMillis()
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    val scheduleNowSec = nowMs / 1000L
    val schedulePaused = scheduleUi.control.isEffectivelyPaused(scheduleNowSec)
    val todayMode = if (scheduleUi.slots.any { !it.mode.isLegacyMode() } || scheduleUi.slots.isEmpty()) {
        ScheduleModeResolver.resolveActiveTable(scheduleUi.control, scheduleNowSec)?.toScheduleMode()
    } else {
        ScheduleModeResolver.resolveModeForDay(
            scheduleUi.control,
            scheduleUi.configs,
            ScheduleModeResolver.dayOfWeekBit(LocalDate.now()),
            scheduleNowSec
        )
    }
    val customModeName = scheduleUi.customModeName

    // 顶栏副标精简至 3 字以内，避免与来源行重复展示或在小屏下折行挤压主标
    val statusSubtitle = resolveHomeTopBarStatusSubtitle(
        schedulePaused = schedulePaused,
        isLongHoliday = scheduleUi.control.isLongHoliday,
        hasTodayMode = todayMode != null
    )
    val statusDotColor = when {
        schedulePaused -> colors.tertiary
        todayMode == null -> extended.offline
        else -> colors.primary
    }

    val sleepTimerActive = pb.sleepTimerEndAtMs > 0L || pb.sleepTimerStopAfterTrack
    val abLoopActive = pb.abLoop.active
    val abLoopArmed = pb.abLoop.aMs > 0L
    val tempPauseActive = pb.tempPauseResumeAtMs != null
    val canTempPause = pb.playing || tempPauseActive
    val boostSelected = settings.speakerBoostLevel
    val boostBypassed = pb.audioOutput.speakerBoostBypassedByExternalDevice && boostSelected != AudioBoostLevel.OFF

    // 来源行（Eyebrow）严格对齐 Web v230 playerEyebrowText()：状态 · 排课模式 · 计划时段名 · 软停止提示
    val activeModeLabel = when {
        scheduleUi.control.isHolidayMode -> homeModeLabel(ScheduleMode.HOLIDAY, customModeName)
        todayMode != null -> homeModeLabel(todayMode, customModeName)
        else -> ""
    }
    val eyebrowText = remember(
        pb.playing,
        tempPauseActive,
        pb.activeScheduleName,
        activeModeLabel,
        pb.softStopPendingFinish
    ) {
        buildList {
            add(
                when {
                    tempPauseActive -> "临时暂停中"
                    pb.playing -> "正在播放"
                    else -> "已暂停"
                }
            )
            val schedName = pb.activeScheduleName?.trim().orEmpty()
            if (schedName.isNotEmpty()) {
                if (activeModeLabel.isNotEmpty() && !schedName.contains(activeModeLabel)) {
                    add(activeModeLabel)
                }
                add(schedName)
            }
            if (pb.softStopPendingFinish) {
                add("本首播完即停")
            }
        }.joinToString(" · ")
    }

    var showPlaylist by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showSpeedSheet by remember { mutableStateOf(false) }
    var showDailyTargetDialog by remember { mutableStateOf(false) }
    var drawerOpen by rememberSaveable { mutableStateOf(false) }
    var expandTitle by remember { mutableStateOf(false) }

    val track = pb.activeTrack
    val dur = (track?.durationMs ?: 0L).coerceAtLeast(1L)
    val pos = (track?.positionMs ?: 0L).coerceIn(0L, dur)

    // 外层 Column 固定吸顶顶栏（不透明底色 + statusBarsPadding），正文区独立裁切滚动杜绝穿帮
    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(colors.background)
    ) {
        // 1. 固定不透明顶栏：品牌徽标 + 第一行「拾级伴听 ● 状态」+ 第二行「日计不足，岁计有余」+ 右侧三件套（公网短胶囊 + 纯 Wi-Fi 图标 + 月亮）
        val publicNodeLabel = ConnectionNodeLabels.publicNodeChipLabel(
            mqttMode = settings.mqttMode,
            activeNodeId = mqttState.activeNodeId,
            remoteEnabled = settings.remoteEnabled,
            phase = mqttState.phase
        )
        val publicNodeDotColor = when {
            !settings.remoteEnabled -> extended.offline
            mqttState.phase == MqttConnPhase.CONNECTED -> colors.primary
            mqttState.phase == MqttConnPhase.CONNECTING || mqttState.phase == MqttConnPhase.RECONNECTING -> colors.tertiary
            mqttState.phase == MqttConnPhase.AUTH_FAILED || mqttState.phase == MqttConnPhase.ERROR -> colors.error
            else -> extended.offline
        }
        val lanUrl = localWebState.url.takeIf { localWebState.running && it.isNotBlank() }
        val wifiOnline = deviceEnv.env in setOf(
            DeviceEnv.HOME_WIFI,
            DeviceEnv.OUTSIDE_WIFI,
            DeviceEnv.WIFI_UNSET
        ) || !lanUrl.isNullOrBlank()
        HomeBrandTopBar(
            statusSubtitle = statusSubtitle,
            statusDotColor = statusDotColor,
            publicNodeLabel = publicNodeLabel,
            publicNodeDotColor = publicNodeDotColor,
            wifiOnline = wifiOnline,
            isDarkTheme = isDarkTheme,
            onToggleTheme = onToggleTheme,
            onClickPublicNode = onNavigateToRemoteSettings,
            onClickWifi = {
                if (!lanUrl.isNullOrBlank()) {
                    clipboard.setText(AnnotatedString(lanUrl))
                    viewModel.showToast("已复制局域网地址：$lanUrl")
                } else if (wifiOnline) {
                    viewModel.showToast(
                        if (settings.localWebEnabled) "当前已连 Wi-Fi，正在获取局域网地址"
                        else "当前已连 Wi-Fi（未开启局域网直连）"
                    )
                } else {
                    viewModel.showToast("当前未连接 Wi-Fi（${deviceEnv.label}）")
                }
            }
        )

        // 下方滚动区严格 clipToBounds()，防止封面与文字滚动穿入状态栏/挖孔区
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
                .clipToBounds()
                .background(
                    Brush.verticalGradient(
                        colors = listOf(extended.bgGlowTop, colors.background),
                        startY = 0f,
                        endY = 480f
                    )
                )
        ) {
            Column(
                modifier = Modifier
                    .fillMaxSize()
                    .verticalScroll(rememberScrollState())
                    .padding(bottom = XuntingDimens.FloatingNavBottomSpace)
            ) {
                // 2. 首页顶部「单条接力」3 步上手引导（Step 1 时抑制重复的权限告警条）
                HomeOnboardingGuideBanner(
                    banner = onboardingDecision.banner,
                    onAction = { step ->
                        when (step) {
                            HomeOnboardingStep.PERMISSIONS -> onNavigateToSettings()
                            HomeOnboardingStep.RESOURCES -> onOpenLibrary()
                            HomeOnboardingStep.SCHEDULE -> onOpenSchedules()
                            HomeOnboardingStep.NONE -> Unit
                        }
                    }
                )
                // 条件告警横幅（单行省略 + 右侧动作，杜绝挤压折行）
                HomeAlertBanners(
                    canScheduleExactAlarms = keepAliveStatus.canScheduleExactAlarms ||
                        onboardingDecision.suppressPermissionAlertBanner,
                    cloudAuthAlerts = cloudAuthAlerts,
                    lastAlertMessage = pb.lastAlertMessage,
                    onOpenExactAlarmPermission = { KeepAliveHelper.openExactAlarmPermission(context) },
                    onCloudRelogin = { providerKey ->
                        if (!viewModel.requestCloudReloginByKey(providerKey)) {
                            onNavigateToSettings()
                        }
                    },
                    onClearAlert = { viewModel.clearAlert() }
                )

                // 假期模式轻量防忘提醒（仅开启时显示，一键切回常规或点击跳转排课）
                if (scheduleUi.control.isHolidayMode) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = XuntingDimens.PageHorizontal)
                            .padding(top = 8.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(colors.primaryContainer.copy(alpha = 0.7f))
                            .clickable { onOpenSchedules() }
                            .padding(horizontal = 12.dp, vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = HearthIcons.Sun,
                            contentDescription = null,
                            tint = colors.onPrimaryContainer,
                            modifier = Modifier.size(16.dp)
                        )
                        Text(
                            text = "当前为假期模式",
                            modifier = Modifier.weight(1f),
                            fontSize = 13.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onPrimaryContainer,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        HearthCompactPill(
                            height = 28.dp,
                            containerColor = colors.surface,
                            horizontalPadding = 10.dp,
                            onClick = { viewModel.setHolidayMode(false) }
                        ) {
                            Text(
                                text = "切回常规",
                                fontSize = 12.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }

                // 3 & 4. 炉边声学主角区 + 音量轻白甲板
                HomePlayerDeckSection(
                    pb = pb,
                    settings = settings,
                    eyebrowText = eyebrowText,
                    tempPauseActive = tempPauseActive,
                    sleepTimerActive = sleepTimerActive,
                    boostSelected = boostSelected,
                    boostBypassed = boostBypassed,
                    nowMs = nowMs,
                    expandTitle = expandTitle,
                    dur = dur,
                    pos = pos,
                    onToggleExpandTitle = { expandTitle = !expandTitle },
                    onSeekTo = { viewModel.seekTo(it) },
                    onOpenPlaylist = {
                        if (pb.queue.isNotEmpty()) showPlaylist = true
                        else viewModel.showToast("当前没有播放列表")
                    },
                    onPreviousTrack = { viewModel.previousTrack() },
                    onTogglePlayPause = { viewModel.togglePlayPause() },
                    onNextTrack = { viewModel.nextTrack() },
                    onOpenSleepTimer = { showSleepTimer = true },
                    onOpenSpeedSheet = { showSpeedSheet = true },
                    onNavigateToAudioSettings = onNavigateToAudioSettings,
                    onToggleLoudnessNorm = { viewModel.setLoudnessNorm(!settings.loudnessNormEnabled) },
                    onSetVolume = { viewModel.setVolume(it) }
                )

                // 5. 临时暂停琥珀倒计时条
                pb.tempPauseResumeAtMs?.takeIf { it > 0L }?.let { resumeAtMs ->
                    HomeTempPauseBanner(
                        resumeAtMs = resumeAtMs,
                        nowMs = nowMs,
                        onResumeNow = { viewModel.cancelTempPause(true) },
                        onCancelResume = { viewModel.cancelTempPause(false) }
                    )
                }

                // 6. 精听工具折叠抽屉
                HomeFineListenDrawer(
                    drawerOpen = drawerOpen,
                    onToggleDrawer = { drawerOpen = !drawerOpen },
                    abLoopActive = abLoopActive,
                    abLoopArmed = abLoopArmed,
                    tempPauseActive = tempPauseActive,
                    tempPauseMinutes = pb.tempPauseMinutes,
                    canTempPause = canTempPause,
                    onRewind10s = { viewModel.rewind10s() },
                    onToggleAbLoop = { viewModel.toggleAbLoop() },
                    onPauseTemporarily = { viewModel.pauseTemporarily(it) }
                )

                // 7 & 8. 今日熏听 + 下一场预告（无框留白 + 发丝线分隔）
                HomeTodayListenAndNextSection(
                    settings = settings,
                    todaySec = todaySec,
                    todayRoleMinutes = todayRoleMinutes,
                    scheduleUi = scheduleUi,
                    schedulePaused = schedulePaused,
                    customModeName = customModeName,
                    nowMinute = nowMinute,
                    onOpenDailyTargetDialog = { showDailyTargetDialog = true },
                    onOpenLedger = onOpenLedger,
                    onOpenRoleLedger = onOpenRoleLedger,
                    onOpenSchedules = onOpenSchedules,
                    onToggleSchedulePaused = {
                        if (schedulePaused) viewModel.setSchedulePaused(false, null)
                        else viewModel.setSchedulePaused(true, endOfTodayEpoch())
                    }
                )

                // 8.5 局域网遥控地址卡片（仅「局域网直连 8080」开启且运行中时显示）
                HomeLanRemoteCard(
                    enabled = settings.localWebEnabled,
                    running = localWebState.running,
                    lanUrl = localWebState.url,
                    onCopy = { url ->
                        clipboard.setText(AnnotatedString(url))
                        viewModel.showToast("已复制局域网地址：$url")
                    }
                )

                // 9. 盲操提示
                Text(
                    text = "长按音量键或双击耳机线控，可回退 10 秒",
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = XuntingDimens.PageHorizontal)
                        .padding(top = 22.dp),
                    fontSize = 12.sp,
                    color = extended.ink3,
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }

    // 修改每日熏听目标弹窗（单孩模式）— HearthDialog + HearthTextField + 饱满实心按钮
    if (showDailyTargetDialog) {
        HomeDailyTargetDialog(
            initialTargetMinutes = settings.dailyTargetMinutes,
            onDismiss = { showDailyTargetDialog = false },
            onSave = { target ->
                viewModel.setDailyTargetMinutes(target)
                showDailyTargetDialog = false
            }
        )
    }

    // 播放列表弹层（HearthBottomSheet + 二次确认清空）
    if (showPlaylist && pb.queue.isNotEmpty()) {
        PlaylistSheet(
            queue = pb.queue,
            currentIndex = pb.queueIndex,
            scheduleName = pb.activeScheduleName,
            onPlay = { viewModel.playQueueItem(it) },
            onClearQueue = { viewModel.clearPlaybackQueue() },
            onDismiss = { showPlaylist = false }
        )
    }

    // 定时关闭弹层（HearthBottomSheet）
    if (showSleepTimer) {
        SleepTimerSheet(
            endAtMs = pb.sleepTimerEndAtMs,
            stopAfterTrack = pb.sleepTimerStopAfterTrack,
            onSetMinutes = { viewModel.setSleepTimer(it) },
            onSetFinishTrack = { viewModel.setSleepTimerFinishTrack() },
            onCancel = { viewModel.cancelSleepTimer() },
            onDismiss = { showSleepTimer = false }
        )
    }

    // 声音与速度弹层（HearthBottomSheet，1:1 对齐 Web v230）
    if (showSpeedSheet) {
        SoundAndSpeedSheet(
            speed = pb.speed,
            loudnessNormEnabled = settings.loudnessNormEnabled,
            audioOutput = pb.audioOutput,
            onAdjustSpeed = { viewModel.adjustSpeed(it) },
            onSetSpeed = { viewModel.setSpeed(it) },
            onToggleLoudnessNorm = { viewModel.setLoudnessNorm(it) },
            onDismiss = { showSpeedSheet = false }
        )
    }
}

/**
 * 播控页专用品牌顶栏：
 * - 第一行：主标「拾级伴听」紧跟无框轻字排课状态（圆点 + 文本，单行不折行）
 * - 第二行：固定品牌口号「日计不足，岁计有余」
 * - 右侧三件套：公网节点短胶囊 + 纯 Wi-Fi 状态图标 + 月亮/太阳（日夜切换）图标
 */
@Composable
private fun HomeBrandTopBar(
    statusSubtitle: String,
    statusDotColor: Color,
    publicNodeLabel: String,
    publicNodeDotColor: Color,
    wifiOnline: Boolean,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onClickPublicNode: () -> Unit,
    onClickWifi: () -> Unit
) {
    val extended = LocalHearthColors.current
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .background(colors.background)
            .statusBarsPadding()
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = XuntingDimens.PageHorizontal, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(30.dp)
                    .clip(RoundedCornerShape(9.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(colors.primary, extended.accentDeep)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.BrandMark,
                    contentDescription = null,
                    tint = colors.onPrimary,
                    modifier = Modifier.size(17.dp)
                )
            }

            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(1.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = AppBrandConfig.APP_DISPLAY_NAME,
                        fontSize = 15.5.sp,
                        lineHeight = 19.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (statusSubtitle.isNotBlank()) {
                        Row(
                            modifier = Modifier.weight(1f, fill = false),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(statusDotColor)
                            )
                            Text(
                                text = statusSubtitle,
                                fontSize = 11.sp,
                                lineHeight = 14.sp,
                                color = colors.onSurfaceVariant,
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
                Text(
                    text = "日计不足，岁计有余",
                    fontSize = 11.sp,
                    lineHeight = 14.sp,
                    color = extended.ink3,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            // 右侧三件套：对齐全站 HearthTopBar 统一规格（34dp 高/直径、17dp 图标、6dp 间距）
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                HearthCompactPill(
                    height = 34.dp,
                    shape = CircleShape,
                    containerColor = colors.surface,
                    borderColor = extended.line,
                    horizontalPadding = 8.dp,
                    contentGap = 4.dp,
                    onClick = onClickPublicNode
                ) {
                    Box(
                        modifier = Modifier
                            .size(6.dp)
                            .clip(CircleShape)
                            .background(publicNodeDotColor)
                    )
                    Text(
                        text = publicNodeLabel,
                        fontSize = 11.sp,
                        lineHeight = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(
                            width = 1.dp,
                            color = if (wifiOnline) colors.primary.copy(alpha = 0.28f) else extended.line,
                            shape = CircleShape
                        )
                        .clickable(onClick = onClickWifi),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Wifi,
                        contentDescription = if (wifiOnline) "Wi-Fi 已连接" else "Wi-Fi 未连接",
                        tint = if (wifiOnline) colors.primary else extended.offline,
                        modifier = Modifier.size(17.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, extended.line, CircleShape)
                        .clickable(onClick = onToggleTheme),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDarkTheme) HearthIcons.Sun else HearthIcons.Moon,
                        contentDescription = if (isDarkTheme) "切换日间暖纸" else "切换夜间暖暗",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

/**
 * 播控页底部条件局域网遥控地址卡片：仅在「局域网直连（8080）」开启且服务运行中时渲染，关闭时彻底隐藏不占位。
 */
@Composable
private fun HomeLanRemoteCard(
    enabled: Boolean,
    running: Boolean,
    lanUrl: String,
    onCopy: (String) -> Unit
) {
    if (!enabled || !running || lanUrl.isBlank()) return
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthSurfaceCard(
        cornerRadius = 16.dp,
        modifier = Modifier
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 18.dp),
        onClick = { onCopy(lanUrl) }
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            SettingsIconBadge(
                icon = HearthIcons.Wifi,
                tone = SettingsBadgeTone.Accent,
                size = 34.dp
            )
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Text(
                    text = lanUrl,
                    fontSize = 14.sp,
                    lineHeight = 19.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = "同一 Wi-Fi 下手机浏览器打开即可遥控",
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            SettingsCopyIconButton(
                contentDescription = "复制局域网地址",
                onClick = { onCopy(lanUrl) },
                modifier = Modifier
                    .background(colors.surfaceVariant, CircleShape)
            )
        }
    }
}

/** 顶部条件告警横幅区（拆分独立 Composable 降低主函数 DEX 寄存器压力） */
@Composable
private fun HomeAlertBanners(
    canScheduleExactAlarms: Boolean,
    cloudAuthAlerts: List<CloudAuthAlertItem>,
    lastAlertMessage: String?,
    onOpenExactAlarmPermission: () -> Unit,
    onCloudRelogin: (String) -> Unit,
    onClearAlert: () -> Unit
) {
    if (canScheduleExactAlarms && cloudAuthAlerts.isEmpty() && lastAlertMessage == null) return
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 6.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (!canScheduleExactAlarms) {
            HearthNoticeBanner(
                text = "未开启闹钟权限，锁屏排课可能延迟",
                tone = HearthChipTone.DangerSoft,
                actionLabel = "去开启",
                onAction = onOpenExactAlarmPermission
            )
        }
        if (cloudAuthAlerts.isNotEmpty()) {
            val alertLabels = cloudAuthAlerts.joinToString("、") { it.providerLabel }
            val handleCloudRelogin: () -> Unit = {
                val first = cloudAuthAlerts.first()
                onCloudRelogin(first.providerKey)
            }
            HearthNoticeBanner(
                text = "${alertLabels}登录已过期",
                tone = HearthChipTone.DangerSoft,
                actionLabel = "重新扫码",
                onAction = handleCloudRelogin,
                onClick = handleCloudRelogin
            )
        }
        lastAlertMessage?.let { alert ->
            HearthNoticeBanner(
                text = alert,
                tone = HearthChipTone.AmberSoft,
                onDismiss = onClearAlert
            )
        }
    }
}

/** 炉边声学主角区 + 音量轻白甲板 */
@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun HomePlayerDeckSection(
    pb: PlaybackUiState,
    settings: AppSettings,
    eyebrowText: String,
    tempPauseActive: Boolean,
    sleepTimerActive: Boolean,
    boostSelected: AudioBoostLevel,
    boostBypassed: Boolean,
    nowMs: Long,
    expandTitle: Boolean,
    dur: Long,
    pos: Long,
    onToggleExpandTitle: () -> Unit,
    onSeekTo: (Long) -> Unit,
    onOpenPlaylist: () -> Unit,
    onPreviousTrack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onOpenSleepTimer: () -> Unit,
    onOpenSpeedSheet: () -> Unit,
    onNavigateToAudioSettings: () -> Unit,
    onToggleLoudnessNorm: () -> Unit,
    onSetVolume: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val track = pb.activeTrack

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 14.dp)
    ) {
        // Eyebrow 来源行：三竖条动态音浪 + 状态 · 排课模式 · 时段名 + 队列序号
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            PlayingWaveIndicator(
                isPlaying = pb.playing,
                isTempPaused = tempPauseActive
            )
            Text(
                text = eyebrowText,
                modifier = Modifier.weight(1f),
                fontSize = 12.5.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            if (pb.queueTotal > 0) {
                HearthCompactPill(
                    height = 22.dp,
                    containerColor = colors.surfaceVariant,
                    horizontalPadding = 8.dp
                ) {
                    Text(
                        text = "${pb.queueIndex + 1} / ${pb.queueTotal}",
                        fontSize = 11.5.sp,
                        lineHeight = 14.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }

        // 专辑徽标 + 曲名与路径
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(56.dp)
                    .shadow(
                        elevation = if (extended.isDark) 8.dp else 10.dp,
                        shape = RoundedCornerShape(16.dp),
                        clip = false,
                        ambientColor = colors.primary.copy(alpha = 0.25f),
                        spotColor = colors.primary.copy(alpha = 0.25f)
                    )
                    .clip(RoundedCornerShape(16.dp))
                    .background(
                        Brush.linearGradient(
                            colors = listOf(extended.playEmblemStart, extended.playEmblemEnd)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Book,
                    contentDescription = null,
                    tint = extended.playEmblemTint,
                    modifier = Modifier.size(28.dp)
                )
            }

            Column(
                modifier = Modifier
                    .weight(1f)
                    .padding(end = 2.dp)
                    .clickable(enabled = track != null, onClick = onToggleExpandTitle)
            ) {
                Text(
                    text = track?.title ?: "当前无播放曲目",
                    fontSize = 20.sp,
                    lineHeight = 27.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = if (expandTitle) 2 else 1,
                    overflow = if (expandTitle) TextOverflow.Ellipsis else TextOverflow.Clip,
                    modifier = if (expandTitle) {
                        Modifier.fillMaxWidth()
                    } else {
                        Modifier
                            .fillMaxWidth()
                            .basicMarquee(
                                initialDelayMillis = 800,
                                repeatDelayMillis = 1500,
                                velocity = 36.dp
                            )
                    }
                )
                Row(
                    modifier = Modifier.padding(top = 3.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(5.dp)
                ) {
                    Icon(
                        imageVector = HearthIcons.Folder,
                        contentDescription = null,
                        tint = extended.ink3,
                        modifier = Modifier.size(14.dp)
                    )
                    Text(
                        text = track?.folderPath ?: "可前往「资源」点播音频",
                        fontSize = 13.sp,
                        lineHeight = 17.sp,
                        color = extended.ink3,
                        maxLines = 1,
                        softWrap = false,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }

        // 防误触进度条 + 三列时间行（左已播 / 中剩余 / 右总长）
        var dragPosMs by remember(track?.id) { mutableStateOf<Long?>(null) }
        val shownPos = dragPosMs ?: pos
        val totalDurMs = if (track != null) dur else 0L
        val remainingMs = if (track != null && track.durationMs > 0L) {
            (dur - shownPos).coerceAtLeast(0L)
        } else {
            null
        }
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp)
        ) {
            WebSlider(
                value = if (track != null) shownPos.toFloat() / dur.toFloat() else 0f,
                onValueChange = { ratio -> dragPosMs = (ratio * dur).toLong().coerceIn(0L, dur) },
                onValueChangeFinished = {
                    dragPosMs?.let(onSeekTo)
                    dragPosMs = null
                },
                enabled = track != null,
                allowTapToJump = false,
                requireThumbOrLongPressDrag = true,
                containerHeight = 32.dp
            )
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 2.dp)
            ) {
                Text(
                    text = formatMs(shownPos),
                    modifier = Modifier.align(Alignment.CenterStart),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
                val abCenterText = when {
                    pb.abLoop.active -> "A ${formatMs(pb.abLoop.aMs)} – B ${formatMs(pb.abLoop.bMs)}"
                    pb.abLoop.aMs > 0L -> "已设 A 点 ${formatMs(pb.abLoop.aMs)}"
                    else -> null
                }
                if (abCenterText != null) {
                    Text(
                        text = abCenterText,
                        modifier = Modifier.align(Alignment.Center),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.primary,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                } else if (remainingMs != null) {
                    Text(
                        text = "-${formatMs(remainingMs)}",
                        modifier = Modifier.align(Alignment.Center),
                        fontSize = 12.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = extended.ink3,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Text(
                    text = formatMs(totalDurMs),
                    modifier = Modifier.align(Alignment.CenterEnd),
                    fontSize = 12.sp,
                    lineHeight = 16.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        // 5 键主控行（拆分为独立 Composable 压薄 HomePlayerDeckSection 寄存器峰值）
        val ringProgress = if (track != null) (shownPos.toFloat() / dur.toFloat()).coerceIn(0f, 1f) else 0f
        HomeTransportDeckRow(
            hasTrack = track != null,
            ringProgress = ringProgress,
            isPlaying = pb.playing,
            tempPauseActive = tempPauseActive,
            sleepTimerActive = sleepTimerActive,
            onOpenPlaylist = onOpenPlaylist,
            onPreviousTrack = onPreviousTrack,
            onTogglePlayPause = onTogglePlayPause,
            onNextTrack = onNextTrack,
            onOpenSleepTimer = onOpenSleepTimer
        )

        // 单行状态芯片行（对齐 Web v231：外环下方留 14dp，每颗精确 30dp 高禁用撑高）
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(6.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            val outputIcon = when (pb.audioOutput.outputType) {
                AudioOutputType.BT_HEADSET, AudioOutputType.WIRED_HEADSET -> HearthIcons.Headphones
                AudioOutputType.BT_SPEAKER, AudioOutputType.SPEAKER -> HearthIcons.Speaker
            }
            val deviceLabel = pb.audioOutput.deviceName.ifBlank { "手机外放" }
            HearthChip(
                text = deviceLabel,
                icon = outputIcon,
                trailingIcon = HearthIcons.ChevronDown,
                tone = HearthChipTone.Surface,
                height = 30.dp,
                horizontalPadding = 11.dp,
                fontSize = 12f,
                modifier = Modifier.weight(1f, fill = false),
                onClick = onOpenSpeedSheet
            )
            HearthChip(
                text = "%.2fx".format(pb.speed),
                icon = HearthIcons.Gauge,
                tone = if (abs(pb.speed - 1.0f) > 0.02f) HearthChipTone.AccentSoft else HearthChipTone.Surface,
                height = 30.dp,
                horizontalPadding = 11.dp,
                fontSize = 12f,
                onClick = onOpenSpeedSheet
            )
            if (sleepTimerActive) {
                val remainMs = (pb.sleepTimerEndAtMs - nowMs).coerceAtLeast(0L)
                HearthChip(
                    text = if (pb.sleepTimerStopAfterTrack) "播完停" else formatMs(remainMs),
                    icon = HearthIcons.Timer,
                    tone = HearthChipTone.AccentSoft,
                    height = 30.dp,
                    horizontalPadding = 11.dp,
                    fontSize = 12f,
                    onClick = onOpenSleepTimer
                )
            }
            if (boostSelected != AudioBoostLevel.OFF) {
                HearthChip(
                    text = if (boostBypassed) "扩音已避让" else "扩音·${boostSelected.label}",
                    tone = if (boostBypassed) HearthChipTone.AmberSoft else HearthChipTone.AccentSoft,
                    height = 30.dp,
                    horizontalPadding = 11.dp,
                    fontSize = 12f,
                    onClick = onNavigateToAudioSettings
                )
            }
        }

        // 4. 音量轻白甲板（拆分为独立 Composable 压薄 HomePlayerDeckSection 寄存器峰值）
        HomeVolumeDeckCard(
            currentVolumePercent = pb.audioOutput.currentVolumePercent,
            loudnessNormEnabled = settings.loudnessNormEnabled,
            onToggleLoudnessNorm = onToggleLoudnessNorm,
            onSetVolume = onSetVolume
        )
    }
}

/** 5 键主控行：[播放列表] [上一首] [72dp主播放键+86dp进度外环] [下一首] [定时] */
@Composable
private fun HomeTransportDeckRow(
    hasTrack: Boolean,
    ringProgress: Float,
    isPlaying: Boolean,
    tempPauseActive: Boolean,
    sleepTimerActive: Boolean,
    onOpenPlaylist: () -> Unit,
    onPreviousTrack: () -> Unit,
    onTogglePlayPause: () -> Unit,
    onNextTrack: () -> Unit,
    onOpenSleepTimer: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 14.dp),
        horizontalArrangement = Arrangement.SpaceBetween,
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenPlaylist),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.QueueList,
                contentDescription = "播放列表",
                tint = colors.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .clickable(onClick = onPreviousTrack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.SkipPrev,
                contentDescription = "上一首",
                tint = colors.onSurface,
                modifier = Modifier.size(28.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(86.dp)
                .clickable(
                    indication = null,
                    interactionSource = remember { MutableInteractionSource() },
                    onClick = onTogglePlayPause
                ),
            contentAlignment = Alignment.Center
        ) {
            Canvas(modifier = Modifier.size(86.dp)) {
                val strokePx = 1.75.dp.toPx()
                val ringDiameter = 78.5.dp.toPx()
                val inset = (size.width - ringDiameter) / 2f
                val arcTopLeft = Offset(inset, inset)
                val arcSize = Size(ringDiameter, ringDiameter)
                drawArc(
                    color = extended.lineStrong,
                    startAngle = -90f,
                    sweepAngle = 360f,
                    useCenter = false,
                    topLeft = arcTopLeft,
                    size = arcSize,
                    style = Stroke(width = strokePx, cap = StrokeCap.Round)
                )
                if (hasTrack && ringProgress > 0f) {
                    drawArc(
                        color = colors.primary,
                        startAngle = -90f,
                        sweepAngle = 360f * ringProgress,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(width = strokePx, cap = StrokeCap.Round)
                    )
                }
            }
            Box(
                modifier = Modifier
                    .size(72.dp)
                    .shadow(
                        elevation = if (extended.isDark) 10.dp else 12.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = colors.primary.copy(alpha = 0.35f),
                        spotColor = colors.primary.copy(alpha = 0.35f)
                    )
                    .clip(CircleShape)
                    .background(
                        Brush.verticalGradient(
                            colors = listOf(colors.primary, extended.accentDeep)
                        )
                    ),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = if (isPlaying && !tempPauseActive) {
                        HearthIcons.PauseSolid
                    } else {
                        HearthIcons.PlaySolid
                    },
                    contentDescription = if (isPlaying && !tempPauseActive) "暂停" else "播放",
                    tint = colors.onPrimary,
                    modifier = Modifier.size(30.dp)
                )
            }
        }
        Box(
            modifier = Modifier
                .size(54.dp)
                .clip(CircleShape)
                .clickable(onClick = onNextTrack),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.SkipNext,
                contentDescription = "下一首",
                tint = colors.onSurface,
                modifier = Modifier.size(28.dp)
            )
        }
        Box(
            modifier = Modifier
                .size(46.dp)
                .clip(CircleShape)
                .clickable(onClick = onOpenSleepTimer),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Timer,
                contentDescription = "定时关闭",
                tint = if (sleepTimerActive) colors.primary else colors.onSurfaceVariant,
                modifier = Modifier.size(22.dp)
            )
            if (sleepTimerActive) {
                Box(
                    modifier = Modifier
                        .align(Alignment.BottomCenter)
                        .padding(bottom = 5.dp)
                        .size(4.dp)
                        .clip(CircleShape)
                        .background(colors.primary)
                )
            }
        }
    }
}

/** 播控状态行左侧三竖条动态音浪（对齐 Web .eq：12×12dp，仅播放态启用动画） */
@Composable
private fun PlayingWaveIndicator(
    isPlaying: Boolean,
    isTempPaused: Boolean,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val active = isPlaying && !isTempPaused
    val barColor = when {
        active -> colors.primary
        isTempPaused -> colors.tertiary.copy(alpha = 0.72f)
        else -> extended.offline.copy(alpha = 0.75f)
    }
    if (active) {
        val transition = rememberInfiniteTransition(label = "playingWaveEq")
        val s1 by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(0)
            ),
            label = "waveBar1"
        )
        val s2 by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(220)
            ),
            label = "waveBar2"
        )
        val s3 by transition.animateFloat(
            initialValue = 0.35f,
            targetValue = 1f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 550, easing = FastOutSlowInEasing),
                repeatMode = RepeatMode.Reverse,
                initialStartOffset = StartOffset(440)
            ),
            label = "waveBar3"
        )
        Row(
            modifier = modifier.size(width = 12.dp, height = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(5.dp * s1 + 1.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(11.dp * s2 + 1.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(7.dp * s3 + 1.5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
        }
    } else {
        Row(
            modifier = modifier.size(width = 12.dp, height = 12.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp),
            verticalAlignment = Alignment.Bottom
        ) {
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(5.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(9.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
            Box(
                modifier = Modifier
                    .width(2.5.dp)
                    .height(6.dp)
                    .clip(RoundedCornerShape(2.dp))
                    .background(barColor)
            )
        }
    }
}

/** 音量轻白甲板（对齐 Web .vol-deck：12/10/8dp 内边距，音量自动平衡 26dp 与左侧严格中线对齐） */
@Composable
private fun HomeVolumeDeckCard(
    currentVolumePercent: Int,
    loudnessNormEnabled: Boolean,
    onToggleLoudnessNorm: () -> Unit,
    onSetVolume: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var dragVolume by remember { mutableStateOf<Int?>(null) }
    val shownVolume = dragVolume ?: currentVolumePercent
    HearthSurfaceCard(
        cornerRadius = 18.dp,
        modifier = Modifier.padding(top = 14.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 10.dp, bottom = 8.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 4.dp),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "播放音量 $shownVolume%",
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
                HearthChip(
                    text = "音量自动平衡 · ${if (loudnessNormEnabled) "开" else "关"}",
                    icon = HearthIcons.Wave,
                    tone = if (loudnessNormEnabled) {
                        HearthChipTone.AccentSoft
                    } else {
                        HearthChipTone.SurfaceVariant
                    },
                    height = 26.dp,
                    horizontalPadding = 10.dp,
                    fontSize = 11.5f,
                    onClick = onToggleLoudnessNorm
                )
            }
            Spacer(modifier = Modifier.height(4.dp))
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(34.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable {
                            onSetVolume((currentVolumePercent - 5).coerceIn(0, 100))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Minus,
                        contentDescription = "减小音量",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
                WebSlider(
                    value = shownVolume.toFloat(),
                    onValueChange = { snapped ->
                        dragVolume = snapped.roundToInt().coerceIn(0, 100)
                    },
                    onValueChangeFinished = {
                        dragVolume?.let(onSetVolume)
                        dragVolume = null
                    },
                    valueRange = 0f..100f,
                    step = 5f,
                    allowTapToJump = false,
                    containerHeight = 32.dp,
                    modifier = Modifier.weight(1f)
                )
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .clickable {
                            onSetVolume((currentVolumePercent + 5).coerceIn(0, 100))
                        },
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Plus,
                        contentDescription = "增大音量",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/** 临时暂停琥珀倒计时条 */
@Composable
private fun HomeTempPauseBanner(
    resumeAtMs: Long,
    nowMs: Long,
    onResumeNow: () -> Unit,
    onCancelResume: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val remainSec = ((resumeAtMs - nowMs).coerceAtLeast(0L) / 1000L)
    Surface(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 12.dp),
        shape = RoundedCornerShape(XuntingDimens.CardRadius),
        color = extended.amberSoft,
        border = BorderStroke(1.dp, colors.tertiary.copy(alpha = 0.16f))
    ) {
        Column(
            modifier = Modifier.padding(horizontal = 16.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = HearthIcons.PauseCircle,
                    contentDescription = null,
                    tint = colors.tertiary,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = "${formatMs(remainSec * 1000L)} 后自动续播",
                    fontSize = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.tertiary,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    modifier = Modifier.weight(1f),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                HearthCompactPill(
                    height = 38.dp,
                    containerColor = colors.tertiary,
                    onClick = onResumeNow,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "立即续播",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onTertiary,
                        maxLines = 1,
                        softWrap = false
                    )
                }
                HearthCompactPill(
                    height = 38.dp,
                    containerColor = colors.surface,
                    borderColor = extended.line,
                    onClick = onCancelResume,
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = "取消续播",
                        fontSize = 13.5.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurface,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/** 精听工具折叠抽屉 */
@Composable
private fun HomeFineListenDrawer(
    drawerOpen: Boolean,
    onToggleDrawer: () -> Unit,
    abLoopActive: Boolean,
    abLoopArmed: Boolean,
    tempPauseActive: Boolean,
    tempPauseMinutes: Int,
    canTempPause: Boolean,
    onRewind10s: () -> Unit,
    onToggleAbLoop: () -> Unit,
    onPauseTemporarily: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val chevAngle by animateFloatAsState(
        targetValue = if (drawerOpen) 180f else 0f,
        animationSpec = tween(
            durationMillis = if (drawerOpen) 220 else 180,
            easing = LinearOutSlowInEasing
        ),
        label = "drawerChev"
    )
    // 摘要区常驻渲染并用 alpha 淡入淡出，避免展开/收起首帧硬插拔引发标题行高度瞬跳
    val summaryAlpha by animateFloatAsState(
        targetValue = if (drawerOpen) 0f else 1f,
        animationSpec = tween(
            durationMillis = if (drawerOpen) 120 else 180,
            easing = LinearOutSlowInEasing
        ),
        label = "drawerSummaryAlpha"
    )
    HearthSurfaceCard(
        cornerRadius = 18.dp,
        modifier = Modifier
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 16.dp, vertical = 12.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(26.dp)
                    .clickable(
                        interactionSource = remember { MutableInteractionSource() },
                        indication = null,
                        onClick = onToggleDrawer
                    ),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = HearthIcons.Ear,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(17.dp)
                )
                Text(
                    text = "精听工具",
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false
                )
                Row(
                    modifier = Modifier
                        .weight(1f)
                        .graphicsLayer { alpha = summaryAlpha },
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    when {
                        abLoopActive || abLoopArmed -> HearthChip(
                            text = if (abLoopActive) "复读中" else "定B点",
                            tone = HearthChipTone.AccentSoft,
                            height = 24.dp,
                            horizontalPadding = 8.dp,
                            fontSize = 11f
                        )
                        tempPauseActive -> HearthChip(
                            text = "暂停中",
                            tone = HearthChipTone.AmberSoft,
                            height = 24.dp,
                            horizontalPadding = 8.dp,
                            fontSize = 11f
                        )
                        else -> Text(
                            text = "退10秒 · A-B · 临时暂停",
                            fontSize = 12.sp,
                            color = extended.ink3,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                Icon(
                    imageVector = HearthIcons.ChevronDown,
                    contentDescription = if (drawerOpen) "收起精听工具" else "展开精听工具",
                    tint = extended.ink3,
                    modifier = Modifier
                        .size(17.dp)
                        .rotate(chevAngle)
                )
            }

            AnimatedVisibility(
                visible = drawerOpen,
                enter = expandVertically(
                    animationSpec = tween(durationMillis = 220, easing = LinearOutSlowInEasing),
                    expandFrom = Alignment.Top,
                    clip = true
                ) + fadeIn(animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing)),
                exit = shrinkVertically(
                    animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing),
                    shrinkTowards = Alignment.Top,
                    clip = true
                ) + fadeOut(animationSpec = tween(durationMillis = 140, easing = LinearOutSlowInEasing))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 10.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    HearthToolPill(
                        text = "退10秒",
                        icon = HearthIcons.Rewind10,
                        tone = HearthChipTone.SurfaceVariant,
                        enabled = true,
                        onClick = onRewind10s,
                        modifier = Modifier.weight(1f)
                    )
                    HearthToolPill(
                        text = when {
                            abLoopActive -> "复读中"
                            abLoopArmed -> "定B点"
                            else -> "A-B"
                        },
                        icon = HearthIcons.AbLoop,
                        tone = if (abLoopActive || abLoopArmed) {
                            HearthChipTone.AccentSoft
                        } else {
                            HearthChipTone.SurfaceVariant
                        },
                        enabled = true,
                        onClick = onToggleAbLoop,
                        modifier = Modifier.weight(1f)
                    )
                    HearthToolPill(
                        text = "停5分",
                        icon = HearthIcons.PauseCircle,
                        tone = if (tempPauseActive && tempPauseMinutes == 5) {
                            HearthChipTone.AmberSoft
                        } else {
                            HearthChipTone.SurfaceVariant
                        },
                        enabled = canTempPause,
                        onClick = { onPauseTemporarily(5) },
                        modifier = Modifier.weight(1f)
                    )
                    HearthToolPill(
                        text = "停10分",
                        icon = HearthIcons.PauseCircle,
                        tone = if (tempPauseActive && tempPauseMinutes == 10) {
                            HearthChipTone.AmberSoft
                        } else {
                            HearthChipTone.SurfaceVariant
                        },
                        enabled = canTempPause,
                        onClick = { onPauseTemporarily(10) },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
        }
    }
}

/** 今日熏听 + 下一场预告 */
@Composable
private fun HomeTodayListenAndNextSection(
    settings: AppSettings,
    todaySec: Int,
    todayRoleMinutes: Map<String, Int>,
    scheduleUi: ScheduleUiState,
    schedulePaused: Boolean,
    customModeName: String,
    nowMinute: LocalDateTime,
    onOpenDailyTargetDialog: () -> Unit,
    onOpenLedger: () -> Unit,
    onOpenRoleLedger: (ChildRole) -> Unit,
    onOpenSchedules: () -> Unit,
    onToggleSchedulePaused: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 24.dp)
    ) {
        HearthSectionHeader(
            title = "今日熏听",
            trailing = {
                if (settings.isMultiRoleEnabled) {
                    Text(
                        text = "点孩子看账本",
                        fontSize = 12.sp,
                        color = extended.ink3,
                        maxLines = 1,
                        softWrap = false
                    )
                } else {
                    Row(
                        modifier = Modifier
                            .clip(CircleShape)
                            .clickable(onClick = onOpenDailyTargetDialog)
                            .padding(horizontal = 4.dp, vertical = 2.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        val todayMin = todaySec / 60
                        val reached = todayMin >= settings.dailyTargetMinutes.coerceIn(5, 600)
                        Text(
                            text = if (reached) "已达标 · 改目标" else "改目标",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.primary,
                            maxLines = 1,
                            softWrap = false
                        )
                        Icon(
                            imageVector = HearthIcons.ChevronRight,
                            contentDescription = null,
                            tint = colors.primary,
                            modifier = Modifier.size(13.dp)
                        )
                    }
                }
            }
        )

        if (settings.isMultiRoleEnabled) {
            HomeTodayMultiRoleList(
                roles = settings.childRoles,
                todayRoleMinutes = todayRoleMinutes,
                onOpenRoleLedger = onOpenRoleLedger
            )
        } else {
            HomeTodaySingleRoleCard(
                todaySec = todaySec,
                dailyTargetMinutes = settings.dailyTargetMinutes,
                onOpenLedger = onOpenLedger
            )
        }

        // 8. 下一场预告区（拆分独立子函数降低寄存器峰值，已彻底移除播控页底部本机体检卡）
        HomeNextSlotPreviewSection(
            scheduleUi = scheduleUi,
            schedulePaused = schedulePaused,
            customModeName = customModeName,
            nowMinute = nowMinute,
            onOpenSchedules = onOpenSchedules,
            onToggleSchedulePaused = onToggleSchedulePaused
        )
    }
}

@Composable
private fun HomeTodayMultiRoleList(
    roles: List<ChildRole>,
    todayRoleMinutes: Map<String, Int>,
    onOpenRoleLedger: (ChildRole) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 6.dp)
    ) {
        roles.forEachIndexed { idx, role ->
            if (idx > 0) {
                HorizontalDivider(thickness = 1.dp, color = extended.line)
            }
            val roleMin = todayRoleMinutes[role.id] ?: 0
            val roleTarget = role.dailyTargetMinutes.coerceIn(5, 600)
            val fraction = (roleMin.toFloat() / roleTarget.toFloat()).coerceIn(0f, 1f)
            val roleColor = roleColorFromHex(role.colorHex)
            val reached = roleMin >= roleTarget
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { onOpenRoleLedger(role) }
                    .padding(vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(
                        modifier = Modifier
                            .size(9.dp)
                            .clip(CircleShape)
                            .background(roleColor)
                    )
                    Text(
                        text = role.name,
                        modifier = Modifier.weight(1f),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = "$roleMin / $roleTarget 分钟" + if (reached) " · 已达标" else "",
                        fontSize = 12.sp,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(5.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth(fraction)
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(roleColor)
                    )
                }
            }
        }
    }
}

@Composable
private fun HomeTodaySingleRoleCard(
    todaySec: Int,
    dailyTargetMinutes: Int,
    onOpenLedger: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val todayMin = todaySec / 60
    val dailyTarget = dailyTargetMinutes.coerceIn(5, 600)
    val fraction = (todayMin.toFloat() / dailyTarget.toFloat()).coerceIn(0f, 1f)
    val remain = (dailyTarget - todayMin).coerceAtLeast(0)
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenLedger)
            .padding(top = 6.dp)
    ) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.Bottom
        ) {
            Text(
                text = "$todayMin",
                fontSize = 38.sp,
                lineHeight = 42.sp,
                fontWeight = FontWeight.Light,
                color = colors.onSurface,
                style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Text(
                text = " / $dailyTarget 分钟",
                fontSize = 14.sp,
                color = colors.onSurfaceVariant,
                modifier = Modifier.padding(bottom = 5.dp),
                style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Spacer(modifier = Modifier.weight(1f))
            Text(
                text = if (remain == 0) "已达标" else "还差 $remain 分钟",
                fontSize = 12.sp,
                color = extended.ink3,
                modifier = Modifier.padding(bottom = 6.dp),
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
        }
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 8.dp)
                .height(5.dp)
                .clip(CircleShape)
                .background(colors.surfaceVariant)
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth(fraction)
                    .fillMaxHeight()
                    .clip(CircleShape)
                    .background(colors.primary)
            )
        }
    }
}

/** 下一场预告区（拆分独立 Composable 控制寄存器压力） */
@Composable
private fun HomeNextSlotPreviewSection(
    scheduleUi: ScheduleUiState,
    schedulePaused: Boolean,
    customModeName: String,
    nowMinute: LocalDateTime,
    onOpenSchedules: () -> Unit,
    onToggleSchedulePaused: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val nextSlot = scheduleUi.slots.firstOrNull { it.id == scheduleUi.nextSlotId }
    val nextAt = scheduleUi.nextTriggerAt
    val showTemplateGuide = ScheduleSlotTemplatePolicy.shouldShowHomeTemplateGuide(
        totalSlotCountAcrossAllModes = scheduleUi.slots.size,
        schedulePaused = schedulePaused
    )
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 20.dp)
    ) {
        HorizontalDivider(thickness = 1.dp, color = extended.line)
        HearthSectionHeader(
            title = "下一场预告",
            modifier = Modifier.padding(top = 18.dp),
            trailing = {
                Text(
                    text = when {
                        schedulePaused -> "已暂停"
                        nextSlot != null && nextAt != null -> "排课中"
                        else -> "空闲"
                    },
                    fontSize = 12.sp,
                    fontWeight = if (schedulePaused) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (schedulePaused) colors.tertiary else extended.ink3,
                    maxLines = 1,
                    softWrap = false
                )
            }
        )
        if (nextSlot != null && nextAt != null && !schedulePaused) {
            val timeText = ScheduleCountdownFormatter.playerNextTimeText(nextAt, nowMinute)
            val summaryText = ScheduleCountdownFormatter.playerNextSummaryText(
                slotLabel = nextSlot.label.ifBlank { homeModeLabel(nextSlot.mode, customModeName) },
                target = nextAt,
                now = nowMinute
            )
            val cachedReady = scheduleUi.nextSlotCachedReady?.takeIf { it.isNotBlank() }
            val fullSummary = if (cachedReady != null) "$summaryText · 离线 $cachedReady" else summaryText
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = timeText,
                    fontSize = 17.sp,
                    lineHeight = 23.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.titleSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = fullSummary,
                    modifier = Modifier.weight(1f),
                    fontSize = 13.5.sp,
                    lineHeight = 20.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        } else {
            Text(
                text = when {
                    schedulePaused -> "排课已暂停 · 手动点播不受影响"
                    showTemplateGuide -> "还没有排课，去选个常用样板快速开听"
                    else -> "暂无待播计划"
                },
                modifier = Modifier.padding(top = 6.dp),
                fontSize = 13.5.sp,
                lineHeight = 20.sp,
                color = colors.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (showTemplateGuide) {
                HearthPillButton(
                    text = "选个排课样板",
                    icon = HearthIcons.Calendar,
                    onClick = onOpenSchedules,
                    variant = HearthButtonVariant.Tonal,
                    height = 42.dp,
                    modifier = Modifier.weight(1f)
                )
            } else {
                HearthSecondaryButton(
                    text = "查看计划",
                    icon = HearthIcons.Calendar,
                    onClick = onOpenSchedules,
                    modifier = Modifier.weight(1f)
                )
            }
            HearthSecondaryButton(
                text = if (schedulePaused) "恢复排课" else "暂停今日",
                icon = if (schedulePaused) HearthIcons.PlayCircle else HearthIcons.PauseCircle,
                onClick = onToggleSchedulePaused,
                modifier = Modifier.weight(1f)
            )
        }
    }
}

/** 修改每日熏听目标弹窗（单孩模式） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun HomeDailyTargetDialog(
    initialTargetMinutes: Int,
    onDismiss: () -> Unit,
    onSave: (Int) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    var targetInput by remember(initialTargetMinutes) {
        mutableStateOf(initialTargetMinutes.toString())
    }
    val parsedTarget = targetInput.trim().toIntOrNull()
    val isValidTarget = parsedTarget != null && parsedTarget in 5..600
    HearthDialog(
        title = "修改每日熏听目标",
        onDismissRequest = onDismiss,
        confirmLabel = "保存",
        dismissLabel = "取消",
        confirmVariant = HearthButtonVariant.Primary,
        confirmEnabled = isValidTarget,
        onConfirm = {
            if (parsedTarget != null) {
                onSave(parsedTarget)
            }
        }
    ) {
        Text(
            text = "设置每天期望的有效熏听时长（5～600 分钟），手机端与远控账本实时同步。",
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant
        )
        HearthTextField(
            value = targetInput,
            onValueChange = { raw -> targetInput = raw.filter { it.isDigit() }.take(3) },
            label = "目标分钟数",
            placeholder = "5～600",
            isError = targetInput.isNotEmpty() && !isValidTarget,
            supportingText = if (isValidTarget || targetInput.isEmpty()) {
                "范围 5～600 分钟"
            } else {
                "请输入 5～600 之间的整数"
            },
            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number)
        )
        FlowRow(
            horizontalArrangement = Arrangement.spacedBy(8.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            listOf(30, 45, 60, 90, 120).forEach { preset ->
                HearthChip(
                    text = "${preset}分",
                    tone = if (parsedTarget == preset) {
                        HearthChipTone.AccentSoft
                    } else {
                        HearthChipTone.SurfaceVariant
                    },
                    height = 32.dp,
                    horizontalPadding = 12.dp,
                    fontSize = 12.5f,
                    onClick = { targetInput = preset.toString() }
                )
            }
        }
    }
}

/** 精听工具轻巧胶囊：height 34dp、12dp 圆角、禁用 M3 撑高、14dp 图标 + 4dp 间距 + 12sp 单行居中文字 */
@Composable
private fun HearthToolPill(
    text: String,
    icon: ImageVector,
    tone: HearthChipTone,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val bg = when {
        !enabled -> colors.surfaceVariant.copy(alpha = 0.55f)
        tone == HearthChipTone.AccentSoft -> colors.primaryContainer
        tone == HearthChipTone.AmberSoft -> extended.amberSoft
        else -> colors.surfaceVariant
    }
    val fg = when {
        !enabled -> colors.onSurfaceVariant.copy(alpha = 0.42f)
        tone == HearthChipTone.AccentSoft -> colors.onPrimaryContainer
        tone == HearthChipTone.AmberSoft -> colors.tertiary
        else -> colors.onSurface
    }
    HearthCompactPill(
        modifier = modifier,
        height = 34.dp,
        shape = RoundedCornerShape(12.dp),
        containerColor = bg,
        horizontalPadding = 4.dp,
        contentGap = 4.dp,
        enabled = enabled,
        onClick = onClick
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (tone == HearthChipTone.SurfaceVariant && enabled) colors.onSurfaceVariant else fg,
            modifier = Modifier.size(14.dp)
        )
        Text(
            text = text,
            fontSize = 12.sp,
            lineHeight = 14.sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Clip
        )
    }
}

@Composable
private fun HearthSecondaryButton(
    text: String,
    icon: ImageVector,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthCompactPill(
        modifier = modifier,
        height = 40.dp,
        shape = CircleShape,
        containerColor = colors.surface,
        borderColor = extended.line,
        horizontalPadding = 12.dp,
        contentGap = 6.dp,
        onClick = onClick
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = colors.onSurface,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = text,
            fontSize = 13.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * 「声音与速度」底部弹层（1:1 对齐 Web v230）：
 * - 小标题 + 居中 40sp 大号 tnum 读数
 * - 三颗等宽饱满胶囊（-0.05 / 1.0x 原速 / +0.05）
 * - 空心圆环倍速滑条 + 7 刻度尺
 * - 音量与输出分组卡（音量自动平衡 HearthSwitch + 当前音频输出真实设备名与百分比）
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SoundAndSpeedSheet(
    speed: Float,
    loudnessNormEnabled: Boolean,
    audioOutput: AudioOutputState,
    onAdjustSpeed: (Float) -> Unit,
    onSetSpeed: (Float) -> Unit,
    onToggleLoudnessNorm: (Boolean) -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var dragSpeed by remember { mutableStateOf<Float?>(null) }
    val shownSpeed = dragSpeed ?: speed
    val isNormalSpeed = abs(shownSpeed - 1.0f) < 0.02f

    HearthBottomSheet(
        title = "声音与速度",
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(modifier = Modifier.fillMaxWidth()) {
            Text(
                text = "播放倍速 (0.5x ~ 2.0x)",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = extended.ink3
            )
            // 居中超大号 tnum 读数（40sp 数字 + 20sp x）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 6.dp, bottom = 12.dp),
                horizontalArrangement = Arrangement.Center,
                verticalAlignment = Alignment.Bottom
            ) {
                Text(
                    text = "%.2f".format(shownSpeed),
                    fontSize = 40.sp,
                    lineHeight = 44.sp,
                    fontWeight = FontWeight.Light,
                    color = colors.onSurface,
                    style = MaterialTheme.typography.displaySmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false
                )
                Text(
                    text = " x",
                    fontSize = 20.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Normal,
                    color = colors.onSurfaceVariant,
                    modifier = Modifier.padding(bottom = 6.dp),
                    maxLines = 1,
                    softWrap = false
                )
            }
            // 三颗等宽饱满胶囊（无细线描边、文字严格居中加粗）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(bottom = 12.dp),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                HearthPillButton(
                    text = "−0.05",
                    onClick = { onAdjustSpeed(-0.05f) },
                    variant = HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
                HearthPillButton(
                    text = "1.0x 原速",
                    onClick = { onSetSpeed(1.0f) },
                    variant = if (isNormalSpeed) HearthButtonVariant.Primary else HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1.2f)
                )
                HearthPillButton(
                    text = "+0.05",
                    onClick = { onAdjustSpeed(0.05f) },
                    variant = HearthButtonVariant.Secondary,
                    height = 44.dp,
                    modifier = Modifier.weight(1f)
                )
            }
            WebSlider(
                value = shownSpeed.coerceIn(0.5f, 2.0f),
                onValueChange = { snapped -> dragSpeed = snapped },
                onValueChangeFinished = {
                    dragSpeed?.let { onSetSpeed(it) }
                    dragSpeed = null
                },
                valueRange = 0.5f..2.0f,
                step = 0.05f,
                allowTapToJump = false,
                containerHeight = 32.dp
            )
            SpeedScaleRuler(
                speed = shownSpeed,
                onPick = onSetSpeed,
                modifier = Modifier.padding(top = 4.dp)
            )

            Spacer(modifier = Modifier.height(20.dp))

            Text(
                text = "音量与输出",
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.6.sp,
                color = extended.ink3,
                modifier = Modifier.padding(bottom = 8.dp)
            )
            // 暖底圆角分组卡
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .clickable { onToggleLoudnessNorm(!loudnessNormEnabled) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "音量自动平衡",
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "拉平不同专辑音量差",
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    HearthSwitch(
                        checked = loudnessNormEnabled,
                        onCheckedChange = onToggleLoudnessNorm
                    )
                }
                HorizontalDivider(
                    modifier = Modifier.padding(start = 16.dp),
                    thickness = 1.dp,
                    color = extended.line
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 58.dp)
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "当前音频输出",
                            fontSize = 15.sp,
                            lineHeight = 20.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = formatAudioOutputDetail(audioOutput),
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Text(
                        text = "${audioOutput.currentVolumePercent}%",
                        fontSize = 14.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        }
    }
}

/**
 * 播放列表弹层（HearthBottomSheet）：顶栏含曲目数、右侧「清空」紧凑胶囊与二次确认弹窗。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistSheet(
    queue: List<QueueItemUi>,
    currentIndex: Int,
    scheduleName: String?,
    onPlay: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val initialIndex = if (currentIndex in queue.indices) (currentIndex - 2).coerceAtLeast(0) else 0
    val listState = rememberLazyListState(initialFirstVisibleItemIndex = initialIndex)
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var showClearConfirm by remember { mutableStateOf(false) }

    LaunchedEffect(currentIndex, queue.size) {
        if (currentIndex in queue.indices) {
            listState.scrollToItem((currentIndex - 2).coerceAtLeast(0))
        }
    }

    if (showClearConfirm) {
        HearthConfirmDialog(
            title = "清空播放队列",
            message = "清空当前待播队列？已保存的专辑与排课进度不会丢失。",
            confirmLabel = "清空",
            isDestructive = true,
            onConfirm = {
                showClearConfirm = false
                onClearQueue()
                scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
            },
            onDismiss = { showClearConfirm = false }
        )
    }

    val queueSubtitle = "${scheduleName?.trim().takeUnless { it.isNullOrBlank() } ?: "当前队列"} · 共 ${queue.size} 首"
    HearthBottomSheet(
        title = "播放列表",
        subtitle = queueSubtitle,
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        contentPadding = PaddingValues(horizontal = 12.dp),
        sheetHeightFraction = 0.84f,
        trailingAction = if (queue.isNotEmpty()) {
            {
                HearthCompactPill(
                    height = 30.dp,
                    containerColor = Color.Transparent,
                    horizontalPadding = 8.dp,
                    onClick = { showClearConfirm = true }
                ) {
                    Text(
                        text = "清空",
                        fontSize = 13.sp,
                        lineHeight = 16.sp,
                        fontWeight = FontWeight.Medium,
                        color = extended.ink3,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        } else null
    ) {
        if (queue.isEmpty()) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(vertical = 28.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "当前没有播放列表",
                    style = MaterialTheme.typography.bodyMedium,
                    color = extended.ink3
                )
            }
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(bottom = 8.dp)
            ) {
                items(count = queue.size, key = { it }) { index ->
                    PlaylistRow(
                        index = index,
                        item = queue[index],
                        isCurrent = index == currentIndex,
                        onClick = {
                            onPlay(index)
                            scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                        }
                    )
                }
            }
        }
    }
}

@Composable
private fun PlaylistRow(
    index: Int,
    item: QueueItemUi,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val highlightFg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
    val subtitleText = buildString {
        append("%.2fx".format(item.speed))
        if (item.durationMs > 0L) {
            append(" · ")
            append(formatMs(item.durationMs))
        }
    }
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(if (isCurrent) colors.primaryContainer else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(start = 6.dp, end = 12.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        Box(
            modifier = Modifier.width(28.dp),
            contentAlignment = Alignment.Center
        ) {
            if (isCurrent) {
                Icon(
                    imageVector = HearthIcons.AudioFile,
                    contentDescription = "当前曲目",
                    tint = highlightFg,
                    modifier = Modifier.size(16.dp)
                )
            } else {
                Text(
                    text = "${index + 1}",
                    fontSize = 13.5.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    textAlign = TextAlign.Center,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = item.title,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Medium,
                color = if (isCurrent) highlightFg else colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = subtitleText,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                color = if (isCurrent) highlightFg.copy(alpha = 0.78f) else extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/**
 * 定时关闭弹层（1:1 复刻 Web v231 / Demo 轻纸底层次）：
 * - 激活态顶部展示柔和主色浅底倒计时卡（右侧 28sp 细体等宽大字）+ 底部透明红字「取消定时」
 * - 5 档单行预设胶囊改轻纸底描边风格（选中态浅绿底 + 1.5dp 主色描边）
 * - 下方合并为唯一一张轻分组卡：自定义时长（可展开滚轮）+ 细线 + 播完当前这首再停
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
    endAtMs: Long,
    stopAfterTrack: Boolean,
    onSetMinutes: (Int) -> Unit,
    onSetFinishTrack: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
    val scope = rememberCoroutineScope()
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val activeAccentText = if (extended.isDark) colors.primary else colors.onPrimaryContainer
    fun close(action: () -> Unit) {
        action()
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    val active = endAtMs > 0L || stopAfterTrack
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(endAtMs) {
        if (endAtMs <= 0L) return@LaunchedEffect
        nowMs = System.currentTimeMillis()
        while (true) {
            delay(1_000L)
            nowMs = System.currentTimeMillis()
        }
    }
    var customMinutes by remember { mutableIntStateOf(30) }
    var wheelOpen by remember { mutableStateOf(false) }
    val wheelChevAngle by animateFloatAsState(
        targetValue = if (wheelOpen) 180f else 0f,
        animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing),
        label = "sleepWheelChev"
    )
    val remainMs = (endAtMs - nowMs).coerceAtLeast(0L)
    val activePresetMin = if (!stopAfterTrack && endAtMs > 0L) {
        listOf(10, 20, 30, 60, 90).firstOrNull { preset ->
            abs(remainMs - preset * 60_000L) <= 30_000L
        }
    } else null

    HearthBottomSheet(
        title = "定时关闭",
        subtitle = if (active) null else "到点后音量渐弱停止，保留断点与队列",
        onDismissRequest = onDismiss,
        sheetState = sheetState,
        footer = if (active) {
            {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(44.dp)
                        .clip(RoundedCornerShape(14.dp))
                        .clickable { close(onCancel) },
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = "取消定时",
                        fontSize = 15.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = colors.error,
                        maxLines = 1,
                        softWrap = false
                    )
                }
            }
        } else null
    ) {
        Column(
            modifier = Modifier.fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            if (active) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(16.dp))
                        .background(colors.primaryContainer)
                        .padding(horizontal = 16.dp, vertical = 14.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Icon(
                            imageVector = HearthIcons.Timer,
                            contentDescription = null,
                            tint = activeAccentText,
                            modifier = Modifier.size(18.dp)
                        )
                        Text(
                            text = if (stopAfterTrack) "播完当前这首后停止" else "剩余倒计时",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = activeAccentText,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    if (!stopAfterTrack && endAtMs > 0L) {
                        Text(
                            text = formatMs(remainMs),
                            fontSize = 28.sp,
                            lineHeight = 32.sp,
                            fontWeight = FontWeight.Light,
                            color = activeAccentText,
                            style = MaterialTheme.typography.headlineSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // 单行等宽轻纸底预设胶囊（10/20/30/60/90 分，360dp 窄屏单行不折行）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(7.dp)
            ) {
                listOf(10, 20, 30, 60, 90).forEach { minutes ->
                    val selected = activePresetMin == minutes
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .height(44.dp)
                            .clip(RoundedCornerShape(14.dp))
                            .background(if (selected) colors.primaryContainer else colors.background)
                            .border(
                                width = if (selected) 1.5.dp else 1.dp,
                                color = if (selected) colors.primary else extended.line,
                                shape = RoundedCornerShape(14.dp)
                            )
                            .clickable { close { onSetMinutes(minutes) } },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = "${minutes}分",
                            fontSize = 13.5.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) activeAccentText else colors.onSurface,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }

            // 统一轻分组卡：自定义时长 + 细线 + 播完当前这首再停
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .clip(RoundedCornerShape(16.dp))
                    .background(colors.background)
                    .border(1.dp, extended.line, RoundedCornerShape(16.dp))
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 52.dp)
                        .clickable { wheelOpen = !wheelOpen }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Icon(
                        imageVector = HearthIcons.Sliders,
                        contentDescription = null,
                        tint = if (wheelOpen) activeAccentText else colors.onSurfaceVariant,
                        modifier = Modifier.size(16.dp)
                    )
                    Text(
                        text = "自定义时长",
                        modifier = Modifier.weight(1f),
                        fontSize = 14.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = if (wheelOpen) "收起" else "$customMinutes 分钟",
                        fontSize = 13.sp,
                        fontWeight = FontWeight.Medium,
                        color = if (wheelOpen) colors.primary else extended.ink3,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                        maxLines = 1,
                        softWrap = false
                    )
                    Icon(
                        imageVector = HearthIcons.ChevronDown,
                        contentDescription = null,
                        tint = extended.ink3,
                        modifier = Modifier
                            .size(16.dp)
                            .rotate(wheelChevAngle)
                    )
                }

                AnimatedVisibility(
                    visible = wheelOpen,
                    enter = expandVertically(
                        animationSpec = tween(durationMillis = 220, easing = LinearOutSlowInEasing),
                        expandFrom = Alignment.Top,
                        clip = true
                    ) + fadeIn(animationSpec = tween(durationMillis = 160, easing = LinearOutSlowInEasing)),
                    exit = shrinkVertically(
                        animationSpec = tween(durationMillis = 180, easing = LinearOutSlowInEasing),
                        shrinkTowards = Alignment.Top,
                        clip = true
                    ) + fadeOut(animationSpec = tween(durationMillis = 120, easing = LinearOutSlowInEasing))
                ) {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = 12.dp, end = 12.dp, bottom = 12.dp),
                        verticalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        HorizontalDivider(thickness = 1.dp, color = extended.line)
                        MinutesWheel(
                            selected = customMinutes,
                            onSelectedChange = { customMinutes = it },
                            modifier = Modifier.fillMaxWidth()
                        )
                        HearthPillButton(
                            text = "开始 $customMinutes 分钟计时",
                            onClick = { close { onSetMinutes(customMinutes) } },
                            variant = HearthButtonVariant.Primary,
                            height = 44.dp,
                            shape = CircleShape,
                            modifier = Modifier.fillMaxWidth()
                        )
                    }
                }

                HorizontalDivider(
                    modifier = Modifier.padding(horizontal = 16.dp),
                    thickness = 1.dp,
                    color = extended.line
                )

                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 56.dp)
                        .background(if (stopAfterTrack) colors.primaryContainer else Color.Transparent)
                        .clickable { close(onSetFinishTrack) }
                        .padding(horizontal = 16.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "播完当前这首再停",
                            fontSize = 14.5.sp,
                            fontWeight = FontWeight.Medium,
                            color = if (stopAfterTrack) activeAccentText else colors.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "不打断正在讲的故事",
                            fontSize = 12.sp,
                            color = if (stopAfterTrack) activeAccentText.copy(alpha = 0.8f) else extended.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    if (stopAfterTrack) {
                        Icon(
                            imageVector = HearthIcons.Check,
                            contentDescription = "已选中",
                            tint = activeAccentText,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun MinutesWheel(
    selected: Int,
    onSelectedChange: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val items = remember { (1..180).toList() }
    val state = rememberLazyListState(initialFirstVisibleItemIndex = (selected - 1).coerceIn(0, items.lastIndex))
    val fling = rememberSnapFlingBehavior(lazyListState = state)
    val colors = MaterialTheme.colorScheme
    val itemHeight = 40.dp

    LaunchedEffect(state) {
        snapshotFlow { state.isScrollInProgress to state.firstVisibleItemIndex }
            .collect { (scrolling, index) ->
                if (!scrolling) onSelectedChange(items[index.coerceIn(0, items.lastIndex)])
            }
    }

    Box(
        modifier = modifier.height(itemHeight * 3),
        contentAlignment = Alignment.Center
    ) {
        Box(
            modifier = Modifier
                .fillMaxWidth()
                .height(itemHeight)
                .background(colors.primaryContainer.copy(alpha = 0.7f), RoundedCornerShape(12.dp))
        )
        LazyColumn(
            state = state,
            flingBehavior = fling,
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(vertical = itemHeight),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            items(count = items.size) { index ->
                val isCenter = index == state.firstVisibleItemIndex
                Box(modifier = Modifier.height(itemHeight), contentAlignment = Alignment.Center) {
                    Text(
                        text = "${items[index]} 分钟",
                        fontSize = if (isCenter) 17.sp else 14.sp,
                        fontWeight = if (isCenter) FontWeight.Bold else FontWeight.Normal,
                        color = if (isCenter) colors.primary else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge.copy(fontFeatureSettings = "tnum")
                    )
                }
            }
        }
    }
}

fun formatMs(ms: Long): String {
    val totalSec = (ms / 1000L).coerceAtLeast(0L)
    val min = totalSec / 60
    val sec = totalSec % 60
    return "%02d:%02d".format(min, sec)
}

/** 今天结束（次日 00:00）的 epoch 秒，首页暂停今天的默认截止点 */
private fun endOfTodayEpoch(): Long =
    LocalDate.now().plusDays(1).atStartOfDay(java.time.ZoneId.systemDefault()).toEpochSecond()
