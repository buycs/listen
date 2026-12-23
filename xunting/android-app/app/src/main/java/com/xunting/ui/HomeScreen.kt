package com.xunting.ui

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.background
import androidx.compose.foundation.basicMarquee
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.gestures.snapping.rememberSnapFlingBehavior
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Headphones
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Replay10
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material.icons.filled.Speaker
import androidx.compose.material.icons.filled.Timer
import androidx.compose.material.icons.rounded.HourglassBottom
import androidx.compose.material.icons.rounded.Repeat
import androidx.compose.material.icons.rounded.RepeatOn
import androidx.compose.material.icons.automirrored.filled.QueueMusic
import androidx.compose.material.icons.automirrored.filled.VolumeUp
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.media.AudioBoostLevel
import com.xunting.media.AudioOutputType
import com.xunting.media.QueueItemUi
import com.xunting.data.db.ScheduleMode
import com.xunting.domain.schedule.ScheduleModeResolver
import java.time.Instant
import java.time.LocalDate
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

private val timeFormatter = DateTimeFormatter.ofPattern("MM-dd HH:mm")
private val homeDateFormatter = DateTimeFormatter.ofPattern("MM-dd")
private val homeClockFormatter = DateTimeFormatter.ofPattern("HH:mm")

private fun homeModeLabel(mode: ScheduleMode, customModeName: String): String =
    ScheduleModeResolver.displayName(mode, customModeName)

@OptIn(ExperimentalLayoutApi::class, ExperimentalFoundationApi::class)
@Composable
fun HomeScreen(
    viewModel: MainViewModel,
    onOpenSchedules: () -> Unit = {},
    onNavigateToSettings: () -> Unit = {}
) {
    val pb by viewModel.playbackState.collectAsState()
    val settings by viewModel.settings.collectAsState()
    val todaySec by viewModel.todayListenSeconds.collectAsState()
    val todayRoleMinutes by viewModel.todayRoleMinutes.collectAsState()
    val localWebState by viewModel.localWebState.collectAsState()
    val scheduleUi by viewModel.scheduleUi.collectAsState()
    val keepAliveStatus by viewModel.keepAliveStatus.collectAsState()
    val cloudAuthAlerts by viewModel.cloudAuthAlerts.collectAsState()
    val context = androidx.compose.ui.platform.LocalContext.current

    // 新调度模型：状态徽章与下一场预告
    LaunchedEffect(Unit) { viewModel.refreshScheduleUi() }
    val scheduleNowSec = System.currentTimeMillis() / 1000L
    val schedulePaused = scheduleUi.control.isEffectivelyPaused(scheduleNowSec)
    val todayMode = ScheduleModeResolver.resolveModeForDay(
        scheduleUi.control,
        scheduleUi.configs,
        ScheduleModeResolver.dayOfWeekBit(LocalDate.now()),
        scheduleNowSec
    )
    val pausedUntil = scheduleUi.control.pausedUntilEpochSec
    val pausedToday = pausedUntil != null && pausedUntil == endOfTodayEpoch()
    val customModeName = scheduleUi.customModeName
    val homeStatus = when {
        schedulePaused && pausedToday -> "已暂停排课（今天）"
        schedulePaused && pausedUntil != null -> "已暂停排课（到点自动恢复）"
        schedulePaused -> "已暂停排课"
        todayMode == ScheduleMode.SCHOOL_DAY -> "自动运行 · 今日上学日"
        todayMode == ScheduleMode.REST_DAY -> "自动运行 · 今日休息日"
        todayMode == ScheduleMode.CUSTOM -> "自动运行 · 今日$customModeName"
        todayMode == ScheduleMode.LONG_HOLIDAY -> "长假期模式"
        else -> "今日无排课"
    }

    val isGloballyPaused = settings.isGloballyPaused()
    var showPlaylist by remember { mutableStateOf(false) }
    var showSleepTimer by remember { mutableStateOf(false) }
    var showDailyTargetDialog by remember { mutableStateOf(false) }
    // 定时停止与临时暂停倒计时显示用的本地时钟（任一倒计时激活时每秒刷新）
    val sleepTimerEndAt = pb.sleepTimerEndAtMs
    val tempPauseResumeAtMs = pb.tempPauseResumeAtMs
    var nowMs by remember { mutableLongStateOf(System.currentTimeMillis()) }
    LaunchedEffect(sleepTimerEndAt, tempPauseResumeAtMs) {
        if (sleepTimerEndAt <= 0L && tempPauseResumeAtMs == null) return@LaunchedEffect
        while (true) {
            nowMs = System.currentTimeMillis()
            delay(1_000L)
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .verticalScroll(rememberScrollState())
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        // 精准闹钟权限缺失显式告警：无此权限时黑屏锁屏下定时播放无法穿透 Doze 准点触发
        if (!keepAliveStatus.canScheduleExactAlarms) {
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "未开启“闹钟和提醒”权限，黑屏锁屏时定时播放可能延迟或无法触发",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f)
                    )
                    FilledTonalButton(
                        onClick = { KeepAliveHelper.openExactAlarmPermission(context) },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text("去开启", style = MaterialTheme.typography.labelMedium, maxLines = 1)
                    }
                }
            }
        }

        // 网盘凭证失效警告条：点击整卡或按钮直接拉起对应网盘重新扫码
        if (cloudAuthAlerts.isNotEmpty()) {
            val alertLabels = cloudAuthAlerts.joinToString("、") { it.providerLabel }
            val handleCloudRelogin: () -> Unit = {
                val first = cloudAuthAlerts.first()
                if (!viewModel.requestCloudReloginByKey(first.providerKey)) {
                    onNavigateToSettings()
                }
            }
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { handleCloudRelogin() }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 12.dp, vertical = 8.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "${alertLabels}登录已过期，点击重新扫码",
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodySmall,
                        modifier = Modifier.weight(1f),
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                    FilledTonalButton(
                        onClick = { handleCloudRelogin() },
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp),
                        modifier = Modifier.height(32.dp)
                    ) {
                        Text(
                            text = "重新扫码",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }

        // 告警条（蓝牙断连、坏文件熔断等），可手动关闭
        pb.lastAlertMessage?.let { alert ->
            Card(
                colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.errorContainer),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    modifier = Modifier.padding(start = 12.dp, end = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = alert,
                        color = MaterialTheme.colorScheme.onErrorContainer,
                        style = MaterialTheme.typography.bodyMedium,
                        modifier = Modifier.weight(1f)
                    )
                    IconButton(
                        onClick = { viewModel.clearAlert() },
                        modifier = Modifier.size(40.dp)
                    ) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = "关闭提示",
                            tint = MaterialTheme.colorScheme.onErrorContainer,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }
            }
        }

        // 顶部状态：外出免打扰总开关 + 今日熏听时长
        // 紧凑布局：卡片上下内边距 6dp、标题行与进度区仅隔 2dp，给下方计划卡腾出首屏空间
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(modifier = Modifier.padding(horizontal = 14.dp, vertical = 6.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = homeStatus,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold
                        )
                        if (localWebState.running && !settings.hideLocalWebOnHome && localWebState.url.isNotBlank()) {
                            Text(
                                text = "局域网控制：${localWebState.url.removePrefix("http://")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                    Switch(
                        checked = !schedulePaused,
                        onCheckedChange = { enabled ->
                            if (enabled) {
                                viewModel.setSchedulePaused(false, null)
                            } else {
                                // 首页默认只暂停今天，次日 00:00 自动恢复
                                viewModel.setSchedulePaused(true, endOfTodayEpoch())
                            }
                        }
                    )
                }
                if (settings.isMultiRoleEnabled) {
                    // 多孩模式：原位替换为等宽双列角色进度格（今日总计 / 未分配秒数仍由统计接口下发给 Web 端，首页不再单独展示）
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        settings.childRoles.chunked(2).forEach { rowRoles ->
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                rowRoles.forEach { role ->
                                    val roleTodayMin = todayRoleMinutes[role.id] ?: 0
                                    val roleTarget = role.dailyTargetMinutes.coerceIn(5, 600)
                                    val roleFraction = (roleTodayMin.toFloat() / roleTarget.toFloat()).coerceIn(0f, 1f)
                                    val roleColor = roleColorFromHex(role.colorHex)
                                    val rolePercent = if (roleTarget > 0) {
                                        ((roleTodayMin.toFloat() / roleTarget.toFloat()) * 100f).roundToInt()
                                    } else {
                                        0
                                    }
                                    Column(
                                        modifier = Modifier
                                            .weight(1f)
                                            .clip(RoundedCornerShape(10.dp))
                                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                                            .clickable {
                                                viewModel.showToast(
                                                    "${role.name} 今日已听 $roleTodayMin/$roleTarget 分钟，占比 $rolePercent% · 完整账本可在 Web 端查看"
                                                )
                                            }
                                            // 角色格内部收紧：上下留白 4dp、名称与进度条间距 3dp（文字行高 16dp 不裁切）
                                            .padding(horizontal = 8.dp, vertical = 4.dp),
                                        verticalArrangement = Arrangement.spacedBy(3.dp)
                                    ) {
                                        Row(
                                            modifier = Modifier.fillMaxWidth(),
                                            verticalAlignment = Alignment.CenterVertically,
                                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                                        ) {
                                            RoleColorDot(colorHex = role.colorHex, size = 7.dp)
                                            Text(
                                                text = role.name,
                                                modifier = Modifier.weight(1f),
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.SemiBold,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis
                                            )
                                            Text(
                                                text = "$roleTodayMin/${roleTarget}分",
                                                style = MaterialTheme.typography.labelSmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                                                maxLines = 1,
                                                softWrap = false
                                            )
                                        }
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(4.dp)
                                                .clip(RoundedCornerShape(2.dp))
                                                .background(roleColor.copy(alpha = 0.18f))
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .fillMaxWidth(roleFraction)
                                                    .height(4.dp)
                                                    .clip(RoundedCornerShape(2.dp))
                                                    .background(roleColor)
                                            )
                                        }
                                    }
                                }
                                if (rowRoles.size < 2) {
                                    Spacer(Modifier.weight(1f))
                                }
                            }
                        }
                    }
                } else {
                    // 今日熏听目标进度条（点击可修改每日目标，与 Web 账本实时双向同步）
                    val todayMin = todaySec / 60
                    val dailyTarget = settings.dailyTargetMinutes.coerceIn(5, 600)
                    val progressPct = ((todayMin * 100) / dailyTarget).coerceIn(0, 100)
                    val reached = todayMin >= dailyTarget
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(10.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                            .clickable { showDailyTargetDialog = true }
                            .padding(horizontal = 10.dp, vertical = 8.dp),
                        verticalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "今日熏听 $todayMin / $dailyTarget 分钟",
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.SemiBold,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (reached) "已达标 · 改目标" else "完成 $progressPct% · 改目标",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                maxLines = 1
                            )
                        }
                        LinearProgressIndicator(
                            progress = { (todayMin.toFloat() / dailyTarget.toFloat()).coerceIn(0f, 1f) },
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(6.dp)
                                .clip(RoundedCornerShape(3.dp))
                        )
                    }
                }
            }
        }

        if (showDailyTargetDialog) {
            var targetInput by remember(settings.dailyTargetMinutes) {
                mutableStateOf(settings.dailyTargetMinutes.toString())
            }
            val parsedTarget = targetInput.trim().toIntOrNull()
            val isValidTarget = parsedTarget != null && parsedTarget in 5..600
            AlertDialog(
                onDismissRequest = { showDailyTargetDialog = false },
                modifier = Modifier.imePadding(),
                title = { Text("修改每日熏听目标") },
                text = {
                    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(
                            text = "设置每天期望的有效熏听时长（5～600 分钟），手机端与网页账本实时同步。",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        OutlinedTextField(
                            value = targetInput,
                            onValueChange = { raw -> targetInput = raw.filter { it.isDigit() }.take(3) },
                            label = { Text("目标分钟数") },
                            singleLine = true,
                            isError = targetInput.isNotEmpty() && !isValidTarget,
                            supportingText = {
                                Text(if (isValidTarget || targetInput.isEmpty()) "范围 5～600 分钟" else "请输入 5～600 之间的整数")
                            },
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                            modifier = Modifier.fillMaxWidth()
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            listOf(30, 45, 60, 90, 120).forEach { preset ->
                                FilterChip(
                                    selected = parsedTarget == preset,
                                    onClick = { targetInput = preset.toString() },
                                    label = { Text("${preset}分", maxLines = 1) }
                                )
                            }
                        }
                    }
                },
                confirmButton = {
                    Button(
                        enabled = isValidTarget,
                        onClick = {
                            if (parsedTarget != null) {
                                viewModel.setDailyTargetMinutes(parsedTarget)
                                showDailyTargetDialog = false
                            }
                        }
                    ) { Text("保存") }
                },
                dismissButton = {
                    TextButton(onClick = { showDailyTargetDialog = false }) { Text("取消") }
                }
            )
        }

        // 下一场计划卡片：2 行左右对称，点击整张卡片跳转「播放计划」Tab
        val nextSlot = scheduleUi.slots.firstOrNull { it.id == scheduleUi.nextSlotId }
        val nextAt = scheduleUi.nextTriggerAt
        val nextStepNames = if (nextSlot != null) {
            scheduleUi.stepsBySlot[nextSlot.id].orEmpty()
                .sortedBy { it.orderIndex }
                .mapNotNull { step -> scheduleUi.plans.firstOrNull { it.id == step.planId }?.name }
        } else emptyList()
        Card(
            onClick = onOpenSchedules,
            colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)),
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 14.dp, vertical = 10.dp),
                verticalArrangement = Arrangement.spacedBy(5.dp)
            ) {
                if (nextSlot != null && nextAt != null && !schedulePaused) {
                    val slotTitle = nextSlot.label.ifBlank { "时间槽" }
                    val hhmm = nextAt.format(homeClockFormatter)
                    // 第 1 行：左「下一场 · 07:20  早间熏听」，右离线就绪胶囊
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "下一场 · $hhmm  $slotTitle",
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.onSurface,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        scheduleUi.nextSlotCachedReady?.let { ready ->
                            Text(
                                text = "离线就绪 $ready",
                                modifier = Modifier
                                    .clip(RoundedCornerShape(999.dp))
                                    .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.14f))
                                    .padding(horizontal = 8.dp, vertical = 2.dp),
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1
                            )
                        }
                    }
                    // 第 2 行：左「12-15 上学日 · 章节书」，右轻量「查看计划 ›」
                    val planTail = if (nextStepNames.isNotEmpty()) " · ${nextStepNames.joinToString(" → ")}" else ""
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "${nextAt.format(homeDateFormatter)} ${homeModeLabel(nextSlot.mode, customModeName)}$planTail",
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "查看计划 ›",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                } else {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = if (schedulePaused) "下一场 · 已暂停排课" else "下一场 · 暂无待触发时间槽",
                            modifier = Modifier
                                .weight(1f)
                                .padding(end = 8.dp),
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Medium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "查看计划 ›",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary,
                            maxLines = 1
                        )
                    }
                }
            }
        }

        // 核心大号播控台卡片
        Card(modifier = Modifier.fillMaxWidth()) {
            Column(
                modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = pb.activeScheduleName?.let { "计划中：$it" } ?: "当前播放",
                        modifier = Modifier
                            .weight(1f)
                            .padding(end = 8.dp),
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.primary,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Icon(
                            imageVector = when (pb.audioOutput.outputType) {
                                AudioOutputType.BT_HEADSET, AudioOutputType.WIRED_HEADSET -> Icons.Default.Headphones
                                AudioOutputType.BT_SPEAKER -> Icons.Default.Speaker
                                AudioOutputType.SPEAKER -> Icons.AutoMirrored.Filled.VolumeUp
                            },
                            contentDescription = null,
                            modifier = Modifier.size(16.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        Text(
                            text = "${pb.audioOutput.deviceName} · ${pb.audioOutput.currentVolumePercent}%",
                            style = MaterialTheme.typography.labelMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }

                val track = pb.activeTrack
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = track?.title ?: "当前无播放曲目",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Clip,
                        modifier = Modifier
                            .fillMaxWidth()
                            .basicMarquee(
                                initialDelayMillis = 600,
                                repeatDelayMillis = 1200,
                                velocity = 40.dp
                            )
                    )
                    val subLine = if (track != null) {
                        val queueInfo = if (pb.queueTotal > 0) " · ${pb.queueIndex + 1}/${pb.queueTotal}" else ""
                        val softInfo = if (pb.softStopPendingFinish) " · 本首播完即停" else ""
                        "${track.folderPath}$queueInfo$softInfo"
                    } else {
                        "可前往「资源库」点击播放"
                    }
                    Text(
                        text = subLine,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    pb.tempPauseResumeAtMs?.takeIf { it > 0L }?.let { resumeAtMs ->
                        val remainSec = ((resumeAtMs - nowMs).coerceAtLeast(0L) / 1000L)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.10f))
                                .padding(horizontal = 10.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "${formatMs(remainSec * 1000L)} 后自动续播",
                                style = MaterialTheme.typography.labelMedium,
                                color = MaterialTheme.colorScheme.primary,
                                fontWeight = FontWeight.Medium,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(4.dp),
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Surface(
                                    onClick = { viewModel.cancelTempPause(true) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.primary.copy(alpha = 0.16f),
                                    contentColor = MaterialTheme.colorScheme.primary
                                ) {
                                    Text(
                                        text = "立即继续",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                                Surface(
                                    onClick = { viewModel.cancelTempPause(false) },
                                    shape = RoundedCornerShape(999.dp),
                                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.8f),
                                    contentColor = MaterialTheme.colorScheme.onSurfaceVariant
                                ) {
                                    Text(
                                        text = "取消续播",
                                        modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
                                        style = MaterialTheme.typography.labelSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                        }
                    }
                }

                // 进度条：防误触，禁用轨道单点跳变；仅按住拇指拖动或长按 ≥250ms 后横向拖动预览，松手后再 seek
                val dur = (track?.durationMs ?: 0L).coerceAtLeast(1L)
                val pos = (track?.positionMs ?: 0L).coerceIn(0L, dur)
                var dragPosMs by remember(track?.id) { mutableStateOf<Long?>(null) }
                val shownPos = dragPosMs ?: pos
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    WebSlider(
                        value = shownPos.toFloat() / dur.toFloat(),
                        onValueChange = { ratio -> dragPosMs = (ratio * dur).toLong().coerceIn(0L, dur) },
                        onValueChangeFinished = {
                            dragPosMs?.let { viewModel.seekTo(it) }
                            dragPosMs = null
                        },
                        enabled = track != null,
                        allowTapToJump = false,
                        requireThumbOrLongPressDrag = true
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        Text(formatMs(shownPos), style = MaterialTheme.typography.labelSmall)
                        Text(formatMs(dur), style = MaterialTheme.typography.labelSmall)
                    }
                }

                // 播放控制行（与常见音频 App 一致）：[播放列表] [上一首] [播放/暂停] [下一首] [定时播放]
                val sleepTimerActive = pb.sleepTimerEndAtMs > 0L || pb.sleepTimerStopAfterTrack
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceEvenly,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = {
                            // 无播放队列时也与其他图标同色，点击给出提示而不是置灰
                            if (pb.queue.isNotEmpty()) showPlaylist = true
                            else viewModel.showToast("当前没有播放列表")
                        },
                        modifier = Modifier.size(48.dp)
                    ) {
                        Icon(
                            imageVector = Icons.AutoMirrored.Filled.QueueMusic,
                            contentDescription = "播放列表",
                            modifier = Modifier.size(26.dp)
                        )
                    }
                    IconButton(onClick = { viewModel.previousTrack() }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Default.SkipPrevious, contentDescription = "上一首", modifier = Modifier.size(34.dp))
                    }
                    FilledIconButton(
                        onClick = { viewModel.togglePlayPause() },
                        shape = CircleShape,
                        modifier = Modifier.size(68.dp)
                    ) {
                        Icon(
                            imageVector = if (pb.playing) Icons.Default.Pause else Icons.Default.PlayArrow,
                            contentDescription = if (pb.playing) "暂停" else "播放",
                            modifier = Modifier.size(40.dp)
                        )
                    }
                    IconButton(onClick = { viewModel.nextTrack() }, modifier = Modifier.size(52.dp)) {
                        Icon(Icons.Default.SkipNext, contentDescription = "下一首", modifier = Modifier.size(34.dp))
                    }
                    IconButton(onClick = { showSleepTimer = true }, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.Timer,
                            contentDescription = "定时播放",
                            modifier = Modifier.size(26.dp),
                            tint = if (sleepTimerActive) MaterialTheme.colorScheme.primary else Color.Unspecified
                        )
                    }
                }

                // 定时停止生效中：显示剩余时间，点击可取消
                if (sleepTimerActive) {
                    val remainMs = (pb.sleepTimerEndAtMs - nowMs).coerceAtLeast(0L)
                    Text(
                        text = if (pb.sleepTimerStopAfterTrack) {
                            "定时停止：播完当前这首后停止 · 点击取消"
                        } else {
                            "定时停止：还剩 ${formatMs(remainMs)} · 点击取消"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary,
                        modifier = Modifier
                            .clickable { viewModel.cancelSleepTimer() }
                            .padding(vertical = 2.dp)
                    )
                }

                // 精听四合一 + 倍速 + 音量 + 外放扩音 + 盲操提示：整组收紧到 8dp 间距；
                // 统一关闭 M3 默认 48dp 最小交互高度，避免标题行右侧小按钮把标题行撑到 48dp 后在滑条上方留出宽缝
                val canTempPause = pb.playing || pb.tempPauseResumeAtMs != null
                val tempPauseActive = pb.tempPauseResumeAtMs != null
                val abLoopActive = pb.abLoop.active
                val abLoopArmed = pb.abLoop.aMs > 0L
                CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
                    Column(
                        modifier = Modifier.fillMaxWidth(),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        // 精听四合一单行等宽胶囊：退10秒 | A-B 三态 | 停5分 | 停10分
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            SlimActionPill(
                                text = "退10秒",
                                icon = Icons.Default.Replay10,
                                active = false,
                                enabled = true,
                                onClick = { viewModel.rewind10s() },
                                modifier = Modifier.weight(1f)
                            )
                            SlimActionPill(
                                text = when {
                                    abLoopActive -> "复读中"
                                    abLoopArmed -> "定B点"
                                    else -> "A-B"
                                },
                                icon = if (abLoopActive) Icons.Rounded.RepeatOn else Icons.Rounded.Repeat,
                                active = abLoopActive || abLoopArmed,
                                enabled = true,
                                onClick = { viewModel.toggleAbLoop() },
                                modifier = Modifier.weight(1f)
                            )
                            SlimActionPill(
                                text = "停5分",
                                icon = Icons.Rounded.HourglassBottom,
                                active = tempPauseActive && pb.tempPauseMinutes == 5,
                                enabled = canTempPause,
                                onClick = { viewModel.pauseTemporarily(5) },
                                modifier = Modifier.weight(1f)
                            )
                            SlimActionPill(
                                text = "停10分",
                                icon = Icons.Rounded.HourglassBottom,
                                active = tempPauseActive && pb.tempPauseMinutes == 10,
                                enabled = canTempPause,
                                onClick = { viewModel.pauseTemporarily(10) },
                                modifier = Modifier.weight(1f)
                            )
                        }

                        // 倍速与音量组合容器：收紧「倍速 → 音量」间距至 6dp
                        Column(
                            modifier = Modifier.fillMaxWidth(),
                            verticalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            // 倍速控制区：标题行（紧凑小按钮）→ 2dp → 28dp 滑条 → 紧贴 7 点细刻度
                            var dragSpeed by remember { mutableStateOf<Float?>(null) }
                            val shownSpeed = dragSpeed ?: pb.speed
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "播放倍速：%.2fx".format(shownSpeed),
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                        WebSmallButton(label = "-0.05", onClick = { viewModel.adjustSpeed(-0.05f) })
                                        // 与网页一致：一键恢复 1.0x 常驻显示，倍速回到 1.0 时按钮不消失
                                        WebSmallButton(label = "1.0x", onClick = { viewModel.setSpeed(1.0f) })
                                        WebSmallButton(label = "+0.05", onClick = { viewModel.adjustSpeed(0.05f) })
                                    }
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                WebSlider(
                                    value = shownSpeed.coerceIn(0.5f, 2.0f),
                                    onValueChange = { snapped -> dragSpeed = snapped },
                                    onValueChangeFinished = {
                                        dragSpeed?.let { viewModel.setSpeed(it) }
                                        dragSpeed = null
                                    },
                                    valueRange = 0.5f..2.0f,
                                    step = 0.05f,
                                    allowTapToJump = false,
                                    containerHeight = 28.dp
                                )
                                SpeedScaleRuler(speed = shownSpeed, onPick = { viewModel.setSpeed(it) })
                            }

                            // 音量控制区：与倍速区严格对称（标题行 → 2dp → 28dp 滑条）
                            var dragVolume by remember { mutableStateOf<Int?>(null) }
                            val shownVolume = dragVolume ?: pb.audioOutput.currentVolumePercent
                            Column(modifier = Modifier.fillMaxWidth()) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically
                                ) {
                                    Text(
                                        text = "音量：$shownVolume%",
                                        modifier = Modifier.weight(1f),
                                        style = MaterialTheme.typography.titleSmall,
                                        fontWeight = FontWeight.SemiBold,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    WebSmallButton(
                                        label = if (settings.loudnessNormEnabled) "响度均衡：开" else "响度均衡：关",
                                        tonal = settings.loudnessNormEnabled,
                                        onClick = { viewModel.setLoudnessNorm(!settings.loudnessNormEnabled) }
                                    )
                                }
                                Spacer(modifier = Modifier.height(2.dp))
                                WebSlider(
                                    value = shownVolume.toFloat(),
                                    onValueChange = { snapped -> dragVolume = kotlin.math.round(snapped).toInt().coerceIn(0, 100) },
                                    onValueChangeFinished = {
                                        dragVolume?.let { viewModel.setVolume(it) }
                                        dragVolume = null
                                    },
                                    valueRange = 0f..100f,
                                    step = 5f,
                                    allowTapToJump = false,
                                    containerHeight = 28.dp
                                )
                            }
                        }

                        // 本机外放扩音：极紧凑单行 4 档胶囊（关 | 轻度 | 户外 | 强力）
                        SpeakerBoostControl(
                            selectedLevel = settings.speakerBoostLevel,
                            bypassedByExternalDevice = pb.audioOutput.speakerBoostBypassedByExternalDevice &&
                                settings.speakerBoostLevel != AudioBoostLevel.OFF,
                            onSelect = { viewModel.setSpeakerBoostLevel(it) }
                        )

                        Text(
                            text = "盲操提示：长按音量键或双击耳机线控回退 8 秒",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }
        }
    }

    // 播放列表弹层：由进度条右侧的图标入口打开
    if (showPlaylist && pb.queue.isNotEmpty()) {
        PlaylistSheet(
            queue = pb.queue,
            currentIndex = pb.queueIndex,
            onPlay = { viewModel.playQueueItem(it) },
            onClearQueue = { viewModel.clearPlaybackQueue() },
            onDismiss = { showPlaylist = false }
        )
    }

    // 定时停止弹层：由「下一首」右侧的定时播放图标打开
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
}

/**
 * 播放列表弹层：按播放顺序列出当前队列，点按任意条目直接跳播并收起；当前条目高亮，打开时自动滚到可见范围。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlaylistSheet(
    queue: List<QueueItemUi>,
    currentIndex: Int,
    onPlay: (Int) -> Unit,
    onClearQueue: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    val listState = rememberLazyListState()
    var showClearConfirm by remember { mutableStateOf(false) }
    // 打开时把当前曲目滚到可见范围（上方多留 2 条作为上下文）
    LaunchedEffect(currentIndex) {
        if (currentIndex in queue.indices) {
            listState.scrollToItem((currentIndex - 2).coerceAtLeast(0))
        }
    }
    if (showClearConfirm) {
        AlertDialog(
            onDismissRequest = { showClearConfirm = false },
            text = { Text("清空当前待播队列？") },
            dismissButton = {
                TextButton(onClick = { showClearConfirm = false }) {
                    Text("取消")
                }
            },
            confirmButton = {
                TextButton(
                    onClick = {
                        showClearConfirm = false
                        onClearQueue()
                        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
                    }
                ) {
                    Text("清空")
                }
            }
        )
    }
    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .fillMaxHeight(0.62f)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = 20.dp, end = 12.dp, top = 4.dp, bottom = 4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "播放列表（${queue.size}）",
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold
                )
                if (queue.isNotEmpty()) {
                    TextButton(onClick = { showClearConfirm = true }) {
                        Text(
                            text = "清空",
                            style = MaterialTheme.typography.labelLarge,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp),
                contentPadding = PaddingValues(start = 12.dp, end = 12.dp, bottom = 24.dp)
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

/** 播放列表中的一行：序号 + 曲名（+ 倍速），当前条目高亮并标「播放中」 */
@Composable
private fun PlaylistRow(
    index: Int,
    item: QueueItemUi,
    isCurrent: Boolean,
    onClick: () -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .background(if (isCurrent) primary.copy(alpha = 0.12f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = "${index + 1}",
            modifier = Modifier.widthIn(min = 28.dp),
            style = MaterialTheme.typography.labelMedium,
            color = if (isCurrent) primary else muted,
            textAlign = TextAlign.Center
        )
        Text(
            text = item.title,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            fontWeight = if (isCurrent) FontWeight.SemiBold else FontWeight.Normal,
            color = if (isCurrent) primary else MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        if (kotlin.math.abs(item.speed - 1.0f) >= 0.01f) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "%.2fx".format(item.speed),
                style = MaterialTheme.typography.labelSmall,
                color = muted
            )
        }
        if (isCurrent) {
            Spacer(modifier = Modifier.width(8.dp))
            Text(
                text = "播放中",
                style = MaterialTheme.typography.labelSmall,
                color = primary
            )
        }
    }
}

/**
 * 定时停止弹层：选择倒计时时长（或自定义分钟数）后到点淡出停止，也可选「播完当前这首再停」或取消。
 */
@OptIn(ExperimentalLayoutApi::class, ExperimentalMaterial3Api::class)
@Composable
private fun SleepTimerSheet(
    endAtMs: Long,
    stopAfterTrack: Boolean,
    onSetMinutes: (Int) -> Unit,
    onSetFinishTrack: () -> Unit,
    onCancel: () -> Unit,
    onDismiss: () -> Unit
) {
    val sheetState = rememberModalBottomSheetState()
    val scope = rememberCoroutineScope()
    // 先执行动作，再收起弹层
    fun close(action: () -> Unit) {
        action()
        scope.launch { sheetState.hide() }.invokeOnCompletion { onDismiss() }
    }
    val active = endAtMs > 0L || stopAfterTrack
    var customMinutes by remember { mutableIntStateOf(30) }
    var wheelOpen by remember { mutableStateOf(false) }
    val primary = MaterialTheme.colorScheme.primary

    ModalBottomSheet(
        onDismissRequest = onDismiss,
        sheetState = sheetState
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 20.dp)
                .padding(bottom = 32.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            Text(
                text = "定时播放",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            if (active) {
                val remainMin = ((endAtMs - System.currentTimeMillis()).coerceAtLeast(0L) + 59_999L) / 60_000L
                Text(
                    text = if (stopAfterTrack) "已设置：播完当前这首后停止" else "已设置：约 $remainMin 分钟后停止",
                    style = MaterialTheme.typography.bodyMedium,
                    color = primary
                )
            }
            // 常用倒计时时长：一行五个等宽按钮（自绘紧凑样式，避免系统 Chip 内边距把「分」裁掉）
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf(10, 20, 30, 60, 90).forEach { minutes ->
                    TimerChip(
                        label = "$minutes 分",
                        onClick = { close { onSetMinutes(minutes) } },
                        modifier = Modifier.weight(1f)
                    )
                }
            }
            // 自定义分钟数：展开上下滚动轮盘选择
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedButton(
                    onClick = { wheelOpen = !wheelOpen },
                    modifier = Modifier.weight(1f)
                ) {
                    Text(
                        text = if (wheelOpen) "收起自定义" else "自定义：$customMinutes 分钟",
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                Button(
                    onClick = { close { onSetMinutes(customMinutes) } },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("开始计时", maxLines = 1)
                }
            }
            if (wheelOpen) {
                MinutesWheel(
                    selected = customMinutes,
                    onSelectedChange = { customMinutes = it },
                    modifier = Modifier.fillMaxWidth()
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                FilledTonalButton(
                    onClick = { close(onSetFinishTrack) },
                    modifier = Modifier.weight(1f)
                ) {
                    Text("播完当前这首再停", maxLines = 1)
                }
                if (active) {
                    OutlinedButton(
                        onClick = { close(onCancel) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text("取消定时", maxLines = 1)
                    }
                }
            }
        }
    }
}

/**
 * 精听四合一等宽胶囊：固定 34dp 高 + 药丸圆角，内部图标/文字紧凑居中；
 * 调用方需将 [LocalMinimumInteractiveComponentSize] 置为 Dp.Unspecified，避免 M3 默认 48dp 交互高度撑出上下白边。
 */
@Composable
private fun SlimActionPill(
    text: String,
    icon: ImageVector,
    active: Boolean,
    enabled: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colorScheme = MaterialTheme.colorScheme
    val containerColor = when {
        !enabled -> colorScheme.onSurface.copy(alpha = 0.12f)
        active -> colorScheme.primaryContainer
        else -> colorScheme.surfaceVariant
    }
    val contentColor = when {
        !enabled -> colorScheme.onSurface.copy(alpha = 0.38f)
        active -> colorScheme.onPrimaryContainer
        else -> colorScheme.onSurfaceVariant
    }
    Surface(
        onClick = onClick,
        enabled = enabled,
        shape = RoundedCornerShape(999.dp),
        color = containerColor,
        contentColor = contentColor,
        modifier = modifier.height(34.dp)
    ) {
        Row(
            modifier = Modifier
                .fillMaxSize()
                .padding(horizontal = 3.dp),
            horizontalArrangement = Arrangement.spacedBy(2.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                modifier = Modifier.size(13.dp)
            )
            Text(
                text = text,
                fontSize = 11.5.sp,
                lineHeight = 13.sp,
                fontWeight = if (active) FontWeight.SemiBold else FontWeight.Medium,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Clip
            )
        }
    }
}

/**
 * 本机外放扩音 4 档分段切换胶囊：360dp 屏幕严格单行不折行；
 * 标题右侧同行内联小号浅灰括号提示（限外放生效 / 外设暂不生效），移除独立副标题行。
 */
@Composable
private fun SpeakerBoostControl(
    selectedLevel: AudioBoostLevel,
    bypassedByExternalDevice: Boolean,
    onSelect: (AudioBoostLevel) -> Unit
) {
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val hintText = if (bypassedByExternalDevice) "（外设暂不生效）" else "（限外放生效）"
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Text(
            text = buildAnnotatedString {
                withStyle(
                    SpanStyle(
                        fontSize = 12.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                ) {
                    append("外放扩音")
                }
                withStyle(
                    SpanStyle(
                        fontSize = 11.sp,
                        fontWeight = FontWeight.Normal,
                        color = muted
                    )
                ) {
                    append(hintText)
                }
            },
            modifier = Modifier.weight(1f),
            lineHeight = 15.sp,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Surface(
            modifier = Modifier
                .width(144.dp)
                .height(26.dp),
            shape = RoundedCornerShape(9.dp),
            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.55f))
        ) {
            Row(
                modifier = Modifier.fillMaxSize(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                AudioBoostLevel.entries.forEach { level ->
                    val isSelected = level == selectedLevel
                    Box(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .padding(1.dp)
                            .clip(RoundedCornerShape(8.dp))
                            .background(if (isSelected) primary else Color.Transparent)
                            .clickable { onSelect(level) },
                        contentAlignment = Alignment.Center
                    ) {
                        Text(
                            text = level.label,
                            fontSize = 11.sp,
                            lineHeight = 13.sp,
                            fontWeight = if (isSelected) FontWeight.Bold else FontWeight.Medium,
                            color = if (isSelected) {
                                MaterialTheme.colorScheme.onPrimary
                            } else {
                                muted
                            },
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 定时时长快捷按钮：紧凑自绘样式，等宽排布，文字不会被系统 Chip 的内边距裁切。
 */
@Composable
private fun TimerChip(label: String, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val primary = MaterialTheme.colorScheme.primary
    Surface(
        onClick = onClick,
        modifier = modifier,
        shape = RoundedCornerShape(9.dp),
        color = primary.copy(alpha = 0.10f),
        contentColor = primary
    ) {
        Text(
            text = label,
            modifier = Modifier
                .fillMaxWidth()
                .padding(vertical = 9.dp),
            textAlign = TextAlign.Center,
            fontSize = 12.sp,
            fontWeight = FontWeight.SemiBold,
            maxLines = 1,
            softWrap = false
        )
    }
}

/**
 * 1–180 分钟的上下滚动轮盘：中间一格高亮，停止滚动后回填选中值。
 */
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
    val primary = MaterialTheme.colorScheme.primary
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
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
                .background(primary.copy(alpha = 0.10f), RoundedCornerShape(10.dp))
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
                        color = if (isCenter) primary else muted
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
