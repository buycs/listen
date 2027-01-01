package com.xunting.media

import android.Manifest
import android.annotation.SuppressLint
import android.app.AlarmManager
import android.app.KeyguardManager
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.bluetooth.BluetoothA2dp
import android.bluetooth.BluetoothAdapter
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.media.AudioAttributes as AndroidAudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.PowerManager
import android.os.SystemClock
import android.util.Log
import android.view.KeyEvent
import android.widget.Toast
import androidx.annotation.OptIn
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.PlaybackException
import androidx.media3.common.PlaybackParameters
import androidx.media3.common.Player
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DefaultDataSource
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.LeastRecentlyUsedCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import androidx.media3.exoplayer.DefaultRenderersFactory
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import androidx.media3.session.MediaStyleNotificationHelper
import com.xunting.AppBrandConfig
import com.xunting.MainActivity
import com.xunting.R
import com.xunting.XuntingApplication
import com.xunting.ui.LockScreenPlayerActivity
import com.xunting.widget.PlaybackAppWidgetProvider
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.StopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.CompiledPlan
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.data.model.LibrarySource
import com.xunting.data.db.FolderEntity
import com.xunting.domain.compiler.CompiledSlotStep
import com.xunting.domain.compiler.ContinueDailyPolicy
import com.xunting.domain.compiler.ContinueDailyStore
import com.xunting.domain.compiler.SlotSessionCompiler
import com.xunting.domain.compiler.SlidingBreakpointWrite
import com.xunting.domain.compiler.SlidingProgressCommitter
import com.xunting.domain.compiler.SlidingProgressWriteRequest
import com.xunting.domain.compiler.SlidingRoundSettlementGuard
import com.xunting.domain.schedule.ManualReplayProgressPolicy
import com.xunting.domain.schedule.ResumeHighWaterTracker
import com.xunting.domain.schedule.SeqResumeFlushReason
import com.xunting.domain.schedule.SeqResumeState
import com.xunting.domain.schedule.SlidingRoundsRuntime
import com.xunting.domain.schedule.SlidingRoundsStore
import com.xunting.domain.scheduler.PreemptAction
import com.xunting.domain.scheduler.PreemptPolicy
import com.xunting.domain.scheduler.SlotScheduler
import com.xunting.diagnostics.DiagnosticsSanitizer
import com.xunting.domain.scheduler.WakeupDiagnosticsLogger
import com.xunting.domain.scheduler.WakeupStage
import com.xunting.domain.scheduler.WakeupWakeLockRelay
import com.xunting.remote.DeviceEnv
import com.xunting.sync.CloudAuthErrorClassifier
import com.xunting.sync.DownloadManager
import com.xunting.sync.WebDavXmlParser
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 规格书 5.4 Media3 前台播放服务：
 * - Jellyfin FFmpeg 软解回落支持 WMA/APE/ALAC
 * - 扁平 CompiledPlayUnit 队列执行（三级倍速/阶梯变速/跟读静音停顿）
 * - 软停止防拖堂、时段撞车抢占、CONTINUE_DAILY 当日接力快照回写
 * - 蓝牙耳机防炸耳 3 秒线性淡入、断连瞬间暂停、响度均衡
 * - 有效收听 >= 5s 建立单次账本记录并按单次收听过程合并更新（周期增量落盘、跨零点拆分、完播防重计）、
 *   坏文件连续 3 首熔断、AB 复读与线控盲操
 */
@OptIn(UnstableApi::class)
class XuntingPlaybackService : MediaSessionService() {

    companion object {
        private const val TAG = "XuntingPlaybackService"
        private const val CHANNEL_ID = "xunting_playback_channel"
        private const val LEGACY_LOCKSCREEN_CHANNEL_ID = "xunting_lockscreen_overlay_channel"
        private const val LEGACY_LOCKSCREEN_CHANNEL_ID_V2 = "xunting_lockscreen_fsi_v2"
        private const val LOCKSCREEN_CHANNEL_ID = "xunting_lockscreen_fsi_v3"
        private const val NOTIFICATION_ID = 1001
        internal const val LOCKSCREEN_NOTIFICATION_ID = 1002
        private const val LOCKSCREEN_FSI_TIMEOUT_MS = 8_000L
        private const val MAX_CONSECUTIVE_ERRORS = 3
        private const val MAX_STREAM_RECONNECT_RETRIES = StreamReconnectGuard.DEFAULT_MAX_RETRIES
        private const val NETDISK_STALL_TIMEOUT_MS = NetdiskStreamStallGuard.DEFAULT_STALL_TIMEOUT_MS
        private val PLAYBACK_AUDIO_ATTRIBUTES: AudioAttributes = AudioAttributes.Builder()
            .setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_SPEECH)
            .build()
        private const val SEQ_RESUME_HEARTBEAT_MS = 15_000L
        private const val FINAL_FLUSH_TIMEOUT_MS = 1_500L
        private const val SESSION_SAVE_INTERVAL_MS = PlaybackSessionSnapshotPolicy.SAVE_INTERVAL_MS
        private const val MAX_RESTORE_AGE_MS = PlaybackSessionSnapshotPolicy.MAX_RESTORE_AGE_MS
        private const val BT_DISCONNECT_DEDUP_MS = 1_500L
        private const val BT_CONNECT_DEDUP_MS = 1_500L

        const val ACTION_START_SLOT = "com.xunting.service.START_SLOT"
        const val ACTION_START_DAEMON = "com.xunting.service.START_DAEMON"
        private const val REQ_CODE_TEMP_PAUSE_ALARM = 4105
        private const val REQ_CODE_TEMP_PAUSE_SHOW = 4106
        private const val REQ_CODE_NOTIF_PREV = 4201
        private const val REQ_CODE_NOTIF_PLAY_PAUSE = 4202
        private const val REQ_CODE_NOTIF_NEXT = 4203
        private const val REQ_CODE_LOCKSCREEN_FSI = 4210
        private val notifTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
        private val queueJson = Json {
            ignoreUnknownKeys = true
            encodeDefaults = true
        }

        /** 本次锁屏周期内用户手动点了退出，避免同次锁屏切歌时反复强弹 */
        @Volatile
        private var lockScreenDismissedInCurrentLock: Boolean = false

        fun markLockScreenDismissedByUser(context: Context) {
            lockScreenDismissedInCurrentLock = true
            cancelLockScreenNotification(context)
        }

        /** 清理一次性锁屏 FullScreenIntent 辅助通知（绝不触碰常驻媒体通知 NOTIFICATION_ID） */
        fun cancelLockScreenNotification(context: Context) {
            runCatching {
                val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as? NotificationManager
                nm?.cancel(LOCKSCREEN_NOTIFICATION_ID)
            }
        }
    }

    private val serviceScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

    private lateinit var app: XuntingApplication
    private lateinit var player: ExoPlayer
    private var mediaSession: MediaSession? = null
    private lateinit var audioEffects: AudioEffectController
    private lateinit var hardwareKeyHandler: HardwareKeyHandler
    private var wakeLock: PowerManager.WakeLock? = null
    private val streamCacheLock = Any()
    @Volatile
    private var streamCache: SimpleCache? = null
    @Volatile
    private var streamCacheDestroyed: Boolean = false
    private var streamCacheInitJob: Job? = null
    private lateinit var okHttpDataSourceFactory: OkHttpDataSource.Factory

    // 播放队列与计划运行时状态
    private var queueUnits: List<CompiledPlayUnit> = emptyList()
    private var currentIndex: Int = -1
    // 播放列表缓存：仅在队列内容变化时重新映射，避免每次刷新进度都重建列表
    private var queueUiSource: List<CompiledPlayUnit>? = null
    private var queueUiCache: List<QueueItemUi> = emptyList()
    private var activePlan: CompiledPlan? = null
    private var activePlanStepIds: List<Long> = emptyList()
    // 新调度模型：当前执行中的时间槽会话（null 表示手动点播或旧计划）
    private var activeSlotId: Long? = null
    private var activeSlotSteps: Map<Long, CompiledSlotStep> = emptyMap()
    // 手动补听会话：达到有效完成门槛后才结算计划进度
    private var activeSlotManual: Boolean = false
    private val manualEffectiveStepIds = mutableSetOf<Long>()
    private val manualTriggerAdvancedStepIds = mutableSetOf<Long>()
    // 串播单元起播偏移一次性消费集合：防同场循环回 0 或二次切入重复回退
    private val consumedUnitStartIndices = mutableSetOf<Int>()
    // 当前单元首次起播已解析的偏移量与是否已成功进入 STATE_READY（重试时不丢失续播偏移）
    private var activeUnitResolvedStartPosMs: Long = 0L
    private var activeUnitReachedReady: Boolean = false
    // 滑窗 DAILY 延迟推进已落盘步骤集合（保证每个步骤单次会话最多推进一次）
    private val committedDailyAdvanceStepIds = mutableSetOf<Long>()
    // 艾宾浩斯延迟推进已落盘/在途步骤集合（保证每个步骤单次会话最多推进一次）
    private val committedEbbinghausAdvanceStepIds = mutableSetOf<Long>()
    // 槽位会话代际令牌（Main 线程维护）：防止旧会话在途 IO 回调污染新会话状态
    private var slotSessionGeneration: Long = 0L
    // 当前步骤累计真实出声播放毫秒数（用于艾宾浩斯 35 秒达标门槛，自动/手动统一口径）
    private var activeStepPlayElapsedMs: Long = 0L
    // 当前步骤是否至少有一次成功进入 STATE_READY（防未就绪/Seek 假完播）
    private var activeStepReachedReady: Boolean = false
    // 当前步骤内各队列下标在 STATE_READY 后上报的真实音频时长（毫秒）
    private val activeStepActualDurationByIndex = mutableMapOf<Int, Long>()
    // 在途艾宾浩斯事务提交句柄（供换场/清空/销毁前等待收尾）
    private val inFlightEbbinghausJobs = java.util.concurrent.CopyOnWriteArrayList<Job>()
    // 步骤时长到期 2s 渐弱停播防重入锁（防 250ms 轮询多次拉起 fadeOutAndStop）
    private var stepFadeOutInProgress: Boolean = false
    private var activeStepId: Long = -1L
    private var activeStepStartElapsedMs: Long = 0L
    private var softStopWaitingTrackEnd: Boolean = false
    // 整列自然播完自动归位第 1 首静默暂停待命标志（不记新账本、不算活动会话、不触发锁屏页）
    @Volatile
    private var queueEndedStandby: Boolean = false

    // 实时倍速覆盖（优先级最高）
    private var manualSpeedOverride: Float? = null

    // 精听 AB 复读
    private var abLoop = AbLoopState()

    // 手动播放队列快照节流
    private var lastSessionPersistElapsedMs: Long = 0L
    // 冷启动恢复实时现场门禁：为 true 时严禁任何播放器初始回调或空状态覆盖 DataStore 中的旧快照
    private val restoreCoordinator = PlaybackRestoreCoordinator()
    private val isRestoringSession: Boolean
        get() = restoreCoordinator.isRestoring
    private var restoreJob: Job? = null

    // 有效听时长统计与坏文件熔断计数
    private lateinit var playLogRecorder: PlayLogSessionRecorder
    // 账本读写串行队列：保证切歌结算/新曲起播/周期落盘严格按事件顺序执行
    private val playLogDispatcher = Dispatchers.IO.limitedParallelism(1)
    // 队列彻底结束清空现场快照后，禁止账本状态回调再把旧快照写回
    @Volatile
    private var suppressPlayLogSnapshotPersist: Boolean = false
    // 手动清空队列进行中门禁：拦截 clearMediaItems()/stop() 引发的回调，防止空状态或 0ms 覆盖已存断点
    @Volatile
    private var isClearingQueue: Boolean = false
    private var lastTickElapsedMs: Long = 0L
    private var consecutiveErrorCount: Int = 0

    // 在线流断连/302 过期或内核瞬时错误自动重连守卫（单曲最多 2 次，进入 STATE_READY 自动清零）
    private val streamReconnectGuard = StreamReconnectGuard(MAX_STREAM_RECONNECT_RETRIES)
    // 网盘在线直连缓冲停滞看门狗（15 秒无缓冲进展自动熔断释放播放加载态）
    private val netdiskStallGuard = NetdiskStreamStallGuard(NETDISK_STALL_TIMEOUT_MS)
    @Volatile
    private var cachedRootDir: java.io.File = java.io.File("/sdcard/Xunting")
    // 记录当前曲目最近一次有效播放进度，防止退回 STATE_IDLE 后 player.currentPosition 归零丢失断点
    private var lastKnownPositionMs: Long = 0L

    // 定时任务句柄
    private var monitorJob: Job? = null
    private lateinit var audioFadeController: AudioFadeController
    @Volatile
    private var audioFadeEnabled: Boolean = true
    @Volatile
    private var sleepTimerFadingOut: Boolean = false
    // 定时停止：sleepTimerEndAtMs > 0 表示倒计时进行中；sleepTimerStopAfterTrack 表示播完当前这首再停
    private var sleepTimerJob: Job? = null
    private var sleepTimerEndAtMs: Long = 0L
    private var sleepTimerStopAfterTrack: Boolean = false
    // 5/10 分钟临时暂停状态机（完全依赖 AlarmManager.setAlarmClock 真实墙钟唤醒，禁用黑屏后台 delay）
    private val tempPauseController = TempPauseController(
        wallClock = { System.currentTimeMillis() },
        elapsedClock = { SystemClock.elapsedRealtime() }
    )
    // 当前正在执行的定时唤醒链路诊断追踪（用于 5 段精准打点与释放接力 WakeLock）
    @Volatile
    private var activeWakeupTraceId: String? = null
    @Volatile
    private var activeWakeupTargetAtMs: Long = 0L
    @Volatile
    private var wakeupPreparedLogged: Boolean = false
    @Volatile
    private var wakeupPlayingLogged: Boolean = false
    // 通知栏与桌面小组件事件驱动去重指纹（避免 250ms 进度刷新导致频繁重绘耗电）
    private var lastExternalSurfaceKey: String = ""
    // 锁屏快捷播控页状态切换去重指纹（仅在播放/临时暂停/活跃会话状态变化时检查一次）
    private var lastLockScreenStateKey: String = ""
    // 临时暂停被清除后待补发的远端状态同步标记（在 UI/通知/小组件更新完成后统一发送一次）
    private var tempPauseClearedNeedsRemoteNotify: Boolean = false
    private var gapJob: Job? = null
    private val gapPauseCoordinator = GapPauseCoordinator()
    private var seqResumeHeartbeatJob: Job? = null
    private var lastSeqResumeMediaId: String? = null
    // 续播断点高水位追踪器：防计划级大回退后短听覆盖倒退（SEQ_RESUME / BY_ROUNDS / 当日接力共用）
    private val resumeHighWaterTracker = ResumeHighWaterTracker()
    // 滑窗落库串行互斥锁：消除 onCurrentTrackEnded 与 onMediaItemTransition 并发乱序竞态
    private val slidingProgressMutex = Mutex()
    // BY_ROUNDS 单场防双计锁：同一 (sessionGeneration, queueIndex) 仅结算一次本窗末曲遍数
    private val slidingRoundSettlementGuard = SlidingRoundSettlementGuard()
    private var pendingPreemptSlotId: Long? = null
    private var pendingPreemptStepId: Long? = null
    private var pendingPreemptManual: Boolean = false
    private var pendingPreemptJob: Job? = null
    private var cachedSoftStopMaxOvertimeMin: Int = 10
    @Volatile
    private var lockScreenPlayerEnabled: Boolean = true
    private var screenReceiverRegistered: Boolean = false
    private val screenEventReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            val tpState = tempPauseController.currentState()
            val tempResumeAt = if (tpState.active && tpState.resumeAtWallMs > 0L) tpState.resumeAtWallMs else null
            val hasLoaded = hasLoadedTrackSession()
            when (action) {
                Intent.ACTION_SCREEN_OFF -> {
                    // 每次息屏无条件重置用户主动退出标记
                    lockScreenDismissedInCurrentLock = false
                    val shouldShow = LockScreenTriggerPolicy.shouldShowOnLockScreen(
                        featureEnabled = lockScreenPlayerEnabled,
                        isPlaying = player.isPlaying,
                        tempPauseResumeAtMs = tempResumeAt,
                        hasLoadedTrack = hasLoaded
                    )
                    Log.i(TAG, "收到 ACTION_SCREEN_OFF: shouldShow=$shouldShow playing=${player.isPlaying} tempPause=${tempResumeAt != null} hasLoaded=$hasLoaded")
                    if (shouldShow) {
                        // 息屏预挂优先：同时辅以静默高优 FullScreenIntent，避免国产 ROM 拦截与亮屏闪烁
                        launchLockScreenPlayerSafely(useFullScreenIntent = true)
                    } else {
                        dismissLockScreenPlayerAndCancelNotification()
                    }
                }
                Intent.ACTION_SCREEN_ON -> {
                    val locked = isDeviceKeyguardLocked()
                    val shouldLaunch = LockScreenTriggerPolicy.shouldLaunchOnScreenOn(
                        featureEnabled = lockScreenPlayerEnabled,
                        isPlaying = player.isPlaying,
                        tempPauseResumeAtMs = tempResumeAt,
                        isKeyguardLocked = locked,
                        isActivityVisible = LockScreenPlayerActivity.isVisible,
                        hasLoadedTrack = hasLoaded,
                        dismissedByUserInCurrentLock = lockScreenDismissedInCurrentLock
                    )
                    Log.i(TAG, "收到 ACTION_SCREEN_ON: locked=$locked visible=${LockScreenPlayerActivity.isVisible} dismissed=$lockScreenDismissedInCurrentLock shouldLaunch=$shouldLaunch")
                    if (shouldLaunch) {
                        launchLockScreenPlayerSafely(useFullScreenIntent = true)
                    } else if (!locked || !LockScreenTriggerPolicy.shouldShowOnLockScreen(
                            featureEnabled = lockScreenPlayerEnabled,
                            isPlaying = player.isPlaying,
                            tempPauseResumeAtMs = tempResumeAt,
                            hasLoadedTrack = hasLoaded
                        )
                    ) {
                        cancelLockScreenNotification(this@XuntingPlaybackService)
                    }
                }
                Intent.ACTION_USER_PRESENT -> {
                    Log.i(TAG, "收到 ACTION_USER_PRESENT: 关闭锁屏页并清理辅助通知")
                    lockScreenDismissedInCurrentLock = false
                    dismissLockScreenPlayerAndCancelNotification()
                }
            }
        }
    }
    // 淡入淡出乘子（与 AudioEffectController 的 1% 精准软件增益相乘后写入 ExoPlayer.volume）
    private var currentFadeMultiplier: Float = 1.0f
    private var lastReportedVolumePct: Int = -1
    private var lastReportedOutputType: AudioOutputType? = null

    // 蓝牙音箱/耳机差异化播控配置与活跃设备缓存（断开瞬间仍可查询刚断开设备信息）
    @Volatile
    private var btSpeakerContinueOnDisconnect: Boolean = true
    @Volatile
    private var btDeviceCategoryOverrides: Map<String, String> = emptyMap()
    @Volatile
    private var homeBtAutoConnectEnabled: Boolean = false
    @Volatile
    private var homeBtSpeakerMac: String = ""
    @Volatile
    private var homeBtSpeakerName: String = ""
    @Volatile
    private var activeBluetoothDevice: TrackedBluetoothDevice? = null
    @Volatile
    private var lastActiveWiredHeadset: Boolean = false
    private val disconnectDeduplicator = BluetoothDisconnectDeduplicator(BT_DISCONNECT_DEDUP_MS)
    private var lastRouteDeviceKey: String = ""
    private var lastConnectHandledMac: String = ""
    private var lastConnectHandledElapsedMs: Long = 0L
    private var bluetoothRouteRegistered: Boolean = false
    private var bluetoothAdapterRef: BluetoothAdapter? = null
    private var bluetoothA2dpProxy: BluetoothA2dp? = null
    // 用户手动暂停/停止标记与双向无缝续播任务（暂停态绝不开播）
    @Volatile
    private var userManuallyPaused: Boolean = false
    private var seamlessResumeJob: Job? = null
    @Volatile
    private var wasPlayingBeforeRouteSwitch: Boolean = false
    // 居家 Wi-Fi 边沿触发自动连接状态
    private var previousDeviceEnv: DeviceEnv? = null
    private var homeSpeakerAutoConnectJob: Job? = null

    private val bluetoothA2dpProfileListener = object : BluetoothProfile.ServiceListener {
        override fun onServiceConnected(profile: Int, proxy: BluetoothProfile?) {
            if (profile != BluetoothProfile.A2DP) return
            bluetoothA2dpProxy = proxy as? BluetoothA2dp
            refreshTrackedAudioDevicesSnapshot()
        }

        override fun onServiceDisconnected(profile: Int) {
            if (profile == BluetoothProfile.A2DP) {
                bluetoothA2dpProxy = null
            }
        }
    }

    private val bluetoothAudioDeviceCallback = object : AudioDeviceCallback() {
        override fun onAudioDevicesAdded(addedDevices: Array<out AudioDeviceInfo>?) {
            if (addedDevices.isNullOrEmpty()) return
            if (addedDevices.any { isWiredHeadsetDeviceType(it.type) }) {
                lastActiveWiredHeadset = true
            }
            if (addedDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }) {
                refreshTrackedAudioDevicesSnapshot(addedDevices)
            }
            refreshReportedAudioOutputChannel()
            audioEffects.onAudioRouteChanged(enforceHeadsetCap = true)
        }

        override fun onAudioDevicesRemoved(removedDevices: Array<out AudioDeviceInfo>?) {
            if (removedDevices.isNullOrEmpty()) return
            val removedWired = removedDevices.any { isWiredHeadsetDeviceType(it.type) }
            val removedBtA2dp = removedDevices.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            if (removedWired) {
                serviceScope.launch(Dispatchers.Main.immediate) {
                    handleAudioRouteDisconnected(
                        disconnectedDevice = null,
                        isWiredHeadset = true,
                        source = "audio_device_removed_wired"
                    )
                }
                lastActiveWiredHeadset = false
            } else if (removedBtA2dp) {
                val removedHint = removedDevices.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                serviceScope.launch(Dispatchers.Main.immediate) {
                    handleAudioRouteDisconnected(
                        disconnectedDevice = extractTrackedFromAudioDeviceInfo(removedHint),
                        isWiredHeadset = false,
                        source = "audio_device_removed_a2dp"
                    )
                }
            }
            refreshReportedAudioOutputChannel()
            audioEffects.onAudioRouteChanged(enforceHeadsetCap = false)
        }
    }

    private val bluetoothRouteReceiver = object : BroadcastReceiver() {
        override fun onReceive(context: Context?, intent: Intent?) {
            val action = intent?.action ?: return
            when (action) {
                AudioManager.ACTION_AUDIO_BECOMING_NOISY -> {
                    serviceScope.launch(Dispatchers.Main.immediate) {
                        val wired = lastActiveWiredHeadset && activeBluetoothDevice == null
                        handleAudioRouteDisconnected(
                            disconnectedDevice = null,
                            isWiredHeadset = wired,
                            source = "becoming_noisy"
                        )
                        audioEffects.onAudioRouteChanged(enforceHeadsetCap = false)
                    }
                }
                BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED -> {
                    val state = intent.getIntExtra(BluetoothProfile.EXTRA_STATE, BluetoothProfile.STATE_DISCONNECTED)
                    val btDevice = extractBluetoothDeviceExtra(intent)
                    val tracked = btDevice?.let { extractTrackedFromBluetoothDevice(it) }
                    when (state) {
                        BluetoothProfile.STATE_CONNECTED -> {
                            if (tracked != null) {
                                cacheAndRememberBluetoothDevice(tracked)
                                serviceScope.launch(Dispatchers.Main.immediate) {
                                    audioEffects.onAudioRouteChanged(enforceHeadsetCap = true)
                                    handleBluetoothA2dpConnected(tracked)
                                }
                            } else {
                                refreshTrackedAudioDevicesSnapshot()
                                audioEffects.onAudioRouteChanged(enforceHeadsetCap = true)
                            }
                        }
                        BluetoothProfile.STATE_DISCONNECTED -> {
                            serviceScope.launch(Dispatchers.Main.immediate) {
                                handleAudioRouteDisconnected(
                                    disconnectedDevice = tracked,
                                    isWiredHeadset = false,
                                    source = "a2dp_disconnected"
                                )
                                audioEffects.onAudioRouteChanged(enforceHeadsetCap = false)
                            }
                        }
                    }
                }
                BluetoothDevice.ACTION_ACL_DISCONNECTED -> {
                    val btDevice = extractBluetoothDeviceExtra(intent)
                    val tracked = btDevice?.let { extractTrackedFromBluetoothDevice(it) }
                    // 仅当断开的 ACL 设备匹配当前活跃蓝牙音频设备时触发，避免手环/鼠标等非音频蓝牙断开误触发
                    val currentActive = activeBluetoothDevice
                    val matchesActive = tracked != null && currentActive != null &&
                        BluetoothPlaybackPolicy.normalizeMac(tracked.macAddress) ==
                        BluetoothPlaybackPolicy.normalizeMac(currentActive.macAddress)
                    if (matchesActive) {
                        serviceScope.launch(Dispatchers.Main.immediate) {
                            handleAudioRouteDisconnected(
                                disconnectedDevice = tracked,
                                isWiredHeadset = false,
                                source = "acl_disconnected"
                            )
                            audioEffects.onAudioRouteChanged(enforceHeadsetCap = false)
                        }
                    }
                }
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        app = application as XuntingApplication
        playLogRecorder = PlayLogSessionRecorder(
            store = RoomPlayLogLedgerStore(app.database) {
                app.autoBackupManager.requestAutoBackup("play_log")
            },
            zone = ZoneId.systemDefault(),
            clock = { System.currentTimeMillis() },
            onStateChanged = {
                serviceScope.launch(Dispatchers.Main.immediate) {
                    if (!isRestoringSession && !suppressPlayLogSnapshotPersist) {
                        persistSessionSnapshot(force = true)
                    }
                }
            }
        )
        ensureNotificationChannel()
        // 随前台播放服务一同启动并守护内嵌 OpenList 进程
        app.openListProcessManager.ensureStarted()

        val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Xunting:PlaybackWakeLock").apply {
            setReferenceCounted(false)
        }

        // 开启 EXTENSION_RENDERER_MODE_ON：优先原生硬解，WMA/APE/ALAC 自动回落 Jellyfin FFmpeg 软解
        val renderersFactory = DefaultRenderersFactory(this)
            .setExtensionRendererMode(DefaultRenderersFactory.EXTENSION_RENDERER_MODE_ON)

        // M3: 将 SimpleCache 移出 onCreate() 主线程，防止同步建目录/扫盘阻塞冷启与 startForeground 5s 窗口；
        // 缓存未就绪前先透传上游 DataSource（本地文件播放完全不受阻），后台 IO 就绪后自动启用边播边存
        streamCacheDestroyed = false
        okHttpDataSourceFactory = OkHttpDataSource.Factory(app.webDavClient.okHttpClient)
        val upstreamFactory = DefaultDataSource.Factory(this, okHttpDataSourceFactory)
        val dynamicCacheDataSourceFactory = DataSource.Factory {
            val readyCache = streamCache
            if (readyCache != null) {
                CacheDataSource.Factory()
                    .setCache(readyCache)
                    .setUpstreamDataSourceFactory(upstreamFactory)
                    .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
                    .createDataSource()
            } else {
                upstreamFactory.createDataSource()
            }
        }
        val mediaSourceFactory = DefaultMediaSourceFactory(dynamicCacheDataSourceFactory)
        streamCacheInitJob = serviceScope.launch(Dispatchers.IO) {
            val created = runCatching {
                val streamCacheDir = File(cacheDir, "xunting_stream_cache").apply { mkdirs() }
                SimpleCache(
                    streamCacheDir,
                    LeastRecentlyUsedCacheEvictor(512L * 1024L * 1024L),
                    StandaloneDatabaseProvider(applicationContext)
                )
            }.getOrNull() ?: return@launch
            val shouldReleaseImmediately = synchronized(streamCacheLock) {
                if (streamCacheDestroyed) {
                    true
                } else {
                    streamCache = created
                    false
                }
            }
            if (shouldReleaseImmediately) {
                runCatching { created.release() }
            }
        }

        player = ExoPlayer.Builder(this, renderersFactory)
            .setMediaSourceFactory(mediaSourceFactory)
            .setAudioAttributes(
                PLAYBACK_AUDIO_ATTRIBUTES,
                true // 自动处理音频焦点
            )
            // 关闭 ExoPlayer 默认 noisy 自动暂停，交由本服务按蓝牙音箱/耳机差异化策略接管
            .setHandleAudioBecomingNoisy(false)
            // 显式启用 Media3 原生 CPU + Wi-Fi 唤醒锁，防止黑屏切歌、准备或 OpenList 网盘缓冲中途被系统挂起线程
            .setWakeMode(C.WAKE_MODE_NETWORK)
            .build()

        hardwareKeyHandler = HardwareKeyHandler(onRewindRepeat8s = { rewindByMs(10_000L) })

        audioEffects = AudioEffectController(
            context = this,
            scope = serviceScope,
            activeBluetoothDeviceProvider = { activeBluetoothDevice }
        ).also { it.register() }
        audioFadeController = AudioFadeController(
            scope = serviceScope,
            getVolume = { currentFadeMultiplier },
            setVolume = { mult ->
                currentFadeMultiplier = mult.coerceIn(0f, 1f)
                applyEffectivePlayerVolume()
            },
            isEnabled = { audioFadeEnabled }
        )
        registerBluetoothRouteTracking()

        mediaSession = MediaSession.Builder(this, player)
            .setCallback(object : MediaSession.Callback {
                override fun onMediaButtonEvent(
                    session: MediaSession,
                    controllerInfo: MediaSession.ControllerInfo,
                    intent: Intent
                ): Boolean {
                    val keyEvent = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT, KeyEvent::class.java)
                    } else {
                        @Suppress("DEPRECATION")
                        intent.getParcelableExtra(Intent.EXTRA_KEY_EVENT)
                    }
                    if (keyEvent != null && hardwareKeyHandler.handleMediaButtonKeyEvent(keyEvent)) {
                        return true
                    }
                    // 蓝牙/线控/系统媒体键统一收口到服务内播控入口，避免绕过队列结束待命兜底
                    if (keyEvent != null && keyEvent.action == KeyEvent.ACTION_DOWN && keyEvent.repeatCount == 0) {
                        when (keyEvent.keyCode) {
                            KeyEvent.KEYCODE_MEDIA_PLAY -> {
                                serviceScope.launch(Dispatchers.Main.immediate) { resumePlayback() }
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_PAUSE -> {
                                serviceScope.launch(Dispatchers.Main.immediate) { pausePlayback(saveDailySnapshot = false) }
                                return true
                            }
                            KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> {
                                serviceScope.launch(Dispatchers.Main.immediate) { togglePlayPause() }
                                return true
                            }
                        }
                    }
                    return super.onMediaButtonEvent(session, controllerInfo, intent)
                }
            })
            .build()

        player.addListener(playerListener)
        observeSettingsAndAudioOutput()
        startProgressMonitorLoop()
        PlaybackHub.activeService = this
        // 冷启动期间通过单一受控协调器发起恢复（持 isRestoringSession 门禁，禁止并发重入）
        requestRestorePlaybackSession(autoPlay = false)
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = mediaSession

    /**
     * 接管 Media3 默认通知更新：暂停或临时暂停期间始终保持 MediaStyle 前台通知存活，
     * 防止锁屏控件消失或息屏倒计时被系统回收。
     */
    override fun onUpdateNotification(session: MediaSession, startInForegroundRequired: Boolean) {
        val notification = buildDaemonNotification()
        runCatching {
            startForeground(NOTIFICATION_ID, notification)
        }.onFailure {
            runCatching {
                val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIFICATION_ID, notification)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        startForeground(NOTIFICATION_ID, buildDaemonNotification())

        when (intent?.action) {
            ACTION_START_SLOT -> {
                val slotId = intent.getLongExtra(SlotScheduler.EXTRA_SLOT_ID, -1L)
                if (slotId > 0L) {
                    // 接力并续期 30 秒唤醒锁，直到 ExoPlayer 进入 STATE_READY 且真正出声后释放
                    WakeupWakeLockRelay.handoffToService(this, "service_start_slot_$slotId")
                    val targetAtMs = intent.getLongExtra(SlotScheduler.EXTRA_TARGET_AT_MS, 0L)
                    val traceId = intent.getStringExtra(SlotScheduler.EXTRA_TRACE_ID)
                        ?.takeIf { it.isNotBlank() }
                        ?: WakeupDiagnosticsLogger.buildSlotTraceId(slotId, targetAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
                    beginWakeupTrace(traceId, targetAtMs, "slot=$slotId")
                    serviceScope.launch { launchSession(slotId, stepId = null, manual = false) }
                } else {
                    WakeupWakeLockRelay.release("service_invalid_slot")
                }
            }
            PlaybackControlReceiver.ACTION_PLAY_PAUSE -> togglePlayPause()
            PlaybackControlReceiver.ACTION_PREV -> previousTrack()
            PlaybackControlReceiver.ACTION_NEXT -> nextTrack()
            PlaybackControlReceiver.ACTION_TEMP_PAUSE_5 -> {
                val allowToggle = intent.getBooleanExtra(PlaybackControlReceiver.EXTRA_ALLOW_TOGGLE_OFF, false)
                pauseTemporarily(5, allowToggleOff = allowToggle)
            }
            PlaybackControlReceiver.ACTION_TEMP_PAUSE_10 -> {
                val allowToggle = intent.getBooleanExtra(PlaybackControlReceiver.EXTRA_ALLOW_TOGGLE_OFF, false)
                pauseTemporarily(10, allowToggleOff = allowToggle)
            }
            PlaybackControlReceiver.ACTION_TEMP_PAUSE_RESUME -> {
                WakeupWakeLockRelay.handoffToService(this, "service_temp_pause_resume")
                val token = intent.getLongExtra(PlaybackControlReceiver.EXTRA_TEMP_PAUSE_TOKEN, 0L)
                val targetAtMs = intent.getLongExtra(SlotScheduler.EXTRA_TARGET_AT_MS, 0L)
                val traceId = intent.getStringExtra(SlotScheduler.EXTRA_TRACE_ID)
                    ?.takeIf { it.isNotBlank() }
                    ?: WakeupDiagnosticsLogger.buildTempPauseTraceId(token, targetAtMs.takeIf { it > 0L } ?: System.currentTimeMillis())
                beginWakeupTrace(traceId, targetAtMs, "tempPauseToken=$token")
                handleTempPauseDue(token)
            }
        }
        return START_STICKY
    }

    override fun onTaskRemoved(rootIntent: Intent?) {
        // 用户从最近任务划掉时先抓最终进度与账本尾数，再交给独立 IO 作用域刷盘
        val positionMs = currentPlaybackPositionForSettle()
        val durationMs = currentPlaybackDurationForSettle()
        val seqSnapshot = captureSeqResumeSnapshot()
        flushFinalState(positionMs, durationMs, seqSnapshot)
        flushSessionSnapshotBlocking()
        super.onTaskRemoved(rootIntent)
    }

    override fun onDestroy() {
        PlaybackHub.activeService = null
        preemptOngoingRestore()
        // 必须在 release/cancel 前抓最终播放位置与未落盘账本尾数
        val positionMs = currentPlaybackPositionForSettle()
        val durationMs = currentPlaybackDurationForSettle()
        val seqSnapshot = captureSeqResumeSnapshot()
        monitorJob?.cancel()
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        cancelHomeSpeakerAutoConnect()
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        disconnectDeduplicator.reset()
        unregisterScreenEventReceiver()
        unregisterBluetoothRouteTracking()
        lockScreenDismissedInCurrentLock = false
        dismissLockScreenPlayerAndCancelNotification()
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        stopSeqResumeHeartbeat()
        clearPendingPreempt()
        flushFinalState(positionMs, durationMs, seqSnapshot)
        flushSessionSnapshotBlocking()
        audioEffects.release()
        player.removeListener(playerListener)
        mediaSession?.release()
        mediaSession = null
        player.release()
        streamCacheInitJob?.cancel()
        streamCacheInitJob = null
        val cacheToRelease = synchronized(streamCacheLock) {
            streamCacheDestroyed = true
            val current = streamCache
            streamCache = null
            current
        }
        if (cacheToRelease != null) {
            runCatching { cacheToRelease.release() }
        }
        releasePlaybackWakeLock()
        clearWakeupTraceAndReleaseRelay("service_destroy")
        serviceScope.cancel()
        super.onDestroy()
    }

    // ==================== 对外公开播控接口 ====================

        /**
     * 点播某个专辑目录（从断点或指定索引开始）
     */
    fun playFolder(folderId: Long, startIndex: Int? = null, source: String? = null) {
        preemptOngoingRestore()
        queueEndedStandby = false
        userManuallyPaused = false
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        clearPendingPreempt()
        interruptNetdiskBufferingIfNeeded()
        serviceScope.launch {
            val (folder, effectiveSource, tracks) = withContext(Dispatchers.IO) {
                val f = app.database.folderDao().getById(folderId)
                if (f == null) {
                    Triple<FolderEntity?, String, List<TrackEntity>>(null, LibrarySource.LOCAL, emptyList())
                } else {
                    val folderSource = LibrarySource.normalize(f.source)
                    val requested = source?.let { LibrarySource.normalize(it) } ?: folderSource
                    if (requested != folderSource) {
                        Triple<FolderEntity?, String, List<TrackEntity>>(f, requested, emptyList())
                    } else {
                        val root = java.io.File(app.preferences.getSettings().rootDirPath)
                        val rawTracks = app.database.trackDao().getByFolderAndSource(folderId, folderSource)
                        val playable = when (folderSource) {
                            LibrarySource.LOCAL ->
                                rawTracks.filter { com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
                            else -> com.xunting.domain.library.LocalLibraryPolicy.filterNetdiskTracks(rawTracks)
                        }
                        Triple<FolderEntity?, String, List<TrackEntity>>(f, folderSource, playable)
                    }
                }
            }
            if (folder == null || tracks.isEmpty()) {
                publishAlert("该目录暂无可播放的音频")
                return@launch
            }
            val defaultSpeed = (folder.defaultSpeed ?: 1.0f).coerceIn(0.5f, 2.0f)
            val units = tracks.map { track ->
                CompiledPlayUnit(
                    trackId = track.id,
                    folderId = folder.id,
                    title = track.title,
                    folderName = folder.relativePath,
                    source = effectiveSource,
                    localPath = track.localPath,
                    remotePath = track.remotePath,
                    durationMs = track.durationMs,
                    speed = defaultSpeed,
                    stopType = StopType.BY_ROUNDS,
                    stopValue = 1,
                    advanceFolderResume = true
                )
            }
            val idx = (startIndex ?: folder.lastTrackIndex).coerceIn(0, units.lastIndex)
            val seekPos = if (startIndex == null) folder.lastPositionMs else 0L

            // 手动点播接管：先等待在途艾宾浩斯提交与旧时间槽断点落盘完成，再结束会话
            awaitInFlightEbbinghausCommits()
            if (activeSlotId != null) {
                persistActiveSlotProgressAwait(naturalEnd = false, stepCompleted = false)
                clearSlotSession()
            }
            consumedUnitStartIndices.clear()
            activeUnitResolvedStartPosMs = 0L
            activeUnitReachedReady = false
            stepFadeOutInProgress = false
            activePlan = null
            activePlanStepIds = emptyList()
            manualSpeedOverride = null
            clearAbLoop()
            queueUnits = units
            // 「播完当前这首再停」只针对换队列时的那一首，新队列开始后失效
            sleepTimerStopAfterTrack = false
            consecutiveErrorCount = 0
            startForeground(NOTIFICATION_ID, buildNotification("正在播放：${folder.name}"))
            playUnitAt(idx, seekPos, fadeIn = true)
        }
    }

    /**
     * 点播单首音频（自动附带同目录同来源后续曲目方便连播）
     */
    fun playTrack(trackId: Long, source: String? = null) {
        preemptOngoingRestore()
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        interruptNetdiskBufferingIfNeeded()
        serviceScope.launch {
            val track: TrackEntity = withContext(Dispatchers.IO) {
                app.database.trackDao().getById(trackId)
            } ?: return@launch
            val trackSource = LibrarySource.resolve(track.source, track.remotePath)
            val requested = source?.let { LibrarySource.normalize(it) }
            if (requested != null && requested != trackSource) {
                publishAlert("来源不匹配，已阻止跨库播放")
                return@launch
            }
            val effectiveSource = requested ?: trackSource
            val tracks = withContext(Dispatchers.IO) {
                val root = java.io.File(app.preferences.getSettings().rootDirPath)
                val raw = app.database.trackDao().getByFolderAndSource(track.folderId, effectiveSource)
                when (effectiveSource) {
                    LibrarySource.LOCAL ->
                        raw.filter { com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
                    else -> com.xunting.domain.library.LocalLibraryPolicy.filterNetdiskTracks(raw)
                }
            }
            if (tracks.isEmpty()) {
                publishAlert("该目录暂无可播放的音频")
                return@launch
            }
            val targetIdx = tracks.indexOfFirst { it.id == trackId }.let { if (it >= 0) it else 0 }
            playFolder(track.folderId, startIndex = targetIdx, source = effectiveSource)
        }
    }

    /**
     * 安全清空当前待播队列（用户主动收摊）：
     * 严格按 1.补存进度 -> 2.复位渐变 -> 3.停播清场 顺序执行，全程持有 isClearingQueue 拦截播放器回调。
     */
    fun clearQueue() {
        if (isClearingQueue) return
        isClearingQueue = true
        serviceScope.launch(Dispatchers.Main.immediate) {
            try {
                // 前置清理所有可能自动拉起的定时与恢复任务
                preemptOngoingRestore()
                stopSeqResumeHeartbeat()
                clearTempPauseAndCompensateStepClock(compensateStepClock = false)
                sleepTimerJob?.cancel()
                sleepTimerJob = null
                sleepTimerEndAtMs = 0L
                sleepTimerStopAfterTrack = false
                cancelGapPause(preserveNextForResume = false)
                clearPendingPreempt()
                seamlessResumeJob?.cancel()
                seamlessResumeJob = null
                netdiskStallGuard.reset()
                streamReconnectGuard.reset()

                // 1. 先等待在途艾宾浩斯提交并补存进度（此时队列元数据、时间槽绑定与播放器位置仍完好）
                val finalPosMs = currentPlaybackPositionForSettle()
                val finalDurMs = currentPlaybackDurationForSettle()
                awaitInFlightEbbinghausCommits()
                if (activeSlotId != null) {
                    persistActiveSlotProgressAwait(naturalEnd = false, stepCompleted = false)
                }
                saveCurrentFolderResumeAsync()
                suppressPlayLogSnapshotPersist = true
                settlePlayLogAsync(
                    ended = false,
                    clearBinding = true,
                    positionMs = finalPosMs,
                    durationMs = finalDurMs
                )

                // 2. 复位渐变（立即取消进行中的淡入/淡出并恢复软音量至 1.0f）
                cancelFadeAndReset()

                // 3. 停播清场并标记主动收摊，避免蓝牙/路由/前台刷新自动拉起
                userManuallyPaused = true
                wasPlayingBeforeRouteSwitch = false
                queueEndedStandby = false
                clearSlotSession()
                activePlan = null
                activePlanStepIds = emptyList()
                queueUnits = emptyList()
                queueUiSource = null
                queueUiCache = emptyList()
                currentIndex = -1
                activeStepId = -1L
                activeStepStartElapsedMs = 0L
                lastKnownPositionMs = 0L
                softStopWaitingTrackEnd = false
                manualSpeedOverride = null
                consecutiveErrorCount = 0
                clearAbLoop()

                player.playWhenReady = false
                player.stop()
                player.clearMediaItems()

                withContext(Dispatchers.IO) {
                    runCatching { app.preferences.clearPlaybackQueueSnapshot() }
                }

                audioEffects.setPlayingState(false)
                releasePlaybackWakeLock()
                clearWakeupTraceAndReleaseRelay("queue_cleared")
                lockScreenDismissedInCurrentLock = false
                dismissLockScreenPlayerAndCancelNotification()
                updateForegroundNotification("当前暂无播放任务")
                syncUiState()
                PlaybackAppWidgetProvider.requestUpdate(this@XuntingPlaybackService)
                app.notifyRemoteChannels(pushSchedules = false)
                Log.i(TAG, "已安全清空待播队列并补存播放断点")
            } finally {
                isClearingQueue = false
            }
        }
    }

    /** 本地文件删除前调用：若当前占用待删文件，立即 stop 释放 Media3/文件句柄并结束当前队列 */
    fun releaseForLocalDeletion(affectedTrackIds: Set<Long>) {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        if (unit.trackId !in affectedTrackIds) return
        netdiskStallGuard.reset()
        streamReconnectGuard.reset()
        cancelFadeAndReset()
        runCatching { player.stop() }
        finishQueueAndStop(clearContinueDaily = false)
    }

    fun togglePlayPause() {
        if (tempPauseController.currentState().active) {
            // 临时暂停期间点击播放：立即取消倒计时并从原进度续播
            resumePlayback()
            return
        }
        if (gapPauseCoordinator.shouldPauseOnToggle(player.isPlaying, gapJob?.isActive == true)) {
            pausePlayback(saveDailySnapshot = false)
        } else {
            resumePlayback()
        }
    }

    /**
     * 统一的 5/10 分钟临时暂停：
     * - 仅在正在播放或已处于临时暂停时生效；空闲无播放任务时安全忽略并轻提示，绝不误拉起历史音频。
     * - 暂停期间不污染排课游标、不触发 SEQ_RESUME 跳过，并保持前台 MediaStyle 通知存活。
     * - 采用协程 + AlarmManager 双重定时兜底，避免息屏 Doze 失效。
     */
    fun pauseTemporarily(minutes: Int, allowToggleOff: Boolean = false): Boolean {
        val hasActive = currentIndex in queueUnits.indices
        val decision = tempPauseController.pauseTemporarily(
            minutes = minutes,
            hasActivePlayback = hasActive,
            isPlaying = player.isPlaying || isInGapPause(),
            allowToggleOff = allowToggleOff
        )
        return when (decision) {
            TempPauseDecision.IgnoredNoPlayback -> {
                Toast.makeText(applicationContext, "当前未在播放", Toast.LENGTH_SHORT).show()
                false
            }
            TempPauseDecision.CancelledAndResume -> {
                cancelTempPauseTimersOnly()
                // 控制器内部已清除激活态，此处补记标记以便恢复完成后同步远端
                tempPauseClearedNeedsRemoteNotify = true
                resumePlayback()
                true
            }
            is TempPauseDecision.Activated -> {
                userManuallyPaused = true
                wasPlayingBeforeRouteSwitch = false
                seamlessResumeJob?.cancel()
                seamlessResumeJob = null
                cancelFadeAndReset()
                cancelGapPause(preserveNextForResume = true)
                if (player.isPlaying) {
                    lastKnownPositionMs = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
                    player.pause()
                }
                audioEffects.setPlayingState(false)
                releasePlaybackWakeLock()
                settlePlayLogAsync(ended = false, clearBinding = false)
                persistSessionSnapshot(force = true)
                scheduleTempPauseResumeTimers(decision.state)
                syncUiState()
                refreshDaemonNotification()
                PlaybackAppWidgetProvider.requestUpdate(this)
                app.notifyRemoteChannels(pushSchedules = false)
                Log.i(TAG, "已开启 ${minutes} 分钟临时暂停，将于 ${decision.state.formatResumeTime()} 自动恢复")
                true
            }
        }
    }

    private fun scheduleTempPauseResumeTimers(state: TempPauseState) {
        cancelTempPauseTimersOnly()
        // 彻底移除依赖 CPU 运行时钟的 delay()，统一收敛到 AlarmManager.setAlarmClock 真实墙钟唤醒
        val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        val traceId = WakeupDiagnosticsLogger.buildTempPauseTraceId(state.token, state.resumeAtWallMs)
        val pi = buildTempPauseAlarmPendingIntent(state.token, traceId, state.resumeAtWallMs)
        val usedAlarmClock = SlotScheduler.scheduleAlarmClock(
            context = this,
            alarmManager = am,
            triggerAtMillis = state.resumeAtWallMs,
            pendingIntent = pi,
            showRequestCode = REQ_CODE_TEMP_PAUSE_SHOW
        )
        WakeupDiagnosticsLogger.record(
            context = this,
            traceId = traceId,
            stage = WakeupStage.ALARM_SCHEDULED,
            targetAtMs = state.resumeAtWallMs,
            detail = "tempPauseToken=${state.token} minutes=${state.durationMinutes} mode=${if (usedAlarmClock) "setAlarmClock" else "fallback_inexact"}"
        )
    }

    private fun handleTempPauseDue(token: Long) {
        val pausedElapsedMs = tempPauseController.consumeIfDue(token)
        if (pausedElapsedMs == null) {
            clearWakeupTraceAndReleaseRelay("temp_pause_token_stale")
            return
        }
        // 到期自动恢复同样属于清除临时暂停，待 UI/通知/小组件更新后补发一次远端状态
        tempPauseClearedNeedsRemoteNotify = true
        cancelTempPauseTimersOnly()
        if (activeStepStartElapsedMs > 0L && pausedElapsedMs > 0L) {
            // 将临时暂停流逝时间补偿回步骤计时起点，避免按时长停止的步骤提前结束
            activeStepStartElapsedMs += pausedElapsedMs
        }
        if (currentIndex !in queueUnits.indices) {
            clearWakeupTraceAndReleaseRelay("temp_pause_empty_queue")
            syncUiState()
            refreshDaemonNotification()
            PlaybackAppWidgetProvider.requestUpdate(this)
            return
        }
        // 临时暂停到期恢复固定回退 3 秒，与计划级续播回退完全解耦
        val resumePosMs = TempPauseController.computeResumePositionMs(player.currentPosition)
        player.seekTo(resumePosMs)
        Log.i(TAG, "临时暂停倒计时到期，固定回退 3 秒至 ${resumePosMs}ms 后自动恢复播放")
        resumePlaybackInternal()
    }

    private fun clearTempPauseAndCompensateStepClock(compensateStepClock: Boolean) {
        cancelTempPauseTimersOnly()
        val wasActive = tempPauseController.currentState().active
        val pausedElapsedMs = tempPauseController.cancel()
        if (wasActive) tempPauseClearedNeedsRemoteNotify = true
        if (compensateStepClock && activeStepStartElapsedMs > 0L && pausedElapsedMs > 0L) {
            activeStepStartElapsedMs += pausedElapsedMs
        }
    }

    private fun cancelTempPauseTimersOnly() {
        val am = getSystemService(Context.ALARM_SERVICE) as? AlarmManager ?: return
        runCatching { am.cancel(buildTempPauseAlarmPendingIntent(0L, "", 0L)) }
    }

    private fun buildTempPauseAlarmPendingIntent(
        token: Long,
        traceId: String,
        targetAtMs: Long
    ): PendingIntent {
        val intent = Intent(this, PlaybackControlReceiver::class.java).apply {
            action = PlaybackControlReceiver.ACTION_TEMP_PAUSE_RESUME
            putExtra(PlaybackControlReceiver.EXTRA_TEMP_PAUSE_TOKEN, token)
            if (traceId.isNotBlank()) putExtra(SlotScheduler.EXTRA_TRACE_ID, traceId)
            if (targetAtMs > 0L) putExtra(SlotScheduler.EXTRA_TARGET_AT_MS, targetAtMs)
        }
        return PendingIntent.getBroadcast(
            this,
            REQ_CODE_TEMP_PAUSE_ALARM,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    fun pausePlayback(saveDailySnapshot: Boolean = false) {
        userManuallyPaused = true
        wasPlayingBeforeRouteSwitch = false
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = true)
        stopSeqResumeHeartbeat()
        clearPendingPreempt()
        interruptNetdiskBufferingIfNeeded()
        // 自动串播被暂停：先存后停，进度冻结
        persistActiveSlotProgress(naturalEnd = false, stepCompleted = false)
        if (saveDailySnapshot) saveContinueDailySnapshotIfNeeded()
        if (player.isPlaying) {
            lastKnownPositionMs = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
            player.pause()
        } else if (currentIndex in queueUnits.indices) {
            val pos = player.currentPosition.coerceAtLeast(0L)
            if (pos > 0L) lastKnownPositionMs = maxOf(lastKnownPositionMs, pos)
        }
        audioEffects.setPlayingState(false)
        releasePlaybackWakeLock()
        saveCurrentFolderResumeAsync()
        settlePlayLogAsync(ended = false, clearBinding = false)
        persistSessionSnapshot(force = true)
        // 暂停但仍有活动队列时保持前台通知存活不降级
        refreshDaemonNotification()
        syncUiState()
    }

    /** 仅当正在执行自动串播时暂停（手动点播不受影响），供「暂停排课」调用 */
    fun pauseIfAutoSchedule(saveDailySnapshot: Boolean = true): Boolean {
        if (activeSlotId == null) return false
        pausePlayback(saveDailySnapshot)
        return true
    }

    fun resumePlayback() {
        clearTempPauseAndCompensateStepClock(compensateStepClock = true)
        resumePlaybackInternal()
    }

    private fun resumePlaybackInternal() {
        userManuallyPaused = false
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        // 冷启动快照恢复进行中收到任意入口播放意图：不并发启动新恢复，升级待播标志，恢复完立即自动起播
        if (restoreCoordinator.requestAutoPlayIfRestoring()) {
            Log.i(TAG, "实时现场快照正在恢复中，已登记待恢复完成后自动起播")
            return
        }
        // 停顿期被暂停后点击恢复：直接消费待续播的下一首，避免因 STATE_ENDED 误判重播旧曲或归位第 1 首
        val pendingGapNextIdx = gapPauseCoordinator.consumePendingNextIndex(queueUnits.size)
        if (pendingGapNextIdx != null) {
            cancelGapPause(preserveNextForResume = false)
            ensureForegroundAndAudioFocusForResume()
            playUnitAt(
                pendingGapNextIdx,
                consumeUnitStartPositionMs(pendingGapNextIdx),
                fadeIn = false,
                autoPlay = true
            )
            return
        }
        cancelGapPause(preserveNextForResume = false)
        // 整列自然播完待命态 / STATE_ENDED / 最后一首末尾 500ms 内：丢弃旧断点，统一从第 1 首 00:00 重新起播
        if (queueUnits.isNotEmpty()) {
            val currentDur = currentPlaybackDurationForSettle()
            val currentPos = if (player.playbackState == Player.STATE_IDLE) {
                lastKnownPositionMs
            } else {
                player.currentPosition.coerceAtLeast(0L)
            }
            val shouldRestart = QueueEndStandbyPolicy.shouldRestartQueueFromBeginning(
                queueSize = queueUnits.size,
                currentIndex = currentIndex,
                playbackState = player.playbackState,
                currentPositionMs = currentPos,
                durationMs = currentDur,
                queueEndedStandby = queueEndedStandby
            )
            if (shouldRestart) {
                queueEndedStandby = false
                suppressPlayLogSnapshotPersist = false
                userManuallyPaused = false
                consumedUnitStartIndices.clear()
                activeUnitResolvedStartPosMs = 0L
                activeUnitReachedReady = false
                stepFadeOutInProgress = false
                activeStepId = -1L
                activeStepStartElapsedMs = 0L
                lastKnownPositionMs = 0L
                consecutiveErrorCount = 0
                val healthyReady = currentIndex == 0 &&
                    player.mediaItemCount > 0 &&
                    player.playerError == null &&
                    (player.playbackState == Player.STATE_READY || player.playbackState == Player.STATE_BUFFERING)
                if (healthyReady) {
                    // 快速直起：第 1 首已静默 prepare 就绪，直接 00:00 开新账本并播放
                    ensureForegroundAndAudioFocusForResume()
                    audioEffects.enforceHeadsetVolumeCapIfNeeded(activePlan?.headsetMaxVol)
                    acquirePlaybackWakeLock()
                    player.seekTo(0, 0L)
                    startPlayLogForStandbyUnit(startPositionMs = 0L)
                    stepFadeOutInProgress = false
                    sleepTimerFadingOut = false
                    audioFadeController.startFadeIn { player.play() }
                    audioEffects.setPlayingState(true)
                    lastTickElapsedMs = SystemClock.elapsedRealtime()
                    persistSessionSnapshot(force = true)
                    syncUiState()
                    refreshDaemonNotification()
                    PlaybackAppWidgetProvider.requestUpdate(this)
                    app.notifyRemoteChannels(pushSchedules = false)
                    return
                }
                // 重载起播：停在末曲末尾/STATE_ENDED，或待命预载已退化/报错，重新解析第 1 首 URI 起播
                ensureForegroundAndAudioFocusForResume()
                playUnitAt(0, 0L, fadeIn = true, autoPlay = true)
                return
            }
        }
        val hasCurrentUnit = currentIndex in queueUnits.indices
        val action = PlaybackResumePolicy.decideResumeAction(
            hasCurrentUnit = hasCurrentUnit,
            playbackState = player.playbackState,
            hasPlayerError = player.playerError != null,
            mediaItemCount = player.mediaItemCount,
            hasPersistedSnapshot = !hasCurrentUnit
        )
        when (action) {
            ResumeAction.IGNORE -> return
            ResumeAction.RESTORE_SNAPSHOT_AND_PLAY -> {
                Log.i(TAG, "恢复播放时内存队列为空，尝试从持久化实时现场快照自愈起播")
                requestRestorePlaybackSession(autoPlay = true)
                return
            }
            ResumeAction.RELOAD_UNIT_AND_PLAY -> {
                val unit = queueUnits.getOrNull(currentIndex) ?: return
                val safePosMs = if (!activeUnitReachedReady && activeUnitResolvedStartPosMs > 0L) {
                    activeUnitResolvedStartPosMs
                } else {
                    val hwMs = resumeHighWaterTracker.currentHighWaterMs(highWaterKey(unit.sourceStepId, currentIndex))
                    val durMs = player.duration.takeIf { it > 0L } ?: unit.durationMs
                    PlaybackResumePolicy.computeSafeResumePositionMs(
                        currentPositionMs = player.currentPosition,
                        lastKnownPositionMs = lastKnownPositionMs,
                        highWaterPositionMs = hwMs,
                        durationMs = durMs,
                        playbackState = player.playbackState
                    )
                }
                Log.i(
                    TAG,
                    "检测到播放器退化态(state=${player.playbackState}, err=${player.playerError?.errorCodeName}, items=${player.mediaItemCount})，自愈重载「${unit.title}」于 ${safePosMs}ms"
                )
                ensureForegroundAndAudioFocusForResume()
                reloadCurrentUnitPreservingStats(safePosMs, fadeIn = true)
                return
            }
            ResumeAction.DIRECT_PLAY -> {
                ensureForegroundAndAudioFocusForResume()
                audioEffects.enforceHeadsetVolumeCapIfNeeded(activePlan?.headsetMaxVol)
                acquirePlaybackWakeLock()
                // 冷启动暂停态还原后点播放：若播放器位置归零但记忆进度 > 1s，先精准定位再起播，绝不跳回 00:00
                if (player.currentPosition < 500L && lastKnownPositionMs > 1_000L) {
                    player.seekTo(lastKnownPositionMs)
                }
                stepFadeOutInProgress = false
                sleepTimerFadingOut = false
                audioFadeController.startFadeIn { player.play() }
                audioEffects.setPlayingState(true)
                lastTickElapsedMs = SystemClock.elapsedRealtime()
                syncUiState()
            }
        }
    }

    /** 恢复播放前确保前台服务存活，并重新激活 ExoPlayer 音频焦点申请（AUDIOFOCUS_GAIN） */
    private fun ensureForegroundAndAudioFocusForResume() {
        runCatching {
            startForeground(NOTIFICATION_ID, buildDaemonNotification())
        }.onFailure {
            refreshDaemonNotification()
        }
        // 长暂停失焦后重新绑定 audioAttributes + handleAudioFocus=true，确保 ExoPlayer 重新请求 AUDIOFOCUS_GAIN
        runCatching {
            player.setAudioAttributes(PLAYBACK_AUDIO_ATTRIBUTES, true)
        }
    }

    fun nextTrack() {
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        clearPendingPreempt()
        interruptNetdiskBufferingIfNeeded()
        if (queueUnits.isEmpty()) return
        queueEndedStandby = false
        resumeHighWaterTracker.clear()
        val next = currentIndex + 1
        if (next in queueUnits.indices) {
            settlePlayLogAsync(ended = false, clearBinding = true)
            clearAbLoop()
            playUnitAt(next, consumeManualSwitchStartPositionMs(next), fadeIn = false)
        } else {
            finishQueueAndStop()
        }
    }

    fun previousTrack() {
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        clearPendingPreempt()
        interruptNetdiskBufferingIfNeeded()
        if (queueUnits.isEmpty()) return
        queueEndedStandby = false
        // 播超 5 秒先回本首开头，否则切上一首（显式重置高水位）
        if (player.currentPosition > 5_000L) {
            val posBeforeRestart = player.currentPosition.coerceAtLeast(0L)
            val durBeforeRestart = currentPlaybackDurationForSettle()
            settlePlayLogAsync(
                ended = false,
                clearBinding = true,
                positionMs = posBeforeRestart,
                durationMs = durBeforeRestart
            )
            queueUnits.getOrNull(currentIndex)?.let { unit ->
                resumeHighWaterTracker.resetOnManualSeek(highWaterKey(unit.sourceStepId, currentIndex), 0L)
            }
            lastKnownPositionMs = 0L
            player.seekTo(0L)
            // 明确重头新开一遍：从 00:00 起另起一条账本记录
            startNewPlayLogPassForCurrentTrack()
            syncUiState()
            return
        }
        resumeHighWaterTracker.clear()
        val prev = (currentIndex - 1).coerceAtLeast(0)
        settlePlayLogAsync(ended = false, clearBinding = true)
        clearAbLoop()
        playUnitAt(prev, 0L, fadeIn = false)
    }

    /**
     * 跳到播放列表中的指定条目（供本地播放列表点播）
     */
    fun playQueueItemAt(index: Int) {
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        clearPendingPreempt()
        interruptNetdiskBufferingIfNeeded()
        if (index !in queueUnits.indices) return
        queueEndedStandby = false
        resumeHighWaterTracker.clear()
        settlePlayLogAsync(ended = false, clearBinding = true)
        clearAbLoop()
        playUnitAt(index, consumeManualSwitchStartPositionMs(index), fadeIn = false)
    }

    // ==================== 定时停止（倒计时后停止播放） ====================

    /**
     * minutes 分钟后柔和淡出并暂停播放，保留断点与当日剩余队列，之后可继续播放（minutes <= 0 等同取消）
     */
    fun setSleepTimer(minutes: Int) {
        sleepTimerJob?.cancel()
        sleepTimerStopAfterTrack = false
        if (sleepTimerFadingOut) {
            cancelFadeAndReset()
        }
        if (minutes <= 0) {
            sleepTimerEndAtMs = 0L
            syncUiState()
            return
        }
        sleepTimerEndAtMs = System.currentTimeMillis() + minutes * 60_000L
        syncUiState()
        sleepTimerJob = serviceScope.launch {
            delay(minutes * 60_000L)
            sleepTimerEndAtMs = 0L
            if (!player.isPlaying) {
                syncUiState()
                return@launch
            }
            sleepTimerFadingOut = true
            audioFadeController.startFadeOutAndPause(
                onPause = {
                    userManuallyPaused = true
                    wasPlayingBeforeRouteSwitch = false
                    seamlessResumeJob?.cancel()
                    seamlessResumeJob = null
                    clearTempPauseAndCompensateStepClock(compensateStepClock = false)
                    cancelGapPause(preserveNextForResume = true)
                    stopSeqResumeHeartbeat()
                    clearPendingPreempt()
                    persistActiveSlotProgress(naturalEnd = false, stepCompleted = false)
                    if (player.isPlaying) {
                        lastKnownPositionMs = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
                        player.pause()
                    }
                    audioEffects.setPlayingState(false)
                    releasePlaybackWakeLock()
                    saveCurrentFolderResumeAsync()
                    settlePlayLogAsync(ended = false, clearBinding = false)
                    persistSessionSnapshot(force = true)
                    refreshDaemonNotification()
                    syncUiState()
                },
                onCompleted = {
                    sleepTimerFadingOut = false
                }
            )
        }
    }

    /**
     * 播完当前这首后停止，不再连播下一首
     */
    fun setSleepTimerFinishCurrentTrack() {
        sleepTimerJob?.cancel()
        sleepTimerEndAtMs = 0L
        if (sleepTimerFadingOut) {
            cancelFadeAndReset()
        }
        sleepTimerStopAfterTrack = true
        syncUiState()
    }

    fun cancelSleepTimer() {
        sleepTimerJob?.cancel()
        sleepTimerEndAtMs = 0L
        sleepTimerStopAfterTrack = false
        if (sleepTimerFadingOut) {
            cancelFadeAndReset()
        }
        syncUiState()
    }

    fun rewindByMs(deltaMs: Long) {
        if (currentIndex !in queueUnits.indices) return
        val target = (player.currentPosition - deltaMs).coerceAtLeast(0L)
        lastKnownPositionMs = target
        player.seekTo(target)
        persistSessionSnapshot(force = true)
        syncUiState()
    }

    fun seekToMs(positionMs: Long) {
        if (currentIndex !in queueUnits.indices) return
        val dur = player.duration.takeIf { it > 0L } ?: Long.MAX_VALUE
        val clamped = positionMs.coerceIn(0L, dur)
        // 用户显式拖动进度条：重置当前曲目高水位，允许主动往回拖
        queueUnits.getOrNull(currentIndex)?.let { unit ->
            resumeHighWaterTracker.resetOnManualSeek(highWaterKey(unit.sourceStepId, currentIndex), clamped)
        }
        lastKnownPositionMs = clamped
        player.seekTo(clamped)
        netdiskStallGuard.reset()
        queueUnits.getOrNull(currentIndex)?.takeIf { it.resolvedSource() == LibrarySource.NETDISK }?.let { unit ->
            if (player.mediaItemCount > 0) {
                netdiskStallGuard.onUnitStarted(
                    "${unit.sourceStepId}#$currentIndex#${unit.trackId}",
                    SystemClock.elapsedRealtime()
                )
            }
        }
        persistSessionSnapshot(force = true)
        syncUiState()
    }

    /**
     * 实时临时倍速调整（最高优先级：实时临时 > 步骤 > 目录 > 1.0x）
     */
    fun setManualSpeed(speed: Float) {
        val clamped = speed.coerceIn(0.5f, 2.0f)
        manualSpeedOverride = clamped
        player.playbackParameters = PlaybackParameters(clamped, 1.0f)
        persistSessionSnapshot(force = true)
        syncUiState()
    }

    fun setVolumePercent(percent: Int) {
        audioEffects.setVolumePercent(percent, activePlan?.headsetMaxVol)
        applyEffectivePlayerVolume()
        syncUiState()
    }

    private fun applyEffectivePlayerVolume() {
        player.volume = (audioEffects.currentSoftwareGain * currentFadeMultiplier).coerceIn(0f, 1f)
    }

    /**
     * 精听 AB 区间复读操作：
     * - 首次点击设 A 点
     * - 第二次点击设 B 点并立即激活循环
     * - 第三次点击清除 AB 复读
     */
    fun toggleAbLoopPoint() {
        if (currentIndex !in queueUnits.indices) return
        val pos = player.currentPosition.coerceAtLeast(0L)
        abLoop = when {
            !abLoop.active && abLoop.aMs == 0L && abLoop.bMs == 0L -> {
                AbLoopState(active = false, aMs = pos, bMs = 0L)
            }
            !abLoop.active && abLoop.bMs == 0L -> {
                val a = minOf(abLoop.aMs, pos)
                val b = maxOf(abLoop.aMs, pos)
                if (b - a < 1000L) {
                    AbLoopState(active = false, aMs = pos, bMs = 0L)
                } else {
                    player.seekTo(a)
                    AbLoopState(active = true, aMs = a, bMs = b)
                }
            }
            else -> AbLoopState()
        }
        syncUiState()
    }

    fun setAbLoop(active: Boolean, aMs: Long, bMs: Long) {
        abLoop = if (!active || bMs <= aMs + 500L) {
            AbLoopState()
        } else {
            AbLoopState(active = true, aMs = aMs.coerceAtLeast(0L), bMs = bMs)
        }
        syncUiState()
    }

    fun clearAbLoop() {
        abLoop = AbLoopState()
    }

    // ==================== 定时计划触发与撞车抢占逻辑 ====================

    /**
     * 新调度模型入口：排课手动触发（整段/单步）与闹钟触发统一走自动推进链路，无额外 5 秒门槛。
     */
    fun startSlotNow(slotId: Long) {
        serviceScope.launch { launchSession(slotId, stepId = null, manual = false) }
    }

    fun startStepNow(slotId: Long, stepId: Long) {
        serviceScope.launch { launchSession(slotId, stepId, manual = false) }
    }

    private suspend fun launchSession(slotId: Long, stepId: Long?, manual: Boolean) {
        // 定时排课或手动试播抢占时立即作废未完成的冷启动快照恢复，防止旧快照晚到覆写新队列
        preemptOngoingRestore()
        // 新定时排课或手动试播触发时，立即取消旧的临时暂停定时器
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        // 若正处于上一场的淡出收尾中，先立即取消防止旧协程在几秒后把新排课暂停
        if (stepFadeOutInProgress || sleepTimerFadingOut) {
            cancelFadeAndReset()
        }
        // 换场前必须等待在途艾宾浩斯提交与旧会话断点落盘完成，消除异步写读竞态
        awaitInFlightEbbinghausCommits()
        if (activeSlotId != null) {
            persistActiveSlotProgressAwait(naturalEnd = false, stepCompleted = false)
        }
        // 撞上正在播放的内容：剩余不足 30 秒等播完，否则立即取消旧渐变并瞬停抢占，新排课随后走柔和淡入
        if (player.isPlaying && currentIndex in queueUnits.indices) {
            val remainingMs = estimateCurrentTrackRemainingWallMs()
            if (PreemptPolicy.decide(remainingMs) == PreemptAction.WAIT_FOR_TRACK_END) {
                // 新任务覆盖旧挂起任务
                pendingPreemptJob?.cancel()
                pendingPreemptSlotId = slotId
                pendingPreemptStepId = stepId
                pendingPreemptManual = manual
                pendingPreemptJob = serviceScope.launch {
                    delay(35_000L)
                    if (pendingPreemptSlotId == slotId && pendingPreemptStepId == stepId) {
                        Log.w(TAG, "撞车挂起超过 35 秒，强制瞬停接管")
                        val nextManual = pendingPreemptManual
                        pendingPreemptSlotId = null
                        pendingPreemptStepId = null
                        pendingPreemptManual = false
                        pendingPreemptJob = null
                        if (activeSlotId != null) {
                            persistActiveSlotProgressAwait(naturalEnd = false, stepCompleted = false)
                        }
                        persistContinueDailySnapshot()
                        stopCurrentForPreempt()
                        startSlotNowInternal(slotId, stepId, nextManual)
                    }
                }
                return
            }
            stopCurrentForPreempt()
        }
        clearPendingPreempt()
        startSlotNowInternal(slotId, stepId, manual)
    }

    /** 抢占旧播控前立即复位渐变并瞬停（配合新排课走柔和淡入，避免旧淡出尾巴打断新场次） */
    private fun stopCurrentForPreempt() {
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        stopSeqResumeHeartbeat()
        if (player.isPlaying) {
            lastKnownPositionMs = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
            player.pause()
        }
        audioEffects.setPlayingState(false)
        releasePlaybackWakeLock()
        saveCurrentFolderResumeAsync()
        settlePlayLogAsync(ended = false, clearBinding = true)
    }

    private suspend fun startSlotNowInternal(
        slotId: Long,
        stepId: Long? = null,
        manual: Boolean = false
    ) {
        val settings = app.preferences.getSettings()
        val session = withContext(Dispatchers.IO) {
            SlotSessionCompiler(
                db = app.database,
                speakerVol = settings.speakerDefaultVolPercent,
                headsetMaxVol = settings.scheduleHeadsetVolPercent,
                headsetSafetyCap = settings.headsetMaxVolPercent
            ).compile(
                slotId = slotId,
                onlyStepId = stepId
            )
        }
        if (session == null || session.plan.units.isEmpty()) {
            clearWakeupTraceAndReleaseRelay("slot_empty_queue")
            publishAlert(if (stepId != null) "该步骤暂无可播放曲目" else "该时间槽暂无可播放曲目")
            return
        }
        activeSlotId = session.slotId
        activeSlotSteps = session.steps.associateBy { it.stepId }
        activeSlotManual = manual
        manualEffectiveStepIds.clear()
        manualTriggerAdvancedStepIds.clear()
        launchCompiledPlan(session.plan, session.steps.map { it.stepId })
    }

    /** 把编译结果装载为当前播放队列（旧计划与新时间槽共用） */
    private fun launchCompiledPlan(plan: CompiledPlan, stepIds: List<Long>) {
        cancelGapPause(preserveNextForResume = false)
        queueEndedStandby = false
        stopSeqResumeHeartbeat()
        lastSeqResumeMediaId = null
        slotSessionGeneration++
        slidingRoundSettlementGuard.clear()
        activePlan = plan
        activePlanStepIds = stepIds
        queueUnits = plan.units
        consumedUnitStartIndices.clear()
        committedDailyAdvanceStepIds.clear()
        committedEbbinghausAdvanceStepIds.clear()
        activeStepPlayElapsedMs = 0L
        activeStepReachedReady = false
        activeStepActualDurationByIndex.clear()
        activeUnitResolvedStartPosMs = 0L
        activeUnitReachedReady = false
        stepFadeOutInProgress = false
        // 「播完当前这首再停」只针对换队列时的那一首，新队列开始后失效
        sleepTimerStopAfterTrack = false
        currentIndex = -1
        activeStepId = -1L
        softStopWaitingTrackEnd = false
        manualSpeedOverride = null
        consecutiveErrorCount = 0
        clearAbLoop()

        // 按输出设备类型应用安全音量
        val targetVol = if (audioEffects.isCurrentlyHeadset()) {
            plan.headsetMaxVol
        } else {
            plan.speakerVol
        }
        audioEffects.setVolumePercent(targetVol, plan.headsetMaxVol)
        applyEffectivePlayerVolume()
        startForeground(NOTIFICATION_ID, buildNotification("正在执行课表：${plan.scheduleName}"))
        playUnitAt(0, consumeUnitStartPositionMs(0), fadeIn = true)
    }

    // ==================== SEQ_RESUME & 滑窗统一游标全生命周期断点 ====================

    private data class SeqResumeSnapshot(
        val planId: Long,
        val cursorIndex: Int,
        val positionMs: Long,
        val sourceUri: String = "",
        val source: String = "",
        /** 滑窗：销毁/划走时的统一写回请求（含推进载荷与断点，经乐观锁单事务落盘） */
        val slidingWriteRequest: SlidingProgressWriteRequest? = null,
        val slidingSessionGen: Long = 0L,
        val slidingQueueIndex: Int = -1
    )

    /** 校验库内最新计划与当前运行态/快照源标识一致；不一致时打日志并拒绝反写 */
    private fun verifyPlanSourceMatches(
        plan: com.xunting.data.db.ListeningPlanEntity,
        expectedSourceUri: String,
        expectedSource: String,
        scene: String
    ): Boolean {
        val matched = com.xunting.domain.schedule.PlanBinding.isSamePlanSource(
            plan = plan,
            expectedSourceUri = expectedSourceUri,
            expectedSource = expectedSource
        )
        if (!matched) {
            Log.w(
                TAG,
                "跳过陈旧运行态进度写回($scene): plan=${plan.id} expected=[$expectedSource:$expectedSourceUri] actual=[${plan.source}:${plan.sourceUri}]"
            )
        }
        return matched
    }

    /** 消费指定队列下标的起播偏移（仅首次有效，后续同场循环回到同一 index 归 0L） */
    private fun consumeUnitStartPositionMs(targetIndex: Int): Long {
        val unitPos = queueUnits.getOrNull(targetIndex)?.startPositionMs ?: 0L
        val resolved = UnitStartPositionPolicy.resolveAutoAdvanceStartPositionMs(
            unitStartPositionMs = unitPos,
            targetIndex = targetIndex,
            consumedIndices = consumedUnitStartIndices
        )
        consumedUnitStartIndices += targetIndex
        return resolved
    }

    /**
     * 手动切歌/播放列表点播时的起播偏移决策：
     * - 跨入不同步骤时接续新步骤已编译的断点偏移（仅首次消费）；
     * - 同一步骤内切换仍从 0L 起播。
     */
    private fun consumeManualSwitchStartPositionMs(targetIndex: Int): Long {
        val targetUnit = queueUnits.getOrNull(targetIndex) ?: return 0L
        val currentStepId = queueUnits.getOrNull(currentIndex)?.sourceStepId ?: activeStepId
        val resolved = StepTransitionPolicy.resolveManualSwitchStartPositionMs(
            currentStepId = currentStepId,
            targetStepId = targetUnit.sourceStepId,
            unitStartPositionMs = targetUnit.startPositionMs,
            targetIndex = targetIndex,
            consumedIndices = consumedUnitStartIndices
        )
        if (targetUnit.sourceStepId != currentStepId) {
            consumedUnitStartIndices += targetIndex
        }
        return resolved
    }

    private fun highWaterKey(stepId: Long, queueIndex: Int): String = "$stepId#$queueIndex"

    private fun isSlidingByRounds(binding: CompiledSlotStep): Boolean =
        binding.playMode == PlaybackMode.SLIDING_WINDOW

    private fun currentProgressTrackedBinding(): CompiledSlotStep? {
        val unit = queueUnits.getOrNull(currentIndex) ?: return null
        val binding = activeSlotSteps[unit.sourceStepId] ?: return null
        return binding.takeIf {
            it.playMode == PlaybackMode.SEQ_RESUME ||
                (isSlidingByRounds(it) && (it.slidingResumeEnabled || it.pendingDailyAdvance != null))
        }
    }

    private fun resolveSeqAbsoluteIndex(unit: CompiledPlayUnit, queueIndex: Int, binding: CompiledSlotStep): Int =
        (unit.resumeTrackIndex ?: (queueIndex - binding.unitStartIndex + binding.trackIndexOffset)).coerceAtLeast(0)

    private fun resolveSlidingMark(unit: CompiledPlayUnit, queueIndex: Int, binding: CompiledSlotStep) =
        unit.slidingRoundMark ?: binding.slidingRoundMarks.getOrNull(queueIndex - binding.unitStartIndex)

    private fun startSeqResumeHeartbeat() {
        if (seqResumeHeartbeatJob?.isActive == true) return
        if (currentProgressTrackedBinding() == null) return
        seqResumeHeartbeatJob = serviceScope.launch {
            while (isActive) {
                delay(SEQ_RESUME_HEARTBEAT_MS)
                if (!player.isPlaying) break
                val binding = currentProgressTrackedBinding() ?: break
                val unit = queueUnits.getOrNull(currentIndex) ?: break
                // 手动补听达到 5 秒有效收听门槛后立刻允许心跳落盘，防止中途强杀丢断点
                if (activeSlotManual && playLogRecorder.hasEffectiveLog()) {
                    manualEffectiveStepIds += unit.sourceStepId
                }
                if (binding.playMode == PlaybackMode.SEQ_RESUME) {
                    persistSeqResumeProgress(
                        index = currentIndex,
                        positionMs = player.currentPosition,
                        durationMs = currentPlaybackDurationForSettle(),
                        reason = SeqResumeFlushReason.HEARTBEAT
                    )
                } else if (isSlidingByRounds(binding)) {
                    persistSlidingByRoundsProgress(
                        index = currentIndex,
                        positionMs = player.currentPosition,
                        durationMs = currentPlaybackDurationForSettle(),
                        completedUnit = false
                    )
                }
            }
        }
    }

    private fun stopSeqResumeHeartbeat() {
        seqResumeHeartbeatJob?.cancel()
        seqResumeHeartbeatJob = null
    }

    private suspend fun persistSeqResumeProgress(
        index: Int,
        positionMs: Long,
        durationMs: Long,
        reason: SeqResumeFlushReason,
        completedUnit: Boolean = false
    ) {
        val unit = queueUnits.getOrNull(index) ?: return
        if (activeSlotManual && unit.sourceStepId !in manualEffectiveStepIds) return
        val binding = activeSlotSteps[unit.sourceStepId] ?: return
        if (binding.playMode != PlaybackMode.SEQ_RESUME) return
        val absoluteIndex = resolveSeqAbsoluteIndex(unit, index, binding)
        val effectivePosMs = if (reason == SeqResumeFlushReason.TRANSITION) {
            0L
        } else {
            resumeHighWaterTracker.resolvePositionToSave(highWaterKey(unit.sourceStepId, index), positionMs)
        }
        val safeDurationMs = durationMs.takeIf { it > 0L } ?: unit.durationMs.coerceAtLeast(0L)
        val (savedIndex, savedPos) = SeqResumeState.resolveForFlush(
            reason = reason,
            currentIndex = absoluteIndex,
            currentPosMs = effectivePosMs,
            durationMs = safeDurationMs,
            totalTracks = binding.trackCount,
            completedUnit = completedUnit
        )
        withContext(Dispatchers.IO) {
            val dao = app.database.listeningPlanDao()
            val plan = dao.getById(binding.planId) ?: return@withContext
            if (!verifyPlanSourceMatches(plan, binding.sourceUri, binding.source, "seq_resume")) {
                return@withContext
            }
            dao.update(
                plan.copy(
                    cursorIndex = savedIndex,
                    positionMs = savedPos,
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    /**
     * 滑动窗口统一进度落盘（覆盖 DAILY / PER_TRIGGER / BY_ROUNDS / MANUAL，心跳/切歌/暂停/停播/单曲播完/手动试播结算共用）：
     * - 统一经 SlidingProgressCommitter 单事务落库：DAILY 跨日推进载荷（若有）与断点顺序写入，不会互相回滚；
     * - 乐观锁：库内 cursor_index / 打卡日期 / 已播天数与编译期基准不符（手调、编辑、其它会话已写）即静默放弃；
     * - 毫秒断点写 listening_plans.position_ms（受 contentKey 隔离，零心跳广播风暴）；
     * - (currentRound, trackIndexInWindow, windowCursorIndex) 写 strategy_states（零点不清零，窗口切换自动校验归零）；
     * - 当 slidingResumeEnabled == false 时，不保存未完结的窗内断点；仅在 BY_ROUNDS 完整播完一整遍时才递增 currentRound / 推进窗口；
     * - 手动试播：仅本步骤达到有效收听门槛后才写（manualEffectiveStepIds），跨日推进随之一起提交。
     */
    private suspend fun persistSlidingByRoundsProgress(
        index: Int,
        positionMs: Long,
        durationMs: Long,
        completedUnit: Boolean
    ) {
        val unit = queueUnits.getOrNull(index) ?: return
        if (activeSlotManual && unit.sourceStepId !in manualEffectiveStepIds) return
        val binding = activeSlotSteps[unit.sourceStepId] ?: return
        if (!isSlidingByRounds(binding)) return
        val sessionGen = slotSessionGeneration
        slidingProgressMutex.withLock {
            val allowRoundSettlement = !slidingRoundSettlementGuard.isSettled(sessionGen, index)
            val request = buildSlidingProgressWriteRequest(
                binding = binding,
                unit = unit,
                index = index,
                positionMs = positionMs,
                durationMs = durationMs,
                completedUnit = completedUnit,
                allowRoundSettlement = allowRoundSettlement
            ) ?: return@withLock
            val result = SlidingProgressCommitter.commitWithResult(app.database, request, scene = "sliding_progress")
            if (result.committed) {
                if (result.settledWindowLastTrack) {
                    slidingRoundSettlementGuard.markSettled(sessionGen, index)
                }
                if (result.cursorChanged || result.roundChanged) {
                    app.notifyRemoteChannels(pushSchedules = true)
                }
            }
        }
    }

    /**
     * 由单元锚点构造统一写回请求（推进载荷取自编译期 binding，断点按高水位与末尾 3 秒容错解析）。
     * resumeEnabled == false 时仅 BY_ROUNDS 满遍完播才携带断点（非末遍连播不写）。
     */
    private fun buildSlidingProgressWriteRequest(
        binding: CompiledSlotStep,
        unit: CompiledPlayUnit,
        index: Int,
        positionMs: Long,
        durationMs: Long,
        completedUnit: Boolean,
        allowRoundSettlement: Boolean = true
    ): SlidingProgressWriteRequest? {
        val mark = resolveSlidingMark(unit, index, binding) ?: return null
        val safeDurationMs = durationMs.takeIf { it > 0L } ?: unit.durationMs.coerceAtLeast(0L)
        val breakpoint = if (!binding.slidingResumeEnabled) {
            val fullRoundDone = binding.windowAdvance == WindowAdvance.BY_ROUNDS &&
                com.xunting.domain.schedule.SlidingRoundsEngine.isFullRoundCompletion(mark)
            if (completedUnit && fullRoundDone) {
                SlidingBreakpointWrite(mark = mark, positionMs = safeDurationMs, durationMs = safeDurationMs, completedUnit = true)
            } else {
                null
            }
        } else {
            val effectivePosMs = if (completedUnit) {
                safeDurationMs
            } else {
                resumeHighWaterTracker.resolvePositionToSave(highWaterKey(unit.sourceStepId, index), positionMs)
            }
            SlidingBreakpointWrite(mark = mark, positionMs = effectivePosMs, durationMs = safeDurationMs, completedUnit = completedUnit)
        }
        if (binding.pendingDailyAdvance == null && breakpoint == null) return null
        return SlidingProgressWriteRequest(
            planId = binding.planId,
            sourceUri = binding.sourceUri,
            source = binding.source,
            pending = binding.pendingDailyAdvance,
            breakpoint = breakpoint,
            expectedWindowAdvance = binding.windowAdvance,
            expectedWindowSize = binding.windowSize,
            expectedStepSize = binding.stepSize,
            totalTracks = binding.trackCount,
            allowRoundSettlement = allowRoundSettlement
        )
    }

    private fun captureSeqResumeSnapshot(): SeqResumeSnapshot? {
        val binding = currentProgressTrackedBinding() ?: return null
        val unit = queueUnits.getOrNull(currentIndex) ?: return null
        if (activeSlotManual && playLogRecorder.hasEffectiveLog()) {
            manualEffectiveStepIds += unit.sourceStepId
        }
        if (activeSlotManual && unit.sourceStepId !in manualEffectiveStepIds) return null
        val effectivePosMs = resumeHighWaterTracker.resolvePositionToSave(
            highWaterKey(unit.sourceStepId, currentIndex),
            player.currentPosition
        )
        if (binding.playMode == PlaybackMode.SEQ_RESUME) {
            val absoluteIndex = resolveSeqAbsoluteIndex(unit, currentIndex, binding)
            val safeDurationMs = player.duration.takeIf { it > 0L } ?: unit.durationMs.coerceAtLeast(0L)
            val (savedIndex, savedPos) = SeqResumeState.resolveForFlush(
                reason = SeqResumeFlushReason.DESTROY,
                currentIndex = absoluteIndex,
                currentPosMs = effectivePosMs,
                durationMs = safeDurationMs,
                totalTracks = binding.trackCount
            )
            return SeqResumeSnapshot(
                planId = binding.planId,
                cursorIndex = savedIndex,
                positionMs = savedPos,
                sourceUri = binding.sourceUri,
                source = binding.source
            )
        }
        if (isSlidingByRounds(binding)) {
            // 滑窗：构造与心跳/完播同款的统一写回请求，销毁/划走时经乐观锁单事务落盘
            val allowRoundSettlement = !slidingRoundSettlementGuard.isSettled(slotSessionGeneration, currentIndex)
            val request = buildSlidingProgressWriteRequest(
                binding = binding,
                unit = unit,
                index = currentIndex,
                positionMs = player.currentPosition,
                durationMs = player.duration,
                completedUnit = false,
                allowRoundSettlement = allowRoundSettlement
            ) ?: return null
            return SeqResumeSnapshot(
                planId = binding.planId,
                cursorIndex = binding.baseCursorIndex,
                positionMs = effectivePosMs,
                sourceUri = binding.sourceUri,
                source = binding.source,
                slidingWriteRequest = request,
                slidingSessionGen = slotSessionGeneration,
                slidingQueueIndex = currentIndex
            )
        }
        return null
    }

    private suspend fun writeSeqResumeSnapshot(snapshot: SeqResumeSnapshot) {
        snapshot.slidingWriteRequest?.let { request ->
            val result = slidingProgressMutex.withLock {
                SlidingProgressCommitter.commitWithResult(app.database, request, scene = "final_snapshot")
            }
            if (result.committed) {
                if (result.settledWindowLastTrack && snapshot.slidingQueueIndex >= 0) {
                    slidingRoundSettlementGuard.markSettled(snapshot.slidingSessionGen, snapshot.slidingQueueIndex)
                }
                if (result.cursorChanged || result.roundChanged) {
                    app.notifyRemoteChannels(pushSchedules = true)
                }
            }
            return
        }
        val dao = app.database.listeningPlanDao()
        val plan = dao.getById(snapshot.planId) ?: return
        if (!verifyPlanSourceMatches(plan, snapshot.sourceUri, snapshot.source, "final_snapshot")) {
            return
        }
        dao.update(
            plan.copy(
                cursorIndex = snapshot.cursorIndex,
                positionMs = snapshot.positionMs,
                updatedAt = System.currentTimeMillis()
            )
        )
    }

    private fun flushFinalState(positionMs: Long, durationMs: Long, seqSnapshot: SeqResumeSnapshot?) {
        // 独立 IO 作用域 + 超时等待：先结算账本尾数并刷新快照，再写计划断点，避免 ANR
        val job = CoroutineScope(SupervisorJob() + playLogDispatcher).launch {
            withContext(NonCancellable) {
                awaitInFlightEbbinghausCommits()
                runCatching {
                    playLogRecorder.settle(
                        ended = false,
                        positionMs = positionMs,
                        durationMs = durationMs,
                        nowMs = System.currentTimeMillis(),
                        clearBinding = false
                    )
                }
                seqSnapshot?.let { writeSeqResumeSnapshot(it) }
            }
        }
        runBlocking {
            withTimeoutOrNull(FINAL_FLUSH_TIMEOUT_MS) { job.join() }
        }
    }

    // ==================== 统一实时播放现场快照（手动点播 + 定时计划全覆盖） ====================

    /** 供外部（如重装外置备份恢复后）在空闲态立即加载已恢复的实时播放现场 */
    fun reloadPersistedSessionIfIdle() {
        if (queueUnits.isNotEmpty() || currentIndex >= 0 || activeSlotId != null) return
        requestRestorePlaybackSession(autoPlay = false)
    }

    /** 统一受控入口：保证同一时刻最多只有 1 个快照恢复协程在运行 */
    private fun requestRestorePlaybackSession(autoPlay: Boolean) {
        when (val decision = restoreCoordinator.beginOrCoalesce(autoPlay)) {
            is PlaybackRestoreCoordinator.BeginDecision.Coalesced -> return
            is PlaybackRestoreCoordinator.BeginDecision.Start -> {
                val gen = decision.generation
                restoreJob = serviceScope.launch(Dispatchers.IO) {
                    restorePlaybackSessionIfAny(gen)
                }
            }
        }
    }

    /** 抢占保护：新播控目标到来时立刻取消旧恢复任务并作废旧代际 */
    private fun preemptOngoingRestore() {
        restoreJob?.cancel()
        restoreJob = null
        restoreCoordinator.cancelForPreempt()
    }

    private fun buildSessionSnapshotJson(): String? {
        if (!PlaybackSessionSnapshotPolicy.canPersistSnapshot(isRestoringSession, queueUnits, currentIndex)) {
            return null
        }
        val unit = queueUnits.getOrNull(currentIndex) ?: return null
        val durMs = runCatching { player.duration }.getOrDefault(0L).takeIf { it > 0L } ?: unit.durationMs
        val playbackState = runCatching { player.playbackState }.getOrDefault(Player.STATE_IDLE)
        val playerPosMs = runCatching { player.currentPosition }.getOrDefault(0L)
        val playLogState = playLogRecorder.state
        val slidingStepConfigs = activeSlotSteps.values
            .filter { it.playMode == PlaybackMode.SLIDING_WINDOW }
            .associate { step ->
                step.stepId to SlidingStepSnapshotConfig(
                    planId = step.planId,
                    windowAdvance = step.windowAdvance,
                    targetRounds = step.targetRounds,
                    windowSize = step.windowSize,
                    stepSize = step.stepSize
                )
            }
        val snapshot = PlaybackSessionSnapshotPolicy.createSnapshot(
            units = queueUnits,
            currentIndex = currentIndex,
            playbackState = playbackState,
            playerPositionMs = playerPosMs,
            lastKnownPositionMs = lastKnownPositionMs,
            durationMs = durMs,
            manualSpeedOverride = manualSpeedOverride,
            activeScheduleName = activePlan?.scheduleName,
            activeSlotId = activeSlotId,
            activeStepId = activeStepId,
            activeSlotManual = activeSlotManual,
            speakerDefaultVol = activePlan?.speakerVol,
            headsetMaxVol = activePlan?.headsetMaxVol,
            planStepIds = activePlanStepIds,
            activePlayLogId = playLogState.activePlayLogId,
            activePlayLogTrackId = playLogState.trackId,
            activePlayLogDateStr = playLogState.dateStr,
            activePlayLogAccumulatedSec = playLogState.accumulatedSec,
            activePlayLogCountedCompleted = playLogState.countedCompleted,
            activeRoleIdsJson = unit.roleIdsJson,
            slidingStepConfigs = slidingStepConfigs
        ) ?: return null
        return runCatching { queueJson.encodeToString(snapshot) }.getOrNull()
    }

    private fun persistSessionSnapshot(force: Boolean = false) {
        if (isRestoringSession || suppressPlayLogSnapshotPersist || isClearingQueue) return
        val json = buildSessionSnapshotJson() ?: return
        val hasProgress = currentIndex > 0 || lastKnownPositionMs > 0L ||
            runCatching { player.currentPosition }.getOrDefault(0L) > 0L
        if (force) {
            lastSessionPersistElapsedMs = SystemClock.elapsedRealtime()
        }
        serviceScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.writePlaybackQueueSnapshot(json) }
            if (hasProgress) {
                app.autoBackupManager.requestAutoBackup("playback_session")
            }
        }
    }

    private fun flushSessionSnapshotBlocking() {
        if (isRestoringSession || suppressPlayLogSnapshotPersist) return
        val json = buildSessionSnapshotJson() ?: return
        val job = CoroutineScope(SupervisorJob() + Dispatchers.IO).launch {
            withContext(NonCancellable) {
                runCatching { app.preferences.writePlaybackQueueSnapshot(json) }
            }
        }
        runBlocking {
            withTimeoutOrNull(FINAL_FLUSH_TIMEOUT_MS) { job.join() }
        }
    }

    private fun clearPersistedSessionSnapshot() {
        serviceScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.clearPlaybackQueueSnapshot() }
        }
    }

    private suspend fun restorePlaybackSessionIfAny(generation: Long) {
        try {
            if (!restoreCoordinator.shouldApplyResult(generation)) return
            if (queueUnits.isNotEmpty() || currentIndex >= 0 || activeSlotId != null) return
            val raw = runCatching { app.preferences.readPlaybackQueueSnapshot() }.getOrNull() ?: return
            if (!restoreCoordinator.shouldApplyResult(generation)) return
            val snapshot = runCatching { queueJson.decodeFromString<PlaybackSessionSnapshot>(raw) }.getOrNull()
            if (snapshot == null || snapshot.units.isEmpty() ||
                (snapshot.savedAt > 0L && System.currentTimeMillis() - snapshot.savedAt > MAX_RESTORE_AGE_MS)
            ) {
                runCatching { app.preferences.clearPlaybackQueueSnapshot() }
                return
            }
            // 按当前库状态重新编译该时间槽：用于校验快照是否过期（滑窗已跨日 / 游标漂移），过期时直接采用新队列
            val freshSession = snapshot.activeSlotId?.let { slotId ->
                runCatching {
                    val settings = app.preferences.getSettings()
                    SlotSessionCompiler(
                        db = app.database,
                        speakerVol = snapshot.speakerDefaultVol ?: settings.speakerDefaultVolPercent,
                        headsetMaxVol = snapshot.headsetMaxVol ?: settings.scheduleHeadsetVolPercent,
                        headsetSafetyCap = settings.headsetMaxVolPercent
                    ).compile(slotId = slotId, onlyStepId = null)
                }.getOrNull()
            }
            // 快照锚定的滑窗窗口已跨日待推进，或库内 cursor_index 已被手调/其它会话改写：整体作废，
            // 改用按当前库状态重编的今日队列，禁止沿用旧窗口继续播或借心跳反写旧游标
            val staleSnapshot = freshSession != null &&
                PlaybackRestoreStalenessPolicy.isStale(
                    snapshotUnits = snapshot.units,
                    freshBindings = freshSession.steps,
                    snapshotIndex = snapshot.index,
                    snapshotStepConfigs = snapshot.slidingStepConfigs
                )
            var idx = snapshot.index.coerceIn(0, snapshot.units.lastIndex)
            var restoredPosMs = snapshot.positionMs.coerceAtLeast(0L)
            var restoredManual = snapshot.activeSlotManual
            val restoredUnits: List<CompiledPlayUnit>
            val restoredSlotSteps: Map<Long, CompiledSlotStep>
            if (staleSnapshot && freshSession != null) {
                if (freshSession.plan.units.isEmpty()) {
                    Log.i(TAG, "冷启动恢复丢弃过期快照且重编结果为空，清空快照: slot=${snapshot.activeSlotId}")
                    runCatching { app.preferences.clearPlaybackQueueSnapshot() }
                    return
                }
                Log.i(TAG, "冷启动恢复丢弃过期快照（滑窗已跨日或游标已漂移），按当前库状态重编: slot=${snapshot.activeSlotId}")
                restoredUnits = freshSession.plan.units
                idx = 0
                restoredPosMs = freshSession.plan.units.first().startPositionMs.coerceAtLeast(0L)
                // 重编队列按手动补听口径：达到有效收听门槛后才提交跨日推进，避免尚未播放就消耗当日播放日
                restoredManual = true
                restoredSlotSteps = freshSession.steps.associateBy { it.stepId }
            } else {
                val rawUnit = snapshot.units[idx]
                // 若数据库里有更新后的本地路径或远端路径，优先对齐
                val dbTrack = runCatching { app.database.trackDao().getById(rawUnit.trackId) }.getOrNull()
                val resolvedLocalPath = listOfNotNull(dbTrack?.localPath, rawUnit.localPath)
                    .firstOrNull { it.isNotBlank() && File(it).exists() }
                val resolvedRemotePath = rawUnit.remotePath?.takeIf { it.isNotBlank() }
                    ?: dbTrack?.remotePath?.takeIf { it.isNotBlank() }
                if (resolvedLocalPath.isNullOrBlank() && resolvedRemotePath.isNullOrBlank()) {
                    // 不在冷启动时武断清空快照（可能是存储权限尚未就绪或外置盘未挂载），仅跳过本次恢复
                    Log.w(TAG, "实时现场快照曲目暂不可访问，保留快照待权限/文件就绪: ${rawUnit.title}")
                    return
                }
                restoredUnits = snapshot.units.mapIndexed { i, u ->
                    if (i == idx) u.copy(localPath = resolvedLocalPath ?: u.localPath, remotePath = resolvedRemotePath ?: u.remotePath)
                    else u
                }
                val todayIso = java.time.LocalDate.now().toString()
                restoredSlotSteps = freshSession
                    ?.steps
                    ?.filter { step ->
                        val sampleUnit = restoredUnits.firstOrNull { it.sourceStepId == step.stepId }
                        if (sampleUnit == null) {
                            false
                        } else {
                            val matched = com.xunting.domain.schedule.PlanBinding.isSamePlanSource(
                                planSourceUri = step.sourceUri,
                                planSource = step.source,
                                expectedSourceUri = sampleUnit.folderName,
                                expectedSource = sampleUnit.source
                            )
                            if (!matched) {
                                Log.w(
                                    TAG,
                                    "冷启动恢复跳过已换目录步骤: step=${step.stepId} plan=${step.planId} snapshot=[${sampleUnit.source}:${sampleUnit.folderName}] current=[${step.source}:${step.sourceUri}]"
                                )
                            }
                            matched
                        }
                    }
                    ?.map { step ->
                        if (step.playMode == PlaybackMode.EBBINGHAUS && step.pendingEbbinghausAdvance != null) {
                            val stepUnits = restoredUnits.filter { it.sourceStepId == step.stepId }
                            val canAttach = com.xunting.domain.schedule.EbbinghausCommitPolicy.canAttachRestoredPending(
                                pending = step.pendingEbbinghausAdvance,
                                restoredStepUnits = stepUnits,
                                snapshotSavedAtMs = snapshot.savedAt,
                                nowTodayIso = todayIso
                            )
                            if (!canAttach) {
                                Log.w(
                                    TAG,
                                    "冷启动恢复丢弃跨日或曲目不匹配的艾宾浩斯待提交快照: step=${step.stepId} plan=${step.planId} savedAt=${snapshot.savedAt} today=$todayIso"
                                )
                                step.copy(pendingEbbinghausAdvance = null)
                            } else {
                                step
                            }
                        } else {
                            step
                        }
                    }
                    ?.associateBy { it.stepId }
                    .orEmpty()
            }
            val restoredPlan = if (staleSnapshot && freshSession != null) {
                freshSession.plan
            } else if (!snapshot.activeScheduleName.isNullOrBlank() || snapshot.activeSlotId != null) {
                CompiledPlan(
                    scheduleId = snapshot.activeSlotId ?: 0L,
                    scheduleName = snapshot.activeScheduleName ?: "定时熏听",
                    triggerId = null,
                    slotPolicy = "",
                    speakerVol = snapshot.speakerDefaultVol ?: 50,
                    headsetMaxVol = snapshot.headsetMaxVol ?: 60,
                    units = restoredUnits,
                    estimatedWallMs = restoredUnits.sumOf { it.estimatedWallDurationMs() },
                    updatedStates = emptyList()
                )
            } else {
                null
            }

            withContext(Dispatchers.Main.immediate) {
                if (!restoreCoordinator.shouldApplyResult(generation)) return@withContext
                if (queueUnits.isNotEmpty() || currentIndex >= 0 || activeSlotId != null) return@withContext
                val effectiveAutoPlay = restoreCoordinator.consumePendingAutoPlay(generation)
                queueEndedStandby = false
                queueUnits = restoredUnits
                slotSessionGeneration++
                slidingRoundSettlementGuard.clear()
                consumedUnitStartIndices.clear()
                committedDailyAdvanceStepIds.clear()
                committedEbbinghausAdvanceStepIds.clear()
                activeStepPlayElapsedMs = 0L
                activeStepReachedReady = false
                activeStepActualDurationByIndex.clear()
                activeUnitResolvedStartPosMs = 0L
                activeUnitReachedReady = false
                stepFadeOutInProgress = false
                currentIndex = idx
                lastKnownPositionMs = restoredPosMs
                manualSpeedOverride = snapshot.speed?.coerceIn(0.5f, 2.0f)
                activePlan = restoredPlan
                activePlanStepIds = if (staleSnapshot) restoredSlotSteps.keys.toList() else snapshot.planStepIds
                activeSlotId = snapshot.activeSlotId
                activeSlotSteps = restoredSlotSteps
                activeSlotManual = restoredManual
                activeStepId = if (!staleSnapshot && snapshot.activeStepId > 0L) snapshot.activeStepId else restoredUnits[idx].sourceStepId
                activeStepStartElapsedMs = SystemClock.elapsedRealtime()
                softStopWaitingTrackEnd = false
                consecutiveErrorCount = 0
                if (effectiveAutoPlay) ensureForegroundAndAudioFocusForResume()
                playUnitAt(
                    index = idx,
                    startPositionMs = restoredPosMs,
                    fadeIn = effectiveAutoPlay,
                    autoPlay = effectiveAutoPlay,
                    // 过期快照重编后曲目已变，旧账本绑定不得续写
                    restoredPlayLogState = if (staleSnapshot) {
                        null
                    } else {
                        PlayLogSessionState(
                            activePlayLogId = snapshot.activePlayLogId,
                            trackId = snapshot.activePlayLogTrackId,
                            dateStr = snapshot.activePlayLogDateStr,
                            accumulatedSec = snapshot.activePlayLogAccumulatedSec,
                            countedCompleted = snapshot.activePlayLogCountedCompleted,
                            roleIdsJson = run {
                                val fromUnit = restoredUnits[idx].roleIdsJson
                                if (com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(fromUnit) != "[]") fromUnit
                                else snapshot.activeRoleIdsJson
                            }
                        )
                    }
                )
                refreshDaemonNotification()
                PlaybackAppWidgetProvider.requestUpdate(this@XuntingPlaybackService)
                app.notifyRemoteChannels(pushSchedules = false)
                Log.i(
                    TAG,
                    "已还原实时播放现场: schedule=${restoredPlan?.scheduleName ?: "手动"} track=${restoredUnits[idx].title} (${idx + 1}/${restoredUnits.size}) @ ${restoredPosMs}ms autoPlay=$effectiveAutoPlay"
                )
            }
        } finally {
            // 仅当前有效代际可复位恢复门禁，过期/被抢占协程严禁提前解锁
            if (restoreCoordinator.finish(generation)) {
                restoreJob = null
                withContext(Dispatchers.Main.immediate) { syncUiState() }
            }
        }
    }

    /**
     * 落库当前时间槽步骤的进度（异步触发入口，供非挂起回调使用）
     */
    private fun persistActiveSlotProgress(naturalEnd: Boolean, stepCompleted: Boolean = naturalEnd) {
        if (activeSlotId == null) return
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        val stepId = unit.sourceStepId
        val binding = activeSlotSteps[stepId] ?: return
        val absoluteIndex = resolveSeqAbsoluteIndex(unit, currentIndex, binding)
        val rawPosMs = player.currentPosition.coerceAtLeast(0L)
        val positionMs = resumeHighWaterTracker.resolvePositionToSave(highWaterKey(stepId, currentIndex), rawPosMs)
        val durationMs = currentPlaybackDurationForSettle()
        val idxSnapshot = currentIndex
        val slotId = activeSlotId ?: return
        if (activeSlotManual) {
            settleManualStepProgress(
                stepId = stepId,
                queueIndex = idxSnapshot,
                positionMs = positionMs,
                durationMs = durationMs,
                naturalEnd = naturalEnd,
                effectiveLog = false,
                stepCompleted = stepCompleted
            )
            return
        }
        serviceScope.launch(Dispatchers.IO) {
            writeActiveSlotProgressToDb(
                slotId = slotId,
                stepId = stepId,
                unit = unit,
                binding = binding,
                queueIndex = idxSnapshot,
                absoluteIndex = absoluteIndex,
                positionMs = positionMs,
                durationMs = durationMs,
                naturalEnd = naturalEnd,
                stepCompleted = stepCompleted
            )
        }
    }

    /**
     * 落库当前时间槽步骤的进度（挂起等待写完，供 launchSession / playFolder / fadeOutAndStop 抢占前消除写读竞态）
     */
    private suspend fun persistActiveSlotProgressAwait(naturalEnd: Boolean, stepCompleted: Boolean = naturalEnd) {
        val slotId = activeSlotId ?: return
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        val stepId = unit.sourceStepId
        val binding = activeSlotSteps[stepId] ?: return
        val absoluteIndex = resolveSeqAbsoluteIndex(unit, currentIndex, binding)
        val rawPosMs = player.currentPosition.coerceAtLeast(0L)
        val positionMs = resumeHighWaterTracker.resolvePositionToSave(highWaterKey(stepId, currentIndex), rawPosMs)
        val durationMs = currentPlaybackDurationForSettle()
        val idxSnapshot = currentIndex
        if (activeSlotManual) {
            settleManualStepProgress(
                stepId = stepId,
                queueIndex = idxSnapshot,
                positionMs = positionMs,
                durationMs = durationMs,
                naturalEnd = naturalEnd,
                effectiveLog = false,
                stepCompleted = stepCompleted
            )
            return
        }
        withContext(Dispatchers.IO) {
            writeActiveSlotProgressToDb(
                slotId = slotId,
                stepId = stepId,
                unit = unit,
                binding = binding,
                queueIndex = idxSnapshot,
                absoluteIndex = absoluteIndex,
                positionMs = positionMs,
                durationMs = durationMs,
                naturalEnd = naturalEnd,
                stepCompleted = stepCompleted
            )
        }
    }

    private suspend fun writeActiveSlotProgressToDb(
        slotId: Long,
        stepId: Long,
        unit: CompiledPlayUnit,
        binding: CompiledSlotStep,
        queueIndex: Int,
        absoluteIndex: Int,
        positionMs: Long,
        durationMs: Long,
        naturalEnd: Boolean,
        stepCompleted: Boolean
    ) {
        val planDao = app.database.listeningPlanDao()
        val plan = planDao.getById(binding.planId) ?: return
        if (!verifyPlanSourceMatches(plan, binding.sourceUri, binding.source, "save_step_progress")) {
            return
        }
        val safeDurationMs = durationMs.takeIf { it > 0L } ?: unit.durationMs.coerceAtLeast(0L)
        when (binding.playMode) {
            PlaybackMode.SEQ_RESUME -> {
                val (index, savedPos) = SeqResumeState.resolveResumeStateToSave(
                    currentIndex = absoluteIndex,
                    currentPosMs = positionMs,
                    durationMs = safeDurationMs,
                    totalTracks = binding.trackCount,
                    completedUnit = naturalEnd
                )
                planDao.update(
                    plan.copy(cursorIndex = index, positionMs = savedPos, updatedAt = System.currentTimeMillis())
                )
            }

            PlaybackMode.SLIDING_WINDOW -> {
                when (binding.windowAdvance) {
                    WindowAdvance.PER_TRIGGER -> {
                        if (stepCompleted) {
                            // 按场推进且本步已完成（自然播完/软停/硬停/防拖堂/maxDurationMin）：事务内二次校验乐观锁后推进并清零窗内进度
                            val committed = app.database.withTransaction {
                                val latest = planDao.getById(binding.planId) ?: return@withTransaction false
                                if (!verifyPlanSourceMatches(latest, binding.sourceUri, binding.source, "save_step_progress")) {
                                    return@withTransaction false
                                }
                                if (latest.playMode != PlaybackMode.SLIDING_WINDOW ||
                                    latest.windowAdvance != WindowAdvance.PER_TRIGGER ||
                                    latest.cursorIndex != binding.baseCursorIndex
                                ) {
                                    Log.i(
                                        TAG,
                                        "按场推进乐观锁跳过: plan=${binding.planId} db=${latest.playMode}/${latest.windowAdvance}/${latest.cursorIndex} base=${binding.baseCursorIndex}"
                                    )
                                    return@withTransaction false
                                }
                                val nextCursor = binding.nextCursorIndex.coerceAtLeast(0)
                                planDao.update(
                                    latest.copy(
                                        cursorIndex = nextCursor,
                                        positionMs = 0L,
                                        updatedAt = System.currentTimeMillis()
                                    )
                                )
                                SlidingRoundsStore(app.database).save(
                                    binding.planId,
                                    nextCursor,
                                    SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 0, windowCursorIndex = nextCursor)
                                )
                                true
                            }
                            if (!committed) return
                        } else {
                            // 中途暂停/打断/抢占：冻结窗口，仅保存当前窗内游标与毫秒断点
                            persistSlidingByRoundsProgress(
                                index = queueIndex,
                                positionMs = positionMs,
                                durationMs = safeDurationMs,
                                completedUnit = false
                            )
                        }
                    }
                    else -> {
                        persistSlidingByRoundsProgress(
                            index = queueIndex,
                            positionMs = positionMs,
                            durationMs = safeDurationMs,
                            completedUnit = naturalEnd
                        )
                    }
                }
            }

            else -> Unit
        }
        Log.i(TAG, "时间槽进度落库: slot=$slotId step=$stepId natural=$naturalEnd stepCompleted=$stepCompleted")
        app.autoBackupManager.requestAutoBackup("slot_progress")
    }

    /**
     * 滑窗 DAILY 延迟推进落盘（自动到点切入该步骤时）：经 SlidingProgressCommitter 乐观锁单事务写入，
     * 库内游标 / 打卡日期 / 已播天数与编译期基准不符（播放中手调、编辑结构）即静默放弃，绝不反写旧载荷；
     * 同日其它场次已推进时幂等跳过。手动试播不走此处，改在达到有效门槛后与断点同事务提交。
     */
    private fun commitPendingDailyAdvanceIfNeeded(binding: CompiledSlotStep?) {
        if (binding == null || activeSlotManual) return
        val pending = binding.pendingDailyAdvance ?: return
        if (!committedDailyAdvanceStepIds.add(binding.stepId)) return
        serviceScope.launch(Dispatchers.IO) {
            val committed = SlidingProgressCommitter.commit(
                app.database,
                SlidingProgressWriteRequest(
                    planId = pending.planId,
                    sourceUri = pending.sourceUri,
                    source = pending.source,
                    pending = pending,
                    expectedWindowAdvance = binding.windowAdvance,
                    expectedWindowSize = binding.windowSize,
                    expectedStepSize = binding.stepSize
                ),
                scene = "pending_daily_advance"
            )
            if (committed) {
                Log.i(TAG, "滑窗 DAILY 延迟推进落盘: plan=${pending.planId} cursor=${pending.targetCursorIndex} changed=${pending.windowChanged}")
            }
        }
    }

    /** 等待在途艾宾浩斯提交事务完成（超时保护防 ANR） */
    private suspend fun awaitInFlightEbbinghausCommits(timeoutMs: Long = FINAL_FLUSH_TIMEOUT_MS) {
        val snapshot = inFlightEbbinghausJobs.toList()
        if (snapshot.isEmpty()) return
        withTimeoutOrNull(timeoutMs) {
            snapshot.forEach { job ->
                if (job.isActive) job.join()
            }
        }
    }

    /** 计算当前艾宾浩斯步骤已知的墙钟总时长（未知时长且已知不足 35s 时返回 0L 走未知时长兜底） */
    private fun resolveStepKnownWallDurationMs(stepId: Long, finishedIdx: Int, finishedDurMs: Long): Long {
        var totalWallMs = 0L
        var hasUnknown = false
        for (idx in queueUnits.indices) {
            val u = queueUnits[idx]
            if (u.sourceStepId != stepId) continue
            val durMs = when {
                idx == finishedIdx && finishedDurMs > 0L -> finishedDurMs
                (activeStepActualDurationByIndex[idx] ?: 0L) > 0L -> activeStepActualDurationByIndex[idx]!!
                u.durationMs > 0L -> u.durationMs
                else -> 0L
            }
            if (durMs <= 0L) {
                hasUnknown = true
                continue
            }
            val speed = u.speed.coerceIn(0.5f, 2.0f)
            totalWallMs += (durMs / speed).toLong().coerceAtLeast(1L)
        }
        if (hasUnknown && totalWallMs < com.xunting.domain.schedule.EbbinghausCommitPolicy.COMMIT_THRESHOLD_MS) {
            return 0L
        }
        return totalWallMs
    }

    /**
     * 艾宾浩斯延迟推进幂等落盘（自动/手动统一入口）：
     * - 仅在累计真实出声播放 >= 35 秒，或整步最后一首自然播完且通过短音频防拖尾校验后触发；
     * - 事务内由 EbbinghausAdvanceCommitter 二次校验模式、源、配置指纹与基线乐观锁；
     * - 通过 slotSessionGeneration 隔离跨会话回调，并用 inFlightEbbinghausJobs 防止写读竞态。
     */
    private fun commitPendingEbbinghausAdvanceIfNeeded(binding: CompiledSlotStep?) {
        if (binding == null) return
        val pending = binding.pendingEbbinghausAdvance ?: return
        if (!pending.needsCommit) {
            committedEbbinghausAdvanceStepIds.add(binding.stepId)
            return
        }
        if (!committedEbbinghausAdvanceStepIds.add(binding.stepId)) return
        val commitGen = slotSessionGeneration
        val stepId = binding.stepId
        lateinit var commitJob: Job
        commitJob = serviceScope.launch(Dispatchers.IO) {
            try {
                val committed = com.xunting.domain.compiler.EbbinghausAdvanceCommitter.commitIfNeeded(
                    app.database,
                    pending
                )
                if (committed) {
                    Log.i(
                        TAG,
                        "艾宾浩斯达标提交落盘: plan=${pending.planId} day=${pending.targetDayIndex} cursor=${pending.targetCursorIndex} date=${pending.targetLastAdvanceDate}"
                    )
                    app.autoBackupManager.requestAutoBackup("slot_progress")
                    app.notifyRemoteChannels(pushSchedules = true)
                } else {
                    Log.i(
                        TAG,
                        "艾宾浩斯达标提交幂等跳过（库内已结算/已变更）: plan=${pending.planId} targetDay=${pending.targetDayIndex} targetDate=${pending.targetLastAdvanceDate}"
                    )
                }
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (t: Throwable) {
                Log.w(TAG, "艾宾浩斯达标提交异常，允许同会话后续重试: plan=${pending.planId}", t)
                withContext(Dispatchers.Main.immediate) {
                    if (slotSessionGeneration == commitGen) {
                        committedEbbinghausAdvanceStepIds.remove(stepId)
                    }
                }
            }
        }
        inFlightEbbinghausJobs.add(commitJob)
        commitJob.invokeOnCompletion { inFlightEbbinghausJobs.remove(commitJob) }
    }

    /**
     * 手动补听结算：只有本步骤达到有效完成门槛后才写计划进度。
     * 自然播完或产生有效 play_logs 都算有效；10 秒试听不写任何进度。
     */
    private fun settleManualStepProgress(
        stepId: Long,
        queueIndex: Int,
        positionMs: Long,
        durationMs: Long,
        naturalEnd: Boolean,
        effectiveLog: Boolean,
        stepCompleted: Boolean = naturalEnd
    ) {
        if (!activeSlotManual) return
        val binding = activeSlotSteps[stepId] ?: return
        if (naturalEnd || effectiveLog) {
            manualEffectiveStepIds += stepId
        }
        if (stepId !in manualEffectiveStepIds) return

        // 艾宾浩斯统一走 35 秒累计 / 整步自然播完达标提交，严禁从 5 秒账本路径绕过
        if (binding.playMode == PlaybackMode.EBBINGHAUS) {
            return
        }

        val safePosMs = resumeHighWaterTracker.resolvePositionToSave(highWaterKey(stepId, queueIndex), positionMs)
        val slotId = activeSlotId ?: return
        val unit = queueUnits.getOrNull(queueIndex) ?: return
        val safeDurationMs = durationMs.takeIf { it > 0L } ?: unit.durationMs.coerceAtLeast(0L)

        if (isSlidingByRounds(binding)) {
            if (binding.windowAdvance == WindowAdvance.PER_TRIGGER && stepCompleted) {
                val alreadyAdvanced = stepId in manualTriggerAdvancedStepIds
                if (!alreadyAdvanced) {
                    manualTriggerAdvancedStepIds += stepId
                    val nextCursor = binding.nextCursorIndex.coerceAtLeast(0)
                    serviceScope.launch(Dispatchers.IO) {
                        app.database.withTransaction {
                            val dao = app.database.listeningPlanDao()
                            val plan = dao.getById(binding.planId) ?: return@withTransaction
                            if (!verifyPlanSourceMatches(plan, binding.sourceUri, binding.source, "manual_settle_per_trigger")) {
                                return@withTransaction
                            }
                            // 乐观锁：模式/推进方式/游标均须与编译期一致才推进，手调或改结构则放弃
                            if (plan.playMode != PlaybackMode.SLIDING_WINDOW ||
                                plan.windowAdvance != WindowAdvance.PER_TRIGGER ||
                                plan.cursorIndex != binding.baseCursorIndex
                            ) {
                                Log.i(
                                    TAG,
                                    "手动按场推进乐观锁跳过: plan=${binding.planId} db=${plan.playMode}/${plan.windowAdvance}/${plan.cursorIndex} base=${binding.baseCursorIndex}"
                                )
                                return@withTransaction
                            }
                            dao.update(
                                plan.copy(
                                    cursorIndex = nextCursor,
                                    positionMs = 0L,
                                    updatedAt = System.currentTimeMillis()
                                )
                            )
                            SlidingRoundsStore(app.database).save(
                                binding.planId,
                                nextCursor,
                                SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 0, windowCursorIndex = nextCursor)
                            )
                        }
                    }
                }
                return
            }
            // DAILY / BY_ROUNDS / MANUAL：与心跳、完播、暂停共用同一条统一写回路径——
            // 跨日推进载荷与断点在同一事务内顺序落盘，不再有第二条协程竞争写同一行；
            // 日期基准取编译期载荷（pending.targetLastPlayedDate），跨零点结算不会吃掉次日播放日。
            serviceScope.launch {
                persistSlidingByRoundsProgress(
                    index = queueIndex,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    completedUnit = naturalEnd
                )
            }
            return
        }

        val alreadyAdvanced = stepId in manualTriggerAdvancedStepIds
        val absoluteIndex = resolveSeqAbsoluteIndex(unit, queueIndex, binding)
        val today = java.time.LocalDate.now().toString()
        serviceScope.launch(Dispatchers.IO) {
            val dao = app.database.listeningPlanDao()
            val plan = dao.getById(binding.planId) ?: return@launch
            if (!verifyPlanSourceMatches(plan, binding.sourceUri, binding.source, "manual_settle_seq")) {
                return@launch
            }
            val updated = ManualReplayProgressPolicy.settle(
                activeSlotId = slotId,
                isManualSession = true,
                plan = plan,
                playMode = binding.playMode,
                windowAdvance = binding.windowAdvance,
                totalTracks = binding.trackCount,
                nextCursorIndex = binding.nextCursorIndex,
                today = today,
                currentIndex = absoluteIndex,
                positionMs = safePosMs,
                durationMs = safeDurationMs,
                effective = true,
                perTriggerAlreadyAdvanced = alreadyAdvanced,
                completedUnit = naturalEnd
            ) ?: return@launch
            dao.update(updated.copy(updatedAt = System.currentTimeMillis()))
        }
    }

    /** 时间槽会话结束时清空会话标记 */
    private fun clearSlotSession() {
        stopSeqResumeHeartbeat()
        slotSessionGeneration++
        slidingRoundSettlementGuard.clear()
        lastSeqResumeMediaId = null
        resumeHighWaterTracker.clear()
        consumedUnitStartIndices.clear()
        committedDailyAdvanceStepIds.clear()
        committedEbbinghausAdvanceStepIds.clear()
        activeStepPlayElapsedMs = 0L
        activeStepReachedReady = false
        activeStepActualDurationByIndex.clear()
        activeUnitResolvedStartPosMs = 0L
        activeUnitReachedReady = false
        stepFadeOutInProgress = false
        activeSlotId = null
        activeSlotSteps = emptyMap()
        activeSlotManual = false
        manualEffectiveStepIds.clear()
        manualTriggerAdvancedStepIds.clear()
    }

    private fun playUnitAt(
        index: Int,
        startPositionMs: Long,
        fadeIn: Boolean,
        autoPlay: Boolean = true,
        restoredPlayLogState: PlayLogSessionState? = null
    ) {
        if (index !in queueUnits.indices) {
            finishQueueAndStop()
            return
        }
        cancelGapPause(preserveNextForResume = false)
        queueEndedStandby = false
        userManuallyPaused = false
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        val unit = queueUnits[index]
        val sourceKind = unit.resolvedSource()
        val localPath = unit.localPath
        val rootDir = cachedRootDir
        val localComplete = !localPath.isNullOrBlank() &&
            com.xunting.domain.library.LocalLibraryPolicy.isCompleteLocalFile(java.io.File(localPath), rootDir)
        // LOCAL 仓库铁律：只读本地真实完整文件，文件缺失绝不回源网盘
        if (sourceKind == LibrarySource.LOCAL) {
            if (!localComplete) {
                Log.w(TAG, "本地音频文件不存在且禁止回源网盘，跳过: ${unit.title} ($localPath)")
                handleTrackFailure(unit, "本地文件不存在", markCorrupted = false)
                return
            }
            launchPreparedUri(
                index = index,
                unit = unit,
                uri = Uri.fromFile(java.io.File(localPath!!)),
                startPositionMs = startPositionMs,
                fadeIn = fadeIn,
                autoPlay = autoPlay,
                restoredPlayLogState = restoredPlayLogState,
                isNetdiskStream = false
            )
            return
        }
        // NETDISK 来源优先读取完整本地镜像缓存；未缓存才走 WebDAV 在线流
        if (localComplete) {
            launchPreparedUri(
                index = index,
                unit = unit,
                uri = Uri.fromFile(java.io.File(localPath!!)),
                startPositionMs = startPositionMs,
                fadeIn = fadeIn,
                autoPlay = autoPlay,
                restoredPlayLogState = restoredPlayLogState,
                isNetdiskStream = false
            )
            return
        }
        // 未命中完整本地缓存：后台解析 WebDAV 在线流（仅在 NETDISK 来源允许）
        serviceScope.launch {
            val (freshLocalPath, resolvedSource) = withContext(Dispatchers.IO) {
                val root = java.io.File(app.preferences.getSettings().rootDirPath)
                val dbTrack = app.database.trackDao().getById(unit.trackId)
                val diskPath = dbTrack?.localPath?.takeIf { path ->
                    com.xunting.domain.library.LocalLibraryPolicy.isCompleteLocalFile(java.io.File(path), root)
                }
                if (diskPath != null) {
                    return@withContext diskPath to null
                }
                if (unit.remotePath.isNullOrBlank()) {
                    return@withContext null to null
                }
                app.openListProcessManager.ensureStarted()
                val folder = app.database.folderDao().getById(unit.folderId)
                val src = folder?.sourceId?.let { app.database.cloudSourceDao().getById(it) }
                    ?: app.webDavClient.getDefaultSource()
                dbTrack?.let { trackEntity ->
                    if (LibrarySource.resolve(trackEntity.source, trackEntity.remotePath) == LibrarySource.NETDISK) {
                        app.downloadManager.enqueueTracks(
                            tracks = listOf(trackEntity),
                            priority = DownloadManager.PRIORITY_STREAM_PROMOTE,
                            sourceIdOverride = src?.id
                        )
                    }
                }
                null to src
            }
            // 用户已切歌/停止时丢弃迟到的解析结果，避免旧流重新占用播放器
            if (queueUnits.getOrNull(index)?.trackId != unit.trackId) return@launch
            if (!freshLocalPath.isNullOrBlank()) {
                launchPreparedUri(
                    index = index,
                    unit = unit.copy(localPath = freshLocalPath),
                    uri = Uri.fromFile(java.io.File(freshLocalPath)),
                    startPositionMs = startPositionMs,
                    fadeIn = fadeIn,
                    autoPlay = autoPlay,
                    restoredPlayLogState = restoredPlayLogState,
                    isNetdiskStream = false
                )
                return@launch
            }
            val remotePath = unit.remotePath
            if (remotePath.isNullOrBlank()) {
                Log.w(TAG, "本地音频文件不存在且无网盘源，跳过: ${unit.title} ($localPath)")
                handleTrackFailure(unit, "文件不存在", markCorrupted = false)
                return@launch
            }
            if (resolvedSource == null) {
                handleTrackFailure(unit, "未配置 OpenList 网盘源", markCorrupted = false)
                return@launch
            }
            val streamUrl = WebDavXmlParser.buildRequestUrl(resolvedSource.baseUrl, remotePath)
            val auth = app.webDavClient.buildAuthHeader(resolvedSource)
            okHttpDataSourceFactory.setDefaultRequestProperties(
                if (auth != null) mapOf("Authorization" to auth) else emptyMap()
            )
            launchPreparedUri(
                index = index,
                unit = unit,
                uri = Uri.parse(streamUrl),
                startPositionMs = startPositionMs,
                fadeIn = fadeIn,
                autoPlay = autoPlay,
                restoredPlayLogState = restoredPlayLogState,
                isNetdiskStream = true
            )
        }
    }

    private fun launchPreparedUri(
        index: Int,
        unit: CompiledPlayUnit,
        uri: Uri,
        startPositionMs: Long,
        fadeIn: Boolean,
        autoPlay: Boolean = true,
        restoredPlayLogState: PlayLogSessionState? = null,
        isNetdiskStream: Boolean = false
    ) {
        val prevIndex = currentIndex
        currentIndex = index
        activeUnitResolvedStartPosMs = startPositionMs.coerceAtLeast(0L)
        activeUnitReachedReady = false
        if (isNetdiskStream) {
            netdiskStallGuard.onUnitStarted(
                unitKey = "${unit.sourceStepId}#$index#${unit.trackId}",
                nowMs = SystemClock.elapsedRealtime()
            )
        } else {
            netdiskStallGuard.reset()
        }
        queueEndedStandby = false
        suppressPlayLogSnapshotPersist = false
        lastKnownPositionMs = startPositionMs.coerceAtLeast(0L)
        // 检测是否进入了新的串联步骤：必须先记录 previousStepId 并清零前步临时手动倍速覆盖，再更新 activeStepId
        val previousStepId = activeStepId
        if (unit.sourceStepId != previousStepId) {
            manualSpeedOverride = StepTransitionPolicy.resolveManualSpeedOverrideForStep(
                previousStepId = previousStepId,
                nextStepId = unit.sourceStepId,
                currentManualOverride = manualSpeedOverride
            )
            activeStepId = unit.sourceStepId
            activeStepStartElapsedMs = SystemClock.elapsedRealtime()
            activeStepPlayElapsedMs = 0L
            activeStepReachedReady = false
            activeStepActualDurationByIndex.clear()
            softStopWaitingTrackEnd = false
            stepFadeOutInProgress = false
            lastSeqResumeMediaId = null
            val binding = activeSlotSteps[unit.sourceStepId]
            if (binding != null && index == binding.unitStartIndex && binding.initialHighWaterPositionMs > 0L) {
                resumeHighWaterTracker.init(
                    highWaterKey(unit.sourceStepId, index),
                    binding.initialHighWaterPositionMs
                )
            } else {
                resumeHighWaterTracker.clear()
            }
            commitPendingDailyAdvanceIfNeeded(binding)
        } else if (index != prevIndex) {
            // 同一步骤内切入后续曲目：立即将高水位重置为新曲起点（常规为 0L），防止前曲高水位污染后曲断点
            resumeHighWaterTracker.resetOnManualSeek(
                highWaterKey(unit.sourceStepId, index),
                startPositionMs.coerceAtLeast(0L)
            )
        }

        val effectiveSpeed = (manualSpeedOverride ?: unit.speed).coerceIn(0.5f, 2.0f)
        val mediaItem = buildMediaItemForUnit(unit, uri)

        if (autoPlay) acquirePlaybackWakeLock()
        audioEffects.enforceHeadsetVolumeCapIfNeeded(activePlan?.headsetMaxVol)

        player.playWhenReady = false
        player.setMediaItems(listOf(mediaItem), 0, startPositionMs.coerceAtLeast(0L))
        player.playbackParameters = PlaybackParameters(effectiveSpeed, 1.0f)
        player.prepare()
        if (autoPlay) {
            if (fadeIn) {
                stepFadeOutInProgress = false
                sleepTimerFadingOut = false
                audioFadeController.startFadeIn { player.play() }
            } else {
                cancelFadeAndReset()
                player.play()
            }
        } else {
            cancelFadeAndReset()
            player.pause()
        }
        audioEffects.setPlayingState(autoPlay)

        lastTickElapsedMs = SystemClock.elapsedRealtime()
        val playLogStartedAtMs = System.currentTimeMillis()
        val rootFolderName = unit.folderName.substringBefore('/').ifBlank { "未分类" }
        val scheduleId = activePlan?.scheduleId
        launchPlayLog {
            onTrackStarted(
                trackId = unit.trackId,
                folderId = unit.folderId,
                rootFolderName = rootFolderName,
                scheduleId = scheduleId,
                speed = effectiveSpeed,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                durationMs = unit.durationMs,
                nowMs = playLogStartedAtMs,
                restoredState = restoredPlayLogState,
                roleIdsJson = unit.roleIdsJson
            )
        }
        // 记录最近访问时间，供落盘网盘缓存 LRU 淘汰策略优先保留近期听过的曲目
        serviceScope.launch(Dispatchers.IO) {
            app.cacheLruEvictor.recordTrackAccessed(unit.trackId, unit.localPath)
        }

        updateForegroundNotification(
            if (autoPlay) "正在播放：${unit.title}" else "已恢复上次播放：${unit.title}"
        )
        // 冷启动恢复期（isRestoringSession == true）严禁落盘，防止 prepare 阶段 position==0 反写覆盖旧快照
        if (!isRestoringSession) {
            persistSessionSnapshot(force = true)
        }
        syncUiState()
    }

    private fun buildMediaItemForUnit(unit: CompiledPlayUnit, uri: Uri): MediaItem =
        MediaItem.Builder()
            .setUri(uri)
            .setMediaId(unit.trackId.toString())
            .setCustomCacheKey("xunting_track_${unit.trackId}")
            .setMediaMetadata(
                MediaMetadata.Builder()
                    .setTitle(unit.title)
                    .setAlbumTitle(unit.folderName)
                    .build()
            )
            .build()

    // ==================== Player 事件监听与软停止监测 ====================

    private val playerListener = object : Player.Listener {
        override fun onAudioSessionIdChanged(audioSessionId: Int) {
            audioEffects.bindAudioSession(audioSessionId)
        }

        override fun onIsPlayingChanged(isPlaying: Boolean) {
            if (isClearingQueue) {
                audioEffects.setPlayingState(false)
                stopSeqResumeHeartbeat()
                return
            }
            if (isPlaying && queueEndedStandby) {
                // 兜底：极少数系统媒体控制器绕过播放入口直接拉起播放时，退出待命并补开正常账本
                queueEndedStandby = false
                suppressPlayLogSnapshotPersist = false
                userManuallyPaused = false
                startPlayLogForStandbyUnit()
            } else if (!isPlaying && queueEndedStandby) {
                // 待命静默准备期间的暂停回调：不结算账本、不落盘旧快照
                audioEffects.setPlayingState(false)
                stopSeqResumeHeartbeat()
                syncUiState()
                return
            }
            audioEffects.setPlayingState(isPlaying)
            if (isPlaying) {
                wasPlayingBeforeRouteSwitch = true
                lastTickElapsedMs = SystemClock.elapsedRealtime()
                audioEffects.bindAudioSession(player.audioSessionId)
                startSeqResumeHeartbeat()
                onWakeupAudioActuallyPlaying()
            } else {
                stopSeqResumeHeartbeat()
                // 暂停/失去音频焦点/蓝牙断开：立即结算账本尾数（保留绑定，续播继续合并）并落盘现场快照
                val curPos = player.currentPosition.coerceAtLeast(0L)
                if (curPos > 0L) lastKnownPositionMs = curPos
                settlePlayLogAsync(
                    ended = false,
                    clearBinding = false,
                    positionMs = curPos,
                    durationMs = currentPlaybackDurationForSettle()
                )
                persistSessionSnapshot(force = true)
                // 暂停/焦点丢失/蓝牙断开：若仍绑定 SEQ_RESUME 或 BY_ROUNDS 会话，立即落库当前断点（带高水位保护）
                val binding = currentProgressTrackedBinding()
                if (binding != null) {
                    val idxSnapshot = currentIndex
                    val posSnapshot = player.currentPosition
                    val durSnapshot = player.duration
                    serviceScope.launch {
                        if (binding.playMode == PlaybackMode.SEQ_RESUME) {
                            persistSeqResumeProgress(
                                index = idxSnapshot,
                                positionMs = posSnapshot,
                                durationMs = durSnapshot,
                                reason = SeqResumeFlushReason.PAUSE
                            )
                        } else if (isSlidingByRounds(binding)) {
                            persistSlidingByRoundsProgress(
                                index = idxSnapshot,
                                positionMs = posSnapshot,
                                durationMs = durSnapshot,
                                completedUnit = false
                            )
                        }
                    }
                }
            }
            syncUiState()
        }

        override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
            if (isClearingQueue || queueEndedStandby) return
            val binding = currentProgressTrackedBinding()
            val mediaId = mediaItem?.mediaId
            // 去重键包含队列下标，避免窗口大小=1或新旧曲重复导致同 trackId 相邻单元漏写
            val transitionKey = if (mediaId != null) "$currentIndex:$mediaId" else null
            if (binding != null) {
                startSeqResumeHeartbeat()
                // 首次装载当前步骤首曲（lastSeqResumeMediaId == null）不写 0，防止冲掉回退起播断点；
                // 仅在真正切到不同队列单元时落库新曲开头
                if (lastSeqResumeMediaId == null) {
                    lastSeqResumeMediaId = transitionKey
                } else if (transitionKey == null || transitionKey != lastSeqResumeMediaId) {
                    lastSeqResumeMediaId = transitionKey
                    val idxSnapshot = currentIndex
                    if (binding.playMode == PlaybackMode.SEQ_RESUME) {
                        serviceScope.launch {
                            persistSeqResumeProgress(
                                index = idxSnapshot,
                                positionMs = 0L,
                                durationMs = 0L,
                                reason = SeqResumeFlushReason.TRANSITION
                            )
                        }
                    } else if (isSlidingByRounds(binding)) {
                        serviceScope.launch {
                            persistSlidingByRoundsProgress(
                                index = idxSnapshot,
                                positionMs = 0L,
                                durationMs = 0L,
                                completedUnit = false
                            )
                        }
                    }
                }
            } else {
                lastSeqResumeMediaId = transitionKey
                stopSeqResumeHeartbeat()
            }
        }

        override fun onPlaybackStateChanged(playbackState: Int) {
            if (isClearingQueue) return
            if (playbackState == Player.STATE_READY) {
                consecutiveErrorCount = 0
                activeUnitReachedReady = true
                activeStepReachedReady = true
                if (player.duration > 0L) {
                    activeStepActualDurationByIndex[currentIndex] = player.duration
                }
                streamReconnectGuard.onPlaybackReady()
                audioEffects.bindAudioSession(player.audioSessionId)
                onWakeupPlayerPrepared()
                if (player.isPlaying) {
                    onWakeupAudioActuallyPlaying()
                }
                // 若数据库中该曲目时长为 0，趁机回写精准时长
                val dur = player.duration
                val unit = queueUnits.getOrNull(currentIndex)
                if (unit != null && unit.durationMs <= 0L && dur > 0L) {
                    serviceScope.launch(Dispatchers.IO) {
                        app.database.trackDao().updateDuration(unit.trackId, dur)
                    }
                }
            } else if (playbackState == Player.STATE_ENDED) {
                onCurrentTrackEnded()
            }
            syncUiState()
        }

        override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
            if (isClearingQueue) return
            // 来电或永久音频焦点丢失：立刻取消淡入淡出并恢复软音量（不干扰系统 Ducking）
            if (!playWhenReady && reason == Player.PLAY_WHEN_READY_CHANGE_REASON_AUDIO_FOCUS_LOSS) {
                cancelFadeAndReset()
            }
        }

        override fun onPlaybackSuppressionReasonChanged(playbackSuppressionReason: Int) {
            if (isClearingQueue) return
            // 临时音频焦点丢失：立刻取消淡入淡出并恢复软音量（不干扰系统 Ducking）
            if (playbackSuppressionReason == Player.PLAYBACK_SUPPRESSION_REASON_TRANSIENT_AUDIO_FOCUS_LOSS) {
                cancelFadeAndReset()
            }
        }

        override fun onPlayerError(error: PlaybackException) {
            val unit = queueUnits.getOrNull(currentIndex)
            if (queueEndedStandby) {
                // 待命静默预载失败绝不自动跳歌/起播，保留第 1 首待命态，待用户点播时走重载起播分支
                Log.w(TAG, "待命静默预载失败，保留第 1 首待命态等待用户点播: ${unit?.title} (${error.errorCodeName})")
                return
            }
            Log.e(TAG, "播放失败: ${unit?.title} (${error.errorCodeName})", error)
            if (unit == null) return
            val httpCode = CloudAuthErrorClassifier.extractHttpStatusCode(error)
            val isOnlineUnit = unit.resolvedSource() == LibrarySource.NETDISK &&
                !com.xunting.domain.library.LocalLibraryPolicy.isCompleteLocalFile(
                    unit.localPath?.let { java.io.File(it) },
                    cachedRootDir
                )
            val fileError = isTrackFileError(error)
            val unitKey = "${unit.sourceStepId}#$currentIndex#${unit.trackId}"
            // 非文件损坏错误（如长暂停 TCP 断流、302 直链过期 403/401、网络抖动或内核瞬时异常）：
            // 自动重新解析最新 URI + 高水位断点 + prepare + play，单曲最多自动重连 2 次防死循环
            if (!fileError && player.playWhenReady) {
                val attempt = streamReconnectGuard.tryConsumeRetry(unitKey)
                if (attempt != null) {
                    // 在线直链单次 401/403 仅记录瞬时提示，绝不直接置位凭证失效告警
                    if (isOnlineUnit && CloudAuthErrorClassifier.isAuthHttpCode(httpCode)) {
                        app.cloudAuthAlertMonitor.recordTransientStreamAuthHint(unit.remotePath, httpCode!!)
                    }
                    val resumePosMs = if (!activeUnitReachedReady && activeUnitResolvedStartPosMs > 0L) {
                        // 首曲/切步首曲在进入 STATE_READY 前重试：必须沿用该次已解析的续播偏移，不因已消费标记丢失
                        activeUnitResolvedStartPosMs
                    } else {
                        val hwMs = resumeHighWaterTracker.currentHighWaterMs(highWaterKey(unit.sourceStepId, currentIndex))
                        val durMs = player.duration.takeIf { it > 0L } ?: unit.durationMs
                        PlaybackResumePolicy.computeSafeResumePositionMs(
                            currentPositionMs = player.currentPosition,
                            lastKnownPositionMs = lastKnownPositionMs,
                            highWaterPositionMs = hwMs,
                            durationMs = durMs,
                            playbackState = Player.STATE_IDLE
                        )
                    }
                    Log.w(
                        TAG,
                        "流/运行时异常，自动重解析 URI 续播第 $attempt/$MAX_STREAM_RECONNECT_RETRIES 次: ${unit.title} @ ${resumePosMs}ms (${error.errorCodeName})"
                    )
                    ensureForegroundAndAudioFocusForResume()
                    reloadCurrentUnitPreservingStats(resumePosMs, fadeIn = false)
                    return
                }
            }
            // 重连耗尽仍为在线资源 401/403：触发 5 分钟冷却核验
            if (isOnlineUnit && CloudAuthErrorClassifier.isAuthHttpCode(httpCode)) {
                app.cloudAuthAlertMonitor.onAuthFailureExhausted(unit.remotePath, "HTTP $httpCode")
            }
            handleTrackFailure(unit, error.errorCodeName, markCorrupted = fileError)
        }
    }

    /**
     * 退化态/断流重载恢复：保留出错前已累计的有效听时长，从高水位断点重新解析最新 URI 并 prepare + play
     */
    private fun reloadCurrentUnitPreservingStats(resumePosMs: Long, fadeIn: Boolean) {
        // 账本绑定保留在 PlayLogSessionRecorder 内存状态中，重载同一曲目且起播位置 > 1s 会自动续写同一条
        playUnitAt(currentIndex, resumePosMs.coerceAtLeast(0L), fadeIn = fadeIn, autoPlay = true)
    }

    private fun onCurrentTrackEnded() {
        if (stepFadeOutInProgress) {
            // 7 秒淡出中途当前曲目恰好自然播完，立刻取消旧淡出避免几秒后误暂停新曲目
            cancelFadeAndReset()
        }
        val finishedIdx = currentIndex
        val finishedUnit = queueUnits.getOrNull(finishedIdx)
        val finishedDurMs = currentPlaybackDurationForSettle()
        val finishedPosMs = runCatching { player.currentPosition }.getOrDefault(0L)
            .coerceAtLeast(0L)
            .let { if (it > 0L) it else finishedDurMs }
        // 自然播完：结算尾数、标记完播并清空 activePlayLogId，下次重听开启新一条
        settlePlayLogAsync(
            ended = true,
            clearBinding = true,
            positionMs = finishedPosMs,
            durationMs = finishedDurMs
        )
        clearAbLoop()

        // 滑窗 BY_ROUNDS：每自然播完一首立即推进遍数/窗口进度（满遍时已指向下一窗口第 1 首）
        if (finishedUnit != null) {
            val binding = activeSlotSteps[finishedUnit.sourceStepId]
            if (binding != null && isSlidingByRounds(binding)) {
                val nextStepId = queueUnits.getOrNull(finishedIdx + 1)?.sourceStepId
                if (activeSlotManual && (nextStepId != finishedUnit.sourceStepId || playLogRecorder.hasEffectiveLog())) {
                    manualEffectiveStepIds += finishedUnit.sourceStepId
                }
                if (!activeSlotManual || finishedUnit.sourceStepId in manualEffectiveStepIds) {
                    serviceScope.launch {
                        persistSlidingByRoundsProgress(
                            index = finishedIdx,
                            positionMs = finishedDurMs,
                            durationMs = finishedDurMs,
                            completedUnit = true
                        )
                    }
                }
            }
        }

        // 撞车挂起：本首自然播完，保存旧任务断点后无缝切入新时间槽
        val preemptSlotId = pendingPreemptSlotId
        if (preemptSlotId != null) {
            val preemptStepId = pendingPreemptStepId
            val preemptManual = pendingPreemptManual
            pendingPreemptSlotId = null
            pendingPreemptStepId = null
            pendingPreemptManual = false
            pendingPreemptJob?.cancel()
            pendingPreemptJob = null
            softStopWaitingTrackEnd = false
            val nextStart = currentIndex + 1
            serviceScope.launch {
                persistContinueDailySnapshot(startIndexOverride = nextStart)
                startSlotNowInternal(preemptSlotId, preemptStepId, preemptManual)
            }
            return
        }

        // 回写 SEQ_RESUME / 手动专辑播放的断点至下一曲
        if (finishedUnit != null && finishedUnit.advanceFolderResume) {
            advanceFolderResumePointAsync(finishedUnit.folderId, finishedUnit.trackId)
        }

        // 艾宾浩斯整步自然播完达标判定（自动/手动统一，口径 2-A：仅整步最后一首且已 READY 才豁免短音频）
        if (finishedUnit != null) {
            val ebbBinding = activeSlotSteps[finishedUnit.sourceStepId]
            val isLastUnitOfStep = queueUnits.getOrNull(finishedIdx + 1)?.sourceStepId != finishedUnit.sourceStepId
            if (ebbBinding != null &&
                ebbBinding.playMode == PlaybackMode.EBBINGHAUS &&
                ebbBinding.pendingEbbinghausAdvance != null &&
                ebbBinding.stepId !in committedEbbinghausAdvanceStepIds &&
                isLastUnitOfStep
            ) {
                val knownStepWallMs = resolveStepKnownWallDurationMs(
                    stepId = finishedUnit.sourceStepId,
                    finishedIdx = finishedIdx,
                    finishedDurMs = finishedDurMs
                )
                val shouldCommit = com.xunting.domain.schedule.EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(
                    stepPlayElapsedMs = activeStepPlayElapsedMs,
                    stepReachedReady = activeStepReachedReady,
                    knownStepWallDurationMs = knownStepWallMs,
                    isLastUnitOfStep = true,
                    finishedTrackId = finishedUnit.trackId,
                    compiledTrackIds = ebbBinding.pendingEbbinghausAdvance.compiledTrackIds
                )
                if (shouldCommit) {
                    if (activeSlotManual) manualEffectiveStepIds += finishedUnit.sourceStepId
                    commitPendingEbbinghausAdvanceIfNeeded(ebbBinding)
                }
            }
        }

        // 手动补听：步骤自然播完即有效，不依赖是否达到 30 秒统计门槛。
        // 放在软停止/定时停止分支之前，避免这些分支提前结束而漏结算。
        if (activeSlotManual && finishedUnit != null) {
            val nextStepId = queueUnits.getOrNull(currentIndex + 1)?.sourceStepId
            if (nextStepId != finishedUnit.sourceStepId &&
                activeSlotSteps[finishedUnit.sourceStepId]?.playMode != PlaybackMode.EBBINGHAUS
            ) {
                settleManualStepProgress(
                    stepId = finishedUnit.sourceStepId,
                    queueIndex = currentIndex,
                    positionMs = player.currentPosition.coerceAtLeast(0L),
                    durationMs = player.duration.coerceAtLeast(0L),
                    naturalEnd = true,
                    effectiveLog = false
                )
            }
        }

        // 定时停止：设置了「播完当前这首再停」，本首播完后不再连播
        if (sleepTimerStopAfterTrack) {
            sleepTimerStopAfterTrack = false
            saveContinueDailySnapshotIfNeeded(startIndexOverride = currentIndex + 1)
            finishQueueAndStop(clearContinueDaily = false)
            return
        }

        // 若当前步骤处于软停止等待本首播完的状态，先完成本步结算（确保 PER_TRIGGER 推进），再切下一步或结束计划
        if (softStopWaitingTrackEnd) {
            softStopWaitingTrackEnd = false
            val nextStepIdx = findNextStepStartIndex(currentIndex)
            if (activeSlotId != null) {
                persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)
            }
            if (nextStepIdx != null) {
                playUnitAt(nextStepIdx, consumeUnitStartPositionMs(nextStepIdx), fadeIn = false)
            } else {
                finishQueueAndStop(clearContinueDaily = false)
            }
            return
        }

        // 跟读停顿 gapAfterMs 支持
        val gapMs = finishedUnit?.gapAfterMs ?: 0L
        val nextIdx = currentIndex + 1
        // 时间槽会话：本步最后一首播完时落库进度（自然结束才推进 PER_TRIGGER）
        if (activeSlotId != null) {
            val nextStepId = queueUnits.getOrNull(nextIdx)?.sourceStepId
            if (nextStepId != finishedUnit?.sourceStepId) {
                persistActiveSlotProgress(naturalEnd = true, stepCompleted = true)
            }
        }
        if (nextIdx !in queueUnits.indices) {
            // 整列自然播完全部步骤/队列：所有结算与落库已完成，归位第 1 首静默待命
            finishQueueAndStop(clearContinueDaily = true, resetToStartStandby = true)
            return
        }

        val shouldWaitGap = gapPauseCoordinator.shouldWaitGapAfterTrack(
            gapMs = gapMs,
            currentStepId = finishedUnit?.sourceStepId,
            nextStepId = queueUnits.getOrNull(nextIdx)?.sourceStepId,
            nextIndex = nextIdx,
            queueSize = queueUnits.size
        )
        if (shouldWaitGap) {
            cancelGapPause(preserveNextForResume = false)
            val gapGen = gapPauseCoordinator.beginGap(nextIdx)
            PlaybackHub.updateState { it.copy(inGapPause = true) }
            var job: Job? = null
            job = serviceScope.launch {
                var completedNormally = false
                try {
                    delay(gapMs)
                    completedNormally = true
                } finally {
                    if (gapJob === job) {
                        gapJob = null
                    }
                    if (gapPauseCoordinator.finishGap(gapGen)) {
                        PlaybackHub.updateState { it.copy(inGapPause = false) }
                    }
                }
                if (completedNormally) {
                    playUnitAt(nextIdx, consumeUnitStartPositionMs(nextIdx), fadeIn = false)
                }
            }
            gapJob = job
        } else {
            playUnitAt(nextIdx, consumeUnitStartPositionMs(nextIdx), fadeIn = false)
        }
    }

    private fun netdiskStallGuardActive(): Boolean = true

    /**
     * 用户暂停/切歌/停止时立即打断正在进行/缓冲中的网盘直连请求：
     * - 仅在线流处于缓冲/未就绪态时执行 stop()，强制取消 Media3 底层 OkHttp 请求；
     * - 已 READY 暂停仍沿用原 pause 语义，避免误触发重新加载。
     */
    private fun interruptNetdiskBufferingIfNeeded() {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        if (unit.resolvedSource() != LibrarySource.NETDISK) return
        val buffering = player.playbackState == Player.STATE_BUFFERING ||
            (!player.isPlaying && player.playWhenReady &&
                player.playbackState != Player.STATE_READY &&
                player.playbackState != Player.STATE_ENDED)
        if (!buffering) return
        val pos = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        if (pos > 0L) lastKnownPositionMs = maxOf(lastKnownPositionMs, pos)
        runCatching { player.stop() }
        netdiskStallGuard.reset()
        streamReconnectGuard.reset()
    }

    /** 网盘在线流 15 秒无缓冲进展熔断：强停加载并跳过/结束，保证播放页退出加载态 */
    private fun abortNetdiskStreamOnStall(unit: CompiledPlayUnit) {
        Log.w(TAG, "网盘在线流连续无缓冲进展，触发 15 秒停滞熔断: ${unit.title}")
        netdiskStallGuard.reset()
        streamReconnectGuard.reset()
        runCatching { player.stop() }
        handleTrackFailure(unit, "网盘缓冲超时", markCorrupted = false)
    }

    /**
     * 跳过出错曲目（连续失败达到上限则熔断停止）。markCorrupted 为 true 时才把曲目标为「疑似损坏」，
     * 与文件无关的错误只跳过、不标记，避免曲目被后续课表永久剔除
     */
    private fun handleTrackFailure(unit: CompiledPlayUnit, reason: String, markCorrupted: Boolean = true) {
        // 异常跳过当前曲目视为切歌：结算并清空本遍绑定
        settlePlayLogAsync(ended = false, clearBinding = true)
        consecutiveErrorCount++
        if (markCorrupted) {
            serviceScope.launch(Dispatchers.IO) {
                app.database.trackDao().markCorrupted(unit.trackId, 1)
            }
        }
        if (consecutiveErrorCount >= MAX_CONSECUTIVE_ERRORS) {
            Log.e(TAG, "连续 $MAX_CONSECUTIVE_ERRORS 首音频解码失败，触发熔断停止！")
            pausePlayback(saveDailySnapshot = true)
            publishAlert("连续 3 首音频解码失败（$reason），已自动熔断停止播放")
            return
        }
        publishAlert(
            if (markCorrupted) "跳过异常音频「${unit.title}」($reason)"
            else "播放出错，已跳过「${unit.title}」($reason)"
        )
        val next = currentIndex + 1
        if (next in queueUnits.indices) {
            playUnitAt(next, consumeUnitStartPositionMs(next), fadeIn = false)
        } else {
            finishQueueAndStop()
        }
    }

    /**
     * 250ms 轮询：刷新进度条、执行 AB 复读跳转、累计有效听时长、检查软/硬停止倒计时
     */
    private fun startProgressMonitorLoop() {
        monitorJob?.cancel()
        monitorJob = serviceScope.launch {
            while (isActive) {
                delay(250L)
                if (isClearingQueue) continue
                val nowElapsed = SystemClock.elapsedRealtime()
                // 网盘在线流 15 秒无缓冲进展熔断：立即停止加载并报错释放播控页
                val streamUnit = queueUnits.getOrNull(currentIndex)?.takeIf {
                    it.resolvedSource() == LibrarySource.NETDISK && netdiskStallGuardActive()
                }
                if (streamUnit != null) {
                    val pos = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
                    val buffered = runCatching { player.bufferedPosition }.getOrDefault(pos).coerceAtLeast(0L)
                    val progress = maxOf(pos, buffered)
                    netdiskStallGuard.onProgressSample(
                        nowMs = nowElapsed,
                        progressPositionMs = progress,
                        isReady = player.playbackState == Player.STATE_READY
                    )
                    if (netdiskStallGuard.shouldAbort(
                            nowMs = nowElapsed,
                            isWaitingForBuffer = player.playbackState == Player.STATE_BUFFERING
                        )
                    ) {
                        abortNetdiskStreamOnStall(streamUnit)
                    }
                }
                if (player.isPlaying && currentIndex in queueUnits.indices) {
                    val nowElapsed = SystemClock.elapsedRealtime()
                    val delta = (nowElapsed - lastTickElapsedMs).coerceIn(0L, 1_000L)
                    lastTickElapsedMs = nowElapsed
                    activeStepPlayElapsedMs += delta
                    val curPos = player.currentPosition.coerceAtLeast(0L)
                    if (curPos > 0L) lastKnownPositionMs = curPos
                    // 艾宾浩斯达标提交（自动/手动统一）：累计真实出声播放 >= 35 秒且曲目归属本步，脱离 5 秒账本门槛
                    val curUnit = queueUnits.getOrNull(currentIndex)
                    val curBinding = curUnit?.let { activeSlotSteps[it.sourceStepId] }
                    val curPendingEbb = curBinding?.pendingEbbinghausAdvance
                    if (curUnit != null &&
                        curBinding != null &&
                        curBinding.playMode == PlaybackMode.EBBINGHAUS &&
                        curPendingEbb != null &&
                        curBinding.stepId !in committedEbbinghausAdvanceStepIds &&
                        com.xunting.domain.schedule.EbbinghausCommitPolicy.shouldCommitOnProgress(
                            stepPlayElapsedMs = activeStepPlayElapsedMs,
                            currentTrackId = curUnit.trackId,
                            compiledTrackIds = curPendingEbb.compiledTrackIds
                        )
                    ) {
                        if (activeSlotManual) manualEffectiveStepIds += curUnit.sourceStepId
                        commitPendingEbbinghausAdvanceIfNeeded(curBinding)
                    }
                    val tickWallMs = System.currentTimeMillis()
                    val tickDurationMs = currentPlaybackDurationForSettle()
                    launchPlayLog {
                        onPlayingDelta(
                            deltaMs = delta,
                            nowMs = tickWallMs,
                            positionMs = curPos,
                            durationMs = tickDurationMs
                        )
                    }

                    // AB 复读检查
                    if (abLoop.active && abLoop.bMs > abLoop.aMs && player.currentPosition >= abLoop.bMs) {
                        player.seekTo(abLoop.aMs)
                    }

                    // 定时计划步骤时长检查（手表真实流逝时间）
                    checkStepDurationStop(nowElapsed)

                    if (nowElapsed - lastSessionPersistElapsedMs >= SESSION_SAVE_INTERVAL_MS) {
                        lastSessionPersistElapsedMs = nowElapsed
                        persistSessionSnapshot()
                    }
                }
                syncUiState()
            }
        }
    }

    private fun checkStepDurationStop(nowElapsedMs: Long) {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        if (softStopWaitingTrackEnd || stepFadeOutInProgress) return

        val elapsedInStep = nowElapsedMs - activeStepStartElapsedMs

        // 1. BY_ROUNDS / BY_TOTAL_PLAYS 的可选安全时长上限（max_duration_min，先到先停，2 秒渐弱停止）
        if (unit.stopType == StopType.BY_ROUNDS || unit.stopType == StopType.BY_TOTAL_PLAYS) {
            val safeCapMin = unit.maxDurationMin ?: return
            if (safeCapMin <= 0) return
            val capMs = safeCapMin.toLong() * 60_000L
            if (elapsedInStep >= capMs) {
                Log.i(TAG, "安全时长上限触发 (max_duration_min=${safeCapMin}m)，执行 2 秒渐弱停止")
                triggerStepFadeOutAndAdvance()
            }
            return
        }

        // 2. BY_DURATION_SOFT / BY_DURATION_HARD 按手表真实流逝时间倒计时
        if (unit.stopValue <= 0) return
        if (unit.stopType != StopType.BY_DURATION_SOFT && unit.stopType != StopType.BY_DURATION_HARD) return

        val budgetMs = unit.stopValue.toLong() * 60_000L
        if (elapsedInStep < budgetMs) return

        if (unit.stopType == StopType.BY_DURATION_HARD) {
            // 硬停止：到点 2 秒渐弱停止并切下一步或结束
            triggerStepFadeOutAndAdvance()
        } else {
            // BY_DURATION_SOFT 软停止与防拖堂保护：
            // 到点时检查本首按倍速折算剩余时长 <= 阈值(默认10分钟)则播完本首，超过则 2 秒渐弱停止并保存断点
            val remainingWallMs = estimateCurrentTrackRemainingWallMs()
            val maxOvertimeMs = cachedSoftStopMaxOvertimeMin.toLong() * 60_000L
            if (remainingWallMs in 0L..maxOvertimeMs) {
                softStopWaitingTrackEnd = true
                Log.i(TAG, "软停止到点：本首剩余 ${remainingWallMs / 1000}s <= ${cachedSoftStopMaxOvertimeMin}m，等待本首播完")
            } else {
                Log.i(TAG, "软停止防拖堂触发：本首剩余 ${remainingWallMs / 1000}s 超过阈值，执行 2 秒渐弱停止")
                triggerStepFadeOutAndAdvance()
            }
        }
    }

    /** 步骤到点渐弱停止并切换下一步（带防重入锁，杜绝 250ms 轮询重复拉起淡出） */
    private fun triggerStepFadeOutAndAdvance() {
        if (stepFadeOutInProgress) return
        stepFadeOutInProgress = true
        var pendingNextStepIdx: Int? = null
        audioFadeController.startFadeOutAndPause(
            onPause = {
                val nextStepIdx = findNextStepStartIndex(currentIndex)
                pendingNextStepIdx = nextStepIdx
                persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)
                saveCurrentFolderResumeAsync()
                settlePlayLogAsync(ended = false, clearBinding = false)
                if (player.isPlaying) {
                    lastKnownPositionMs = player.currentPosition.coerceAtLeast(lastKnownPositionMs)
                    player.pause()
                }
                audioEffects.setPlayingState(false)
                if (StepFadeOutPolicy.shouldReleaseWakeLockOnPause(hasNextStep = nextStepIdx != null)) {
                    releasePlaybackWakeLock()
                }
                if (nextStepIdx == null) {
                    userManuallyPaused = true
                    wasPlayingBeforeRouteSwitch = false
                    clearTempPauseAndCompensateStepClock(compensateStepClock = false)
                    stopSeqResumeHeartbeat()
                    persistSessionSnapshot(force = true)
                    refreshDaemonNotification()
                }
                syncUiState()
            },
            onCompleted = {
                stepFadeOutInProgress = false
                val nextStepIdx = pendingNextStepIdx
                if (nextStepIdx != null) {
                    playUnitAt(nextStepIdx, consumeUnitStartPositionMs(nextStepIdx), fadeIn = true)
                }
            }
        )
    }

    private fun estimateCurrentTrackRemainingWallMs(): Long {
        val dur = player.duration.takeIf { it > 0L }
            ?: queueUnits.getOrNull(currentIndex)?.durationMs
            ?: 0L
        if (dur <= 0L) return 0L
        val remainAudio = (dur - player.currentPosition).coerceAtLeast(0L)
        val speed = player.playbackParameters.speed.coerceIn(0.5f, 2.0f)
        return (remainAudio / speed).toLong()
    }

    private fun findNextStepStartIndex(fromIndex: Int): Int? {
        val curStepId = queueUnits.getOrNull(fromIndex)?.sourceStepId ?: return null
        for (i in (fromIndex + 1) until queueUnits.size) {
            if (queueUnits[i].sourceStepId != curStepId) return i
        }
        return null
    }

    /** 当前是否处于曲间静音停顿倒计时 */
    private fun isInGapPause(): Boolean =
        gapJob?.isActive == true || gapPauseCoordinator.isInGapPause

    /** 统一取消曲间停顿任务并可靠复位 PlaybackHub.inGapPause（供暂停/切歌/停播/抢占/清队列复用） */
    private fun cancelGapPause(preserveNextForResume: Boolean = false): Boolean {
        gapJob?.cancel()
        gapJob = null
        val wasInGap = gapPauseCoordinator.cancelGap(preserveNextForResume)
        PlaybackHub.updateState { if (it.inGapPause) it.copy(inGapPause = false) else it }
        return wasInGap
    }

    /** 统一取消淡入淡出协程并立即将软音量复位为 1.0f（用于瞬停、切歌、打断、抢占、清空队列与销毁） */
    private fun cancelFadeAndReset() {
        stepFadeOutInProgress = false
        sleepTimerFadingOut = false
        if (::audioFadeController.isInitialized) {
            audioFadeController.cancelAndReset()
        } else {
            currentFadeMultiplier = 1.0f
            if (::player.isInitialized && ::audioEffects.isInitialized) {
                applyEffectivePlayerVolume()
            }
        }
    }

    private fun finishQueueAndStop(clearContinueDaily: Boolean = true, resetToStartStandby: Boolean = false) {
        userManuallyPaused = true
        netdiskStallGuard.reset()
        wasPlayingBeforeRouteSwitch = false
        seamlessResumeJob?.cancel()
        seamlessResumeJob = null
        val finalPositionMs = currentPlaybackPositionForSettle()
        val finalDurationMs = currentPlaybackDurationForSettle()
        // 1. 取消临停/fade/gap/pendingPreempt
        clearTempPauseAndCompensateStepClock(compensateStepClock = false)
        cancelFadeAndReset()
        cancelGapPause(preserveNextForResume = false)
        clearPendingPreempt()
        // 2. 按需清理当日接力
        if (clearContinueDaily) clearContinueDailySnapshots()
        // 3. 清空时间槽会话，彻底阻断对已推进滑窗/SEQ_RESUME 进度的任何回写
        clearSlotSession()
        // 4. 队列结束：账本收尾并清空绑定，同时禁止状态回调在清理后反写旧快照
        suppressPlayLogSnapshotPersist = true
        settlePlayLogAsync(
            ended = false,
            clearBinding = true,
            positionMs = finalPositionMs,
            durationMs = finalDurationMs
        )
        // 5. 清空计划与步骤现场状态
        activePlan = null
        softStopWaitingTrackEnd = false
        activeStepId = -1L
        activeStepStartElapsedMs = 0L
        clearPersistedSessionSnapshot()
        // 6. 释放 WakeLock 并关闭锁屏页与辅助通知
        audioEffects.setPlayingState(false)
        releasePlaybackWakeLock()
        clearWakeupTraceAndReleaseRelay("queue_finished")
        lockScreenDismissedInCurrentLock = false
        dismissLockScreenPlayerAndCancelNotification()
        val enterStandby = QueueEndStandbyPolicy.shouldEnterQueueEndStandby(
            isNaturalQueueEnd = resetToStartStandby,
            hasNextStep = false,
            isTimedOrSleepStop = !clearContinueDaily,
            queueSize = queueUnits.size
        )
        if (enterStandby) {
            // 7a. 整列自然播完：归位第 1 首静默 prepare 为暂停待命态（绝不自动重播/记账/落快照/要焦点/持 WakeLock）
            queueEndedStandby = true
            currentIndex = 0
            lastKnownPositionMs = 0L
            consecutiveErrorCount = 0
            prepareQueueStartStandby()
        } else {
            // 7b. 睡眠/限时/异常/手动清理：保持原逻辑彻底停止
            queueEndedStandby = false
            player.stop()
            updateForegroundNotification("熏听播放已完成")
            syncUiState()
        }
        // 播放结束后台空闲时按缓存上限做一次轻量 LRU 检查
        serviceScope.launch(Dispatchers.IO) {
            runCatching { app.cacheLruEvictor.evictIfNeeded() }
        }
    }

    /** 待命静默预载解析结果：URI 与在线流认证头 */
    private data class StandbyResolvedSource(
        val uri: Uri,
        val headers: Map<String, String>?
    )

    /**
     * 整列自然播完后的静默归位准备：只将第 1 首装回播放器并 prepare 为暂停待命态。
     * 严格零副作用：不 play、不计账本、不写会话快照、不请求音频焦点、不获取 WakeLock、不启心跳/写断点。
     */
    private fun prepareQueueStartStandby() {
        val unit = queueUnits.getOrNull(0) ?: return
        val localPath = unit.localPath
        val rootDir = cachedRootDir
        val localComplete = com.xunting.domain.library.LocalLibraryPolicy.isCompleteLocalFile(
            localPath?.takeIf { it.isNotBlank() }?.let { java.io.File(it) },
            rootDir
        )
        if (localComplete) {
            installQueueStartStandbyMediaItem(unit, Uri.fromFile(java.io.File(localPath!!)))
            return
        }
        if (unit.resolvedSource() == LibrarySource.LOCAL) {
            // LOCAL 来源缺本地文件时绝不回源网盘
            return
        }
        // 仅 NETDISK 在线流：后台解析最新 URI 与认证头，完成后再次校验仍处于待命态才装入
        serviceScope.launch {
            val resolved = withContext(Dispatchers.IO) {
                runCatching {
                    val dbTrack = app.database.trackDao().getById(unit.trackId)
                    val diskPath = dbTrack?.localPath?.takeIf {
                        com.xunting.domain.library.LocalLibraryPolicy.isCompleteLocalFile(java.io.File(it), rootDir)
                    }
                    if (!diskPath.isNullOrBlank()) {
                        StandbyResolvedSource(Uri.fromFile(File(diskPath)), null)
                    } else {
                        val remotePath = unit.remotePath?.takeIf { it.isNotBlank() }
                        if (remotePath == null) {
                            null
                        } else {
                            app.openListProcessManager.ensureStarted()
                            val folder = app.database.folderDao().getById(unit.folderId)
                            val source = folder?.sourceId?.let { app.database.cloudSourceDao().getById(it) }
                                ?: app.webDavClient.getDefaultSource()
                            if (source == null) {
                                null
                            } else {
                                val streamUrl = WebDavXmlParser.buildRequestUrl(source.baseUrl, remotePath)
                                val auth = app.webDavClient.buildAuthHeader(source)
                                StandbyResolvedSource(
                                    uri = Uri.parse(streamUrl),
                                    headers = if (auth != null) mapOf("Authorization" to auth) else emptyMap()
                                )
                            }
                        }
                    }
                }.getOrNull()
            } ?: return@launch
            if (!queueEndedStandby || player.isPlaying || currentIndex != 0) return@launch
            resolved.headers?.let { okHttpDataSourceFactory.setDefaultRequestProperties(it) }
            installQueueStartStandbyMediaItem(unit, resolved.uri)
        }
    }

    private fun installQueueStartStandbyMediaItem(unit: CompiledPlayUnit, uri: Uri) {
        val effectiveSpeed = (manualSpeedOverride ?: unit.speed).coerceIn(0.5f, 2.0f)
        val mediaItem = buildMediaItemForUnit(unit, uri)
        // 先关闭 playWhenReady 再换源，避免 ENDED 态残留 playWhenReady=true 导致自动重播
        player.playWhenReady = false
        player.setMediaItems(listOf(mediaItem), 0, 0L)
        player.playWhenReady = false
        player.playbackParameters = PlaybackParameters(effectiveSpeed, 1.0f)
        player.prepare()
        // 立刻刷新首页/通知/小组件/远端，让 App 与 Web 端看到 1 / N、00:00 暂停待命态
        syncUiState()
        refreshDaemonNotification()
        PlaybackAppWidgetProvider.requestUpdate(this)
        app.notifyRemoteChannels(pushSchedules = false)
    }

    /** 待命态被外部强制起播或用户点播时，为当前曲目补开一条正常账本记录 */
    private fun startPlayLogForStandbyUnit(startPositionMs: Long = 0L) {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        val effectiveSpeed = (manualSpeedOverride ?: unit.speed).coerceIn(0.5f, 2.0f)
        val rootFolderName = unit.folderName.substringBefore('/').ifBlank { "未分类" }
        val scheduleId = activePlan?.scheduleId
        val nowWallMs = System.currentTimeMillis()
        val safeStartPos = startPositionMs.coerceAtLeast(0L)
        launchPlayLog {
            onTrackStarted(
                trackId = unit.trackId,
                folderId = unit.folderId,
                rootFolderName = rootFolderName,
                scheduleId = scheduleId,
                speed = effectiveSpeed,
                startPositionMs = safeStartPos,
                durationMs = unit.durationMs,
                nowMs = nowWallMs,
                restoredState = null,
                roleIdsJson = unit.roleIdsJson
            )
        }
    }

    // ==================== 统计入账、断点与当日接力快照 ====================

    /** 当日接力快照已由统一滑窗游标（SlidingRoundsRuntime v2）取代，停用新写入（旧表保留零迁移） */
    private fun saveContinueDailySnapshotIfNeeded(startIndexOverride: Int? = null) = Unit

    /** 当日接力快照已停用新写入（旧表保留零迁移） */
    private suspend fun persistContinueDailySnapshot(startIndexOverride: Int? = null) = Unit

    private fun clearContinueDailySnapshots() {
        if (activeSlotId == null) return
        val planIds = activeSlotSteps.values.map { it.planId }.distinct()
        if (planIds.isEmpty()) return
        serviceScope.launch(Dispatchers.IO) {
            val store = ContinueDailyStore(app.database)
            planIds.forEach { store.clear(it) }
        }
    }

    private fun clearPendingPreempt() {
        pendingPreemptSlotId = null
        pendingPreemptStepId = null
        pendingPreemptManual = false
        pendingPreemptJob?.cancel()
        pendingPreemptJob = null
    }

    private fun launchPlayLog(block: suspend PlayLogSessionRecorder.() -> Unit) {
        serviceScope.launch(playLogDispatcher) {
            runCatching { playLogRecorder.block() }
                .onFailure { Log.w(TAG, "账本记账失败", it) }
        }
    }

    private fun currentPlaybackPositionForSettle(): Long {
        val pos = runCatching { player.currentPosition }.getOrDefault(0L).coerceAtLeast(0L)
        return if (pos > 0L) pos else lastKnownPositionMs.coerceAtLeast(0L)
    }

    private fun currentPlaybackDurationForSettle(): Long {
        val unitDuration = queueUnits.getOrNull(currentIndex)?.durationMs ?: 0L
        return runCatching { player.duration }.getOrDefault(0L).takeIf { it > 0L } ?: unitDuration
    }

    /**
     * 结算当前账本尾数并落盘：
     * - clearBinding=false：暂停/失焦/蓝牙断开/服务销毁，保留 activePlayLogId 供续播合并；
     * - clearBinding=true：切歌/自然播完，清空 activePlayLogId 与快照绑定。
     */
    private fun settlePlayLogAsync(
        ended: Boolean,
        clearBinding: Boolean,
        positionMs: Long = currentPlaybackPositionForSettle(),
        durationMs: Long = currentPlaybackDurationForSettle()
    ) {
        if (activeSlotManual) {
            val curUnit = queueUnits.getOrNull(currentIndex)
            val stepId = curUnit?.sourceStepId
            val curBinding = stepId?.let { activeSlotSteps[it] }
            if (stepId != null &&
                curBinding?.playMode != PlaybackMode.EBBINGHAUS &&
                playLogRecorder.hasEffectiveLog()
            ) {
                settleManualStepProgress(
                    stepId = stepId,
                    queueIndex = currentIndex,
                    positionMs = positionMs,
                    durationMs = durationMs,
                    naturalEnd = ended,
                    effectiveLog = true
                )
            }
        }
        launchPlayLog {
            settle(
                ended = ended,
                positionMs = positionMs,
                durationMs = durationMs,
                nowMs = System.currentTimeMillis(),
                clearBinding = clearBinding
            )
        }
    }

    /** 明确从 00:00 重头新开一遍时，为当前曲目开启新的账本记录 */
    private fun startNewPlayLogPassForCurrentTrack() {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        val speed = runCatching { player.playbackParameters.speed }
            .getOrDefault(unit.speed)
            .coerceIn(0.5f, 2.0f)
        val rootFolderName = unit.folderName.substringBefore('/').ifBlank { "未分类" }
        val scheduleId = activePlan?.scheduleId
        val nowWallMs = System.currentTimeMillis()
        launchPlayLog {
            onTrackStarted(
                trackId = unit.trackId,
                folderId = unit.folderId,
                rootFolderName = rootFolderName,
                scheduleId = scheduleId,
                speed = speed,
                startPositionMs = 0L,
                durationMs = unit.durationMs,
                nowMs = nowWallMs,
                restoredState = null,
                roleIdsJson = unit.roleIdsJson
            )
        }
    }

    private fun saveCurrentFolderResumeAsync() {
        val unit = queueUnits.getOrNull(currentIndex) ?: return
        if (!unit.advanceFolderResume) return
        val pos = currentPlaybackPositionForSettle()
        serviceScope.launch(Dispatchers.IO) {
            val tracks = app.database.trackDao().getByFolderAndSource(unit.folderId, unit.resolvedSource())
            val idx = tracks.indexOfFirst { it.id == unit.trackId }
            if (idx >= 0) {
                app.database.folderDao().updateResumePoint(unit.folderId, idx, pos)
                if (idx > 0 || pos > 0L) {
                    app.autoBackupManager.requestAutoBackup("folder_resume")
                }
            }
        }
    }

    private fun advanceFolderResumePointAsync(folderId: Long, finishedTrackId: Long) {
        serviceScope.launch(Dispatchers.IO) {
            val finishedUnit = queueUnits.getOrNull(currentIndex)
            val source = finishedUnit?.resolvedSource() ?: LibrarySource.LOCAL
            val tracks = app.database.trackDao().getByFolderAndSource(folderId, source)
            if (tracks.isEmpty()) return@launch
            val finishedIdx = tracks.indexOfFirst { it.id == finishedTrackId }
            if (finishedIdx >= 0) {
                val nextIdx = (finishedIdx + 1) % tracks.size
                app.database.folderDao().updateResumePoint(folderId, nextIdx, 0L)
            }
        }
    }

    // ==================== 辅助方法 ====================

    private fun observeSettingsAndAudioOutput() {
        serviceScope.launch {
            app.preferences.settingsFlow.collectLatest { settings ->
                cachedRootDir = java.io.File(settings.rootDirPath)
                cachedSoftStopMaxOvertimeMin = settings.softStopMaxOvertimeMin
                audioFadeEnabled = settings.audioFadeEnabled
                lockScreenPlayerEnabled = settings.lockScreenPlayerEnabled
                btSpeakerContinueOnDisconnect = settings.btSpeakerContinueOnDisconnect
                btDeviceCategoryOverrides = settings.btDeviceCategoryOverrides
                homeBtAutoConnectEnabled = settings.homeBtAutoConnectEnabled
                homeBtSpeakerMac = BluetoothPlaybackPolicy.normalizeMac(settings.homeBtSpeakerMac)
                homeBtSpeakerName = settings.homeBtSpeakerName
                if (!homeBtAutoConnectEnabled || homeBtSpeakerMac.isBlank()) {
                    cancelHomeSpeakerAutoConnect()
                }
                // 用户修改某蓝牙 MAC 手动分类覆盖时，立即重新判定并上报当前声音输出通道
                refreshReportedAudioOutputChannel()
                if (settings.lockScreenPlayerEnabled) {
                    registerScreenEventReceiver()
                } else {
                    unregisterScreenEventReceiver()
                    lockScreenDismissedInCurrentLock = false
                    dismissLockScreenPlayerAndCancelNotification()
                }
                audioEffects.updateSettings(
                    headsetMaxVolPercent = settings.headsetMaxVolPercent,
                    loudnessNormEnabled = settings.loudnessNormEnabled,
                    btSpeakerKeepAliveEnabled = settings.btSpeakerKeepAliveEnabled,
                    speakerBoostLevel = settings.speakerBoostLevel,
                    btDeviceCategoryOverrides = settings.btDeviceCategoryOverrides
                )
                syncUiState()
                // 自定义模式改名等设置变更时，同步刷新通知栏与桌面小组件的模式展示名
                refreshDaemonNotification()
                PlaybackAppWidgetProvider.requestUpdate(this@XuntingPlaybackService)
            }
        }
        serviceScope.launch {
            audioEffects.outputState.collectLatest { out ->
                applyEffectivePlayerVolume()
                syncUiState()
                val changed = lastReportedVolumePct != out.currentVolumePercent ||
                    lastReportedOutputType != out.outputType
                if (changed) {
                    val isFirst = lastReportedOutputType == null
                    lastReportedVolumePct = out.currentVolumePercent
                    lastReportedOutputType = out.outputType
                    if (!isFirst) {
                        app.notifyRemoteChannels(pushSchedules = false)
                    }
                }
            }
        }
        // 监听下一场计划、OpenList 与 MQTT 状态变化，实时刷新常驻通知栏与桌面小组件
        serviceScope.launch {
            app.slotScheduler.nextTrigger.collectLatest {
                refreshDaemonNotification()
                PlaybackAppWidgetProvider.requestUpdate(this@XuntingPlaybackService)
            }
        }
        serviceScope.launch {
            app.openListProcessManager.state.collectLatest { refreshDaemonNotification() }
        }
        serviceScope.launch {
            app.mqttBridge.state.collectLatest { refreshDaemonNotification() }
        }
        // 只读订阅既有网络环境检测器：非居家 Wi-Fi 进入居家 Wi-Fi 的边沿触发自动连接指定音箱
        serviceScope.launch {
            app.deviceEnvironmentDetector.snapshot
                .map { it.env }
                .distinctUntilChanged()
                .collectLatest { env ->
                    val previous = previousDeviceEnv
                    previousDeviceEnv = env
                    if (env == DeviceEnv.HOME_WIFI && previous != null && previous != DeviceEnv.HOME_WIFI) {
                        if (homeBtAutoConnectEnabled && homeBtSpeakerMac.isNotBlank()) {
                            scheduleHomeSpeakerAutoConnect()
                        }
                    } else if (env != DeviceEnv.HOME_WIFI) {
                        cancelHomeSpeakerAutoConnect()
                    }
                }
        }
    }

    private fun syncUiState() {
        val unit = queueUnits.getOrNull(currentIndex)
        val activeTrack = unit?.let {
            val durMs = if (queueEndedStandby) {
                it.durationMs
            } else {
                player.duration.takeIf { d -> d > 0L } ?: it.durationMs
            }
            val displayPosMs = if (queueEndedStandby) {
                0L
            } else {
                PlaybackSessionSnapshotPolicy.resolveDisplayPositionMs(
                    playbackState = player.playbackState,
                    playerPositionMs = player.currentPosition,
                    lastKnownPositionMs = lastKnownPositionMs,
                    durationMs = durMs
                )
            }
            ActiveTrackUi(
                id = it.trackId,
                folderId = it.folderId,
                title = it.title,
                folderPath = it.folderName,
                positionMs = displayPosMs,
                durationMs = durMs
            )
        }
        val tp = tempPauseController.currentState()
        val tempResumeAt = if (tp.active && tp.resumeAtWallMs > 0L) tp.resumeAtWallMs else null
        val tempMinutes = if (tp.active) tp.durationMinutes else 0
        val hasLoaded = hasLoadedTrackSession()
        val hasActiveSession = LockScreenTriggerPolicy.hasActiveSession(
            isPlaying = player.isPlaying,
            tempPauseResumeAtMs = tempResumeAt,
            hasLoadedTrack = hasLoaded
        )
        PlaybackHub.publishState(
            PlaybackHub.state.value.copy(
                playing = player.isPlaying,
                activeTrack = activeTrack,
                speed = player.playbackParameters.speed,
                hasManualSpeedOverride = manualSpeedOverride != null,
                abLoop = abLoop,
                audioOutput = audioEffects.outputState.value,
                activeScheduleName = activePlan?.scheduleName,
                queueIndex = currentIndex.coerceAtLeast(0),
                queueTotal = queueUnits.size,
                queue = currentQueueUi(),
                sleepTimerEndAtMs = sleepTimerEndAtMs,
                sleepTimerStopAfterTrack = sleepTimerStopAfterTrack,
                tempPauseResumeAtMs = tempResumeAt,
                tempPauseMinutes = tempMinutes,
                softStopPendingFinish = softStopWaitingTrackEnd,
                inGapPause = gapPauseCoordinator.isInGapPause,
                hasActiveSession = hasActiveSession,
                isRestoringSession = isRestoringSession,
                stateSynced = true
            )
        )
        // 事件驱动刷新：仅当播放状态、曲目、计划名或临时暂停状态发生变化时刷新通知与小组件，避免每秒轮询耗电
        val surfaceKey = "${player.isPlaying}|${activeTrack?.id}|${activeTrack?.title}|${activePlan?.scheduleName}|$tempResumeAt|$tempMinutes|$hasActiveSession"
        if (surfaceKey != lastExternalSurfaceKey) {
            lastExternalSurfaceKey = surfaceKey
            refreshDaemonNotification()
            PlaybackAppWidgetProvider.requestUpdate(this)
        }
        syncLockScreenWithPlaybackState(
            isPlaying = player.isPlaying,
            tempResumeAtMs = tempResumeAt,
            hasLoadedTrack = hasLoaded
        )
        // 临时暂停清除后的远端状态同步：确保 UI/通知/小组件已先刷新，且只发送一次
        if (tempPauseClearedNeedsRemoteNotify) {
            tempPauseClearedNeedsRemoteNotify = false
            app.notifyRemoteChannels(pushSchedules = false)
        }
    }

    /** 队列对象未变时直接复用上次的播放列表映射结果 */
    private fun currentQueueUi(): List<QueueItemUi> {
        if (queueUiSource !== queueUnits) {
            queueUiSource = queueUnits
            queueUiCache = queueUnits.map { unit ->
                QueueItemUi(
                    trackId = unit.trackId,
                    title = unit.title,
                    speed = unit.speed,
                    stepOrder = unit.stepOrder,
                    durationMs = unit.durationMs
                )
            }
        }
        return queueUiCache
    }

    private fun publishAlert(message: String) {
        PlaybackHub.updateState { it.copy(lastAlertMessage = message) }
    }

    private fun acquirePlaybackWakeLock() {
        val wl = wakeLock ?: return
        if (!wl.isHeld) {
            // 单次最长 3 小时保护，防止异常永久持锁
            wl.acquire(3 * 60 * 60 * 1000L)
        }
    }

    private fun releasePlaybackWakeLock() {
        val wl = wakeLock ?: return
        if (wl.isHeld) {
            runCatching { wl.release() }
        }
    }

    /** 唤醒诊断打点 #3（SERVICE_STARTED）：登记本场次 traceId 准备串联 #4/#5 */
    private fun beginWakeupTrace(traceId: String, targetAtMs: Long, detail: String) {
        activeWakeupTraceId = traceId
        activeWakeupTargetAtMs = targetAtMs
        wakeupPreparedLogged = false
        wakeupPlayingLogged = false
        WakeupDiagnosticsLogger.record(
            context = this,
            traceId = traceId,
            stage = WakeupStage.SERVICE_STARTED,
            targetAtMs = targetAtMs,
            detail = detail
        )
    }

    /** 唤醒诊断打点 #4（PLAYER_PREPARED）：ExoPlayer 进入 STATE_READY */
    private fun onWakeupPlayerPrepared() {
        val traceId = activeWakeupTraceId ?: return
        if (wakeupPreparedLogged) return
        wakeupPreparedLogged = true
        val unit = queueUnits.getOrNull(currentIndex)
        WakeupDiagnosticsLogger.record(
            context = this,
            traceId = traceId,
            stage = WakeupStage.PLAYER_PREPARED,
            targetAtMs = activeWakeupTargetAtMs,
            detail = "track=${DiagnosticsSanitizer.anonymizeTrackTitle(unit?.trackId, unit?.title)}"
        )
    }

    /** 唤醒诊断打点 #5（AUDIO_PLAYING）：真正出声，安全释放唤醒接力锁 */
    private fun onWakeupAudioActuallyPlaying() {
        val traceId = activeWakeupTraceId ?: return
        if (wakeupPlayingLogged) return
        if (!wakeupPreparedLogged && player.playbackState == Player.STATE_READY) {
            onWakeupPlayerPrepared()
        }
        wakeupPlayingLogged = true
        val unit = queueUnits.getOrNull(currentIndex)
        WakeupDiagnosticsLogger.record(
            context = this,
            traceId = traceId,
            stage = WakeupStage.AUDIO_PLAYING,
            targetAtMs = activeWakeupTargetAtMs,
            detail = "track=${DiagnosticsSanitizer.anonymizeTrackTitle(unit?.trackId, unit?.title)}"
        )
        activeWakeupTraceId = null
        activeWakeupTargetAtMs = 0L
        WakeupWakeLockRelay.release("audio_playing")
    }

    private fun clearWakeupTraceAndReleaseRelay(reason: String) {
        activeWakeupTraceId = null
        activeWakeupTargetAtMs = 0L
        wakeupPreparedLogged = false
        wakeupPlayingLogged = false
        WakeupWakeLockRelay.release(reason)
    }

    private fun ensureNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // 现有常驻媒体通知渠道保持 IMPORTANCE_LOW 不变
            val channel = NotificationChannel(
                CHANNEL_ID,
                getString(R.string.notification_channel_playback),
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = getString(R.string.notification_channel_playback_desc)
                setShowBadge(false)
            }
            nm.createNotificationChannel(channel)

            // 清理旧版无声被系统降级的渠道，重建独立静默高优渠道：
            // 绑定 20ms 全 0 纯静音 WAV 作为提示音 URI，防止 Android 12 / ColorOS 因 sound==null && vibration==false
            // 将 IMPORTANCE_HIGH 强降为 importance=3 导致 FullScreenIntent 被拦截；人耳实际 0 声音、0 震动、0 亮灯
            runCatching { nm.deleteNotificationChannel(LEGACY_LOCKSCREEN_CHANNEL_ID) }
            runCatching { nm.deleteNotificationChannel(LEGACY_LOCKSCREEN_CHANNEL_ID_V2) }
            val silentSoundUri = Uri.parse("android.resource://$packageName/${R.raw.xunting_silent}")
            val silentSoundAttrs = AndroidAudioAttributes.Builder()
                .setUsage(AndroidAudioAttributes.USAGE_NOTIFICATION)
                .setContentType(AndroidAudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()
            val lockScreenChannel = NotificationChannel(
                LOCKSCREEN_CHANNEL_ID,
                getString(R.string.notification_channel_lockscreen),
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = getString(R.string.notification_channel_lockscreen_desc)
                setSound(silentSoundUri, silentSoundAttrs)
                enableVibration(false)
                enableLights(false)
                setShowBadge(false)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
            }
            nm.createNotificationChannel(lockScreenChannel)
        }
    }

    private fun buildDaemonNotification(): Notification {
        val pb = PlaybackHub.state.value
        val activeTrack = pb.activeTrack
        val nextSlot = app.slotScheduler.nextTrigger.value
        val customModeName = app.scheduleSnapshotRepository.snapshotFlow.value.customModeName
        val nextStr = if (nextSlot != null) {
            val hhmm = nextSlot.triggerAt.format(notifTimeFormatter)
            val modeText = com.xunting.domain.schedule.ScheduleModeResolver.displayName(
                nextSlot.slot.mode,
                customModeName
            )
            "下一场 $hhmm ${nextSlot.slot.label.ifBlank { "时间槽 ${nextSlot.slot.startTime}" }} · $modeText"
        } else {
            "暂无待播课表"
        }

        val title = activeTrack?.title?.takeIf { it.isNotBlank() } ?: "${AppBrandConfig.APP_DISPLAY_NAME} · 待机守护中"

        val tempResumeAtMs = pb.tempPauseResumeAtMs
        val subtitle = when {
            tempResumeAtMs != null && tempResumeAtMs > 0L -> {
                val resumeStr = Instant.ofEpochMilli(tempResumeAtMs)
                    .atZone(ZoneId.systemDefault())
                    .format(notifTimeFormatter)
                val planSuffix = pb.activeScheduleName?.takeIf { it.isNotBlank() }?.let { " · $it" }.orEmpty()
                "临时暂停 · $resumeStr 恢复$planSuffix"
            }
            !pb.activeScheduleName.isNullOrBlank() -> pb.activeScheduleName
            activeTrack != null && pb.playing -> "正在播放 · ${"%.2fx".format(pb.speed)}"
            activeTrack != null -> "已暂停 · $nextStr"
            else -> nextStr
        }

        return buildMediaNotification(title, subtitle, pb.playing)
    }

    private fun refreshDaemonNotification() {
        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(NOTIFICATION_ID, buildDaemonNotification())
        }
    }

    private fun buildControlBroadcastPendingIntent(
        action: String,
        requestCode: Int,
        allowToggleOff: Boolean = false
    ): PendingIntent {
        val intent = Intent(this, PlaybackControlReceiver::class.java).apply {
            this.action = action
            if (allowToggleOff) {
                putExtra(PlaybackControlReceiver.EXTRA_ALLOW_TOGGLE_OFF, true)
            }
        }
        return PendingIntent.getBroadcast(
            this,
            requestCode,
            intent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
    }

    private fun registerScreenEventReceiver() {
        if (screenReceiverRegistered) return
        val filter = IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
            addAction(Intent.ACTION_USER_PRESENT)
        }
        runCatching {
            // 系统广播（SCREEN_OFF/SCREEN_ON/USER_PRESENT）：Android 13+ 用 RECEIVER_EXPORTED，
            // Android 12 及以下直接用无权限参数的 registerReceiver，避免挂上 DYNAMIC_RECEIVER_NOT_EXPORTED_PERMISSION
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(this, screenEventReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(screenEventReceiver, filter)
            }
            screenReceiverRegistered = true
        }.onFailure {
            Log.w(TAG, "注册锁屏屏幕广播失败", it)
        }
    }

    private fun unregisterScreenEventReceiver() {
        if (!screenReceiverRegistered) return
        screenReceiverRegistered = false
        runCatching { unregisterReceiver(screenEventReceiver) }
    }

    // ==================== 蓝牙音箱/耳机差异化播放状态控制 ====================

    private fun registerBluetoothRouteTracking() {
        if (bluetoothRouteRegistered) return
        val filter = IntentFilter().apply {
            addAction(AudioManager.ACTION_AUDIO_BECOMING_NOISY)
            addAction(BluetoothA2dp.ACTION_CONNECTION_STATE_CHANGED)
            addAction(BluetoothDevice.ACTION_ACL_DISCONNECTED)
        }
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                ContextCompat.registerReceiver(this, bluetoothRouteReceiver, filter, ContextCompat.RECEIVER_EXPORTED)
            } else {
                @Suppress("DEPRECATION")
                registerReceiver(bluetoothRouteReceiver, filter)
            }
            bluetoothRouteRegistered = true
        }.onFailure {
            Log.w(TAG, "注册蓝牙音频路由广播失败", it)
        }

        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.registerAudioDeviceCallback(bluetoothAudioDeviceCallback, Handler(Looper.getMainLooper()))
        }.onFailure {
            Log.w(TAG, "注册 AudioDeviceCallback 失败", it)
        }

        ensureBluetoothA2dpProxyBound()

        refreshTrackedAudioDevicesSnapshot()
    }

    /** 权限授予后或 Proxy 尚未就绪时重新绑定 A2DP ProfileProxy */
    @SuppressLint("MissingPermission")
    fun ensureBluetoothA2dpProxyBound() {
        runCatching {
            val btMgr = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            val adapter = btMgr?.adapter ?: return
            bluetoothAdapterRef = adapter
            if (!adapter.isEnabled) return
            if (bluetoothA2dpProxy != null) return
            adapter.getProfileProxy(this, bluetoothA2dpProfileListener, BluetoothProfile.A2DP)
        }.onFailure {
            Log.w(TAG, "获取 BluetoothA2dp ProfileProxy 失败", it)
        }
    }

    private fun unregisterBluetoothRouteTracking() {
        if (bluetoothRouteRegistered) {
            runCatching { unregisterReceiver(bluetoothRouteReceiver) }
            bluetoothRouteRegistered = false
        }
        runCatching {
            val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.unregisterAudioDeviceCallback(bluetoothAudioDeviceCallback)
        }
        runCatching {
            val proxy = bluetoothA2dpProxy
            if (proxy != null) {
                bluetoothAdapterRef?.closeProfileProxy(BluetoothProfile.A2DP, proxy)
            }
        }
        bluetoothA2dpProxy = null
        bluetoothAdapterRef = null
    }

    @SuppressLint("MissingPermission")
    private fun refreshTrackedAudioDevicesSnapshot(addedHint: Array<out AudioDeviceInfo>? = null) {
        val am = runCatching { getSystemService(Context.AUDIO_SERVICE) as AudioManager }.getOrNull()
        val outputs = runCatching { am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty() }.getOrDefault(emptyArray())
        lastActiveWiredHeadset = outputs.any { isWiredHeadsetDeviceType(it.type) }

        val connectedA2dp = runCatching { bluetoothA2dpProxy?.connectedDevices.orEmpty() }.getOrDefault(emptyList())
        if (connectedA2dp.isNotEmpty()) {
            val tracked = extractTrackedFromBluetoothDevice(connectedA2dp.last())
            if (tracked != null) {
                cacheAndRememberBluetoothDevice(tracked)
                return
            }
        }

        val infoCandidate = addedHint?.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
            ?: outputs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
        if (infoCandidate != null) {
            val tracked = extractTrackedFromAudioDeviceInfo(infoCandidate)
            if (tracked != null) {
                cacheAndRememberBluetoothDevice(tracked)
            }
        }
        refreshReportedAudioOutputChannel()
    }

    private fun cacheAndRememberBluetoothDevice(device: TrackedBluetoothDevice) {
        val normalizedMac = BluetoothPlaybackPolicy.normalizeMac(device.macAddress)
        val existing = activeBluetoothDevice
        val merged = TrackedBluetoothDevice(
            macAddress = normalizedMac,
            name = device.name.ifBlank { existing?.name.orEmpty() },
            deviceClass = if (device.deviceClass != 0) device.deviceClass else (existing?.deviceClass ?: 0),
            lastSeenAtMs = System.currentTimeMillis()
        )
        activeBluetoothDevice = merged
        if (normalizedMac.isNotEmpty()) {
            lastRouteDeviceKey = normalizedMac
            serviceScope.launch(Dispatchers.IO) {
                runCatching { app.preferences.rememberKnownBtDevice(merged) }
            }
        }
        refreshReportedAudioOutputChannel()
        if (::audioEffects.isInitialized) {
            audioEffects.onAudioRouteChanged(enforceHeadsetCap = false)
        }
    }

    private fun isActivelyPlayingForRouteSwitch(): Boolean =
        player.isPlaying || (player.playWhenReady && !tempPauseController.currentState().active && !userManuallyPaused)

    /** 仅调用轻量 player.play() 恢复路由切换瞬间被系统短暂打断的播放，绝不重载曲目或重写账本 */
    private fun scheduleSeamlessPlayerResume(delayMs: Long) {
        seamlessResumeJob?.cancel()
        seamlessResumeJob = serviceScope.launch(Dispatchers.Main.immediate) {
            delay(delayMs)
            if (userManuallyPaused) return@launch
            if (tempPauseController.currentState().active) return@launch
            if (!hasLoadedTrackSession()) return@launch
            if (player.isPlaying) return@launch
            ensureForegroundAndAudioFocusForResume()
            audioEffects.enforceHeadsetVolumeCapIfNeeded(activePlan?.headsetMaxVol)
            acquirePlaybackWakeLock()
            player.play()
            audioEffects.setPlayingState(true)
            lastTickElapsedMs = SystemClock.elapsedRealtime()
            syncUiState()
        }
    }

    private fun handleAudioRouteDisconnected(
        disconnectedDevice: TrackedBluetoothDevice?,
        isWiredHeadset: Boolean,
        source: String
    ) {
        // 在清空缓存前先读取刚断开设备信息，确保断开瞬间仍能查到 MAC / 名称 / deviceClass
        val cached = activeBluetoothDevice
        val candidate = when {
            isWiredHeadset -> null
            disconnectedDevice != null && cached != null &&
                (disconnectedDevice.macAddress.isBlank() ||
                    BluetoothPlaybackPolicy.normalizeMac(disconnectedDevice.macAddress) ==
                    BluetoothPlaybackPolicy.normalizeMac(cached.macAddress)) -> {
                TrackedBluetoothDevice(
                    macAddress = disconnectedDevice.macAddress.ifBlank { cached.macAddress },
                    name = disconnectedDevice.name.ifBlank { cached.name },
                    deviceClass = if (disconnectedDevice.deviceClass != 0) disconnectedDevice.deviceClass else cached.deviceClass,
                    lastSeenAtMs = System.currentTimeMillis()
                )
            }
            disconnectedDevice != null -> disconnectedDevice
            else -> cached
        }

        // 按设备维度独立去重：同设备 1.5s 内重复广播忽略，不同设备（音箱/耳机/有线）互不误吞
        val resolvedDisconnectedMac = if (isWiredHeadset) {
            null
        } else {
            candidate?.macAddress?.takeIf { it.isNotBlank() }
                ?: lastRouteDeviceKey.takeIf { it.isNotBlank() }
        }
        val deviceKey = BluetoothDisconnectDeduplicator.buildDeviceKey(
            macAddress = resolvedDisconnectedMac,
            isWiredHeadset = isWiredHeadset,
            fallbackName = candidate?.name
        )
        val nowElapsed = SystemClock.elapsedRealtime()
        if (!disconnectDeduplicator.shouldHandle(deviceKey, nowElapsed)) {
            Log.d(TAG, "设备 $deviceKey 断开事件在防抖窗口内已处理，忽略重复回调 source=$source")
            return
        }
        if (!isWiredHeadset && !deviceKey.startsWith("NAME:") &&
            deviceKey != BluetoothDisconnectDeduplicator.KEY_UNKNOWN &&
            deviceKey != BluetoothDisconnectDeduplicator.KEY_WIRED
        ) {
            lastRouteDeviceKey = deviceKey
        }

        val wasPlaying = wasPlayingBeforeRouteSwitch || isActivelyPlayingForRouteSwitch()
        val category = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = candidate?.macAddress,
            deviceClass = candidate?.deviceClass ?: 0,
            name = candidate?.name,
            manualOverrides = btDeviceCategoryOverrides,
            isWiredHeadset = isWiredHeadset
        )
        val decision = BluetoothPlaybackPolicy.decideOnDisconnect(
            disconnectedMac = resolvedDisconnectedMac,
            disconnectedCategory = category,
            isWiredHeadset = isWiredHeadset,
            homeBtSpeakerMac = homeBtSpeakerMac,
            continueOnSpeakerDisconnect = btSpeakerContinueOnDisconnect,
            wasPlaying = wasPlaying
        )

        Log.i(
            TAG,
            "音频设备断开: source=$source wired=$isWiredHeadset key=$deviceKey device=${candidate?.name ?: "未知"}(${candidate?.macAddress ?: "-"}, class=${candidate?.deviceClass ?: 0}) category=$category decision=$decision wasPlaying=$wasPlaying"
        )

        // 完成判定后再清理不再活跃的蓝牙设备缓存
        if (!isWiredHeadset) {
            if (candidate == null || cached == null ||
                BluetoothPlaybackPolicy.normalizeMac(candidate.macAddress) ==
                BluetoothPlaybackPolicy.normalizeMac(cached.macAddress)
            ) {
                activeBluetoothDevice = null
            }
        }
        refreshReportedAudioOutputChannel()

        when (decision) {
            DisconnectPlaybackDecision.PAUSE_AND_PERSIST -> {
                cancelFadeAndReset()
                if (player.isPlaying || wasPlaying || currentIndex in queueUnits.indices) {
                    pausePlayback(saveDailySnapshot = false)
                }
                if (wasPlaying) {
                    val label = if (isWiredHeadset) "有线耳机" else (candidate?.name?.takeIf { it.isNotBlank() } ?: "蓝牙耳机")
                    publishAlert("检测到 $label 断开，已暂停并保存播放进度")
                }
            }
            DisconnectPlaybackDecision.KEEP_PAUSED -> {
                // 原本已暂停：保持暂停，绝不开播
                Log.i(TAG, "指定蓝牙音箱断开前已处于暂停态，保持暂停不开播")
            }
            DisconnectPlaybackDecision.KEEP_PLAYING -> {
                // 指定蓝牙音箱断开且开启继续播放：不暂停，若路由切换瞬间被短暂打断则轻量续播
                Log.i(TAG, "指定蓝牙音箱断开，保持播放不暂停并无缝切回本机外放")
                scheduleSeamlessPlayerResume(delayMs = 300L)
            }
        }
    }

    private fun handleBluetoothA2dpConnected(device: TrackedBluetoothDevice) {
        val normalizedMac = BluetoothPlaybackPolicy.normalizeMac(device.macAddress)
        val nowElapsed = SystemClock.elapsedRealtime()
        if (normalizedMac.isNotEmpty() &&
            normalizedMac == lastConnectHandledMac &&
            nowElapsed - lastConnectHandledElapsedMs < BT_CONNECT_DEDUP_MS
        ) {
            return
        }
        lastConnectHandledMac = normalizedMac
        lastConnectHandledElapsedMs = nowElapsed

        val category = BluetoothPlaybackPolicy.resolveCategory(
            macAddress = device.macAddress,
            deviceClass = device.deviceClass,
            name = device.name,
            manualOverrides = btDeviceCategoryOverrides,
            isWiredHeadset = false
        )
        val wasPlaying = wasPlayingBeforeRouteSwitch || isActivelyPlayingForRouteSwitch()
        val decision = BluetoothPlaybackPolicy.decideOnConnect(
            connectedCategory = category,
            wasPlaying = wasPlaying
        )
        val matchesHomeSpeaker = homeBtSpeakerMac.isNotBlank() &&
            normalizedMac == BluetoothPlaybackPolicy.normalizeMac(homeBtSpeakerMac)

        Log.i(
            TAG,
            "蓝牙 A2DP 已连接: device=${device.name}(${device.macAddress}, class=${device.deviceClass}) category=$category wasPlaying=$wasPlaying matchesHomeSpeaker=$matchesHomeSpeaker decision=$decision"
        )

        // 彻底移除暂停态自动开播：仅连上指定居家音箱且连前正在播放时，才在路由切换打断时轻量恢复
        if (decision == ConnectPlaybackDecision.SEAMLESS_CONTINUE_IF_PLAYING &&
            matchesHomeSpeaker &&
            wasPlaying &&
            !userManuallyPaused
        ) {
            scheduleSeamlessPlayerResume(delayMs = 400L)
        }
    }

    private fun cancelHomeSpeakerAutoConnect() {
        homeSpeakerAutoConnectJob?.cancel()
        homeSpeakerAutoConnectJob = null
    }

    private fun scheduleHomeSpeakerAutoConnect() {
        homeSpeakerAutoConnectJob?.cancel()
        homeSpeakerAutoConnectJob = serviceScope.launch(Dispatchers.Main.immediate) {
            // 先防抖 1.5s 并再次确认仍处于居家 Wi-Fi 且开关仍开启
            delay(1_500L)
            if (app.deviceEnvironmentDetector.snapshot.value.env != DeviceEnv.HOME_WIFI) return@launch
            if (!homeBtAutoConnectEnabled || homeBtSpeakerMac.isBlank()) return@launch

            val wakeLock = runCatching {
                val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
                pm?.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Xunting:HomeBtConnectWakeLock")?.apply {
                    setReferenceCounted(false)
                    acquire(10_000L)
                }
            }.getOrNull()
            try {
                if (ensureHomeSpeakerConnectOnce()) return@launch
                for (attempt in 1..3) {
                    delay(3_000L)
                    if (!isActive) break
                    if (app.deviceEnvironmentDetector.snapshot.value.env != DeviceEnv.HOME_WIFI) break
                    if (!homeBtAutoConnectEnabled || homeBtSpeakerMac.isBlank()) break
                    if (ensureHomeSpeakerConnectOnce()) break
                }
            } finally {
                runCatching { if (wakeLock?.isHeld == true) wakeLock.release() }
            }
        }
    }

    @SuppressLint("MissingPermission")
    private fun findBondedHomeSpeakerDevice(): BluetoothDevice? {
        val mac = homeBtSpeakerMac
        if (mac.isBlank()) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S &&
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            return null
        }
        return runCatching {
            val btMgr = getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
            btMgr?.adapter?.bondedDevices.orEmpty().firstOrNull { dev ->
                BluetoothPlaybackPolicy.normalizeMac(runCatching { dev.address }.getOrNull()) == mac
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun ensureHomeSpeakerConnectOnce(): Boolean {
        val mac = homeBtSpeakerMac
        if (mac.isBlank()) return false
        val proxy = bluetoothA2dpProxy
        if (proxy == null) {
            ensureBluetoothA2dpProxyBound()
            return false
        }
        val device = findBondedHomeSpeakerDevice() ?: return false
        val alreadyConnected = runCatching {
            proxy.connectedDevices.orEmpty().any {
                BluetoothPlaybackPolicy.normalizeMac(it.address) == mac
            }
        }.getOrDefault(false)
        if (alreadyConnected) return true
        return runCatching {
            val method = BluetoothA2dp::class.java.getMethod("connect", BluetoothDevice::class.java)
            method.invoke(proxy, device) as? Boolean ?: false
        }.getOrElse { err ->
            Log.w(TAG, "自动连接居家蓝牙音箱失败: ${err.message}")
            false
        }
    }

    private suspend fun awaitBluetoothA2dpProxy(timeoutMs: Long): BluetoothA2dp? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            bluetoothA2dpProxy?.let { return it }
            delay(100L)
        }
        return bluetoothA2dpProxy
    }

    /** 设置页「测试连接音箱」：依次校验配置、蓝牙、权限、配对与连接状态后发起连接 */
    suspend fun testConnectHomeSpeaker(): HomeSpeakerConnectResult {
        val mac = homeBtSpeakerMac
        if (mac.isBlank()) return HomeSpeakerConnectResult.NO_SPEAKER_CONFIGURED
        val btMgr = runCatching { getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager }.getOrNull()
        val adapter = runCatching { btMgr?.adapter }.getOrNull()
            ?: return HomeSpeakerConnectResult.BLUETOOTH_DISABLED
        val hasPermission = Build.VERSION.SDK_INT < Build.VERSION_CODES.S ||
            ContextCompat.checkSelfPermission(this, Manifest.permission.BLUETOOTH_CONNECT) ==
            PackageManager.PERMISSION_GRANTED
        if (!hasPermission) return HomeSpeakerConnectResult.MISSING_PERMISSION
        val enabled = runCatching { adapter.isEnabled }.getOrDefault(false)
        if (!enabled) return HomeSpeakerConnectResult.BLUETOOTH_DISABLED
        val device = runCatching {
            adapter.bondedDevices.orEmpty().firstOrNull { dev ->
                BluetoothPlaybackPolicy.normalizeMac(runCatching { dev.address }.getOrNull()) == mac
            }
        }.getOrNull() ?: return HomeSpeakerConnectResult.DEVICE_NOT_BONDED
        var proxy = bluetoothA2dpProxy
        if (proxy == null) {
            ensureBluetoothA2dpProxyBound()
            proxy = awaitBluetoothA2dpProxy(1_500L)
        }
        if (proxy == null) return HomeSpeakerConnectResult.PROXY_UNAVAILABLE
        val connected = runCatching {
            proxy.connectedDevices.orEmpty().any {
                BluetoothPlaybackPolicy.normalizeMac(it.address) == mac
            }
        }.getOrDefault(false)
        if (connected) return HomeSpeakerConnectResult.ALREADY_CONNECTED
        val requested = runCatching {
            val method = BluetoothA2dp::class.java.getMethod("connect", BluetoothDevice::class.java)
            method.invoke(proxy, device) as? Boolean ?: false
        }.getOrDefault(false)
        return if (requested) {
            HomeSpeakerConnectResult.CONNECT_REQUESTED
        } else {
            HomeSpeakerConnectResult.SYSTEM_RESTRICTED
        }
    }

    private fun isWiredHeadsetDeviceType(type: Int): Boolean {
        return type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
            type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
            type == AudioDeviceInfo.TYPE_USB_HEADSET
    }

    /**
     * 只读计算当前声音输出通道并发布给遥测中心；
     * 仅在 (type, label, deviceName) 发生变化时立即触发远端状态上报。
     * 不参与任何播放/暂停/音量/均衡/保活决策。
     */
    @SuppressLint("MissingPermission")
    private fun refreshReportedAudioOutputChannel() {
        val am = runCatching { getSystemService(Context.AUDIO_SERVICE) as? AudioManager }.getOrNull()
        val outputs = runCatching {
            am?.getDevices(AudioManager.GET_DEVICES_OUTPUTS).orEmpty()
        }.getOrDefault(emptyArray())
        val wiredActive = lastActiveWiredHeadset || outputs.any { isWiredHeadsetDeviceType(it.type) }

        val btInput = activeBluetoothDevice?.let { tracked ->
            BluetoothAudioDeviceInput(
                macAddress = tracked.macAddress,
                deviceClass = tracked.deviceClass,
                name = tracked.name
            )
        } ?: outputs.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }?.let { info ->
            val tracked = extractTrackedFromAudioDeviceInfo(info)
            BluetoothAudioDeviceInput(
                macAddress = tracked?.macAddress.orEmpty(),
                deviceClass = tracked?.deviceClass ?: 0,
                name = tracked?.name ?: info.productName?.toString().orEmpty()
            )
        }

        val next = AudioOutputChannelPolicy.resolve(
            bluetoothDevice = btInput,
            wiredHeadsetActive = wiredActive,
            manualOverrides = btDeviceCategoryOverrides
        )
        if (AudioOutputChannelHub.updateIfChanged(next)) {
            app.notifyRemoteChannels(pushSchedules = false)
        }
    }

    private fun extractBluetoothDeviceExtra(intent: Intent): BluetoothDevice? {
        return runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE, BluetoothDevice::class.java)
            } else {
                @Suppress("DEPRECATION")
                intent.getParcelableExtra(BluetoothDevice.EXTRA_DEVICE)
            }
        }.getOrNull()
    }

    @SuppressLint("MissingPermission")
    private fun extractTrackedFromBluetoothDevice(device: BluetoothDevice): TrackedBluetoothDevice? {
        val mac = runCatching { device.address }.getOrNull().orEmpty()
        val name = runCatching { device.name }.getOrNull().orEmpty()
        val devClass = runCatching { device.bluetoothClass?.deviceClass ?: 0 }.getOrDefault(0)
        if (mac.isBlank() && name.isBlank()) return null
        return TrackedBluetoothDevice(
            macAddress = BluetoothPlaybackPolicy.normalizeMac(mac),
            name = name,
            deviceClass = devClass,
            lastSeenAtMs = System.currentTimeMillis()
        )
    }

    private fun extractTrackedFromAudioDeviceInfo(info: AudioDeviceInfo?): TrackedBluetoothDevice? {
        if (info == null) return null
        val mac = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            runCatching { info.address }.getOrNull().orEmpty()
        } else {
            ""
        }
        val name = runCatching { info.productName?.toString() }.getOrNull().orEmpty()
        if (mac.isBlank() && name.isBlank()) return null
        return TrackedBluetoothDevice(
            macAddress = BluetoothPlaybackPolicy.normalizeMac(mac),
            name = name,
            deviceClass = 0,
            lastSeenAtMs = System.currentTimeMillis()
        )
    }

    /** 方案 B 判定：当前是否存在已加载且未彻底停止的曲目会话（含普通手动暂停；待命态不算活动会话） */
    private fun hasLoadedTrackSession(): Boolean =
        QueueEndStandbyPolicy.hasLoadedTrackSession(
            queueEndedStandby = queueEndedStandby,
            currentIndex = currentIndex,
            queueSize = queueUnits.size,
            playbackState = player.playbackState
        )

    private fun isDeviceKeyguardLocked(): Boolean {
        val km = getSystemService(Context.KEYGUARD_SERVICE) as? KeyguardManager
        return km?.isKeyguardLocked == true
    }

    /**
     * 播放状态变化时的锁屏态同步（方案 B）：
     * - 仅在真正空待机（!hasActiveSession）时自动关闭锁屏页并清理辅助通知；
     * - 普通手动暂停（hasLoadedTrack == true）保持锁屏页常驻不关闭、不误清锁屏状态；
     * - 已锁屏且新进入活动播放任务时触发锁屏快捷播控页。
     */
    private fun syncLockScreenWithPlaybackState(
        isPlaying: Boolean,
        tempResumeAtMs: Long?,
        hasLoadedTrack: Boolean
    ) {
        val inTempPause = tempResumeAtMs != null && tempResumeAtMs > 0L
        val hasActive = LockScreenTriggerPolicy.hasActiveSession(isPlaying, tempResumeAtMs, hasLoadedTrack)
        val stateKey = "$isPlaying|$inTempPause|$hasLoadedTrack"
        if (stateKey == lastLockScreenStateKey) return
        val prevWasActive = lastLockScreenStateKey.endsWith("|true") ||
            lastLockScreenStateKey.startsWith("true|") ||
            lastLockScreenStateKey.contains("|true|")
        lastLockScreenStateKey = stateKey

        if (LockScreenTriggerPolicy.shouldAutoCloseOnIdle(
                isPlaying = isPlaying,
                tempPauseResumeAtMs = tempResumeAtMs,
                hasActiveTrack = hasActive
            )
        ) {
            lockScreenDismissedInCurrentLock = false
            dismissLockScreenPlayerAndCancelNotification()
            return
        }

        // 若从真正空待机新进入活动播放任务（例如锁屏时定时课表起播），允许在锁屏下自动唤起
        if (!prevWasActive && hasActive) {
            lockScreenDismissedInCurrentLock = false
        }
        // 仅当由空闲新进入活动或开始播放/临时暂停且锁屏页未可见时主动拉起；普通手动暂停不关闭、不重复强弹
        val shouldProactivelyTrigger = (!prevWasActive && hasActive) || isPlaying || inTempPause
        if (shouldProactivelyTrigger &&
            LockScreenTriggerPolicy.shouldLaunchOnPlaybackStateChanged(
                featureEnabled = lockScreenPlayerEnabled,
                isPlaying = isPlaying,
                tempPauseResumeAtMs = tempResumeAtMs,
                isKeyguardLocked = isDeviceKeyguardLocked(),
                isActivityVisible = LockScreenPlayerActivity.isVisible,
                hasLoadedTrack = hasLoadedTrack,
                dismissedByUserInCurrentLock = lockScreenDismissedInCurrentLock
            )
        ) {
            launchLockScreenPlayerSafely(useFullScreenIntent = true)
        }
    }

    private fun dismissLockScreenPlayerAndCancelNotification() {
        cancelLockScreenNotification(this)
        LockScreenPlayerActivity.dismissIfShowing()
    }

    private fun launchLockScreenPlayerSafely(useFullScreenIntent: Boolean = false) {
        val intent = Intent(this, LockScreenPlayerActivity::class.java).apply {
            addFlags(
                Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP or
                    Intent.FLAG_ACTIVITY_NO_ANIMATION
            )
        }
        runCatching {
            startActivity(intent)
        }.onFailure { err ->
            Log.w(TAG, "直接拉起锁屏播控页受系统策略限制，将由静默全屏通知兜底: ${err.message}")
        }

        if (useFullScreenIntent && !LockScreenPlayerActivity.isVisible) {
            postSilentLockScreenFullScreenIntent(intent)
        }
    }

    /**
     * 发送一次性静默高优 FullScreenIntent 辅助通知：
     * - 静默无声/无震动/不亮灯由独立 IMPORTANCE_HIGH 渠道 LOCKSCREEN_CHANNEL_ID 控制；
     * - 严禁在 Builder 上调用 setSilent(true)（否则 AndroidX 会将 groupAlertBehavior 设为 GROUP_ALERT_SUMMARY，
     *   导致 SystemUI InterruptionStateProvider 判定 "No FullScreenIntent: Not important enough" 而直接拦截）；
     * - 一旦锁屏页 onResume 可见、用户解锁或回到真正空待机即刻 cancel，并附 8 秒超时兜底防残留。
     */
    private fun postSilentLockScreenFullScreenIntent(activityIntent: Intent) {
        val fullScreenPi = PendingIntent.getActivity(
            this,
            REQ_CODE_LOCKSCREEN_FSI,
            activityIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val pb = PlaybackHub.state.value
        val title = pb.activeTrack?.title?.takeIf { it.isNotBlank() } ?: AppBrandConfig.APP_DISPLAY_NAME
        val tempResumeAt = pb.tempPauseResumeAtMs?.takeIf { it > 0L }
        val subtitle = when {
            tempResumeAt != null -> {
                val hhmm = Instant.ofEpochMilli(tempResumeAt)
                    .atZone(ZoneId.systemDefault())
                    .format(notifTimeFormatter)
                "临时暂停 · $hhmm 恢复"
            }
            !pb.activeScheduleName.isNullOrBlank() -> pb.activeScheduleName
            pb.playing -> "锁屏快捷播控"
            else -> "已暂停 · 锁屏快捷播控"
        }

        val notification = NotificationCompat.Builder(this, LOCKSCREEN_CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_xunting)
            .setContentTitle(title)
            .setContentText(subtitle)
            .setContentIntent(fullScreenPi)
            .setFullScreenIntent(fullScreenPi, true)
            .setCategory(NotificationCompat.CATEGORY_ALARM)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setGroupAlertBehavior(NotificationCompat.GROUP_ALERT_ALL)
            .setAutoCancel(true)
            .setTimeoutAfter(LOCKSCREEN_FSI_TIMEOUT_MS)
            .build()

        runCatching {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            // 先撤回旧条目再发全新通知，保证每次锁屏都能重新触发 FullScreenIntent
            nm.cancel(LOCKSCREEN_NOTIFICATION_ID)
            nm.notify(LOCKSCREEN_NOTIFICATION_ID, notification)
            Log.i(TAG, "已发送静默高优 FullScreenIntent 辅助通知 (id=$LOCKSCREEN_NOTIFICATION_ID, channel=$LOCKSCREEN_CHANNEL_ID)")
        }.onFailure { err ->
            Log.w(TAG, "发送静默锁屏全屏通知失败: ${err.message}")
        }
    }

    private fun buildMediaNotification(title: String, contentText: String, isPlaying: Boolean): Notification {
        val openIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP
        }
        val contentPi = PendingIntent.getActivity(
            this,
            0,
            openIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )

        val prevPi = buildControlBroadcastPendingIntent(PlaybackControlReceiver.ACTION_PREV, REQ_CODE_NOTIF_PREV)
        val playPausePi = buildControlBroadcastPendingIntent(PlaybackControlReceiver.ACTION_PLAY_PAUSE, REQ_CODE_NOTIF_PLAY_PAUSE)
        val nextPi = buildControlBroadcastPendingIntent(PlaybackControlReceiver.ACTION_NEXT, REQ_CODE_NOTIF_NEXT)

        val builder = NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_xunting)
            .setContentTitle(title)
            .setContentText(contentText)
            .setContentIntent(contentPi)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .setOngoing(true)
            .setSilent(true)
            .setOnlyAlertOnce(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_TRANSPORT)
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            // 精简保留 3 个标准媒体按钮：0 上一首 | 1 播放/暂停 | 2 下一首
            .addAction(R.drawable.ic_notif_prev, "上一首", prevPi)
            .addAction(
                if (isPlaying) R.drawable.ic_notif_pause else R.drawable.ic_notif_play,
                if (isPlaying) "暂停" else "播放",
                playPausePi
            )
            .addAction(R.drawable.ic_notif_next, "下一首", nextPi)

        mediaSession?.let { session ->
            builder.setStyle(
                MediaStyleNotificationHelper.MediaStyle(session)
                    .setShowActionsInCompactView(0, 1, 2)
            )
        }
        return builder.build()
    }

    private fun buildNotification(contentText: String): Notification =
        buildDaemonNotification()

    private fun updateForegroundNotification(contentText: String) {
        refreshDaemonNotification()
    }
}
