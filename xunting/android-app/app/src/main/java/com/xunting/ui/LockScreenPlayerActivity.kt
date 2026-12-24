package com.xunting.ui

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.Build
import android.os.Bundle
import android.util.Log
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import kotlinx.coroutines.delay
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.Icon
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import com.xunting.AppBrandConfig
import com.xunting.XuntingApplication
import com.xunting.media.LockScreenTriggerPolicy
import com.xunting.media.PlaybackControlReceiver
import com.xunting.media.PlaybackHub
import com.xunting.media.XuntingPlaybackService
import com.xunting.ui.theme.XuntingTheme
import java.lang.ref.WeakReference
import java.time.Instant
import java.time.LocalDateTime
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.Locale

/**
 * 锁屏快捷播控页：
 * - 仅配置 showWhenLocked，严禁调用 requestDismissKeyguard 或 FLAG_DISMISS_KEYGUARD，保持设备锁屏保护；
 * - 低眩光护眼深色背景 + 清晰分区层次，适配 360dp 窄屏单行不折行；
 * - onResume 即清理一次性 FullScreenIntent 辅助通知；解锁、播放结束回到待机或手动点击退出时自动 finish()。
 */
class LockScreenPlayerActivity : ComponentActivity() {

    companion object {
        private const val TAG = "LockScreenPlayerActivity"

        @Volatile
        var isVisible: Boolean = false
            private set

        @Volatile
        private var activeRef: WeakReference<LockScreenPlayerActivity>? = null

        private val CLOCK_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val DATE_FORMATTER: DateTimeFormatter = DateTimeFormatter.ofPattern("M月d日 EEEE", Locale.CHINA)

        fun dismissIfShowing() {
            val activity = activeRef?.get() ?: return
            activity.runOnUiThread {
                if (!activity.isFinishing && !activity.isDestroyed) {
                    activity.finish()
                }
            }
        }
    }

    private val currentDateTime = mutableStateOf(LocalDateTime.now())

    private val systemEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            when (intent?.action) {
                Intent.ACTION_TIME_TICK,
                Intent.ACTION_TIME_CHANGED,
                Intent.ACTION_TIMEZONE_CHANGED -> {
                    currentDateTime.value = LocalDateTime.now()
                }
                Intent.ACTION_USER_PRESENT -> {
                    XuntingPlaybackService.cancelLockScreenNotification(this@LockScreenPlayerActivity)
                    if (!isFinishing && !isDestroyed) finish()
                }
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        // 仅允许显示在锁屏之上，绝不解除锁屏保护（严禁 requestDismissKeyguard / FLAG_DISMISS_KEYGUARD）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
        } else {
            @Suppress("DEPRECATION")
            window.addFlags(WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED)
        }

        val bgArgb = Color(0xFF0E1511).toArgb()
        @Suppress("DEPRECATION")
        window.statusBarColor = bgArgb
        @Suppress("DEPRECATION")
        window.navigationBarColor = bgArgb

        activeRef = WeakReference(this)
        currentDateTime.value = LocalDateTime.now()

        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_TIME_TICK)
            addAction(Intent.ACTION_TIME_CHANGED)
            addAction(Intent.ACTION_TIMEZONE_CHANGED)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.registerReceiver(this, systemEventReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
        } else {
            @Suppress("DEPRECATION")
            registerReceiver(systemEventReceiver, filter)
        }

        val app = application as XuntingApplication

        setContent {
            XuntingTheme {
                val pb by PlaybackHub.state.collectAsState()
                val nextTrigger by app.slotScheduler.nextTrigger.collectAsState()
                val settings by app.preferences.settingsFlow.collectAsState(
                    initial = com.xunting.data.prefs.AppSettings()
                )
                val now = currentDateTime.value

                val activeTitle = pb.activeTrack?.title?.takeIf { it.isNotBlank() }
                val hasActiveSession = pb.hasActiveSession

                // 兜底自动退出（方案 B + 状态已同步护栏）：
                // 严禁在首帧未同步默认态或服务未就绪时触发秒退；仅当确认回到真正空待机态才自动关闭
                LaunchedEffect(pb.stateSynced, pb.playing, pb.tempPauseResumeAtMs, hasActiveSession) {
                    if (!pb.stateSynced || PlaybackHub.activeService == null) return@LaunchedEffect
                    if (LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                            isPlaying = pb.playing,
                            tempPauseResumeAtMs = pb.tempPauseResumeAtMs,
                            hasActiveTrack = hasActiveSession
                        )
                    ) {
                        delay(250L)
                        val latest = PlaybackHub.state.value
                        if (latest.stateSynced &&
                            PlaybackHub.activeService != null &&
                            LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                                isPlaying = latest.playing,
                                tempPauseResumeAtMs = latest.tempPauseResumeAtMs,
                                hasActiveTrack = latest.hasActiveSession
                            )
                        ) {
                            Log.i(TAG, "检测到播放任务已彻底结束进入空待机，自动关闭锁屏播控页")
                            XuntingPlaybackService.cancelLockScreenNotification(this@LockScreenPlayerActivity)
                            if (!isFinishing && !isDestroyed) finish()
                        }
                    }
                }

                val nextHint = nextTrigger?.let { next ->
                    val hhmm = next.triggerAt.format(CLOCK_FORMATTER)
                    val modeText = com.xunting.domain.schedule.ScheduleModeResolver.displayName(
                        next.slot.mode,
                        settings.customModeName
                    )
                    val label = next.slot.label.trim()
                    if (label.isNotEmpty()) "下一场 $hhmm $label · $modeText" else "下一场 $hhmm $modeText"
                } ?: "暂无待播计划"

                val mainTitle = activeTitle ?: nextHint
                val subHint = when {
                    activeTitle != null && !pb.activeScheduleName.isNullOrBlank() -> "当前计划：${pb.activeScheduleName}"
                    activeTitle != null -> nextHint
                    else -> "按课表自动守护"
                }

                LockScreenPlayerContent(
                    clockText = now.format(CLOCK_FORMATTER),
                    dateText = now.format(DATE_FORMATTER),
                    isPlaying = pb.playing,
                    hasActiveTrack = activeTitle != null,
                    trackTitle = mainTitle,
                    scheduleOrNextHint = subHint,
                    tempPauseResumeAtMs = pb.tempPauseResumeAtMs,
                    tempPauseMinutes = pb.tempPauseMinutes,
                    onExit = { exitByUser() },
                    onPrev = { dispatchControl(PlaybackControlReceiver.ACTION_PREV) },
                    onPlayPause = { dispatchControl(PlaybackControlReceiver.ACTION_PLAY_PAUSE) },
                    onNext = { dispatchControl(PlaybackControlReceiver.ACTION_NEXT) },
                    onPause5 = { dispatchControl(PlaybackControlReceiver.ACTION_TEMP_PAUSE_5, allowToggleOff = true) },
                    onPause10 = { dispatchControl(PlaybackControlReceiver.ACTION_TEMP_PAUSE_10, allowToggleOff = true) }
                )
            }
        }
    }

    override fun onResume() {
        super.onResume()
        isVisible = true
        activeRef = WeakReference(this)
        currentDateTime.value = LocalDateTime.now()
        Log.i(TAG, "锁屏快捷播控页已展示，清理一次性全屏辅助通知")
        // 锁屏页已可见，立即撤回一次性静默 FullScreenIntent 辅助通知，避免通知栏残留
        XuntingPlaybackService.cancelLockScreenNotification(this)
    }

    override fun onPause() {
        isVisible = false
        super.onPause()
    }

    override fun onDestroy() {
        isVisible = false
        if (activeRef?.get() === this) {
            activeRef = null
        }
        runCatching { unregisterReceiver(systemEventReceiver) }
        super.onDestroy()
    }

    private fun exitByUser() {
        XuntingPlaybackService.markLockScreenDismissedByUser(this)
        if (!isFinishing && !isDestroyed) finish()
    }

    private fun dispatchControl(action: String, allowToggleOff: Boolean = false) {
        val activeService = PlaybackHub.activeService
        if (activeService != null) {
            when (action) {
                PlaybackControlReceiver.ACTION_PREV -> activeService.previousTrack()
                PlaybackControlReceiver.ACTION_PLAY_PAUSE -> activeService.togglePlayPause()
                PlaybackControlReceiver.ACTION_NEXT -> activeService.nextTrack()
                PlaybackControlReceiver.ACTION_TEMP_PAUSE_5 -> activeService.pauseTemporarily(5, allowToggleOff = allowToggleOff)
                PlaybackControlReceiver.ACTION_TEMP_PAUSE_10 -> activeService.pauseTemporarily(10, allowToggleOff = allowToggleOff)
            }
            return
        }
        val intent = Intent(this, XuntingPlaybackService::class.java).apply {
            this.action = action
            if (allowToggleOff) {
                putExtra(PlaybackControlReceiver.EXTRA_ALLOW_TOGGLE_OFF, true)
            }
        }
        runCatching { ContextCompat.startForegroundService(this, intent) }
    }
}

@Composable
private fun LockScreenPlayerContent(
    clockText: String,
    dateText: String,
    isPlaying: Boolean,
    hasActiveTrack: Boolean,
    trackTitle: String,
    scheduleOrNextHint: String,
    tempPauseResumeAtMs: Long?,
    tempPauseMinutes: Int,
    onExit: () -> Unit,
    onPrev: () -> Unit,
    onPlayPause: () -> Unit,
    onNext: () -> Unit,
    onPause5: () -> Unit,
    onPause10: () -> Unit
) {
    val bgColor = Color(0xFF0E1511)
    val surfaceColor = Color(0xFF16211B)
    val surfaceBorder = Color(0xFF25362D)
    val primaryGreen = Color(0xFF2E7D32)
    val accentGreen = Color(0xFF81C784)
    val textPrimary = Color(0xFFF0F5F1)
    val textSecondary = Color(0xFF9FB3A7)
    val textMuted = Color(0xFF7B9185)

    val resumeClock = tempPauseResumeAtMs?.takeIf { it > 0L }?.let {
        Instant.ofEpochMilli(it).atZone(ZoneId.systemDefault()).format(DateTimeFormatter.ofPattern("HH:mm"))
    }
    val statusBadgeText = when {
        resumeClock != null -> "临时暂停 · $resumeClock 恢复"
        isPlaying -> "播放中"
        hasActiveTrack -> "已暂停"
        else -> "待机中"
    }
    val is5Active = resumeClock != null && tempPauseMinutes == 5
    val is10Active = resumeClock != null && tempPauseMinutes == 10

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(bgColor)
            .statusBarsPadding()
            .navigationBarsPadding()
            .padding(horizontal = 20.dp, vertical = 12.dp),
        horizontalAlignment = Alignment.CenterHorizontally
    ) {
        // 1. 顶部轻栏：品牌标识 + 清晰退出按钮
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(
                text = AppBrandConfig.APP_DISPLAY_NAME,
                color = textMuted,
                fontSize = 13.sp,
                fontWeight = FontWeight.Medium,
                maxLines = 1,
                softWrap = false
            )
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(surfaceColor)
                    .border(1.dp, surfaceBorder, RoundedCornerShape(999.dp))
                    .clickable(onClick = onExit)
                    .padding(horizontal = 14.dp, vertical = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = "退出",
                    color = textSecondary,
                    fontSize = 13.sp,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }

        Spacer(modifier = Modifier.weight(0.55f))

        // 2. 低眩光时钟区
        Column(
            modifier = Modifier.fillMaxWidth(),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Text(
                text = clockText,
                color = textPrimary,
                fontSize = 54.sp,
                fontWeight = FontWeight.Light,
                letterSpacing = 1.5.sp,
                style = androidx.compose.ui.text.TextStyle(fontFeatureSettings = "tnum"),
                maxLines = 1,
                softWrap = false
            )
            Spacer(modifier = Modifier.height(2.dp))
            Text(
                text = dateText,
                color = textMuted,
                fontSize = 14.sp,
                maxLines = 1,
                softWrap = false
            )
        }

        Spacer(modifier = Modifier.weight(0.55f))

        // 3. 轻量化播控主体卡（信息 + 控播一体化，弱化大弹窗割裂感）
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .clip(RoundedCornerShape(24.dp))
                .background(surfaceColor)
                .border(1.dp, surfaceBorder, RoundedCornerShape(24.dp))
                .padding(horizontal = 18.dp, vertical = 20.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(
                        if (resumeClock != null || isPlaying) primaryGreen.copy(alpha = 0.24f)
                        else Color(0xFF23312A)
                    )
                    .padding(horizontal = 12.dp, vertical = 4.dp)
            ) {
                Text(
                    text = statusBadgeText,
                    color = if (resumeClock != null || isPlaying) accentGreen else textSecondary,
                    fontSize = 12.sp,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }

            Spacer(modifier = Modifier.height(12.dp))

            Text(
                text = trackTitle,
                color = textPrimary,
                fontSize = 19.sp,
                lineHeight = 26.sp,
                fontWeight = FontWeight.SemiBold,
                textAlign = TextAlign.Center,
                maxLines = 2,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(6.dp))

            Text(
                text = scheduleOrNextHint,
                color = textSecondary,
                fontSize = 13.sp,
                textAlign = TextAlign.Center,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis,
                modifier = Modifier.fillMaxWidth()
            )

            Spacer(modifier = Modifier.height(22.dp))

            // 居中舒展主控三键（64dp / 80dp / 64dp，大触控区防误触）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceEvenly,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1D2A23))
                        .border(1.dp, surfaceBorder, CircleShape)
                        .clickable(onClick = onPrev),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipPrevious,
                        contentDescription = "上一首",
                        tint = textPrimary,
                        modifier = Modifier.size(32.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(80.dp)
                        .clip(CircleShape)
                        .background(primaryGreen)
                        .clickable(onClick = onPlayPause),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isPlaying) Icons.Default.Pause else Icons.Default.PlayArrow,
                        contentDescription = if (isPlaying) "暂停" else "播放",
                        tint = Color.White,
                        modifier = Modifier.size(42.dp)
                    )
                }

                Box(
                    modifier = Modifier
                        .size(64.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF1D2A23))
                        .border(1.dp, surfaceBorder, CircleShape)
                        .clickable(onClick = onNext),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Default.SkipNext,
                        contentDescription = "下一首",
                        tint = textPrimary,
                        modifier = Modifier.size(32.dp)
                    )
                }
            }

            Spacer(modifier = Modifier.height(18.dp))

            // 两个等宽临时暂停胶囊（360dp 下强制单行不折行）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                LockScreenTempPausePill(
                    label = if (is5Active) "取消暂停" else "暂停 5 分钟",
                    active = is5Active,
                    onClick = onPause5,
                    modifier = Modifier.weight(1f)
                )
                LockScreenTempPausePill(
                    label = if (is10Active) "取消暂停" else "暂停 10 分钟",
                    active = is10Active,
                    onClick = onPause10,
                    modifier = Modifier.weight(1f)
                )
            }
        }

        Spacer(modifier = Modifier.weight(0.75f))

        // 4. 底部轻退出入口（单手拇指顺手退出）
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .clickable(onClick = onExit)
                .padding(horizontal = 20.dp, vertical = 10.dp),
            contentAlignment = Alignment.Center
        ) {
            Text(
                text = "退出锁屏播控",
                color = textMuted,
                fontSize = 13.sp,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}

@Composable
private fun LockScreenTempPausePill(
    label: String,
    active: Boolean,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val bg = if (active) Color(0xFF223E2C) else Color(0xFF1C2922)
    val border = if (active) Color(0xFF56A662) else Color(0xFF2D4036)
    val textColor = if (active) Color(0xFFB9F0C0) else Color(0xFFE0EDE3)

    Box(
        modifier = modifier
            .height(48.dp)
            .clip(RoundedCornerShape(999.dp))
            .background(bg)
            .border(1.dp, border, RoundedCornerShape(999.dp))
            .clickable(onClick = onClick)
            .padding(horizontal = 10.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = label,
            color = textColor,
            fontSize = 14.sp,
            fontWeight = FontWeight.Medium,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}
