package com.xunting.ui

import android.annotation.SuppressLint
import android.app.Application
import android.bluetooth.BluetoothClass
import android.bluetooth.BluetoothManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import android.os.BatteryManager
import android.os.Build
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.room.withTransaction
import com.xunting.AppBrandConfig
import com.xunting.BuildConfig
import com.xunting.XuntingApplication
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.update.AppUpdateChecker
import com.xunting.update.UpdateCheckResult
import com.xunting.update.UpdateCheckUiState
import com.xunting.data.db.BackupExportOptions
import com.xunting.data.db.BackupModule
import com.xunting.data.db.BackupPayloadCodec
import com.xunting.data.db.BackupRemoteFetcher
import com.xunting.data.db.BackupRestoreMode
import com.xunting.data.db.BackupRestoreOptions
import com.xunting.data.db.BackupRestorePreview
import com.xunting.data.db.BackupSourceType
import com.xunting.data.db.CloudSourceEntity
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.LocalBackupModuleCounts
import com.xunting.data.db.ManualBackupRestore
import com.xunting.data.db.ModularBackupPreview
import com.xunting.data.db.PendingRestoreSummary
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.prefs.AppSettings
import com.xunting.data.scanner.ScanProgress
import com.xunting.diagnostics.DiagnosticsReportBuilder
import com.xunting.diagnostics.DiagnosticsReportInput
import com.xunting.domain.deletion.LocalDeletePreview
import com.xunting.domain.deletion.LocalDeleteResult
import com.xunting.domain.library.visibleLocalFolderIds
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyResult
import com.xunting.domain.schedule.CopySlotsRequest
import com.xunting.domain.schedule.CopyStrategy
import com.xunting.domain.schedule.ListeningPlanRepository
import com.xunting.domain.schedule.PlanBinding
import com.xunting.domain.schedule.ScheduleControlRepository
import com.xunting.domain.schedule.ScheduleControlState
import com.xunting.domain.scheduler.WakeupDiagnosticsLogger
import com.xunting.media.AudioBoostLevel
import com.xunting.media.BluetoothDeviceCategory
import com.xunting.media.BluetoothPlaybackPolicy
import com.xunting.media.HomeSpeakerConnectResult
import com.xunting.media.PlaybackHub
import com.xunting.media.PlaybackUiState
import com.xunting.media.TrackedBluetoothDevice
import com.xunting.media.XuntingPlaybackService
import com.xunting.data.model.ChildRolePolicy
import com.xunting.remote.DeviceEnv
import com.xunting.remote.LocalFallbackServer
import com.xunting.remote.LocalWebState
import com.xunting.remote.MqttBridgeState
import com.xunting.remote.PairingQrPayload
import com.xunting.remote.PlayRecordDto
import com.xunting.remote.StatsResponseDto
import com.xunting.sync.CloudAuthAlertItem
import com.xunting.sync.CloudCachePreviewDto
import com.xunting.sync.OpenListApiException
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessState
import com.xunting.sync.WebDavEntry
import com.xunting.sync.toDto
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File
import java.text.SimpleDateFormat
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.LocalTime
import java.time.ZoneId
import java.util.Date
import java.util.Locale
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 设置页展示的蓝牙音频设备条目（合并系统已配对与历史连接过的蓝牙音频设备）
 */
data class BluetoothAudioDeviceUiItem(
    val macAddress: String,
    val name: String,
    val deviceClass: Int,
    val effectiveCategory: BluetoothDeviceCategory,
    val isManualOverride: Boolean,
    val isBonded: Boolean
)

/**
 * 本地文件删除二次确认弹窗状态。
 */
data class LocalDeleteDialogState(
    val targetName: String,
    val isFolder: Boolean,
    val trackId: Long?,
    val folderId: Long?,
    val preview: LocalDeletePreview,
    val targetPath: String? = null
)

/** 网盘目录受控递归缓存二次确认弹窗状态 */
data class CloudCachePreviewDialogState(
    val entry: WebDavEntry,
    val preview: CloudCachePreviewDto
)

/** 播控首页设备体检只读 UI 状态（电量、温度、充电态与本机剩余存储） */
data class DeviceHealthUiState(
    val batteryPct: Int = 0,
    val batteryTempC: Double = 0.0,
    val charging: Boolean = false,
    val freeStorageGb: Double = 0.0,
    val totalStorageGb: Double = 0.0
)

@OptIn(ExperimentalCoroutinesApi::class)
class MainViewModel(application: Application) : AndroidViewModel(application) {

    private val app = application as XuntingApplication

    val playbackState: StateFlow<PlaybackUiState> = PlaybackHub.state
    val settings: StateFlow<AppSettings> = app.preferences.settingsFlow
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), AppSettings())
    val homeNetworkDisplayText: StateFlow<String> = settings
        .map { s ->
            if (!s.isHomeNetworkConfigured) {
                "未设置"
            } else {
                val parts = listOf(
                    s.homeWifiSsid,
                    s.homeSubnetPrefix.ifBlank { s.homeGatewayIp }
                ).filter { it.isNotBlank() }
                if (parts.isEmpty()) "已设置" else "已设置（${parts.joinToString(" / ")}）"
            }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), "未设置")
    val scanProgress: StateFlow<ScanProgress> = app.mediaScanner.progress
    val mqttState: StateFlow<MqttBridgeState> = app.mqttBridge.state
    val localWebState: StateFlow<LocalWebState> = app.localFallbackServer.state
    val deviceEnvironment: StateFlow<com.xunting.remote.DeviceEnvironmentSnapshot> = app.deviceEnvironmentDetector.snapshot
    val openListState: StateFlow<OpenListProcessState> = app.openListProcessManager.state
    val cloudSources: StateFlow<List<CloudSourceEntity>> = app.database.cloudSourceDao().observeAll()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    /** 网盘缓存任务状态（单实例引擎共享数据源，按条件轻量刷新） */
    private val _downloadTasks = MutableStateFlow<List<com.xunting.sync.DownloadTaskDto>>(emptyList())
    val downloadTasks: StateFlow<List<com.xunting.sync.DownloadTaskDto>> = _downloadTasks.asStateFlow()

    fun refreshDownloadTasksNow() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                _downloadTasks.value = app.downloadManager.listTasks().map { it.toDto() }
            }
        }
    }

    // ==================== 资源库双仓库对称浏览状态 ====================
    private val _librarySource = MutableStateFlow(com.xunting.data.model.LibrarySource.LOCAL)
    val librarySource: StateFlow<String> = _librarySource.asStateFlow()

    private val _netdiskLibrary = MutableStateFlow(NetdiskLibraryUiState())
    val netdiskLibrary: StateFlow<NetdiskLibraryUiState> = _netdiskLibrary.asStateFlow()

    private val _cachePreviewDialog = MutableStateFlow<CloudCachePreviewDialogState?>(null)
    val cachePreviewDialog: StateFlow<CloudCachePreviewDialogState?> = _cachePreviewDialog.asStateFlow()

    private val _cloudCacheScanningPath = MutableStateFlow<String?>(null)
    val cloudCacheScanningPath: StateFlow<String?> = _cloudCacheScanningPath.asStateFlow()
    private var cacheScanJob: Job? = null
    private var cacheScanGeneration = 0L

    // 网盘凭证失效告警（播放/下载/主动巡检统一汇聚）
    val cloudAuthAlerts: StateFlow<List<CloudAuthAlertItem>> = app.cloudAuthAlertMonitor.alerts

    // 跨页面共享的网盘重新登录弹窗状态
    private val _pendingCloudLoginProvider = MutableStateFlow<CloudLoginProvider?>(null)
    val pendingCloudLoginProvider: StateFlow<CloudLoginProvider?> = _pendingCloudLoginProvider.asStateFlow()

    fun requestCloudRelogin(provider: CloudLoginProvider) {
        _pendingCloudLoginProvider.value = provider
    }

    fun requestCloudReloginByKey(providerKey: String): Boolean {
        val provider = when (providerKey.trim().lowercase()) {
            "quark" -> CloudLoginProvider.QUARK
            "baidu" -> CloudLoginProvider.BAIDU
            else -> return false
        }
        _pendingCloudLoginProvider.value = provider
        return true
    }

    fun dismissCloudLogin() {
        _pendingCloudLoginProvider.value = null
    }

    fun onCloudCredentialCaptured(provider: CloudLoginProvider, credential: String) {
        _pendingCloudLoginProvider.value = null
        if (provider == CloudLoginProvider.QUARK) {
            mountQuarkWithCookie(credential)
        } else {
            mountBaiduWithRefreshToken(credential)
        }
    }

    // 今日有效熏听秒数
    val todayListenSeconds: StateFlow<Int> = app.database.playLogDao()
        .observeTotalSecondsSince(
            LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        )
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), 0)

    // 今日各角色已听分钟数（仅多角色启用时供首页胶囊展示；单孩模式不渲染）
    val todayRoleMinutes: StateFlow<Map<String, Int>> = combine(
        app.database.playLogDao().observeSince(
            LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        ),
        app.preferences.settingsFlow
    ) { logs, currentSettings ->
        if (currentSettings.childRoles.isEmpty()) {
            emptyMap()
        } else {
            com.xunting.remote.StatsAggregator.computeTodayRoleMinutes(
                logs = logs,
                roles = currentSettings.childRoles
            )
        }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyMap())

    // 今日总计（每条记录只计一次）与未分配秒数：仅多角色模式的首页「今日总计」行使用，单孩模式不渲染
    val todayListeningSummary: StateFlow<com.xunting.remote.TodayListeningSummary> = combine(
        app.database.playLogDao().observeSince(
            LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
        ),
        app.preferences.settingsFlow
    ) { logs, currentSettings ->
        com.xunting.remote.StatsAggregator.computeTodayListeningSummary(
            logs = logs,
            roles = currentSettings.childRoles,
            // 查询本身已限定今日，这里不再按时间二次过滤
            startMs = 0L,
            endMs = Long.MAX_VALUE
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        com.xunting.remote.TodayListeningSummary()
    )

    // 目录树当前浏览父节点（null 表示顶级目录）
    private val _currentFolderId = MutableStateFlow<Long?>(null)
    val currentFolderId: StateFlow<Long?> = _currentFolderId.asStateFlow()

    val allFolders: StateFlow<List<FolderEntity>> = app.database.folderDao().observeAllFolders()
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    // 有本地文件的目录集合：本地目录只显示这些目录（含其祖先），纯网盘镜像条目不出现
    private val localFolderIds: StateFlow<Set<Long>> = app.database.trackDao()
        .observeFolderIdsWithLocalFiles()
        .map { it.toSet() }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptySet())

    val childFolders: StateFlow<List<FolderEntity>> = combine(
        _currentFolderId,
        app.database.folderDao().observeAllFolders(),
        localFolderIds
    ) { parentId, folders, localIds ->
        val visible = visibleLocalFolderIds(folders, localIds)
        folders.filter { it.parentId == parentId && it.id in visible }
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    val currentFolderTracks: StateFlow<List<TrackEntity>> = _currentFolderId
        .flatMapLatest { folderId ->
            if (folderId == null) flowOf(emptyList())
            else app.database.trackDao().observeByFolder(folderId)
                .map { tracks ->
                    val root = File(settings.value.rootDirPath)
                    tracks.filter {
                        com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root)
                    }
                }
        }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _keepAliveStatus = MutableStateFlow(KeepAliveHelper.inspectStatus(app))
    val keepAliveStatus: StateFlow<KeepAliveStatus> = _keepAliveStatus.asStateFlow()
    private var lastCanScheduleExactAlarms: Boolean = _keepAliveStatus.value.canScheduleExactAlarms

    // 设备体检只读 UI 状态（后台 IO 刷新，严禁阻塞主线程）
    private val _deviceHealthUi = MutableStateFlow(DeviceHealthUiState())
    val deviceHealthUi: StateFlow<DeviceHealthUiState> = _deviceHealthUi.asStateFlow()

    // 本地熏听账本二级页只读状态（复用 RemoteCommandRouter 聚合口，不改 Room Schema v15）
    private val _ledgerStats = MutableStateFlow<StatsResponseDto?>(null)
    val ledgerStats: StateFlow<StatsResponseDto?> = _ledgerStats.asStateFlow()
    private val _ledgerStatsRoleFilter = MutableStateFlow<String?>(null)
    val ledgerStatsRoleFilter: StateFlow<String?> = _ledgerStatsRoleFilter.asStateFlow()
    private val _ledgerLoading = MutableStateFlow(false)
    val ledgerLoading: StateFlow<Boolean> = _ledgerLoading.asStateFlow()
    private val _ledgerDayLogs = MutableStateFlow<List<PlayRecordDto>>(emptyList())
    val ledgerDayLogs: StateFlow<List<PlayRecordDto>> = _ledgerDayLogs.asStateFlow()
    private val _ledgerDayLogsLoading = MutableStateFlow(false)
    val ledgerDayLogsLoading: StateFlow<Boolean> = _ledgerDayLogsLoading.asStateFlow()
    private var ledgerStatsJob: Job? = null
    private var ledgerDayLogsJob: Job? = null

    // 首次全新安装且关键权限缺失时弹出一次的轻量权限向导（可选择跳过，不强锁）
    private val _permissionWizardVisible = MutableStateFlow(false)
    val permissionWizardVisible: StateFlow<Boolean> = _permissionWizardVisible.asStateFlow()

    // 「关于 → 检查更新」状态：手动点击或每 24h 静默拉取 version.json；静默失败绝不打扰用户
    private val _updateCheckState = MutableStateFlow<UpdateCheckUiState>(UpdateCheckUiState.Idle)
    val updateCheckState: StateFlow<UpdateCheckUiState> = _updateCheckState.asStateFlow()

    /** 仅当检测到可用新版时非空，供「设置 → 关于」行展示轻量红点与提示 */
    val availableUpdate: StateFlow<UpdateCheckResult.UpdateAvailable?> = _updateCheckState
        .map { (it as? UpdateCheckUiState.Done)?.result as? UpdateCheckResult.UpdateAvailable }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val silentUpdateCheckRunning = AtomicBoolean(false)

    @Volatile
    private var lastSilentUpdateFailAtMs: Long = 0L

    private val _bondedBtDevices = MutableStateFlow<List<TrackedBluetoothDevice>>(emptyList())
    val bluetoothAudioDevices: StateFlow<List<BluetoothAudioDeviceUiItem>> = combine(
        _bondedBtDevices,
        settings
    ) { bonded, appSettings ->
        val bondedMacs = bonded.map { BluetoothPlaybackPolicy.normalizeMac(it.macAddress) }.toSet()
        val mergedByMac = LinkedHashMap<String, TrackedBluetoothDevice>()
        bonded.forEach { dev ->
            val key = BluetoothPlaybackPolicy.normalizeMac(dev.macAddress)
            if (key.isNotEmpty()) mergedByMac[key] = dev.copy(macAddress = key)
        }
        appSettings.btKnownDevices.forEach { dev ->
            val key = BluetoothPlaybackPolicy.normalizeMac(dev.macAddress)
            if (key.isNotEmpty()) {
                val existing = mergedByMac[key]
                mergedByMac[key] = if (existing == null) {
                    dev.copy(macAddress = key)
                } else {
                    existing.copy(
                        name = existing.name.ifBlank { dev.name },
                        deviceClass = if (existing.deviceClass != 0) existing.deviceClass else dev.deviceClass,
                        lastSeenAtMs = maxOf(existing.lastSeenAtMs, dev.lastSeenAtMs)
                    )
                }
            }
        }
        val overrides = appSettings.btDeviceCategoryOverrides
        mergedByMac.values
            .map { dev ->
                val manual = overrides[dev.macAddress]?.trim()?.uppercase()
                val isManual = manual == BluetoothDeviceCategory.SPEAKER.name ||
                    manual == BluetoothDeviceCategory.HEADPHONES.name
                val effective = BluetoothPlaybackPolicy.resolveCategory(
                    macAddress = dev.macAddress,
                    deviceClass = dev.deviceClass,
                    name = dev.name,
                    manualOverrides = overrides,
                    isWiredHeadset = false
                )
                BluetoothAudioDeviceUiItem(
                    macAddress = dev.macAddress,
                    name = dev.name.ifBlank { "蓝牙音频设备" },
                    deviceClass = dev.deviceClass,
                    effectiveCategory = effective,
                    isManualOverride = isManual,
                    isBonded = dev.macAddress in bondedMacs
                )
            }
            .sortedWith(
                compareByDescending<BluetoothAudioDeviceUiItem> { it.isBonded }
                    .thenBy { it.name.lowercase() }
            )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5000), emptyList())

    private val _toastMessage = MutableStateFlow<String?>(null)
    val toastMessage: StateFlow<String?> = _toastMessage.asStateFlow()

    private val _homeSpeakerTestMessage = MutableStateFlow<String?>(null)
    val homeSpeakerTestMessage: StateFlow<String?> = _homeSpeakerTestMessage.asStateFlow()

    private val _homeSpeakerTestBusy = MutableStateFlow(false)
    val homeSpeakerTestBusy: StateFlow<Boolean> = _homeSpeakerTestBusy.asStateFlow()

    // 阶段 3：本机 OpenList 挂载列表与一键登录挂载中状态
    private val _cloudStorageMounts = MutableStateFlow<List<com.xunting.sync.OpenListStorageItem>>(emptyList())
    val cloudStorageMounts: StateFlow<List<com.xunting.sync.OpenListStorageItem>> = _cloudStorageMounts.asStateFlow()

    private val _cloudMountBusy = MutableStateFlow(false)
    val cloudMountBusy: StateFlow<Boolean> = _cloudMountBusy.asStateFlow()

    // 阶段 4：落盘网盘缓存占用与 LRU 清理
    private val _cacheStats = MutableStateFlow(com.xunting.sync.CacheStatsSnapshot())
    val cacheStats: StateFlow<com.xunting.sync.CacheStatsSnapshot> = _cacheStats.asStateFlow()

    private val _cacheEvicting = MutableStateFlow(false)
    val cacheEvicting: StateFlow<Boolean> = _cacheEvicting.asStateFlow()

    private val _deleteDialog = MutableStateFlow<LocalDeleteDialogState?>(null)
    val deleteDialog: StateFlow<LocalDeleteDialogState?> = _deleteDialog.asStateFlow()

    // 重装外置共享备份待恢复确认弹窗状态（权限授予 + 首次本地扫描入库完成后才检测并弹出）
    private val _pendingRestoreDialog = MutableStateFlow<PendingRestoreSummary?>(null)
    val pendingRestoreDialog: StateFlow<PendingRestoreSummary?> = _pendingRestoreDialog.asStateFlow()

    private val _restoreBusy = MutableStateFlow(false)
    val restoreBusy: StateFlow<Boolean> = _restoreBusy.asStateFlow()

    @Volatile
    private var initialScanRestoreCheckRunning = false
    private var lastLocalFileAccessGranted: Boolean? = null

    // 三模式排课页状态
    private val _scheduleUi = MutableStateFlow(ScheduleUiState())
    // 新建计划后待打开计划设置的 id（独立事件，避免被 refreshScheduleUi 覆盖）
    private val _pendingPlanEdit = MutableStateFlow<Long?>(null)
    val pendingPlanEdit: StateFlow<Long?> = _pendingPlanEdit.asStateFlow()
    // 新增步骤后待打开参数弹窗的 id
    private val _pendingStepEdit = MutableStateFlow<Long?>(null)
    val pendingStepEdit: StateFlow<Long?> = _pendingStepEdit.asStateFlow()
    val scheduleUi: StateFlow<ScheduleUiState> = _scheduleUi.asStateFlow()

    // 首页顶部 3 步单条接力上手引导（冷启动就绪门控：偏好与排期快照都到达前返回 NONE 防闪黄条）
    private val _scheduleSnapshotLoaded = MutableStateFlow(false)
    private val _homeOnboardingCompleted = MutableStateFlow<Boolean?>(null)
    val homeOnboardingDecision: StateFlow<com.xunting.domain.onboarding.HomeOnboardingDecision> = combine(
        _homeOnboardingCompleted,
        _scheduleSnapshotLoaded,
        _keepAliveStatus,
        _scheduleUi,
        _cloudStorageMounts
    ) { completed, snapshotLoaded, keepAlive, sched, mounts ->
        val stateLoaded = completed != null && snapshotLoaded
        val requiredPermissionsOk = PermissionChecklistPolicy.missingRequiredCount(
            PermissionChecklistPolicy.evaluate(keepAlive.toPermissionSnapshot())
        ) == 0
        val hasLocal = sched.playableAlbumIds.isNotEmpty() || sched.visibleFolderIds.isNotEmpty()
        val hasCloud = mounts.any { !it.disabled }
        val hasPlans = sched.plans.isNotEmpty()
        val hasEffectiveSlot = sched.slots.any { slot ->
            sched.stepsBySlot[slot.id].orEmpty().isNotEmpty()
        }
        com.xunting.domain.onboarding.HomeOnboardingGuidePolicy.evaluate(
            com.xunting.domain.onboarding.HomeOnboardingInput(
                stateLoaded = stateLoaded,
                onboardingCompleted = completed == true,
                requiredPermissionsAllGranted = requiredPermissionsOk,
                hasLocalAudioResources = hasLocal,
                hasCloudMounts = hasCloud,
                hasExistingPlans = hasPlans,
                hasEffectiveScheduleSlotWithSteps = hasEffectiveSlot
            )
        )
    }.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        com.xunting.domain.onboarding.HomeOnboardingDecision(
            step = com.xunting.domain.onboarding.HomeOnboardingStep.NONE,
            banner = null,
            shouldMarkCompleted = false,
            suppressPermissionAlertBanner = false
        )
    )

    // 冷启动恢复会话门禁（与 XuntingPlaybackService.isRestoringSession 联动，防止初始空态误覆盖）
    private val _isRestoringSession = MutableStateFlow(false)
    val isRestoringSession: StateFlow<Boolean> = _isRestoringSession.asStateFlow()

    init {
        // 保证全新安装打开「远程控制」页前已生成并落盘随机 4 位 PIN
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.ensurePin() }
        }
        refreshDeviceHealth()
        maybeShowPermissionWizardOnFirstRun()
        // 首页 3 步上手引导：读取持久化完成标记、观察结果并在完成/老用户豁免时自动落库
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.homeOnboardingCompletedFlow.collect { done ->
                _homeOnboardingCompleted.value = done
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            homeOnboardingDecision
                .map { it.shouldMarkCompleted }
                .distinctUntilChanged()
                .collect { shouldMark ->
                    if (shouldMark) {
                        runCatching { app.preferences.setHomeOnboardingCompleted(true) }
                    }
                }
        }
        // OpenList 首次就绪后静默刷新一次挂载快照，确保已绑定网盘的用户不会误停在「上手 2/3」
        viewModelScope.launch {
            var queriedOnce = false
            openListState
                .map { it.alive }
                .distinctUntilChanged()
                .collect { alive ->
                    if (alive && !queriedOnce) {
                        queriedOnce = true
                        refreshCloudMounts(silent = true)
                    }
                }
        }
        viewModelScope.launch(Dispatchers.IO) {
            app.slotScheduler.scheduleNext()
        }
        // 冷启动预检测：若服务尚未完成同步但 DataStore 已存有实时播放现场，先开启门禁等待服务还原
        viewModelScope.launch(Dispatchers.IO) {
            if (PlaybackHub.state.value.activeTrack == null) {
                val raw = runCatching { app.preferences.readPlaybackQueueSnapshot() }.getOrNull()
                if (!raw.isNullOrBlank()) {
                    _isRestoringSession.value = true
                    try {
                        PlaybackHub.activeService?.reloadPersistedSessionIfIdle()
                    } finally {
                        _isRestoringSession.value = false
                    }
                }
            }
        }
        // 单源响应式：本地 UI 只订阅统一排课快照，不再依赖按钮后的一次性刷新
        viewModelScope.launch(Dispatchers.IO) {
            combine(
                app.scheduleSnapshotRepository.snapshotFlow,
                app.database.folderDao().observeAllFolders(),
                app.database.trackDao().observeFolderIdsWithLocalFiles()
            ) { snapshot, folders, localFolderIds ->
                val localIds = localFolderIds.toSet()
                val nextSlotCachedReady = snapshot.nextSlotId?.let { slotId ->
                    val folderBySourceAndPath = folders.associateBy {
                        "${com.xunting.data.model.LibrarySource.normalize(it.source)}|${it.relativePath.trim('/')}"
                    }
                    val planById = snapshot.plans.associateBy { it.id }
                    val enabledSteps = snapshot.stepsBySlot[slotId].orEmpty().filter { it.enabled }
                    var cached = 0
                    var total = 0
                    enabledSteps.forEach { step ->
                        val plan = planById[step.planId] ?: return@forEach
                        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
                        val folder = folderBySourceAndPath["$planSource|${plan.sourceUri.trim('/')}"]
                            ?: return@forEach
                        val tracks = app.database.trackDao().getByFolderAndSource(folder.id, planSource)
                        total += tracks.size
                        cached += tracks.count { it.isCached == 1 }
                    }
                    if (total > 0) "$cached/$total" else null
                }
                val strategyStates = app.database.strategyStateDao().getAll()
                val roundsByPlan = strategyStates.associate { st ->
                    st.scheduleItemId to com.xunting.domain.schedule.SlidingRoundsCodec.decode(st.dailyQueueSnapshotJson)
                }
                val ebbDatesByPlan = strategyStates.mapNotNull { st ->
                    st.lastAdvanceDate?.takeIf { it.isNotBlank() }?.let { st.scheduleItemId to it }
                }.toMap()
                val planTrackCounts = snapshot.plans.associate { plan ->
                    val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
                    val folder = folders.firstOrNull {
                        com.xunting.data.model.LibrarySource.normalize(it.source) == planSource &&
                            it.relativePath.trim('/') == plan.sourceUri.trim('/')
                    }
                    val count = if (folder != null) {
                        com.xunting.domain.compiler.PlanTrackSelection.apply(
                            plan,
                            app.database.trackDao().getByFolderAndSource(folder.id, planSource)
                        ).size
                    } else {
                        0
                    }
                    plan.id to count
                }
                ScheduleUiState(
                    control = snapshot.control,
                    configs = snapshot.configs,
                    slots = snapshot.slots,
                    stepsBySlot = snapshot.stepsBySlot,
                    plans = snapshot.plans,
                    planTrackCounts = planTrackCounts,
                    slidingRoundsByPlan = roundsByPlan,
                    ebbinghausLastAdvanceDateByPlan = ebbDatesByPlan,
                    nextTriggerAt = snapshot.nextTriggerAt,
                    nextSlotId = snapshot.nextSlotId,
                    nextSlotCachedReady = nextSlotCachedReady,
                    playableAlbumIds = folders
                        .filter { it.isAlbum == 1 && it.id in localIds }
                        .map { it.id }
                        .toSet(),
                    visibleFolderIds = visibleLocalFolderIds(folders, localIds),
                    customModeName = snapshot.customModeName
                )
            }.collect {
                _scheduleUi.value = it
                _scheduleSnapshotLoaded.value = true
            }
        }
        // 轻量订阅 strategy_states 变化，仅更新 App 端计划卡片的「第 X/Y 遍」展示，不触发远端心跳广播
        viewModelScope.launch {
            app.database.strategyStateDao().observeAll().collect { list ->
                val map = list.associate { st ->
                    st.scheduleItemId to com.xunting.domain.schedule.SlidingRoundsCodec.decode(st.dailyQueueSnapshotJson)
                }
                val ebbDatesByPlan = list.mapNotNull { st ->
                    st.lastAdvanceDate?.takeIf { it.isNotBlank() }?.let { st.scheduleItemId to it }
                }.toMap()
                _scheduleUi.value = _scheduleUi.value.copy(
                    slidingRoundsByPlan = map,
                    ebbinghausLastAdvanceDateByPlan = ebbDatesByPlan
                )
            }
        }
        // 下载任务状态变化时：同步本地任务快照；终态变化且网盘页已加载时刷新目录 isCached 状态
        viewModelScope.launch(Dispatchers.IO) {
            app.database.downloadTaskDao().observeAll().collect { tasks ->
                _downloadTasks.value = tasks.map { it.toDto() }
            }
        }
        viewModelScope.launch(Dispatchers.IO) {
            var lastTerminalSignature = ""
            var primed = false
            app.database.downloadTaskDao().observeAll()
                .map { tasks ->
                    tasks.filter {
                        it.status == com.xunting.data.db.DownloadStatus.COMPLETED ||
                            it.status == com.xunting.data.db.DownloadStatus.FAILED ||
                            it.status == com.xunting.data.db.DownloadStatus.CANCELLED
                    }.joinToString(",") { "${it.id}:${it.status}:${it.downloadedBytes}" }
                }
                .distinctUntilChanged()
                .collect { signature ->
                    if (primed && signature != lastTerminalSignature && _netdiskLibrary.value.loaded) {
                        loadCloudDir(_netdiskLibrary.value.path)
                    }
                    primed = true
                    lastTerminalSignature = signature
                }
        }
    }

    fun clearToast() {
        _toastMessage.value = null
    }

    fun showToast(message: String) {
        _toastMessage.value = message
    }

    fun refreshKeepAliveStatus() {
        val latest = KeepAliveHelper.inspectStatus(app)
        val exactAlarmNewlyGranted = !lastCanScheduleExactAlarms && latest.canScheduleExactAlarms
        lastCanScheduleExactAlarms = latest.canScheduleExactAlarms
        _keepAliveStatus.value = latest
        // 用户从系统设置授予精准闹钟权限后回到前台，立即将此前回落的非精准闹钟升级重排为 setAlarmClock
        if (exactAlarmNewlyGranted) {
            viewModelScope.launch(Dispatchers.IO) {
                runCatching { app.slotScheduler.scheduleNext() }
            }
        }
    }

    /** 异步刷新本机电量、温度、充电态与剩余存储，供播控页设备体检卡展示 */
    fun refreshDeviceHealth() {
        viewModelScope.launch(Dispatchers.IO) {
            val batteryIntent = runCatching {
                app.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
            }.getOrNull()
            val level = batteryIntent?.getIntExtra(BatteryManager.EXTRA_LEVEL, -1) ?: -1
            val scale = batteryIntent?.getIntExtra(BatteryManager.EXTRA_SCALE, 100) ?: 100
            val pct = if (level >= 0 && scale > 0) (level * 100) / scale else 0
            val status = batteryIntent?.getIntExtra(BatteryManager.EXTRA_STATUS, -1) ?: -1
            val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
                status == BatteryManager.BATTERY_STATUS_FULL
            val tempRaw = batteryIntent?.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 0) ?: 0
            val tempC = tempRaw / 10.0
            val freeGb = runCatching { app.telemetryBuilder.readFreeStorageGb() }.getOrDefault(0.0)
            val totalGb = runCatching { app.telemetryBuilder.readTotalStorageGb() }.getOrDefault(0.0)
            _deviceHealthUi.value = DeviceHealthUiState(
                batteryPct = pct.coerceIn(0, 100),
                batteryTempC = tempC,
                charging = charging,
                freeStorageGb = freeGb,
                totalStorageGb = totalGb
            )
        }
    }

    // ==================== 本地熏听账本桥接（批次 3 二级页复用） ====================

    fun loadLedgerStats(roleFilter: String? = null) {
        val normalized = roleFilter?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(ChildRolePolicy.ALL_FILTER, ignoreCase = true) }
        ledgerStatsJob?.cancel()
        val job = viewModelScope.launch(Dispatchers.IO) {
            _ledgerLoading.value = true
            try {
                val stats = app.commandRouter.computeStatsForApi(normalized)
                _ledgerStats.value = stats
                _ledgerStatsRoleFilter.value = normalized
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _toastMessage.value = "加载账本失败：${t.message ?: "请稍后重试"}"
            } finally {
                if (coroutineContext[Job] === ledgerStatsJob) {
                    _ledgerLoading.value = false
                }
            }
        }
        ledgerStatsJob = job
    }

    fun loadLedgerDayLogs(dateStr: String, roleFilter: String? = null) {
        val normalized = roleFilter?.trim()
            ?.takeIf { it.isNotEmpty() && !it.equals(ChildRolePolicy.ALL_FILTER, ignoreCase = true) }
        ledgerDayLogsJob?.cancel()
        val job = viewModelScope.launch(Dispatchers.IO) {
            _ledgerDayLogsLoading.value = true
            try {
                _ledgerDayLogs.value = app.commandRouter.computeDayLogsForApi(dateStr, normalized)
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                _toastMessage.value = "加载当日明细失败：${t.message ?: "请稍后重试"}"
            } finally {
                if (coroutineContext[Job] === ledgerDayLogsJob) {
                    _ledgerDayLogsLoading.value = false
                }
            }
        }
        ledgerDayLogsJob = job
    }

    /** 与 RemoteCommandRouter UPDATE_PLAY_LOG_ROLES 严格同口径 */
    fun updatePlayLogRoles(
        logId: Long,
        roleIds: List<String>,
        onUpdated: (() -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val normalized = ChildRolePolicy.normalizeRoleIds(roleIds)
                app.database.playLogDao().getById(logId) ?: error("账本记录不存在")
                app.database.playLogDao().updateRoleIds(logId, ChildRolePolicy.encodeRoleIds(normalized))
                app.notifyRemoteChannels(pushSchedules = false)
                app.autoBackupManager.requestAutoBackup("local_play_log_roles")
            }.onSuccess {
                withContext(Dispatchers.Main.immediate) { onUpdated?.invoke() }
            }.onFailure { err ->
                _toastMessage.value = "更新归属失败：${err.message ?: "请稍后重试"}"
            }
        }
    }

    /** 与 RemoteCommandRouter deletePlayLogSafely 严格同口径：仅已完播记录删后才减 playCount */
    fun deletePlayLog(
        logId: Long,
        onDeleted: (() -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.database.withTransaction {
                    val existing = app.database.playLogDao().getById(logId) ?: return@withTransaction false
                    val affected = app.database.playLogDao().deleteById(logId)
                    if (affected > 0 && existing.completed == 1) {
                        app.database.trackDao().decrementPlayCountSafely(existing.trackId)
                    }
                    affected > 0
                }
            }.onSuccess { deleted ->
                if (deleted) {
                    app.notifyRemoteChannels(pushSchedules = false)
                    app.autoBackupManager.requestAutoBackup("local_delete_play_log")
                    withContext(Dispatchers.Main.immediate) { onDeleted?.invoke() }
                } else {
                    _toastMessage.value = "记录不存在或已被删除"
                }
            }.onFailure { err ->
                _toastMessage.value = "删除记录失败：${err.message ?: "请稍后重试"}"
            }
        }
    }

    /**
     * 首次全新安装启动时检查关键权限：
     * - 全新安装且存在关键权限缺失 → 弹出一次轻量向导；
     * - 老用户覆盖升级（或关键权限已齐）→ 不打扰，直接标记已处理；
     * - 用户点击「跳过，稍后在设置里处理」或「完成」后不再自动弹出，设置内可随时复查。
     */
    private fun maybeShowPermissionWizardOnFirstRun() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                if (app.preferences.isPermissionWizardHandled()) return@runCatching
                if (!app.isFreshInstallAtLaunch) {
                    app.preferences.setPermissionWizardHandled(true)
                    return@runCatching
                }
                val latest = KeepAliveHelper.inspectStatus(app)
                _keepAliveStatus.value = latest
                val items = PermissionChecklistPolicy.evaluate(latest.toPermissionSnapshot())
                if (PermissionChecklistPolicy.missingRequiredCount(items) == 0) {
                    app.preferences.setPermissionWizardHandled(true)
                } else {
                    _permissionWizardVisible.value = true
                }
            }
        }
    }

    fun dismissPermissionWizard() {
        _permissionWizardVisible.value = false
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.setPermissionWizardHandled(true) }
        }
        // 向导完成/跳过关闭时立即重检权限；若已获权则静默创建根目录并触发一次本地音频扫描
        onAppForegrounded()
    }

    /** 手动检查更新：拉取 version.json?v=<versionName> 对比 versionCode；成功时同步刷新 24h 静默检查时间戳 */
    fun checkAppUpdate() {
        if (_updateCheckState.value is UpdateCheckUiState.Checking) return
        _updateCheckState.value = UpdateCheckUiState.Checking
        viewModelScope.launch(Dispatchers.IO) {
            val result = AppUpdateChecker.checkWithFetch(BuildConfig.VERSION_CODE) {
                fetchVersionManifestJson()
            }
            if (result is UpdateCheckResult.UpToDate || result is UpdateCheckResult.UpdateAvailable) {
                runCatching { app.preferences.setLastUpdateCheckAtMs(System.currentTimeMillis()) }
            }
            _updateCheckState.value = UpdateCheckUiState.Done(result)
        }
    }

    /**
     * 24 小时静默检查更新（对接 Worker 零隐私统计）：
     * - 仅在距上次成功检查满 24h 时后台拉取 `version.json?v=<versionName>`；
     * - 绝不阻塞主线程/播放/闹钟，不弹 Toast/Dialog；
     * - 失败仅记录 1 小时进程内冷却，不污染关于页错误提示。
     */
    fun maybeCheckAppUpdateSilently() {
        if (_updateCheckState.value is UpdateCheckUiState.Checking) return
        if (!silentUpdateCheckRunning.compareAndSet(false, true)) return
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val nowMs = System.currentTimeMillis()
                val lastFailMs = lastSilentUpdateFailAtMs
                if (lastFailMs > 0L && nowMs - lastFailMs in 0L until 3_600_000L) {
                    return@launch
                }
                val lastCheckedAtMs = runCatching { app.preferences.getLastUpdateCheckAtMs() }.getOrDefault(0L)
                if (!AppUpdateChecker.shouldRunSilentCheck(lastCheckedAtMs, nowMs)) {
                    return@launch
                }
                val result = AppUpdateChecker.checkWithFetch(BuildConfig.VERSION_CODE) {
                    fetchVersionManifestJson()
                }
                when (result) {
                    is UpdateCheckResult.UpdateAvailable -> {
                        runCatching { app.preferences.setLastUpdateCheckAtMs(nowMs) }
                        if (_updateCheckState.value !is UpdateCheckUiState.Checking) {
                            _updateCheckState.value = UpdateCheckUiState.Done(result)
                        }
                    }
                    is UpdateCheckResult.UpToDate -> {
                        runCatching { app.preferences.setLastUpdateCheckAtMs(nowMs) }
                        val currentDone = (_updateCheckState.value as? UpdateCheckUiState.Done)?.result
                        if (currentDone is UpdateCheckResult.UpdateAvailable) {
                            _updateCheckState.value = UpdateCheckUiState.Idle
                        }
                    }
                    is UpdateCheckResult.Failed -> {
                        lastSilentUpdateFailAtMs = nowMs
                    }
                }
            } finally {
                silentUpdateCheckRunning.set(false)
            }
        }
    }

    private fun fetchVersionManifestJson(): String? {
        val client = okhttp3.OkHttpClient.Builder()
            .connectTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .readTimeout(4, java.util.concurrent.TimeUnit.SECONDS)
            .callTimeout(8, java.util.concurrent.TimeUnit.SECONDS)
            .build()
        val manifestUrl = AppUpdateChecker.buildManifestUrl(
            AppBrandConfig.VERSION_MANIFEST_URL,
            BuildConfig.VERSION_NAME
        )
        val request = okhttp3.Request.Builder()
            .url(manifestUrl)
            .header("Cache-Control", "no-cache")
            .build()
        client.newCall(request).execute().use { resp ->
            if (!resp.isSuccessful) return null
            return resp.body?.string()
        }
    }

    // ==================== 播放服务交互 ====================

    private fun withPlaybackService(
        fallbackAction: String? = null,
        block: (XuntingPlaybackService) -> Unit
    ) {
        val svc = PlaybackHub.activeService
        if (svc != null) {
            block(svc)
            return
        }
        val intent = Intent(app, XuntingPlaybackService::class.java).apply {
            if (!fallbackAction.isNullOrBlank()) action = fallbackAction
        }
        runCatching { ContextCompat.startForegroundService(app, intent) }
        if (!fallbackAction.isNullOrBlank()) {
            // 带有显式服务动作时已通过 onStartCommand 投递执行，避免重复调用
            return
        }
        viewModelScope.launch {
            repeat(25) {
                delay(100L)
                val ready = PlaybackHub.activeService
                if (ready != null) {
                    block(ready)
                    return@launch
                }
            }
            _toastMessage.value = "播放服务启动中，请稍后再试"
        }
    }

    fun togglePlayPause() = withPlaybackService(
        fallbackAction = com.xunting.media.PlaybackControlReceiver.ACTION_PLAY_PAUSE
    ) { it.togglePlayPause() }
    fun nextTrack() = withPlaybackService { it.nextTrack() }
    fun previousTrack() = withPlaybackService { it.previousTrack() }
    fun playQueueItem(index: Int) = withPlaybackService { it.playQueueItemAt(index) }
    fun clearPlaybackQueue() = withPlaybackService { it.clearQueue() }
    fun setSleepTimer(minutes: Int) = withPlaybackService { it.setSleepTimer(minutes) }
    fun setSleepTimerFinishTrack() = withPlaybackService { it.setSleepTimerFinishCurrentTrack() }
    fun cancelSleepTimer() = withPlaybackService { it.cancelSleepTimer() }
    // 告警条只保存在状态中心，关闭它不依赖播放服务在场
    fun clearAlert() = PlaybackHub.clearAlert()
    fun pauseTemporarily(minutes: Int, allowToggleOff: Boolean = true) {
        val service = PlaybackHub.activeService
        if (service != null) {
            service.pauseTemporarily(minutes, allowToggleOff)
        } else {
            showToast("当前未在播放")
        }
    }
    fun cancelTempPause(resumeImmediately: Boolean) {
        if (resumeImmediately) {
            PlaybackHub.activeService?.resumePlayback() ?: togglePlayPause()
        } else {
            PlaybackHub.activeService?.pausePlayback(saveDailySnapshot = false)
            showToast("已取消自动续播")
        }
    }
    fun rewind10s() = withPlaybackService { it.rewindByMs(10_000L) }
    fun rewind8s() = withPlaybackService { it.rewindByMs(8_000L) }
    fun seekTo(posMs: Long) = withPlaybackService { it.seekToMs(posMs) }
    fun setSpeed(speed: Float) = withPlaybackService { it.setManualSpeed(speed) }
    fun adjustSpeed(delta: Float) = withPlaybackService {
        val next = (kotlin.math.round((playbackState.value.speed + delta) * 20f) / 20f).coerceIn(0.5f, 2.0f)
        it.setManualSpeed(next)
    }
    fun toggleAbLoop() = withPlaybackService { it.toggleAbLoopPoint() }
    fun setVolume(percent: Int) = withPlaybackService { it.setVolumePercent(percent) }
    fun playFolder(folderId: Long) = withPlaybackService {
        it.playFolder(folderId, source = com.xunting.data.model.LibrarySource.LOCAL)
    }
    fun playTrack(trackId: Long) = withPlaybackService {
        it.playTrack(trackId, source = com.xunting.data.model.LibrarySource.LOCAL)
    }

    // ==================== 本地目录浏览与扫描 ====================

    fun openFolder(folderId: Long?) {
        _currentFolderId.value = folderId
    }

    fun navigateUp() {
        val currentId = _currentFolderId.value ?: return
        val current = allFolders.value.firstOrNull { it.id == currentId }
        _currentFolderId.value = current?.parentId
    }

    fun scanLocalLibrary() {
        viewModelScope.launch {
            val root = settings.value.rootDirPath
            val res = app.mediaScanner.scanRoot(root)
            if (res.lastError != null) {
                _toastMessage.value = res.lastError
            } else {
                runCatching { app.preferences.markSourceSplitLocalScanDone() }
                _toastMessage.value = "扫描完成：${res.foldersFound} 个目录，${res.tracksFound} 首音频"
                app.notifyRemoteChannels(pushSchedules = true)
                checkPendingRestoreAfterScan()
            }
        }
    }

    /** 本地资源页顶部刷新：物理目录重扫并同步列表 */
    fun refreshLocalLibrary() = scanLocalLibrary()

    /**
     * 严格执行「存储权限已授予 → 首次本地目录扫描入库完成 → 检测外置共享备份并弹窗恢复」时序：
     * - 未授权 MANAGE_EXTERNAL_STORAGE 时静默等待，不误解除待恢复锁，防止后续空库覆写备份；
     * - 一旦授权回到前台，先自动完成一次本地目录扫描入库，再检查 `/sdcard/Xunting/_backup/auto_backup_latest.json`。
     */
    fun onAppForegrounded() {
        refreshKeepAliveStatus()
        refreshDeviceHealth()
        app.localFallbackServer.refreshLanUrl()
        // 前台恢复时旁路触发低频网盘凭证巡检（受 30 分钟冷却与 OpenList 就绪保护）
        app.triggerCloudAuthActiveInspectAsync()
        // 前台恢复时旁路触发 24 小时静默检查更新（仅传版本号，零设备标识，绝不弹窗）
        maybeCheckAppUpdateSilently()
        val hasAccess = KeepAliveHelper.hasAllFilesAccess(app)
        val previous = lastLocalFileAccessGranted
        lastLocalFileAccessGranted = hasAccess
        val justGranted = hasAccess && previous == false
        if (!hasAccess) return
        if (initialScanRestoreCheckRunning) return
        initialScanRestoreCheckRunning = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val root = app.preferences.getSettings().rootDirPath
                // 获权后静默确保根目录存在
                runCatching { java.io.File(root).mkdirs() }
                val needScan = justGranted || !app.preferences.isSourceSplitLocalScanDone()
                if (needScan) {
                    val scanRes = app.mediaScanner.scanRoot(root)
                    if (scanRes.lastError == null) app.preferences.markSourceSplitLocalScanDone()
                    if (scanRes.lastError != null) return@launch
                }
                // 本地扫描入库完成后检测外置共享备份，保证目录 ID 已建立
                if (app.preferences.isAutoBackupRestoreResolved()) return@launch
                if (_pendingRestoreDialog.value != null) return@launch
                val summary = app.autoBackupManager.inspectPendingRestoreAfterScan()
                if (summary != null) {
                    _pendingRestoreDialog.value = summary
                }
            } finally {
                initialScanRestoreCheckRunning = false
            }
        }
    }

    /** 进入资源库时兜底：升级后尚未补扫过本地目录则自动扫描一次（权限未授予则等待下次进入/前台） */
    fun ensureSourceSplitLocalScan() {
        if (scanProgress.value.scanning) return
        viewModelScope.launch(Dispatchers.IO) {
            if (app.preferences.isSourceSplitLocalScanDone()) return@launch
            if (!KeepAliveHelper.hasAllFilesAccess(app)) return@launch
            val root = app.preferences.getSettings().rootDirPath
            val res = app.mediaScanner.scanRoot(root)
            if (res.lastError == null) {
                app.preferences.markSourceSplitLocalScanDone()
                app.notifyRemoteChannels(pushSchedules = true)
            }
        }
    }

    private suspend fun checkPendingRestoreAfterScan() {
        if (!KeepAliveHelper.hasAllFilesAccess(app)) return
        val summary = app.autoBackupManager.inspectPendingRestoreAfterScan()
        if (summary != null) {
            _pendingRestoreDialog.value = summary
        }
    }

    /** 自动恢复与手动恢复共用的恢复后置同步链路 */
    private suspend fun onBackupRestoredSuccess(syncAutoBackupState: Boolean) {
        if (syncAutoBackupState) {
            app.autoBackupManager.onExternalRestoreCompleted()
        }
        app.slotScheduler.scheduleNext()
        // 若备份包含实时播放现场快照，空闲时立刻装载到播放器与首页 UI（暂停态）
        PlaybackHub.activeService?.reloadPersistedSessionIfIdle()
        app.notifyRemoteChannels(pushSchedules = true)
    }

    fun confirmRestoreFromAutoBackup() {
        if (_restoreBusy.value) return
        _restoreBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                app.autoBackupManager.restoreLatestBackup()
                    .onSuccess { summary ->
                        _pendingRestoreDialog.value = null
                        onBackupRestoredSuccess(syncAutoBackupState = false)
                        _toastMessage.value = "已恢复 ${summary.planCount} 个计划、${summary.playLogCount} 条熏听记录与全部播放进度"
                    }
                    .onFailure { err ->
                        _toastMessage.value = "恢复失败：${friendlyBackupError(err, defaultMessage = "请检查存储权限后重试")}"
                    }
            } finally {
                _restoreBusy.value = false
            }
        }
    }

    fun dismissPendingRestore() {
        viewModelScope.launch(Dispatchers.IO) {
            app.autoBackupManager.dismissPendingRestore()
            _pendingRestoreDialog.value = null
        }
    }

    fun updateFolderDefaultSpeed(folderId: Long, speed: Float?) {
        viewModelScope.launch(Dispatchers.IO) {
            app.database.folderDao().updateDefaultSpeed(folderId, speed)
            app.autoBackupManager.requestAutoBackup("folder_speed")
            _toastMessage.value = if (speed == null) "已恢复继承全局倍速" else "目录默认倍速已设为 ${speed}x"
        }
    }

    // ==================== 网盘资源浏览 / 缓存 / 排课（NETDISK 显式来源） ====================

    fun switchLibrarySource(source: String) {
        val normalized = com.xunting.data.model.LibrarySource.normalize(source)
        _librarySource.value = normalized
        if (normalized == com.xunting.data.model.LibrarySource.NETDISK) {
            loadCloudDir(_netdiskLibrary.value.path.ifBlank { "/" })
        }
    }

    fun loadCloudDir(
        path: String = _netdiskLibrary.value.path,
        forceRefresh: Boolean = false
    ) {
        val normalized = com.xunting.sync.WebDavXmlParser.normalizeRemotePath(path.ifBlank { "/" })
        val isSamePath = normalized == _netdiskLibrary.value.path
        _netdiskLibrary.value = _netdiskLibrary.value.copy(
            path = normalized,
            loading = true,
            entries = if (isSamePath) _netdiskLibrary.value.entries else emptyList(),
            error = null
        )
        viewModelScope.launch(Dispatchers.IO) {
            try {
                var source = app.webDavClient.getDefaultSource()
                if (source == null) {
                    // 全新安装本机 OpenList 源可能尚未绑定凭据：先自动自举，绝不拿空账密直接打 /dav
                    val authRes = app.openListBootstrap.authenticate()
                    if (authRes.isFailure) {
                        _netdiskLibrary.value = _netdiskLibrary.value.copy(
                            path = normalized,
                            loading = false,
                            entries = emptyList(),
                            error = authRes.exceptionOrNull()?.message
                                ?: "网盘服务正在启动，请稍后重试",
                            loaded = false
                        )
                        return@launch
                    }
                    source = app.webDavClient.getDefaultSource()
                }
                if (source == null) {
                    _netdiskLibrary.value = _netdiskLibrary.value.copy(
                        path = normalized,
                        loading = false,
                        entries = emptyList(),
                        error = null,
                        loaded = true
                    )
                    return@launch
                }
                if (com.xunting.sync.OpenListBootstrapPolicy.isLocalOpenListUrl(source.baseUrl) &&
                    app.openListBootstrap.isRateLimitCircuitOpen()
                ) {
                    error(com.xunting.sync.OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE)
                }
                val entries = app.webDavClient.listDirectory(
                    source = source,
                    remotePath = normalized,
                    forceRefresh = forceRefresh
                )
                // 用最新目录结果整体覆盖 App 侧该路径的内存快照，避免残留旧条目
                _netdiskLibrary.value = _netdiskLibrary.value.copy(
                    path = normalized,
                    loading = false,
                    entries = entries,
                    error = null,
                    loaded = true
                )
            } catch (t: Throwable) {
                _netdiskLibrary.value = _netdiskLibrary.value.copy(
                    path = normalized,
                    loading = false,
                    entries = emptyList(),
                    error = t.message ?: "无法连接网盘服务",
                    loaded = false
                )
            }
        }
    }

    /** 显式点击刷新：穿透本机 OpenList 30 分钟目录缓存并覆盖内存快照 */
    fun refreshCloudDir() = loadCloudDir(_netdiskLibrary.value.path, forceRefresh = true)

    fun openCloudDir(entry: com.xunting.sync.WebDavEntry) {
        if (entry.isDirectory) loadCloudDir(entry.remotePath)
    }

    /** 不递归预扫描：仅检查/播放当前网盘目录直属音频，纯父目录给出轻提示 */
    fun playCloudEntry(entry: com.xunting.sync.WebDavEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在系统设置挂载网盘"
                return@launch
            }
            runCatching {
                if (entry.isDirectory) {
                    val tracks = app.webDavClient.syncCloudFolderToDb(source, entry.remotePath, recursive = false)
                    val playable = tracks.filter {
                        com.xunting.domain.library.LocalLibraryPolicy.isPlayableNetdiskTrack(it)
                    }
                    if (playable.isEmpty()) {
                        _toastMessage.value = "该目录下暂无直属音视频，请进入子目录操作"
                        return@launch
                    }
                    val folderId = playable.first().folderId
                    withContext(Dispatchers.Main.immediate) {
                        withPlaybackService {
                            it.playFolder(
                                folderId = folderId,
                                source = com.xunting.data.model.LibrarySource.NETDISK
                            )
                        }
                    }
                    _toastMessage.value = "已发送网盘播放指令"
                } else {
                    val track = app.webDavClient.syncSingleCloudFileToDb(source, entry)
                    withContext(Dispatchers.Main.immediate) {
                        withPlaybackService {
                            it.playTrack(
                                trackId = track.id,
                                source = com.xunting.data.model.LibrarySource.NETDISK
                            )
                        }
                    }
                    _toastMessage.value = "正在播放网盘音频：${entry.name}"
                }
            }.onFailure {
                _toastMessage.value = "网盘播放失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun cacheCloudEntry(entry: com.xunting.sync.WebDavEntry) {
        if (!entry.isDirectory) {
            cacheSingleCloudFile(entry)
            return
        }
        if (_cloudCacheScanningPath.value == entry.remotePath) {
            cancelCloudCacheScan()
            return
        }
        cacheScanJob?.cancel()
        val generation = ++cacheScanGeneration
        _cloudCacheScanningPath.value = entry.remotePath
        cacheScanJob = viewModelScope.launch(Dispatchers.IO) {
            try {
                val source = app.webDavClient.getDefaultSource()
                if (source == null) {
                    _toastMessage.value = "请先在系统设置挂载网盘"
                    return@launch
                }
                val preview = app.downloadManager.previewCloudCacheDir(
                    source = source,
                    remotePath = entry.remotePath
                )
                if (generation != cacheScanGeneration) return@launch
                when {
                    preview.scannedMediaFiles == 0 -> {
                        _toastMessage.value = "该目录及子目录下暂无可缓存音视频"
                    }
                    preview.pendingCount == 0 -> {
                        _toastMessage.value = "该目录已全部缓存"
                        if (_netdiskLibrary.value.loaded) loadCloudDir(_netdiskLibrary.value.path)
                    }
                    !preview.needsConfirm -> {
                        val result = app.downloadManager.cacheCloudDir(
                            source = source,
                            remotePath = entry.remotePath,
                            recursive = true
                        )
                        refreshDownloadTasksNow()
                        _toastMessage.value = result.message.ifBlank {
                            "已加入 ${result.enqueuedCount} 个文件到缓存队列"
                        }
                        if (_netdiskLibrary.value.loaded) loadCloudDir(_netdiskLibrary.value.path)
                    }
                    else -> {
                        _cachePreviewDialog.value = CloudCachePreviewDialogState(
                            entry = entry,
                            preview = preview
                        )
                    }
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                if (generation == cacheScanGeneration) {
                    _toastMessage.value = "扫描网盘目录失败：${t.message ?: "网络异常"}"
                }
            } finally {
                if (generation == cacheScanGeneration) {
                    _cloudCacheScanningPath.value = null
                    cacheScanJob = null
                }
            }
        }
    }

    fun cancelCloudCacheScan() {
        cacheScanGeneration++
        cacheScanJob?.cancel()
        cacheScanJob = null
        _cloudCacheScanningPath.value = null
        _toastMessage.value = "已取消目录扫描"
    }

    fun dismissCloudCachePreview() {
        _cachePreviewDialog.value = null
    }

    fun confirmCloudCachePreview() {
        val dialog = _cachePreviewDialog.value ?: return
        _cachePreviewDialog.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在系统设置挂载网盘"
                return@launch
            }
            runCatching {
                val result = app.downloadManager.cacheCloudDir(
                    source = source,
                    remotePath = dialog.entry.remotePath,
                    recursive = true,
                    maxDepth = com.xunting.sync.CloudCachePlanner.HARD_MAX_DEPTH,
                    maxFiles = com.xunting.sync.CloudCachePlanner.HARD_MAX_FILES
                )
                refreshDownloadTasksNow()
                _toastMessage.value = result.message.ifBlank {
                    "已加入 ${result.enqueuedCount} 个文件到缓存队列"
                }
                if (_netdiskLibrary.value.loaded) loadCloudDir(_netdiskLibrary.value.path)
            }.onFailure {
                _toastMessage.value = "加入缓存队列失败：${it.message ?: "网络异常"}"
            }
        }
    }

    private fun cacheSingleCloudFile(entry: com.xunting.sync.WebDavEntry) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在系统设置挂载网盘"
                return@launch
            }
            runCatching {
                val track = app.webDavClient.syncSingleCloudFileToDb(source, entry)
                val added = app.downloadManager.enqueueTracks(
                    tracks = listOf(track),
                    priority = com.xunting.sync.DownloadManager.PRIORITY_MANUAL,
                    sourceIdOverride = source.id
                )
                refreshDownloadTasksNow()
                _toastMessage.value = if (added > 0) {
                    "已加入缓存队列：${entry.name}"
                } else {
                    "该曲目已缓存或已在缓存队列"
                }
                if (_netdiskLibrary.value.loaded) loadCloudDir(_netdiskLibrary.value.path)
            }.onFailure {
                _toastMessage.value = "加入缓存队列失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun addCloudEntryToPlan(entry: com.xunting.sync.WebDavEntry) {
        val dirPath = if (entry.isDirectory) {
            entry.remotePath
        } else {
            entry.remotePath.substringBeforeLast('/', "").ifBlank { "/" }
        }
        val planName = if (entry.isDirectory) entry.name else {
            dirPath.trimEnd('/').substringAfterLast('/').ifBlank { "网盘计划" }
        }
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在系统设置挂载网盘"
                return@launch
            }
            runCatching {
                // 与播放一致：不做父目录递归预扫描，仅同步当前目录直属音频
                val tracks = app.webDavClient.syncCloudFolderToDb(source, dirPath, recursive = false)
                val playable = tracks.filter {
                    com.xunting.domain.library.LocalLibraryPolicy.isPlayableNetdiskTrack(it)
                }
                if (playable.isEmpty()) {
                    _toastMessage.value = "该目录下暂无直属音视频，请进入子目录操作"
                    return@launch
                }
                val folder = app.database.folderDao().getById(playable.first().folderId)
                if (folder == null) {
                    _toastMessage.value = "未找到网盘目录记录"
                    return@launch
                }
                val id = app.database.listeningPlanDao().insert(
                    ListeningPlanEntity(
                        name = planName.ifBlank { folder.name },
                        sourceUri = folder.relativePath,
                        source = com.xunting.data.model.LibrarySource.NETDISK,
                        playMode = PlaybackMode.ALL
                    )
                )
                _pendingPlanEdit.value = id
                app.notifyRemoteChannels(pushSchedules = true)
                refreshScheduleUi()
                _toastMessage.value = "已创建计划「${planName.ifBlank { folder.name }}」，请选择播放模式"
            }.onFailure {
                _toastMessage.value = "加入排课失败：${it.message ?: "网络异常"}"
            }
        }
    }

    // ==================== 本地文件安全删除 ====================

    fun requestDeleteTrack(track: TrackEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val preview = app.localMediaDeletionRepository.previewTrack(track.id)
            if (preview == null) {
                _toastMessage.value = "曲目不存在或已被删除"
                return@launch
            }
            _deleteDialog.value = LocalDeleteDialogState(
                targetName = track.title,
                isFolder = false,
                trackId = track.id,
                folderId = null,
                preview = preview
            )
        }
    }

    fun requestDeleteFolder(folder: FolderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val preview = app.localMediaDeletionRepository.previewFolder(folder.id)
            if (preview == null) {
                _toastMessage.value = "目录不存在或已被删除"
                return@launch
            }
            _deleteDialog.value = LocalDeleteDialogState(
                targetName = folder.name,
                isFolder = true,
                trackId = null,
                folderId = folder.id,
                preview = preview
            )
        }
    }

    /** 路径级本地删除（覆盖任意本地可见文件/非空目录/空目录，含网盘缓存目录） */
    fun requestDeletePath(rawPath: String, displayName: String = rawPath) {
        viewModelScope.launch(Dispatchers.IO) {
            val preview = app.localMediaDeletionRepository.previewPath(rawPath)
            if (preview == null) {
                _toastMessage.value = "目标不存在或路径非法"
                return@launch
            }
            _deleteDialog.value = LocalDeleteDialogState(
                targetName = displayName,
                isFolder = preview.folderCount > 0,
                trackId = null,
                folderId = null,
                preview = preview,
                targetPath = rawPath
            )
        }
    }

    fun dismissDeleteDialog() {
        _deleteDialog.value = null
    }

    fun confirmDelete() {
        val dialog = _deleteDialog.value ?: return
        // 先关闭确认框，避免重复点击触发第二次删除
        _deleteDialog.value = null
        viewModelScope.launch(Dispatchers.IO) {
            val result = when {
                dialog.targetPath != null ->
                    app.localMediaDeletionRepository.deletePath(dialog.targetPath)
                dialog.isFolder ->
                    app.localMediaDeletionRepository.deleteFolder(dialog.folderId ?: return@launch)
                else ->
                    app.localMediaDeletionRepository.deleteTrack(dialog.trackId ?: return@launch)
            }
            // 目录与曲目快照可能变化，立即回推远端状态；若网盘页已加载则同步刷新已缓存状态
            app.mediaScanner.startAsyncDurationProbing()
            refreshDownloadTasksNow()
            if (_netdiskLibrary.value.loaded) loadCloudDir(_netdiskLibrary.value.path)
            app.notifyRemoteChannels(pushSchedules = true)
            _toastMessage.value = buildDeleteResultMessage(result)
        }
    }

    // ==================== 网盘缓存任务管理（单实例 DownloadTaskEngine） ====================

    fun cancelDownloadTask(taskId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val result = app.downloadManager.cancelTask(taskId)
                refreshDownloadTasksNow()
                _toastMessage.value = if (result.cancelled) {
                    "已取消并从列表移除缓存任务"
                } else {
                    "任务已结束或不存在，任务列表已刷新"
                }
                app.notifyRemoteChannels(pushSchedules = false)
            }.onFailure {
                _toastMessage.value = "取消缓存任务失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun retryDownloadTask(taskId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val task = app.downloadManager.retryTask(taskId)
            _toastMessage.value = if (task != null) "已重新排队缓存任务" else "任务不存在或当前不可重试"
            refreshDownloadTasksNow()
            app.notifyRemoteChannels(pushSchedules = false)
        }
    }

    fun deleteDownloadTask(taskId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val result = app.downloadManager.deleteTask(taskId)
                refreshDownloadTasksNow()
                _toastMessage.value = when {
                    result.deleted -> "已移除任务记录（不会删除已缓存的本地文件）"
                    else -> "任务记录已不存在，列表已刷新"
                }
                app.notifyRemoteChannels(pushSchedules = false)
            }.onFailure {
                _toastMessage.value = "移除任务记录失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun clearFinishedDownloadTasks() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.downloadManager.clearFinishedTasks()
                refreshDownloadTasksNow()
                _toastMessage.value = if (count > 0) {
                    "已清空 $count 条历史记录（不会删除已缓存的本地文件）"
                } else {
                    "当前没有可清空的历史记录"
                }
                app.notifyRemoteChannels(pushSchedules = false)
            }.onFailure {
                _toastMessage.value = "清空历史记录失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun retryAllFailedDownloadTasks() {
        viewModelScope.launch(Dispatchers.IO) {
            val count = app.downloadManager.retryAllFailed()
            _toastMessage.value = "已重新排队 $count 条任务"
        }
    }

    /** 一键终止全部 DOWNLOADING / QUEUED 缓存任务，立即中断请求并清理临时文件 */
    fun cancelAllDownloadTasks() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val count = app.downloadManager.cancelAllActiveDownloads()
                refreshDownloadTasksNow()
                _toastMessage.value = if (count > 0) {
                    "已终止并移除 $count 个缓存任务，未完成临时文件已清理"
                } else {
                    "当前没有进行中或排队中的缓存任务"
                }
                app.notifyRemoteChannels(pushSchedules = false)
            }.onFailure {
                _toastMessage.value = "全部终止缓存任务失败：${it.message ?: "网络异常"}"
            }
        }
    }

    private fun buildDeleteResultMessage(result: LocalDeleteResult): String {
        val nothingDone = result.deletedFiles == 0 && result.removedTrackRecords == 0 &&
            result.clearedCacheRecords == 0 && result.removedFolderRecords == 0
        val head = when {
            nothingDone -> "没有可删除的本地文件：这里只有网盘条目，本地未下载"
            result.deletedFiles > 0 -> "已删除 ${result.deletedFiles} 个本地文件，释放 ${formatBytes(result.freedBytes)}"
            else -> "未删除本地文件"
        }
        val details = buildList {
            if (result.removedTrackRecords > 0) add("移除 ${result.removedTrackRecords} 条纯本地曲目")
            if (result.clearedCacheRecords > 0) add("清除 ${result.clearedCacheRecords} 条网盘缓存")
            if (result.removedFolderRecords > 0) add("清理 ${result.removedFolderRecords} 个空目录")
        }
        val tail = if (details.isEmpty()) "" else "；${details.joinToString("，")}"
        val err = if (result.errors.isEmpty()) "" else "；${result.errors.size} 项失败：${result.errors.first()}"
        return head + tail + err
    }

    // ==================== 系统设置更新 ====================

    fun setHeadsetMaxVol(percent: Int) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setHeadsetMaxVolPercent(percent)
    }

    fun setLoudnessNorm(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setLoudnessNormEnabled(enabled)
    }

    fun setAudioFadeEnabled(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setAudioFadeEnabled(enabled)
    }

    fun setSpeakerBoostLevel(level: AudioBoostLevel) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setSpeakerBoostLevel(level)
    }

    fun setBtSpeakerKeepAlive(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setBtSpeakerKeepAliveEnabled(enabled)
    }

    fun setScheduleSpeakerVol(percent: Int) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setSpeakerDefaultVolPercent(percent)
        _toastMessage.value = "排课外放音量已设为 ${percent.coerceIn(0, 100)}%"
    }

    fun setScheduleHeadsetVol(percent: Int) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setScheduleHeadsetVolPercent(percent)
        _toastMessage.value = "排课耳机音量已设为 ${percent.coerceIn(0, 100)}%"
    }

    fun setSoftStopMaxOvertime(minutes: Int) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setSoftStopMaxOvertimeMin(minutes)
    }

    fun setLocalWebEnabled(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setLocalWebEnabled(enabled)
    }

    fun setHideLocalWebOnHome(hide: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.setHideLocalWebOnHome(hide)
    }

    fun setRemoteEnabled(enabled: Boolean) = viewModelScope.launch(Dispatchers.IO) {
        if (enabled) app.preferences.ensureRemoteAesKey()
        app.preferences.setRemoteEnabled(enabled)
        _toastMessage.value = if (enabled) "远程控制已开启" else "远程控制已关闭"
    }

    fun setMqttMode(mode: String) = viewModelScope.launch(Dispatchers.IO) {
        val normalized = if (mode == "private") "private" else "pool"
        val current = if (settings.value.mqttMode == "private") "private" else "pool"
        if (normalized == current) return@launch
        app.preferences.ensureRemoteAesKey()
        app.preferences.setMqttMode(normalized)
        _toastMessage.value = if (normalized == "private") "已切换至私有 EMQX 模式" else "已切换至免配置公共节点池"
    }

    fun setPublicWebBaseUrl(url: String) = viewModelScope.launch(Dispatchers.IO) {
        val clean = com.xunting.data.prefs.XuntingPreferences.normalizePublicWebBaseUrl(url)
        app.preferences.setPublicWebBaseUrl(url)
        _toastMessage.value = when {
            clean.isNotBlank() -> "公网遥控页地址已保存"
            url.isNotBlank() -> "地址无效，已恢复内置默认公网地址"
            else -> "已恢复内置默认公网地址"
        }
    }

    fun setPinCode(pin: String) = viewModelScope.launch(Dispatchers.IO) {
        val clean = pin.trim()
        if (clean.isBlank()) {
            _toastMessage.value = "PIN 码不能为空"
            return@launch
        }
        app.preferences.setPinCode(clean)
        _toastMessage.value = "校验 PIN 码已更新"
    }

    fun regenerateRemoteAesKey() = viewModelScope.launch(Dispatchers.IO) {
        app.preferences.regenerateRemoteAesKey()
        _toastMessage.value = "AES-256 加密密钥已重置，请让家人重新扫码配对"
    }

    fun saveEmqxManual(tlsUrl: String, wssUrl: String, username: String, password: String, pin: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.ensureRemoteAesKey()
            app.preferences.saveEmqxConfig(tlsUrl, wssUrl, username, password, pin)
            _toastMessage.value = "远程控制参数已保存，正在尝试建连"
        }
    }

    fun reconnectMqtt() {
        app.mqttBridge.reconnectManually()
    }

    fun switchNextPublicMqttNode() {
        val next = app.mqttBridge.switchToNextPoolNode()
        if (next != null) {
            _toastMessage.value = "正在切换到 ${next.label} (${next.host})"
        } else {
            _toastMessage.value = "请先开启远程控制并选择公共节点池模式"
        }
    }

    /**
     * 生成 v2 URL Hash `#cfg=` 配对链接（兼容公共池模式与私有 EMQX 模式）
     */
    fun buildPairingUrl(): String? {
        val s = settings.value
        if (s.deviceId.isBlank() || !com.xunting.remote.AesGcmCrypto.isValidKeyBase64(s.remoteAesKey)) return null
        val isPrivate = s.mqttMode == com.xunting.remote.MqttNodePool.MODE_PRIVATE
        val broker = if (isPrivate) {
            com.xunting.data.prefs.XuntingPreferences.validatePrivatePairing(s) ?: return null
        } else null
        val lanUrl = localWebState.value.url.ifBlank {
            app.telemetryBuilder.getLocalWifiIpv4()?.let { "http://$it:${LocalFallbackServer.DEFAULT_PORT}" }.orEmpty()
        }
        // 与 /api/info、/api/pairing 共用同一口径：手动填写 > 内置默认公网地址 > 局域网地址
        val remoteUrl = com.xunting.data.prefs.XuntingPreferences.resolveEffectivePublicWebUrl(
            configured = s.publicWebBaseUrl,
            lanUrl = lanUrl
        )
        val pin = s.pin.trim()
        if (pin.isEmpty()) return null
        val payload = com.xunting.remote.PairingQrPayloadV2(
            v = 2,
            m = if (isPrivate) com.xunting.remote.MqttNodePool.MODE_PRIVATE else com.xunting.remote.MqttNodePool.MODE_POOL,
            d = s.deviceId.trim(),
            k = s.remoteAesKey.trim(),
            lan = lanUrl.ifBlank { null },
            pub = remoteUrl.ifBlank { null },
            b = broker,
            pin = pin
        )
        return com.xunting.remote.PairingLinkCodec.encodeToUrl(payload, remoteUrl)
    }

    fun buildPairingQrJson(): String? {
        val s = settings.value
        if (s.mqttWssUrl.isBlank() || s.deviceId.isBlank()) return null
        val payload = PairingQrPayload(
            v = 1,
            wss = s.mqttWssUrl.trim(),
            u = s.mqttUsername.trim(),
            p = s.mqttPassword,
            d = s.deviceId.trim(),
            pin = s.pin.trim()
        )
        return Json.encodeToString(payload)
    }

    /**
     * 构建脱敏后的纯文本诊断报告（磁盘读取放到 IO 线程，不阻塞主线程）。
     * 设备环境仅输出中文环境标签，绝不含 SSID/BSSID/IP 或真实曲名。
     */
    suspend fun buildSanitizedDiagnosticsReport(): String = withContext(Dispatchers.IO) {
        val keepAlive = KeepAliveHelper.inspectStatus(app)
        val mqttState = app.mqttBridge.state.value
        val localWebState = app.localFallbackServer.state.value
        val currentSettings = app.preferences.getSettings()
        val envLabel = when (app.deviceEnvironmentDetector.snapshot.value.env) {
            DeviceEnv.HOME_WIFI -> "在家 Wi-Fi"
            DeviceEnv.OUTSIDE_WIFI -> "外出 Wi-Fi"
            DeviceEnv.CELLULAR -> "移动网络"
            DeviceEnv.WIFI_UNSET -> "Wi-Fi（未设居家）"
            DeviceEnv.OFFLINE -> "离线"
        }
        val input = DiagnosticsReportInput(
            appVersionName = BuildConfig.VERSION_NAME,
            appVersionCode = BuildConfig.VERSION_CODE,
            deviceManufacturer = Build.MANUFACTURER,
            deviceModel = Build.MODEL,
            androidRelease = Build.VERSION.RELEASE,
            androidSdkInt = Build.VERSION.SDK_INT,
            hasAllFilesAccess = keepAlive.hasAllFilesAccess,
            canScheduleExactAlarms = keepAlive.canScheduleExactAlarms,
            ignoringBatteryOptimizations = keepAlive.ignoringBatteryOptimizations,
            notificationsEnabled = keepAlive.notificationsEnabled,
            canDrawOverlays = KeepAliveHelper.canDrawOverlays(app),
            deviceEnvLabel = envLabel,
            mqttMode = currentSettings.mqttMode,
            mqttPhase = mqttState.phase.name,
            mqttNodeLabel = mqttState.activeBrokerLabel,
            mqttLastError = mqttState.message,
            localWebRunning = localWebState.running,
            localWebPort = LocalFallbackServer.DEFAULT_PORT,
            openListAlive = app.openListProcessManager.isAliveNow(),
            expiredCloudProviders = app.cloudAuthAlertMonitor.alerts.value.map { it.providerLabel },
            recentWakeupLines = WakeupDiagnosticsLogger.readRecentLines(app, 80),
            generatedAtText = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date())
        )
        DiagnosticsReportBuilder.build(input, maxLogLines = 80)
    }

    /**
     * 导出脱敏诊断报告到应用缓存目录 diagnostics/，并清理超过 5 份的旧报告文件。
     */
    suspend fun exportSanitizedDiagnosticsFile(): File = withContext(Dispatchers.IO) {
        val report = buildSanitizedDiagnosticsReport()
        val dir = File(app.cacheDir, "diagnostics").apply { if (!exists()) mkdirs() }
        val timestamp = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).format(Date())
        val file = File(dir, "xunting-diagnostics-$timestamp.txt")
        file.writeText(report, Charsets.UTF_8)
        runCatching {
            val oldReports = dir.listFiles { f ->
                f.isFile && f.name.startsWith("xunting-diagnostics-") && f.name.endsWith(".txt")
            }?.sortedByDescending { it.lastModified() } ?: emptyList()
            oldReports.drop(5).forEach { it.delete() }
        }
        file
    }

    // ==================== 数据备份与恢复 ====================

    private val _backupBusy = MutableStateFlow(false)
    val backupBusy: StateFlow<Boolean> = _backupBusy.asStateFlow()

    // 本机各备份模块数据统计（供「本地备份」「分享配置」弹层实时展示）
    private val _localBackupModuleCounts = MutableStateFlow<LocalBackupModuleCounts?>(null)
    val localBackupModuleCounts: StateFlow<LocalBackupModuleCounts?> = _localBackupModuleCounts.asStateFlow()

    // 用户选中/拉取且校验通过、等待预览确认的模块化备份（本地恢复与网络恢复共用）
    private val _pendingBackupRestore = MutableStateFlow<ModularBackupPreview?>(null)
    val pendingBackupRestore: StateFlow<ModularBackupPreview?> = _pendingBackupRestore.asStateFlow()

    private val _remoteBackupLoading = MutableStateFlow(false)
    val remoteBackupLoading: StateFlow<Boolean> = _remoteBackupLoading.asStateFlow()

    private val _remoteBackupError = MutableStateFlow<String?>(null)
    val remoteBackupError: StateFlow<String?> = _remoteBackupError.asStateFlow()

    @Volatile
    private var pendingBackupRestoreRaw: String? = null

    @Volatile
    private var pendingBackupRestoreSourceType: BackupSourceType = BackupSourceType.LOCAL_FILE

    @Volatile
    private var pendingBackupRestoreSourceLabel: String = ""

    fun defaultBackupFileName(): String = BackupTransferPolicy.defaultBackupFileName()

    fun defaultShareFileName(): String = BackupTransferPolicy.defaultShareFileName()

    fun clearRemoteBackupError() {
        _remoteBackupError.value = null
    }

    /** 刷新本机各备份模块条目数量 */
    fun refreshLocalBackupModuleCounts() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.backupManager.inspectLocalModuleCounts() }
                .onSuccess { _localBackupModuleCounts.value = it }
        }
    }

    /** 导出脱敏备份并写入用户通过系统文件选择器选定的位置（默认兼容旧全量入口） */
    fun saveBackupTo(uri: Uri) {
        saveModularBackupTo(
            uri = uri,
            options = BackupExportOptions.forLocal(
                modules = BackupModule.DEFAULT_LOCAL_MODULES,
                includeCredentials = false
            )
        )
    }

    /** 按勾选模块与凭据开关导出本地备份，通过 SAF 写入用户选定位置 */
    fun saveModularBackupTo(uri: Uri, options: BackupExportOptions) {
        if (_backupBusy.value) return
        _backupBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val text = app.backupManager.exportModularJson(options)
                app.contentResolver.openOutputStream(uri, "wt")?.bufferedWriter(Charsets.UTF_8)?.use { it.write(text) }
                    ?: error("无法写入所选位置")
                val tip = if (BackupModule.CREDENTIALS in options.modules) {
                    "备份已保存（含网盘与远控密码，请妥善保管）"
                } else {
                    "备份已保存（已自动隐去密码）"
                }
                _toastMessage.value = tip
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _toastMessage.value = "保存失败：${friendlyBackupError(e, defaultMessage = "请更换保存位置后重试")}"
            } finally {
                _backupBusy.value = false
            }
        }
    }

    /** 导出强制脱敏的分享配置 JSON 到缓存目录，供 FileProvider 拉起系统分享面板 */
    suspend fun exportShareBackupFileToCache(
        options: BackupExportOptions = BackupExportOptions.forShare(BackupModule.DEFAULT_SHARE_MODULES)
    ): File = withContext(Dispatchers.IO) {
        _backupBusy.value = true
        try {
            // 二次收敛为 SHARE profile，任何情况下都不允许分享带凭据文件
            val safeOptions = BackupExportOptions.forShare(options.modules)
            val text = app.backupManager.exportModularJson(safeOptions)
            val dir = File(app.cacheDir, "backups").apply { if (!exists()) mkdirs() }
            val file = File(dir, defaultShareFileName())
            file.writeText(text, Charsets.UTF_8)
            runCatching {
                val oldBackups = dir.listFiles { f ->
                    f.isFile &&
                        (f.name.startsWith("xunting-backup-") || f.name.startsWith("xunting-share-")) &&
                        f.name.endsWith(".json")
                }?.sortedByDescending { it.lastModified() } ?: emptyList()
                oldBackups.drop(5).forEach { it.delete() }
            }
            file
        } finally {
            _backupBusy.value = false
        }
    }

    /** 读取用户选中的本地备份文件并完整校验：通过则进入统一预览弹层，失败则提示具体原因且数据库零改动 */
    fun parseBackupFrom(uri: Uri) {
        if (_backupBusy.value) return
        _backupBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val raw = readBackupText(uri)
                val label = resolveDocumentDisplayName(uri).ifBlank { "本地备份文件" }
                val (_, preview) = app.backupManager.previewForManualRestore(
                    rawJson = raw,
                    sourceType = BackupSourceType.LOCAL_FILE,
                    sourceLabel = label
                )
                pendingBackupRestoreRaw = raw
                pendingBackupRestoreSourceType = BackupSourceType.LOCAL_FILE
                pendingBackupRestoreSourceLabel = label
                _pendingBackupRestore.value = preview
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IllegalArgumentException) {
                _toastMessage.value = "无法导入：${friendlyBackupError(e)}"
            } catch (e: Exception) {
                _toastMessage.value = "读取文件失败，请重试"
            } finally {
                _backupBusy.value = false
            }
        }
    }

    /** 从 http/https 链接获取备份并校验：成功通过回调关闭输入弹层并进入统一预览弹层 */
    fun fetchRemoteBackupFrom(rawUrl: String, onSuccess: () -> Unit = {}) {
        if (_remoteBackupLoading.value || _backupBusy.value) return
        _remoteBackupError.value = null
        _remoteBackupLoading.value = true
        _backupBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                val normalizedUrl = BackupRemoteFetcher.validateAndNormalizeUrl(rawUrl)
                val fetcher = BackupRemoteFetcher(BackupRemoteFetcher.defaultClient(app.webDavClient.okHttpClient))
                val raw = fetcher.fetchJson(normalizedUrl)
                val (_, preview) = app.backupManager.previewForManualRestore(
                    rawJson = raw,
                    sourceType = BackupSourceType.REMOTE_URL,
                    sourceLabel = normalizedUrl
                )
                pendingBackupRestoreRaw = raw
                pendingBackupRestoreSourceType = BackupSourceType.REMOTE_URL
                pendingBackupRestoreSourceLabel = normalizedUrl
                _pendingBackupRestore.value = preview
                withContext(Dispatchers.Main.immediate) { onSuccess() }
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: IllegalArgumentException) {
                _remoteBackupError.value = friendlyBackupError(e)
            } catch (e: Exception) {
                _remoteBackupError.value = friendlyBackupError(e, defaultMessage = "获取失败，请检查网络后重试")
            } finally {
                _remoteBackupLoading.value = false
                _backupBusy.value = false
            }
        }
    }

    /** 将底层解析与校验异常转为自然简短的大白话，不向用户暴露 JSON/Schema/版本/表名等术语 */
    private fun friendlyBackupError(
        err: Throwable,
        defaultMessage: String = "文件无法识别，请确认是拾级伴听的备份文件"
    ): String {
        val msg = err.message.orEmpty().trim()
        val hasChinese = msg.any { it in '\u4E00'..'\u9FFF' }
        return when {
            msg.isEmpty() -> defaultMessage
            msg.contains("备份文件为空") -> "备份文件为空，请重新选择"
            msg.contains("超过 5MB") -> msg
            msg.contains("备份文件过大") -> "文件过大，请确认是拾级伴听的备份文件"
            msg.contains("更新版本") -> "请先更新拾级伴听后再导入此备份"
            msg.contains("过旧") -> "这份备份过于陈旧，请在原设备重新导出后再试"
            msg.contains("没有可恢复") -> "这份备份里没有可恢复的内容"
            msg.contains("无法写入所选位置") -> "无法写入所选位置，请更换位置后重试"
            msg.contains("不是有效的 JSON") ||
                msg.contains("不是本应用的备份") ||
                msg.contains("缺少版本") ||
                msg.contains("结构损坏") ||
                msg.contains("JSON", ignoreCase = true) ||
                msg.contains("Schema", ignoreCase = true) ||
                msg.contains("模块") -> "文件无法识别，请确认是拾级伴听的备份文件"
            !hasChinese -> defaultMessage
            else -> msg
        }
    }

    /** 统一确认恢复入口：按用户选定的模式（追加合并/全量覆盖）与勾选内容事务提交 */
    fun confirmModularBackupRestore(options: BackupRestoreOptions) {
        val raw = pendingBackupRestoreRaw ?: return
        if (_backupBusy.value) return
        _backupBusy.value = true
        viewModelScope.launch(Dispatchers.IO) {
            try {
                app.autoBackupManager.cancelPendingAutoBackup()
                val payload = app.backupManager.parseAndValidateForManualRestore(raw)
                val result = app.backupManager.importModularPayload(
                    payload,
                    options.copy(sourceType = pendingBackupRestoreSourceType)
                )
                onBackupRestoredSuccess(syncAutoBackupState = true)
                dismissPendingBackupRestore()
                _toastMessage.value = buildRestoreResultToast(result)
            } catch (ce: CancellationException) {
                throw ce
            } catch (e: Exception) {
                _toastMessage.value = "恢复失败：${friendlyBackupError(e)}"
            } finally {
                _backupBusy.value = false
            }
        }
    }

    private fun buildRestoreResultToast(result: com.xunting.data.db.BackupRestoreResult): String {
        val actionLabel = if (result.mode == BackupRestoreMode.APPEND_MERGE) "已追加合并" else "已覆盖恢复"
        val parts = buildList {
            if (BackupModule.PLANS in result.restoredModules) add("计划 ${result.planCount} 个")
            if (BackupModule.SCHEDULES in result.restoredModules) add("时段 ${result.slotCount} 个")
            if (BackupModule.PLAY_LOGS in result.restoredModules) add("账本 ${result.playLogCount} 条")
            if (BackupModule.PREFERENCES in result.restoredModules) add("偏好设置")
            if (BackupModule.CREDENTIALS in result.restoredModules) add("网盘与远控密码")
        }
        val notes = buildList {
            if (result.renamedPlanCount > 0) add("${result.renamedPlanCount} 个重名计划已加后缀")
            if (result.conflictedSlotCount > 0) add("${result.conflictedSlotCount} 个撞时间时段已顺延并关闭")
            if (result.skippedDuplicateLogCount > 0) add("跳过 ${result.skippedDuplicateLogCount} 条重复账本")
        }
        val summary = if (parts.isEmpty()) actionLabel else "$actionLabel：${parts.joinToString("、")}"
        return if (notes.isEmpty()) summary else "$summary（${notes.joinToString("，")}）"
    }

    private fun resolveDocumentDisplayName(uri: Uri): String = runCatching {
        app.contentResolver.query(
            uri,
            arrayOf(android.provider.OpenableColumns.DISPLAY_NAME),
            null,
            null,
            null
        )?.use { cursor ->
            if (cursor.moveToFirst()) cursor.getString(0).orEmpty() else ""
        }.orEmpty()
    }.getOrDefault("")

    fun dismissPendingBackupRestore() {
        pendingBackupRestoreRaw = null
        pendingBackupRestoreSourceType = BackupSourceType.LOCAL_FILE
        pendingBackupRestoreSourceLabel = ""
        _pendingBackupRestore.value = null
    }

    /** 带上限的文本读取：超限文件直接判定为非本应用备份，避免误选大文件占满内存 */
    private fun readBackupText(uri: Uri): String {
        app.contentResolver.openInputStream(uri)?.bufferedReader(Charsets.UTF_8)?.use { reader ->
            val builder = StringBuilder()
            val buffer = CharArray(64 * 1024)
            while (true) {
                val read = reader.read(buffer)
                if (read < 0) break
                builder.append(buffer, 0, read)
                if (builder.length > BackupPayloadCodec.MAX_BACKUP_CHARS) {
                    throw IllegalArgumentException("备份文件过大，不是本应用的备份")
                }
            }
            return builder.toString()
        }
        error("无法读取所选文件")
    }

    fun importEmqxJson(rawJson: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val res = app.preferences.importEmqxConfigJson(rawJson)
            _toastMessage.value = if (res.isSuccess) {
                "已从 JSON 导入 EMQX 配置并切换为私有模式"
            } else {
                "JSON 导入失败：${res.exceptionOrNull()?.message}"
            }
        }
    }

    fun saveOpenListSource(baseUrl: String, username: String, password: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val cleanUrl = baseUrl.trim().ifBlank { com.xunting.sync.OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL }
            val cleanUser = username.trim()
            if (com.xunting.sync.OpenListBootstrapPolicy.isLocalOpenListUrl(cleanUrl)) {
                val currentSources = app.database.cloudSourceDao().getAll()
                val existingLocal = com.xunting.sync.OpenListBootstrapPolicy.findLocalSource(currentSources)
                val existing = existingLocal ?: currentSources.firstOrNull()
                val storedPwd = app.preferences.getSettings().openListAdminPassword
                val switchingFromExternal = existingLocal == null && existing != null &&
                    !com.xunting.sync.OpenListBootstrapPolicy.isLocalOpenListUrl(existing.baseUrl)
                var finalPwd = if (switchingFromExternal) {
                    storedPwd.ifBlank { password.trim() }
                } else {
                    password.trim().ifBlank {
                        existing?.password.orEmpty().ifBlank { storedPwd }
                    }
                }
                if (finalPwd.isBlank()) {
                    val authRes = app.openListBootstrap.authenticate()
                    if (authRes.isFailure) {
                        _toastMessage.value = authRes.exceptionOrNull()?.message ?: "初始化本机 OpenList 失败"
                        return@launch
                    }
                    finalPwd = app.preferences.getSettings().openListAdminPassword
                }
                val targetUser = com.xunting.sync.OpenListBootstrapPolicy.DEFAULT_ADMIN_USERNAME
                val passwordChanged = finalPwd.isNotBlank() &&
                    (existing?.password != finalPwd || storedPwd != finalPwd)
                if (passwordChanged) {
                    val syncRes = app.openListBootstrap.updateLocalAdminPassword(finalPwd)
                    if (syncRes.isFailure) {
                        _toastMessage.value = "同步本机 OpenList 密码失败：${syncRes.exceptionOrNull()?.message ?: "请重试"}"
                        return@launch
                    }
                }
                app.database.withTransaction {
                    val latest = app.database.cloudSourceDao().getAll()
                    val target = com.xunting.sync.OpenListBootstrapPolicy.findLocalSource(latest) ?: latest.firstOrNull()
                    if (target != null) {
                        app.database.cloudSourceDao().update(
                            target.copy(
                                type = target.type.ifBlank { "WEBDAV" },
                                name = target.name.ifBlank { com.xunting.sync.OpenListBootstrapPolicy.DEFAULT_SOURCE_NAME },
                                baseUrl = cleanUrl,
                                username = targetUser,
                                password = finalPwd,
                                enabled = 1
                            )
                        )
                    } else {
                        app.database.cloudSourceDao().insert(
                            CloudSourceEntity(
                                type = "WEBDAV",
                                name = com.xunting.sync.OpenListBootstrapPolicy.DEFAULT_SOURCE_NAME,
                                baseUrl = cleanUrl,
                                username = targetUser,
                                password = finalPwd,
                                enabled = 1
                            )
                        )
                    }
                }
                app.preferences.saveOpenListAdminPassword(finalPwd)
                runCatching { app.preferences.clearOpenListBootstrapPending() }
                _toastMessage.value = "本机 OpenList 配置已保存并同步"
            } else {
                // 外部 WebDAV：仅保存外部配置，不触碰本机 OpenList 管理员密码
                val existing = app.database.cloudSourceDao().getAll().firstOrNull()
                if (existing != null) {
                    app.database.cloudSourceDao().update(
                        existing.copy(baseUrl = cleanUrl, username = cleanUser, password = password, enabled = 1)
                    )
                } else {
                    app.database.cloudSourceDao().insert(
                        CloudSourceEntity(
                            type = "WEBDAV",
                            name = "外部 WebDAV",
                            baseUrl = cleanUrl,
                            username = cleanUser,
                            password = password,
                            enabled = 1
                        )
                    )
                }
                _toastMessage.value = "外部 WebDAV 配置已保存（未改动本机 OpenList）"
            }
        }
    }

    fun restartOpenList() {
        app.openListProcessManager.restart()
        _toastMessage.value = "正在重启内嵌 OpenList 服务（将清除认证限流状态）..."
    }

    /** 应用内打开 OpenList 管理页前，确保内嵌服务已启动（保持前台不被系统冻结） */
    fun ensureOpenListStartedForAdmin() {
        runCatching { app.openListProcessManager.ensureStarted() }
    }

    suspend fun awaitOpenListReadyForAdmin(timeoutMs: Long = 8_000L): Boolean =
        app.openListBootstrap.awaitLocalOpenListReady(timeoutMs)

    /** 后台 IO 获取本机 OpenList 托管登录 Token（复用同进程代际缓存，失败静默返回 null 由复制密码兜底） */
    suspend fun fetchOpenListAdminToken(): String? = withContext(Dispatchers.IO) {
        runCatching { app.openListBootstrap.getOrAuthenticateToken().getOrNull()?.token }
            .getOrNull()
            ?.trim()
            ?.takeIf { it.isNotBlank() }
    }

    fun resetOpenListPassword() {
        viewModelScope.launch(Dispatchers.IO) {
            val res = app.openListBootstrap.resetLocalAdminPassword()
            res.onSuccess {
                _toastMessage.value = "已重置本机 OpenList 管理密码并同步到本地 WebDAV 源"
            }.onFailure {
                _toastMessage.value = "重置本机 OpenList 密码失败：${it.message ?: "请重试"}"
            }
        }
    }

    fun testOpenListConnection() {
        viewModelScope.launch(Dispatchers.IO) {
            var source = app.webDavClient.getDefaultSource()
            if (source == null) {
                val authRes = app.openListBootstrap.authenticate()
                if (authRes.isFailure) {
                    _toastMessage.value = "连接失败：${authRes.exceptionOrNull()?.message ?: "本机 OpenList 尚未就绪"}"
                    return@launch
                }
                source = app.webDavClient.getDefaultSource()
            }
            if (source == null) {
                _toastMessage.value = "尚未配置 OpenList 网盘源"
                return@launch
            }
            if (com.xunting.sync.OpenListBootstrapPolicy.isLocalOpenListUrl(source.baseUrl)) {
                if (app.openListBootstrap.isRateLimitCircuitOpen()) {
                    _toastMessage.value = "连接失败：${com.xunting.sync.OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE}"
                    return@launch
                }
                app.webDavClient.verifyAccess(source)
                    .onSuccess { code ->
                        _toastMessage.value = "OpenList 连接成功！已使用已托管凭据通过 WebDAV 认证（HTTP $code）"
                    }
                    .onFailure { err ->
                        _toastMessage.value = "连接失败：${err.message ?: "请重试"}"
                    }
            } else {
                runCatching {
                    app.webDavClient.listDirectory(source, "/")
                }.onSuccess { list ->
                    _toastMessage.value = "OpenList 连接成功！根目录发现 ${list.size} 项内容"
                }.onFailure { err ->
                    _toastMessage.value = "连接失败：${err.message}"
                }
            }
        }
    }

    /**
     * 统一委托本机 OpenList 自举协调器：自动等待服务就绪/首次初始化密码/同步本机 WebDAV 源凭据，
     * 内部 Mutex 串行化启动自举、设置页刷新与挂载流程，避免全新安装首次初始化并发竞态。
     */
    private suspend fun authenticateLocalOpenList(): Result<Triple<String, String, String>> {
        return app.openListBootstrap.authenticate().map { auth ->
            Triple(auth.token, auth.username, auth.password)
        }
    }

    private fun isOpenListAuthExpired(err: Throwable?): Boolean {
        if (err == null) return false
        if (err is OpenListApiException) return err.httpCode == 401 || err.httpCode == 403
        val msg = err.message.orEmpty()
        return msg.contains("管理员登录失败或令牌已过期") ||
            msg.contains("token is expired", ignoreCase = true) ||
            msg.contains("invalid token", ignoreCase = true) ||
            msg.contains("HTTP 401") || msg.contains("HTTP 403")
    }

    /** 本地 OpenList 管理调用统一封装：登录前等待服务就绪，遇到 Token 过期自动重新登录并重试一次 */
    private suspend fun <T> withOpenListTokenRetry(
        operation: suspend (String) -> Result<T>
    ): Result<T> {
        val firstAuth = authenticateLocalOpenList()
        val firstAuthInfo = firstAuth.getOrElse { return Result.failure(it) }
        val firstResult = operation(firstAuthInfo.first)
        if (firstResult.isSuccess) return firstResult
        if (!isOpenListAuthExpired(firstResult.exceptionOrNull())) return firstResult
        val retryAuth = authenticateLocalOpenList()
        val retryAuthInfo = retryAuth.getOrElse { return firstResult }
        return operation(retryAuthInfo.first)
    }

    private suspend fun probeCloudMountReadable(
        providerLabel: String,
        item: com.xunting.sync.OpenListStorageItem
    ): Result<Int> {
        val allSources = app.database.cloudSourceDao().getAll()
        val source = com.xunting.sync.OpenListBootstrapPolicy.findLocalSource(allSources)
            ?: app.webDavClient.getDefaultSource()
            ?: return Result.failure(IllegalStateException("本地 WebDAV 网盘源未配置，请重新登录后重试"))
        val mountPath = item.mountPath.trim().ifBlank { "/" }
        return runCatching {
            app.webDavClient.listDirectory(source, mountPath).size
        }.fold(
            onSuccess = { Result.success(it) },
            onFailure = { err ->
                Result.failure(IllegalStateException(formatMountProbeError(providerLabel, err)))
            }
        )
    }

    private fun formatMountProbeError(providerLabel: String, err: Throwable): String {
        val raw = err.message.orEmpty().trim()
        return when {
            com.xunting.sync.OpenListBootstrapPolicy.isRateLimitError(err) || raw.contains("HTTP 429") -> {
                com.xunting.sync.OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE
            }
            raw.contains("HTTP 401") || raw.contains("HTTP 403") -> {
                "${providerLabel}挂载已写入，但目录读取被拒绝（凭证未被 OpenList 接受），请重新登录更新凭证"
            }
            raw.contains("HTTP 404") -> {
                "${providerLabel}挂载已写入，但未找到挂载目录，请刷新挂载列表后重试"
            }
            raw.contains("OpenList WebDAV 访问失败") &&
                (raw.contains("HTTP 500") || raw.contains("HTTP 502") || raw.contains("HTTP 503")) -> {
                "${providerLabel}挂载已写入，但目录读取失败（OpenList 驱动初始化异常），请重新登录或检查凭证是否过期"
            }
            raw.contains("Failed to connect", ignoreCase = true) ||
                raw.contains("Connection refused", ignoreCase = true) ||
                raw.contains("timeout", ignoreCase = true) ||
                raw.contains("Unable to resolve host", ignoreCase = true) -> {
                "本地 OpenList 服务未就绪，请等待启动完成或点击「一键重启」后重试"
            }
            else -> "${providerLabel}挂载已写入，但目录读取失败：${raw.take(120).ifBlank { "请稍后重试" }}"
        }
    }

    private fun formatCloudOperationError(providerLabel: String, action: String, err: Throwable): String {
        val msg = err.message.orEmpty().trim()
        if (err is OpenListApiException) return msg.ifBlank { "${providerLabel}${action}失败，请稍后重试" }
        val alreadyFriendly = listOf(
            providerLabel, "本地 OpenList", "OpenList", "网盘", "无法", "未检测", "未能", "夸克", "百度"
        ).any { msg.startsWith(it) }
        return if (alreadyFriendly && msg.isNotBlank()) {
            msg
        } else {
            "${providerLabel}${action}失败：${msg.take(120).ifBlank { "请稍后重试" }}"
        }
    }

    fun refreshCloudMounts(silent: Boolean = true) {
        viewModelScope.launch(Dispatchers.IO) {
            withOpenListTokenRetry { token -> app.openListApiClient.listStorages(token) }
                .onSuccess { list ->
                    _cloudStorageMounts.value = list
                    app.cloudAuthAlertMonitor.applyStorageSnapshot(list)
                }
                .onFailure {
                    if (!silent) {
                        _toastMessage.value = formatCloudOperationError("网盘", "刷新状态", it)
                    }
                }
        }
    }

    fun mountQuarkWithCookie(cookie: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _cloudMountBusy.value = true
            try {
                val mergedCookie = OpenListLocalApiClient.mergeCookieHeaders(cookie)
                if (!OpenListLocalApiClient.isValidQuarkCookie(mergedCookie)) {
                    _toastMessage.value = "夸克 Cookie 不完整：需同时包含 __pus 与 __puus，请重新登录或手动粘贴完整 Cookie"
                    return@launch
                }
                val upsert = withOpenListTokenRetry { token ->
                    app.openListApiClient.upsertQuarkStorage(token, mergedCookie)
                }
                val item = upsert.getOrElse { err ->
                    _toastMessage.value = formatCloudOperationError("夸克网盘", "挂载", err)
                    return@launch
                }
                // 先刷新挂载快照，让界面展示 OpenList 实际状态
                withOpenListTokenRetry { token -> app.openListApiClient.listStorages(token) }
                    .onSuccess { list ->
                        _cloudStorageMounts.value = list
                        app.cloudAuthAlertMonitor.applyStorageSnapshot(list)
                    }
                val probe = probeCloudMountReadable("夸克网盘", item)
                val entryCount = probe.getOrElse { err ->
                    _toastMessage.value = err.message ?: "夸克网盘挂载已写入，但目录读取失败，请重新登录后重试"
                    return@launch
                }
                app.cloudAuthAlertMonitor.clearProviderAlert("quark")
                app.notifyRemoteChannels(pushSchedules = false)
                _toastMessage.value = "夸克网盘挂载成功（${item.mountPath}），目录读取正常（${entryCount} 项）"
            } finally {
                _cloudMountBusy.value = false
            }
        }
    }

    /**
     * 夸克登录弹窗自动/重试挂载入口：
     * 成功时由弹窗关闭并展示成功 Toast；失败时把具体中文原因回传给弹窗保持打开并允许重试。
     */
    fun mountQuarkFromLogin(cookie: String, onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch(Dispatchers.IO) {
            _cloudMountBusy.value = true
            try {
                val mergedCookie = OpenListLocalApiClient.mergeCookieHeaders(cookie)
                if (!OpenListLocalApiClient.isValidQuarkCookie(mergedCookie)) {
                    withContext(Dispatchers.Main.immediate) {
                        onResult(Result.failure(IllegalStateException("夸克 Cookie 不完整：需同时包含 __pus 与 __puus，请重新登录或手动粘贴完整 Cookie")))
                    }
                    return@launch
                }
                val upsert = withOpenListTokenRetry { token ->
                    app.openListApiClient.upsertQuarkStorage(token, mergedCookie)
                }
                val item = upsert.getOrElse { err ->
                    withContext(Dispatchers.Main.immediate) {
                        onResult(Result.failure(IllegalStateException(formatCloudOperationError("夸克网盘", "挂载", err))))
                    }
                    return@launch
                }
                withOpenListTokenRetry { token -> app.openListApiClient.listStorages(token) }
                    .onSuccess { list ->
                        _cloudStorageMounts.value = list
                        app.cloudAuthAlertMonitor.applyStorageSnapshot(list)
                    }
                val probe = probeCloudMountReadable("夸克网盘", item)
                val entryCount = probe.getOrElse { err ->
                    withContext(Dispatchers.Main.immediate) {
                        onResult(Result.failure(IllegalStateException(err.message ?: "夸克网盘挂载已写入，但目录读取失败，请重新登录后重试")))
                    }
                    return@launch
                }
                app.cloudAuthAlertMonitor.clearProviderAlert("quark")
                app.notifyRemoteChannels(pushSchedules = false)
                _toastMessage.value = "夸克网盘挂载成功（${item.mountPath}），目录读取正常（${entryCount} 项）"
                withContext(Dispatchers.Main.immediate) {
                    onResult(Result.success(entryCount))
                }
            } catch (ce: CancellationException) {
                throw ce
            } catch (err: Throwable) {
                withContext(Dispatchers.Main.immediate) {
                    onResult(Result.failure(IllegalStateException(formatCloudOperationError("夸克网盘", "挂载", err))))
                }
            } finally {
                _cloudMountBusy.value = false
            }
        }
    }

    fun mountBaiduWithRefreshToken(refreshToken: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _cloudMountBusy.value = true
            try {
                val extracted = OpenListLocalApiClient.extractBaiduRefreshToken(refreshToken)
                if (extracted.isNullOrBlank()) {
                    _toastMessage.value = "未识别到有效的百度网盘 refresh_token，请重新登录或粘贴完整 refresh_token"
                    return@launch
                }
                val upsert = withOpenListTokenRetry { token ->
                    app.openListApiClient.upsertBaiduStorage(token, extracted)
                }
                val item = upsert.getOrElse { err ->
                    _toastMessage.value = formatCloudOperationError("百度网盘", "挂载", err)
                    return@launch
                }
                withOpenListTokenRetry { token -> app.openListApiClient.listStorages(token) }
                    .onSuccess { list ->
                        _cloudStorageMounts.value = list
                        app.cloudAuthAlertMonitor.applyStorageSnapshot(list)
                    }
                val probe = probeCloudMountReadable("百度网盘", item)
                val entryCount = probe.getOrElse { err ->
                    _toastMessage.value = err.message ?: "百度网盘挂载已写入，但目录读取失败，请重新登录后重试"
                    return@launch
                }
                app.cloudAuthAlertMonitor.clearProviderAlert("baidu")
                app.notifyRemoteChannels(pushSchedules = false)
                _toastMessage.value = "百度网盘挂载成功（${item.mountPath}），目录读取正常（${entryCount} 项）"
            } finally {
                _cloudMountBusy.value = false
            }
        }
    }

    fun unmountCloudStorage(storageId: Long, label: String) {
        viewModelScope.launch(Dispatchers.IO) {
            _cloudMountBusy.value = true
            try {
                withOpenListTokenRetry { token ->
                    app.openListApiClient.deleteStorage(token, storageId)
                }.onSuccess {
                    withOpenListTokenRetry { token -> app.openListApiClient.listStorages(token) }
                        .onSuccess { list ->
                            _cloudStorageMounts.value = list
                            app.cloudAuthAlertMonitor.applyStorageSnapshot(list)
                        }
                    app.notifyRemoteChannels(pushSchedules = false)
                    _toastMessage.value = "已解绑 $label（不影响网盘源文件）"
                }.onFailure { err ->
                    _toastMessage.value = formatCloudOperationError(label, "解绑", err)
                }
            } finally {
                _cloudMountBusy.value = false
            }
        }
    }

    fun refreshCacheStats() {
        viewModelScope.launch(Dispatchers.IO) {
            _cacheStats.value = app.cacheLruEvictor.inspectStats()
        }
    }

    fun setCacheLimitMb(limitMb: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setCacheLimitMb(limitMb)
            _cacheStats.value = app.cacheLruEvictor.inspectStats()
            app.notifyRemoteChannels(pushSchedules = false)
            val label = if (limitMb <= 0) "不限" else "${limitMb / 1024} GB"
            _toastMessage.value = "缓存上限已设为 $label"
        }
    }

    fun setDailyTargetMinutes(minutes: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                app.preferences.setDailyTargetMinutes(minutes)
            }.onSuccess { saved ->
                app.notifyRemoteChannels(pushSchedules = false)
                app.autoBackupManager.requestAutoBackup("daily_target")
                _toastMessage.value = "每日熏听目标已设为 $saved 分钟"
            }.onFailure { err ->
                _toastMessage.value = err.message ?: "每日目标需在 5～600 分钟之间"
            }
        }
    }

    fun setLockScreenPlayerEnabled(enabled: Boolean) {        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setLockScreenPlayerEnabled(enabled)
            _toastMessage.value = if (enabled) "已开启全屏锁屏播控页" else "已关闭全屏锁屏播控页"
        }
    }

    fun setBtSpeakerContinueOnDisconnect(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setBtSpeakerContinueOnDisconnect(enabled)
            _toastMessage.value = if (enabled) "蓝牙音箱断开时将继续播放" else "蓝牙音箱断开时将暂停播放"
        }
    }

    fun setBtSpeakerAutoResumeOnConnect(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setBtSpeakerAutoResumeOnConnect(enabled)
            _toastMessage.value = if (enabled) "已开启蓝牙音箱连接自动续播" else "已关闭蓝牙音箱连接自动续播"
        }
    }

    // ==================== 居家 Wi-Fi 与指定蓝牙音箱无缝续播 ====================

    fun captureCurrentWifiAsHome() {
        viewModelScope.launch(Dispatchers.IO) {
            val fp = runCatching { app.deviceEnvironmentDetector.captureCurrentWifiFingerprint() }.getOrNull()
            if (fp == null) {
                _toastMessage.value = "当前未连接 Wi-Fi，请先连接家庭 Wi-Fi"
                return@launch
            }
            app.preferences.setHomeNetworkFingerprint(fp.ssid, fp.bssid, fp.gatewayIp, fp.subnetPrefix)
            app.notifyRemoteChannels(pushSchedules = false)
            _toastMessage.value = "已将当前 Wi-Fi 设为居家网络"
        }
    }

    fun setHomeBtAutoConnectEnabled(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setHomeBtAutoConnectEnabled(enabled)
            _toastMessage.value = if (enabled) "已开启回家自动连接指定音箱" else "已关闭回家自动连接指定音箱"
        }
    }

    fun setHomeBtSpeaker(mac: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setHomeBtSpeaker(mac, name)
            val normalized = BluetoothPlaybackPolicy.normalizeMac(mac)
            _homeSpeakerTestMessage.value = null
            _toastMessage.value = if (normalized.isBlank()) {
                "已清除指定居家蓝牙音箱"
            } else {
                "已指定居家蓝牙音箱：${name.ifBlank { normalized }}"
            }
        }
    }

    fun testConnectHomeSpeaker() {
        viewModelScope.launch {
            if (_homeSpeakerTestBusy.value) return@launch
            _homeSpeakerTestBusy.value = true
            try {
                val svc = awaitPlaybackServiceForHomeSpeakerTest()
                if (svc == null) {
                    val msg = "播放服务暂未就绪，请稍后重试"
                    _homeSpeakerTestMessage.value = msg
                    _toastMessage.value = msg
                    return@launch
                }
                val result = runCatching {
                    withContext(Dispatchers.Main.immediate) { svc.testConnectHomeSpeaker() }
                }.getOrElse { HomeSpeakerConnectResult.SYSTEM_RESTRICTED }
                val msg = result.userMessage
                _homeSpeakerTestMessage.value = msg
                _toastMessage.value = msg
            } finally {
                _homeSpeakerTestBusy.value = false
            }
        }
    }

    private suspend fun awaitPlaybackServiceForHomeSpeakerTest(): XuntingPlaybackService? {
        PlaybackHub.activeService?.let { return it }
        val intent = Intent(app, XuntingPlaybackService::class.java)
        runCatching { ContextCompat.startForegroundService(app, intent) }
        repeat(25) {
            delay(100L)
            PlaybackHub.activeService?.let { return it }
        }
        return PlaybackHub.activeService
    }

    fun onBluetoothPermissionGranted() {
        refreshBluetoothAudioDevices()
        PlaybackHub.activeService?.ensureBluetoothA2dpProxyBound()
    }

    fun clearHomeSpeakerTestMessage() {
        _homeSpeakerTestMessage.value = null
    }

    fun setBtDeviceCategory(macAddress: String, category: BluetoothDeviceCategory) {
        viewModelScope.launch(Dispatchers.IO) {
            app.preferences.setBtDeviceCategoryOverride(macAddress, category)
            val label = if (category == BluetoothDeviceCategory.SPEAKER) "蓝牙音箱" else "蓝牙耳机"
            _toastMessage.value = "已将该设备标记为「$label」"
        }
    }

    @SuppressLint("MissingPermission")
    fun refreshBluetoothAudioDevices(showFeedback: Boolean = false) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = runCatching {
                val btMgr = app.getSystemService(Context.BLUETOOTH_SERVICE) as? BluetoothManager
                val adapter = btMgr?.adapter
                val bonded = adapter?.bondedDevices.orEmpty()
                bonded.mapNotNull { dev ->
                    val mac = runCatching { dev.address }.getOrNull().orEmpty()
                    if (mac.isBlank()) return@mapNotNull null
                    val majorClass = runCatching { dev.bluetoothClass?.majorDeviceClass ?: 0 }.getOrDefault(0)
                    val devClass = runCatching { dev.bluetoothClass?.deviceClass ?: 0 }.getOrDefault(0)
                    val name = runCatching { dev.name }.getOrNull().orEmpty()
                    val isAudioMajor = majorClass == BluetoothClass.Device.Major.AUDIO_VIDEO ||
                        majorClass == BluetoothClass.Device.Major.UNCATEGORIZED
                    val looksLikeSpeakerByName = BluetoothPlaybackPolicy.inferDefaultCategory(devClass, name) ==
                        BluetoothDeviceCategory.SPEAKER
                    val normalizedMac = BluetoothPlaybackPolicy.normalizeMac(mac)
                    val alreadyKnown = settings.value.btDeviceCategoryOverrides.containsKey(normalizedMac) ||
                        settings.value.btKnownDevices.any {
                            BluetoothPlaybackPolicy.normalizeMac(it.macAddress) == normalizedMac
                        }
                    if (!isAudioMajor && !looksLikeSpeakerByName && !alreadyKnown) {
                        return@mapNotNull null
                    }
                    TrackedBluetoothDevice(
                        macAddress = normalizedMac,
                        name = name,
                        deviceClass = devClass,
                        lastSeenAtMs = 0L
                    )
                }
            }
            result.onSuccess { list ->
                _bondedBtDevices.value = list
                if (showFeedback) {
                    _toastMessage.value = if (list.isEmpty()) "未发现新的已配对蓝牙音频设备" else "已刷新 ${list.size} 台已配对蓝牙音频设备"
                }
            }.onFailure {
                if (showFeedback) {
                    _toastMessage.value = "读取系统蓝牙配对列表受限（请检查附近设备权限或蓝牙开关）"
                }
            }
        }
    }

    fun evictCacheLruNow() {
        viewModelScope.launch(Dispatchers.IO) {
            _cacheEvicting.value = true
            try {
                val res = app.cacheLruEvictor.evictIfNeeded()
                _cacheStats.value = app.cacheLruEvictor.inspectStats()
                app.notifyRemoteChannels(pushSchedules = false)
                _toastMessage.value = if (res.evictedFiles > 0) {
                    val freedMb = (res.freedBytes / (1024L * 1024L)).coerceAtLeast(1L)
                    "已清理 ${res.evictedFiles} 个最久没听的本地副本，释放约 ${freedMb} MB"
                } else {
                    "当前缓存未超上限，无需清理"
                }
            } finally {
                _cacheEvicting.value = false
            }
        }
    }

    // ==================== 多孩角色管理 ====================

    /** 新增/编辑角色：校验落盘 → 刷新远端状态与排课快照 → 触发防抖外置自动备份 */
    fun upsertChildRole(role: com.xunting.data.model.ChildRole) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.upsertChildRole(role) }
                .onSuccess { saved ->
                    app.notifyRemoteChannels(pushSchedules = false)
                    app.autoBackupManager.requestAutoBackup("child_role_upsert")
                    _toastMessage.value = "已保存角色「${saved.name}」"
                }
                .onFailure { err ->
                    _toastMessage.value = err.message ?: "角色保存失败"
                }
        }
    }

    /** 删除角色配置（绝不删除任何历史 play_logs）→ 刷新远端与自动备份 */
    fun deleteChildRole(roleId: String) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.deleteChildRole(roleId) }
                .onSuccess {
                    app.notifyRemoteChannels(pushSchedules = false)
                    app.autoBackupManager.requestAutoBackup("child_role_delete")
                    _toastMessage.value = "已删除角色，历史播放记录完整保留"
                }
                .onFailure { err ->
                    _toastMessage.value = err.message ?: "角色删除失败"
                }
        }
    }

    /** 整表保存角色（兼容批量编辑/同步场景） */
    fun saveChildRoles(roles: List<com.xunting.data.model.ChildRole>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.preferences.saveChildRoles(roles) }
                .onSuccess {
                    app.notifyRemoteChannels(pushSchedules = false)
                    app.autoBackupManager.requestAutoBackup("child_roles_save")
                    _toastMessage.value = "已保存 ${it.size} 个角色"
                }
                .onFailure { err ->
                    _toastMessage.value = err.message ?: "角色保存失败"
                }
        }
    }

    // ==================== 三模式排课（Step 3） ====================

    private val planRepository get() = ListeningPlanRepository(app.database)
    private val controlRepository get() = ScheduleControlRepository(app.preferences)

    /** 兼容旧调用点：排课数据由统一快照流实时推送，这里只兜底默认配置 */
    fun refreshScheduleUi() {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { planRepository.ensureDefaultConfigs() }
        }
    }

    fun setSchedulePaused(paused: Boolean, untilEpochSec: Long? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            controlRepository.setPaused(paused, untilEpochSec)
            if (paused) {
                // 暂停立即生效：取消闹钟并停掉正在执行的自动串播（手动点播不受影响）
                app.slotScheduler.cancelAlarm()
                // ExoPlayer 只能在主线程访问，切回主线程再操作播放器
                withContext(Dispatchers.Main.immediate) {
                    PlaybackHub.activeService?.pauseIfAutoSchedule(saveDailySnapshot = true)
                }
            }
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            _toastMessage.value = if (!paused) "已恢复排课" else if (untilEpochSec == null) "已暂停排课" else "已暂停排课，到点自动恢复"
            refreshScheduleUi()
        }
    }

    fun setHolidayMode(enabled: Boolean) = setLongHoliday(enabled)

    fun setLongHoliday(enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            controlRepository.setHolidayMode(enabled)
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            _toastMessage.value = if (enabled) "已开启假期模式" else "已切回常规课表"
            refreshScheduleUi()
        }
    }

    /** 自定义模式改名：标准化落盘并立即同步远端排课快照与自动备份 */
    fun setCustomModeName(name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = app.preferences.setCustomModeName(name)
            app.notifyRemoteChannels(pushSchedules = true)
            app.autoBackupManager.requestAutoBackup("custom_mode_name")
            _toastMessage.value = "自定义模式名称已设为「$saved」"
            refreshScheduleUi()
        }
    }

    fun toggleWeekday(mode: ScheduleMode, dayIndex: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val configs = planRepository.loadConfigs()
            val bit = 1 shl dayIndex.coerceIn(0, 6)
            val newMask = (configs[mode] ?: 0) xor bit
            planRepository.updateWeekdays(mode, newMask)
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
        }
    }

    /**
     * 弹窗内联校验保存时段（支持新增与编辑）：
     * 撞车抛出 [com.xunting.domain.schedule.ScheduleSlotConflictException] 时转为友好中文 failure 返回，
     * 不关窗、不自动扣减其他时段。
     */
    suspend fun upsertSlotWithValidation(
        slotId: Long,
        table: com.xunting.domain.schedule.ScheduleTable,
        startTime: String,
        daysOfWeek: List<Int>,
        label: String,
        enabled: Boolean = true,
        speakerVolOverride: Int? = null,
        headsetVolOverride: Int? = null
    ): Result<Long> = kotlinx.coroutines.withContext(Dispatchers.IO) {
        val daysErr = ScheduleV2UiStatePolicy.validateDaysForSave(daysOfWeek)
        if (daysErr != null) {
            return@withContext Result.failure(IllegalArgumentException(daysErr))
        }
        val normalized = startTime.trim()
        if (!Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(normalized)) {
            return@withContext Result.failure(IllegalArgumentException("时间格式应为 HH:mm，例如 16:25"))
        }
        runCatching {
            val savedId = planRepository.upsertSlot(
                slotId = slotId,
                mode = table.toScheduleMode(),
                startTime = normalized,
                daysOfWeek = daysOfWeek,
                label = label,
                enabled = enabled,
                speakerVolOverride = speakerVolOverride,
                headsetVolOverride = headsetVolOverride
            )
            app.slotScheduler.scheduleNext()
            precacheSlotAsync(savedId)
            app.notifyRemoteChannels(pushSchedules = true)
            app.autoBackupManager.requestAutoBackup(if (slotId > 0L) "update_slot" else "add_slot")
            refreshScheduleUi()
            _toastMessage.value = if (slotId > 0L) "已更新时段 $normalized" else "已添加时段 $normalized"
            savedId
        }.recoverCatching { err ->
            if (err is com.xunting.domain.schedule.ScheduleSlotConflictException) {
                throw IllegalStateException(ScheduleV2UiStatePolicy.formatSlotConflictMessage(err.conflict))
            }
            throw err
        }
    }

    /**
     * 双课表极简复制/导入（统一经 [ListeningPlanRepository.copyTable] 与精准扣减内核执行）。
     */
    fun copyTableSlots(
        sourceTable: com.xunting.domain.schedule.ScheduleTable,
        targetTable: com.xunting.domain.schedule.ScheduleTable,
        slotIds: List<Long>,
        strategy: com.xunting.domain.schedule.ScheduleWriteStrategy,
        conflictPolicy: com.xunting.domain.schedule.ScheduleMergeConflictPolicy,
        onCompleted: (() -> Unit)? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val result = planRepository.copyTable(
                    sourceTable = sourceTable,
                    targetTable = targetTable,
                    slotIds = slotIds,
                    strategy = strategy,
                    conflictPolicy = conflictPolicy
                )
                val changed = result.insertedSlots + result.replacedSourceSlots + result.deletedExistingSlots > 0
                if (changed) {
                    app.slotScheduler.scheduleNext()
                    result.targetSlotIds.forEach { precacheSlotAsync(it) }
                    app.notifyRemoteChannels(pushSchedules = true)
                    app.autoBackupManager.requestAutoBackup("copy_table")
                }
                refreshScheduleUi()
                _toastMessage.value = ScheduleV2UiStatePolicy.formatCopyResultToast(targetTable, result)
                onCompleted?.invoke()
            }.onFailure { err ->
                _toastMessage.value = err.message ?: "复制排课失败"
            }
        }
    }

    fun addSlot(
        mode: ScheduleMode,
        startTime: String,
        label: String,
        speakerVolOverride: Int? = null,
        headsetVolOverride: Int? = null,
        daysOfWeek: List<Int>? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = startTime.trim()
            if (!Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(normalized)) {
                _toastMessage.value = "时间格式应为 HH:mm，例如 16:25"
                return@launch
            }
            val effectiveDays = daysOfWeek
                ?: com.xunting.domain.schedule.ScheduleDaysOfWeek.ALL_DAYS
            val newSlotId = runCatching {
                planRepository.upsertSlot(
                    slotId = 0L,
                    mode = mode,
                    startTime = normalized,
                    daysOfWeek = effectiveDays,
                    label = label,
                    enabled = true,
                    speakerVolOverride = speakerVolOverride,
                    headsetVolOverride = headsetVolOverride
                )
            }.getOrElse { err ->
                _toastMessage.value = err.message ?: "添加时段失败"
                return@launch
            }
            app.slotScheduler.scheduleNext()
            precacheSlotAsync(newSlotId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已添加时段 $normalized"
        }
    }

    fun updateSlot(
        slotId: Long,
        startTime: String,
        label: String,
        speakerVolOverride: Int? = null,
        headsetVolOverride: Int? = null,
        daysOfWeek: List<Int>? = null
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalized = startTime.trim()
            if (!Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(normalized)) {
                _toastMessage.value = "时间格式应为 HH:mm，例如 16:25"
                return@launch
            }
            val slot = app.database.scheduleSlotDao().getById(slotId) ?: return@launch
            val effectiveDays = daysOfWeek ?: slot.daysOfWeek
            runCatching {
                planRepository.upsertSlot(
                    slotId = slotId,
                    mode = slot.mode,
                    startTime = normalized,
                    daysOfWeek = effectiveDays,
                    label = label,
                    enabled = slot.enabled,
                    speakerVolOverride = speakerVolOverride,
                    headsetVolOverride = headsetVolOverride
                )
            }.onFailure { err ->
                _toastMessage.value = err.message ?: "更新时段失败"
                return@launch
            }
            app.slotScheduler.scheduleNext()
            precacheSlotAsync(slotId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已更新时段 $normalized"
        }
    }

    fun deleteSlot(slotId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            planRepository.deleteSlot(slotId)
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已删除时段"
        }
    }

    fun setSlotEnabled(slotId: Long, enabled: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val slot = app.database.scheduleSlotDao().getById(slotId) ?: return@launch
            app.database.scheduleSlotDao().update(slot.copy(enabled = enabled))
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
        }
    }

    private fun modeLabel(mode: ScheduleMode): String =
        com.xunting.domain.schedule.ScheduleModeResolver.displayName(mode, settings.value.customModeName)

    fun addStepFromPlan(slotId: Long, planId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val steps = app.database.scheduleStepDao().getBySlot(slotId)
            val stepId = app.database.scheduleStepDao().insert(
                ScheduleStepEntity(
                    slotId = slotId,
                    orderIndex = PlanBinding.nextOrderIndex(steps),
                    planId = planId,
                    stopType = StepStopType.BY_DURATION,
                    repeatCount = 1,
                    durationLimitMin = 20
                )
            )
            // 新增后立即弹出该步骤的参数设置
            _pendingStepEdit.value = stepId
            app.slotScheduler.scheduleNext()
            precacheSlotAsync(slotId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已添加播放步骤"
        }
    }

    /** 新建计划并立即挂到当前时段（添加步骤「新建音频计划」入口） */
    fun createPlanForSlot(slotId: Long, folder: FolderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            createPlanForSlotInternal(slotId, folder)
        }
    }

    fun createPlanForSlotFromCloud(slotId: Long, remotePath: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在「系统设置」里启动网盘服务"
                return@launch
            }
            _toastMessage.value = "正在同步网盘目录…"
            runCatching {
                val folder = app.webDavClient.syncPlanFolder(source, remotePath)
                if (folder == null) {
                    _toastMessage.value = "该网盘目录下没有可用音频"
                    return@launch
                }
                createPlanForSlotInternal(slotId, folder, name)
            }.onFailure {
                _toastMessage.value = "网盘同步失败：${it.message ?: "网络异常"}"
            }
        }
    }

    private suspend fun createPlanForSlotInternal(
        slotId: Long,
        folder: FolderEntity,
        planName: String = folder.name
    ) {
        val planId = app.database.listeningPlanDao().insert(
            ListeningPlanEntity(
                name = planName.ifBlank { folder.name },
                sourceUri = folder.relativePath,
                source = com.xunting.data.model.LibrarySource.normalize(folder.source),
                playMode = PlaybackMode.ALL
            )
        )
        val steps = app.database.scheduleStepDao().getBySlot(slotId)
        val stepId = app.database.scheduleStepDao().insert(
            ScheduleStepEntity(
                slotId = slotId,
                orderIndex = PlanBinding.nextOrderIndex(steps),
                planId = planId,
                stopType = StepStopType.BY_DURATION,
                repeatCount = 1,
                durationLimitMin = 20
            )
        )
        _pendingStepEdit.value = stepId
        app.slotScheduler.scheduleNext()
        precacheSlotAsync(slotId)
        app.notifyRemoteChannels(pushSchedules = true)
        refreshScheduleUi()
        _toastMessage.value = "已新建计划并添加到当前时段"
    }

    /** 复制单个时段到其他模式；overwrite=true 时覆盖目标模式同时段 */
    fun copySlotToMode(slotId: Long, targetMode: ScheduleMode, overwrite: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val targetId = planRepository.copySlot(slotId, targetMode, overwrite)
                app.slotScheduler.scheduleNext()
                precacheSlotAsync(targetId)
                app.notifyRemoteChannels(pushSchedules = true)
                app.autoBackupManager.requestAutoBackup("copy_slot")
                refreshScheduleUi()
                _toastMessage.value = "已复制到${modeLabel(targetMode)}"
            }.onFailure {
                _toastMessage.value = it.message ?: "复制时段失败"
            }
        }
    }

    /** 复制整套模式到目标模式；目标模式旧排课在事务内被替换 */
    fun copyMode(sourceMode: ScheduleMode, targetMode: ScheduleMode) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val targetIds = planRepository.copyMode(sourceMode, targetMode)
                app.slotScheduler.scheduleNext()
                targetIds.forEach { precacheSlotAsync(it) }
                app.notifyRemoteChannels(pushSchedules = true)
                app.autoBackupManager.requestAutoBackup("copy_mode")
                refreshScheduleUi()
                _toastMessage.value = "已复制${modeLabel(sourceMode)}到${modeLabel(targetMode)}"
            }.onFailure {
                _toastMessage.value = it.message ?: "复制模式失败"
            }
        }
    }

    /** 高级模式/时间槽复制：支持子集、覆盖/合并与冲突策略 */
    fun copySlots(
        sourceMode: ScheduleMode,
        targetMode: ScheduleMode,
        slotIds: List<Long>? = null,
        strategy: CopyStrategy = CopyStrategy.OVERWRITE,
        conflictPolicy: ConflictPolicy = ConflictPolicy.SKIP
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val result = planRepository.copySlots(
                    CopySlotsRequest(
                        sourceMode = sourceMode,
                        targetMode = targetMode,
                        slotIds = slotIds,
                        strategy = strategy,
                        conflictPolicy = conflictPolicy
                    )
                )
                val changed = result.copiedSlots + result.replacedSlots + result.appendedSlots > 0
                if (changed) {
                    app.slotScheduler.scheduleNext()
                    result.targetSlotIds.forEach { precacheSlotAsync(it) }
                    app.notifyRemoteChannels(pushSchedules = true)
                    app.autoBackupManager.requestAutoBackup("copy_slots")
                }
                refreshScheduleUi()
                _toastMessage.value = copySlotsSummary(result)
            }.onFailure {
                _toastMessage.value = it.message ?: "复制排课失败"
            }
        }
    }

    private fun copySlotsSummary(result: CopyResult): String {
        val parts = mutableListOf<String>()
        if (result.copiedSlots > 0) parts += "复制 ${result.copiedSlots} 个时段"
        if (result.replacedSlots > 0) parts += "替换 ${result.replacedSlots} 个"
        if (result.appendedSlots > 0) parts += "追加 ${result.appendedSlots} 个"
        if (result.skippedSlots > 0) parts += "跳过 ${result.skippedSlots} 个"
        if (parts.isEmpty()) return "没有可复制的时段"
        return "已复制排课：${parts.joinToString("，")}（共 ${result.copiedSteps} 个步骤）"
    }

    /** 批量删除指定模式下选中的时段与步骤 */
    fun deleteSlots(mode: ScheduleMode, slotIds: List<Long>) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val deleted = planRepository.deleteSlots(mode, slotIds)
                if (deleted > 0) {
                    app.slotScheduler.scheduleNext()
                    app.notifyRemoteChannels(pushSchedules = true)
                    app.autoBackupManager.requestAutoBackup("delete_slots")
                    _toastMessage.value = "已删除 $deleted 个时段"
                } else {
                    _toastMessage.value = "没有可删除的时段"
                }
                refreshScheduleUi()
            }.onFailure {
                _toastMessage.value = it.message ?: "批量删除时段失败"
            }
        }
    }

    /** 清空指定模式全部时段与步骤 */
    fun clearMode(mode: ScheduleMode) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching {
                val deleted = planRepository.clearMode(mode)
                if (deleted > 0) {
                    app.slotScheduler.scheduleNext()
                    app.notifyRemoteChannels(pushSchedules = true)
                    app.autoBackupManager.requestAutoBackup("clear_mode")
                    _toastMessage.value = "已清空${modeLabel(mode)}：删除 $deleted 个时段"
                } else {
                    _toastMessage.value = "${modeLabel(mode)}没有时段"
                }
                refreshScheduleUi()
            }.onFailure {
                _toastMessage.value = it.message ?: "清空模式失败"
            }
        }
    }

    fun deleteStep(stepId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            planRepository.deleteStep(stepId)
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已删除步骤"
        }
    }

    fun deletePlan(planId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            planRepository.deletePlan(planId)
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已删除计划，引用它的步骤一并移除"
        }
    }

    fun updateStep(step: ScheduleStepEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val normalizedStopType = step.stopType.takeIf { it in StepStopType.ALL } ?: StepStopType.BY_DURATION
            val isDuration = normalizedStopType == StepStopType.BY_DURATION ||
                normalizedStopType == StepStopType.BY_DURATION_HARD
            app.database.scheduleStepDao().update(
                step.copy(
                    stopType = normalizedStopType,
                    repeatCount = if (isDuration) 1 else step.repeatCount.coerceAtLeast(1),
                    durationLimitMin = if (isDuration) step.durationLimitMin.coerceAtLeast(1) else 0,
                    maxDurationMin = if (isDuration) null else step.maxDurationMin?.takeIf { it > 0 },
                    speed = step.speed?.coerceIn(0.5f, 2.0f)
                )
            )
            precacheSlotAsync(step.slotId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "步骤参数已保存"
        }
    }

    fun moveStep(stepId: Long, up: Boolean) {
        viewModelScope.launch(Dispatchers.IO) {
            val step = app.database.scheduleStepDao().getById(stepId) ?: return@launch
            val siblings = app.database.scheduleStepDao().getBySlot(step.slotId)
            val index = siblings.indexOfFirst { it.id == stepId }
            val swapWith = if (up) index - 1 else index + 1
            if (index < 0 || swapWith !in siblings.indices) return@launch
            val other = siblings[swapWith]
            app.database.scheduleStepDao().update(step.copy(orderIndex = other.orderIndex))
            app.database.scheduleStepDao().update(other.copy(orderIndex = step.orderIndex))
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
        }
    }

    /** 本地文件夹播放：空分类目录/无可用媒体时给出轻提示，不发送空队列 */
    fun playLocalFolderChecked(folderId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val root = java.io.File(settings.value.rootDirPath)
            val tracks = app.database.trackDao()
                .getByFolderAndSource(folderId, com.xunting.data.model.LibrarySource.LOCAL)
                .filter { com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
            if (tracks.isEmpty()) {
                _toastMessage.value = "该目录下暂无音频"
                return@launch
            }
            withContext(Dispatchers.Main.immediate) {
                withPlaybackService {
                    it.playFolder(folderId, source = com.xunting.data.model.LibrarySource.LOCAL)
                }
            }
        }
    }

    fun createPlanFromFolder(folder: FolderEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            createPlanFromLocalFolderInternal(folder)
        }
    }

    private suspend fun createPlanFromLocalFolderInternal(folder: FolderEntity): Boolean {
        val root = java.io.File(settings.value.rootDirPath)
        val playable = app.database.trackDao()
            .getByFolderAndSource(folder.id, com.xunting.data.model.LibrarySource.LOCAL)
            .filter { com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root) }
        if (playable.isEmpty()) {
            _toastMessage.value = "该目录下暂无音频"
            return false
        }
        val id = app.database.listeningPlanDao().insert(
            ListeningPlanEntity(
                name = folder.name,
                sourceUri = folder.relativePath,
                source = com.xunting.data.model.LibrarySource.LOCAL,
                playMode = PlaybackMode.ALL
            )
        )
        // 独立事件流：不参与 refreshScheduleUi 的整体状态覆盖
        _pendingPlanEdit.value = id
        app.notifyRemoteChannels(pushSchedules = true)
        refreshScheduleUi()
        _toastMessage.value = "已创建计划「${folder.name}」，请选择播放模式"
        return true
    }

    /** 本地单文件 [+]：按现有排课规则带入所属目录 */
    fun addLocalTrackToPlan(track: TrackEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val folder = app.database.folderDao().getById(track.folderId)
            if (folder == null || com.xunting.data.model.LibrarySource.normalize(folder.source) !=
                com.xunting.data.model.LibrarySource.LOCAL
            ) {
                _toastMessage.value = "未找到所属本地目录"
                return@launch
            }
            createPlanFromLocalFolderInternal(folder)
        }
    }

    fun updatePlan(plan: ListeningPlanEntity) {
        viewModelScope.launch(Dispatchers.IO) {
            val result = planRepository.savePlanEditWithResult(plan)
            val saved = result?.plan
            // 先用落库结果更新 UI，避免刷新完成前重新打开计划设置看到旧值
            if (saved != null && result != null) {
                if (result.tier != com.xunting.domain.schedule.PlanEditResetTier.TIER_4_NAME_OR_NOOP) {
                    com.xunting.media.invalidatePlaybackSnapshotForPlan(app.database, app.preferences, saved.id)
                }
                val latestState = app.database.strategyStateDao().getByItemId(saved.id)
                val updatedRoundsMap = if (latestState != null) {
                    _scheduleUi.value.slidingRoundsByPlan + (
                        saved.id to com.xunting.domain.schedule.SlidingRoundsCodec.decode(latestState.dailyQueueSnapshotJson)
                        )
                } else {
                    _scheduleUi.value.slidingRoundsByPlan - saved.id
                }
                _scheduleUi.value = _scheduleUi.value.copy(
                    plans = _scheduleUi.value.plans.map { if (it.id == saved.id) saved else it },
                    slidingRoundsByPlan = updatedRoundsMap
                )
            }
            precachePlanAsync(plan.id)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "计划参数已保存"
        }
    }

    /** 重置滑窗当前窗口进度：保留 cursorIndex 不变，清零遍数/天数/断点并失效旧恢复快照 */
    fun resetSlidingWindowProgress(planId: Long, windowAdvanceHint: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = planRepository.resetSlidingWindowProgress(planId) ?: return@launch
            com.xunting.media.invalidatePlaybackSnapshotForPlan(app.database, app.preferences, planId)
            _scheduleUi.value = _scheduleUi.value.copy(
                plans = _scheduleUi.value.plans.map { if (it.id == saved.id) saved else it },
                slidingRoundsByPlan = _scheduleUi.value.slidingRoundsByPlan - planId
            )
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            val adv = windowAdvanceHint ?: saved.windowAdvance
            _toastMessage.value = when (adv) {
                com.xunting.data.db.WindowAdvance.BY_ROUNDS -> "已重置本窗进度，将从第 1 遍重头播放"
                com.xunting.data.db.WindowAdvance.DAILY -> "已重置本窗进度，将从第 1 天重头计次"
                else -> "已重置本窗进度"
            }
        }
    }

    fun resetEbbinghausProgress(planId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            val saved = planRepository.resetEbbinghausProgress(planId)
            if (saved != null) {
                _scheduleUi.value = _scheduleUi.value.copy(
                    plans = _scheduleUi.value.plans.map { if (it.id == saved.id) saved else it }
                )
            }
            app.slotScheduler.scheduleNext()
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已重置学习进度"
        }
    }

    fun changeStepSource(stepId: Long, sourceUri: String, source: String? = null) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedSource = source ?: run {
                val rel = sourceUri.trim('/')
                app.database.folderDao().getBySourceAndRelativePath(
                    com.xunting.data.model.LibrarySource.LOCAL,
                    rel
                )?.source ?: app.database.folderDao().getBySourceAndRelativePath(
                    com.xunting.data.model.LibrarySource.NETDISK,
                    rel
                )?.source
            }
            val newPlanId = planRepository.changeStepSource(
                stepId,
                sourceUri,
                resolvedSource?.let { com.xunting.data.model.LibrarySource.normalize(it) }
            )
            if (newPlanId == null) {
                _toastMessage.value = "步骤或计划已删除"
                return@launch
            }
            app.slotScheduler.scheduleNext()
            precachePlanAsync(newPlanId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已为当前步骤更换目录；共享计划的其他时段不受影响"
        }
    }

    fun changeStepSourceFromCloud(stepId: Long, remotePath: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在「系统设置」里启动网盘服务"
                return@launch
            }
            _toastMessage.value = "正在同步网盘目录…"
            runCatching {
                val folder = app.webDavClient.syncPlanFolder(source, remotePath)
                if (folder == null) {
                    _toastMessage.value = "该网盘目录下没有可用音频"
                    return@launch
                }
                changeStepSource(stepId, folder.relativePath, com.xunting.data.model.LibrarySource.NETDISK)
            }.onFailure {
                _toastMessage.value = "网盘同步失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun changePlanSource(
        planId: Long,
        sourceUri: String,
        source: String? = null,
        openEditorAfterSave: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val resolvedSource = source ?: run {
                val rel = sourceUri.trim('/')
                app.database.folderDao().getBySourceAndRelativePath(
                    com.xunting.data.model.LibrarySource.LOCAL,
                    rel
                )?.source ?: app.database.folderDao().getBySourceAndRelativePath(
                    com.xunting.data.model.LibrarySource.NETDISK,
                    rel
                )?.source
            }
            val saved = planRepository.changePlanSource(
                planId,
                sourceUri,
                resolvedSource?.let { com.xunting.data.model.LibrarySource.normalize(it) }
            )
            if (saved == null) {
                _toastMessage.value = "目录不存在或计划已删除"
                return@launch
            }
            // 先把已重置进度与新来源的 saved 写入 UI 状态，再触发编辑弹层，防止带着旧 cursorIndex 打开回写
            _scheduleUi.value = _scheduleUi.value.copy(
                plans = _scheduleUi.value.plans.map { if (it.id == saved.id) saved else it }
            )
            if (openEditorAfterSave) {
                _pendingPlanEdit.value = saved.id
            }
            app.slotScheduler.scheduleNext()
            precachePlanAsync(planId)
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "已更换目录，进度与内容选择已重置"
        }
    }

    fun changePlanSourceFromCloud(
        planId: Long,
        remotePath: String,
        openEditorAfterSave: Boolean = false
    ) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在「系统设置」里启动网盘服务"
                return@launch
            }
            _toastMessage.value = "正在同步网盘目录…"
            runCatching {
                val folder = app.webDavClient.syncPlanFolder(source, remotePath)
                if (folder == null) {
                    _toastMessage.value = "该网盘目录下没有可用音频"
                    return@launch
                }
                changePlanSource(
                    planId,
                    folder.relativePath,
                    com.xunting.data.model.LibrarySource.NETDISK,
                    openEditorAfterSave = openEditorAfterSave
                )
            }.onFailure {
                _toastMessage.value = "网盘同步失败：${it.message ?: "网络异常"}"
            }
        }
    }

    fun advancePlanCursor(planId: Long, delta: Int) {
        viewModelScope.launch(Dispatchers.IO) {
            val plan = app.database.listeningPlanDao().getById(planId) ?: return@launch
            val next = plan.cursorIndex + delta
            // 仓库层按可播曲目总数钳制；播放中的旧会话继续放完，下次到点按新窗口生效（写回乐观锁保证不反写）
            val saved = planRepository.markManualProgressChange(planId, next) ?: return@launch
            app.notifyRemoteChannels(pushSchedules = true)
            refreshScheduleUi()
            _toastMessage.value = "起始集数已调整为第 ${saved.cursorIndex + 1} 集"
        }
    }

    fun startSlotNow(slotId: Long) {
        withPlaybackService { it.startSlotNow(slotId) }
        _toastMessage.value = "正在执行时段"
    }

    fun startStepNow(slotId: Long, stepId: Long) {
        withPlaybackService { it.startStepNow(slotId, stepId) }
        _toastMessage.value = "正在试播步骤"
    }

    fun precacheSlot(slotId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.downloadManager.packScheduleOffline(slotId) }
                .onSuccess { added ->
                    _toastMessage.value = if (added > 0) {
                        "已将 $added 首曲目加入离线缓存队列"
                    } else {
                        "该时段曲目均已离线就绪"
                    }
                }
                .onFailure {
                    _toastMessage.value = "离线缓存触发失败：${it.message ?: "请检查网盘连接"}"
                }
        }
    }

    private fun precacheSlotAsync(slotId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.downloadManager.packScheduleOffline(slotId) }
        }
    }

    private fun precachePlanAsync(planId: Long) {
        viewModelScope.launch(Dispatchers.IO) {
            runCatching { app.downloadManager.packSlotsForPlan(planId) }
        }
    }

    fun consumePendingPlanEdit() {
        _pendingPlanEdit.value = null
    }

    fun consumePendingStepEdit() {
        _pendingStepEdit.value = null
    }

    /** 新建计划：浏览网盘目录（只列子目录） */
    suspend fun loadCloudFolders(remotePath: String): List<CloudFolderEntry> =
        withContext(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource() ?: return@withContext emptyList()
            app.webDavClient.listDirectory(source, remotePath)
                .filter { it.isDirectory }
                .sortedBy { it.name }
                .map {
                    CloudFolderEntry(
                        name = it.name,
                        path = it.remotePath,
                        source = com.xunting.data.model.LibrarySource.NETDISK
                    )
                }
        }

    /** 新建计划：把网盘目录同步入库（只同步元数据，不下载音频）并创建计划 */
    fun createPlanFromCloudFolder(remotePath: String, name: String) {
        viewModelScope.launch(Dispatchers.IO) {
            val source = app.webDavClient.getDefaultSource()
            if (source == null) {
                _toastMessage.value = "请先在「系统设置」里启动网盘服务"
                return@launch
            }
            _toastMessage.value = "正在同步网盘目录…"
            runCatching {
                val folder = app.webDavClient.syncPlanFolder(source, remotePath)
                if (folder == null) {
                    _toastMessage.value = "该网盘目录下没有可用音频"
                    return@launch
                }
                val id = app.database.listeningPlanDao().insert(
                    ListeningPlanEntity(
                        name = name.ifBlank { folder.name },
                        sourceUri = folder.relativePath,
                        source = com.xunting.data.model.LibrarySource.NETDISK,
                        playMode = PlaybackMode.ALL
                    )
                )
                _pendingPlanEdit.value = id
                app.notifyRemoteChannels(pushSchedules = true)
                refreshScheduleUi()
                _toastMessage.value = "已创建计划「${folder.name}」，请选择播放模式"
            }.onFailure {
                _toastMessage.value = "网盘同步失败：${it.message ?: "网络异常"}"
            }
        }
    }

    /** 计划设置里的音频勾选列表（目录内全部可播曲目） */
    suspend fun loadPlanTracks(planId: Long): List<PlanTrackItem> = withContext(Dispatchers.IO) {
        val plan = app.database.listeningPlanDao().getById(planId) ?: return@withContext emptyList()
        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
        val folder = app.database.folderDao().getBySourceAndRelativePath(
            planSource,
            plan.sourceUri.trim('/')
        ) ?: return@withContext emptyList()
        app.database.trackDao().getByFolderAndSource(folder.id, planSource)
            .let { com.xunting.domain.compiler.PlanTrackSelection.playable(it) }
            .map { PlanTrackItem(id = it.id, title = it.title, durationMs = it.durationMs) }
    }

    /** 步骤参数弹窗的实时预览数据：计划 + 可播曲目（只读一次，改动在本地即时计算） */
    suspend fun loadStepPreviewSource(planId: Long): StepPreviewSource? = withContext(Dispatchers.IO) {
        val plan = app.database.listeningPlanDao().getById(planId) ?: return@withContext null
        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
        val folder = app.database.folderDao().getBySourceAndRelativePath(
            planSource,
            plan.sourceUri.trim('/')
        ) ?: return@withContext null
        val tracks = com.xunting.domain.compiler.PlanTrackSelection.apply(
            plan,
            app.database.trackDao().getByFolderAndSource(folder.id, planSource)
        )
        val state = app.database.strategyStateDao().getByItemId(plan.id)
        val context = com.xunting.domain.compiler.StepPreviewPlanner.context(
            plan = plan,
            tracks = tracks,
            today = java.time.LocalDate.now().toString(),
            ebbinghausHistoryJson = state?.ebbinghausHistoryJson,
            ebbinghausCursorIndex = state?.cursorIndex,
            ebbinghausLastAdvanceDate = state?.lastAdvanceDate
        )
        StepPreviewSource(
            plan = context.plan,
            tracks = tracks,
            folderDefaultSpeed = folder.defaultSpeed ?: 1.0f,
            pendingCrossDay = context.pendingCrossDay,
            ebbinghausTracks = context.ebbinghausTracks,
            slidingRoundsRuntime = com.xunting.domain.schedule.SlidingRoundsCodec.decode(state?.dailyQueueSnapshotJson)
        )
    }
}

/** 计划设置里可勾选的音频 */
data class PlanTrackItem(val id: Long, val title: String, val durationMs: Long)

/** 网盘目录条目（新建计划用） */
data class CloudFolderEntry(
    val name: String,
    val path: String,
    val source: String = com.xunting.data.model.LibrarySource.NETDISK
)

/** 网盘资源页浏览状态 */
data class NetdiskLibraryUiState(
    val path: String = "/",
    val entries: List<com.xunting.sync.WebDavEntry> = emptyList(),
    val loading: Boolean = false,
    val error: String? = null,
    val loaded: Boolean = false
)

/** 步骤预览数据源（计划 + 曲目；已含跨日虚拟推进结果） */
data class StepPreviewSource(
    val plan: com.xunting.data.db.ListeningPlanEntity,
    val tracks: List<com.xunting.data.db.TrackEntity>,
    val folderDefaultSpeed: Float = 1.0f,
    val pendingCrossDay: Boolean = false,
    val ebbinghausTracks: List<com.xunting.data.db.TrackEntity>? = null,
    val slidingRoundsRuntime: com.xunting.domain.schedule.SlidingRoundsRuntime? = null
)

/** 排课页 UI 状态快照 */
data class ScheduleUiState(
    val control: ScheduleControlState = ScheduleControlState(),
    val configs: Map<ScheduleMode, Int> = emptyMap(),
    val slots: List<ScheduleSlotEntity> = emptyList(),
    val stepsBySlot: Map<Long, List<ScheduleStepEntity>> = emptyMap(),
    val plans: List<ListeningPlanEntity> = emptyList(),
    val planTrackCounts: Map<Long, Int> = emptyMap(),
    val slidingRoundsByPlan: Map<Long, com.xunting.domain.schedule.SlidingRoundsRuntime> = emptyMap(),
    val ebbinghausLastAdvanceDateByPlan: Map<Long, String> = emptyMap(),
    val nextTriggerAt: LocalDateTime? = null,
    val nextSlotId: Long? = null,
    val nextSlotCachedReady: String? = null,
    val playableAlbumIds: Set<Long> = emptySet(),
    val visibleFolderIds: Set<Long> = emptySet(),
    val customModeName: String = "自定义"
)
