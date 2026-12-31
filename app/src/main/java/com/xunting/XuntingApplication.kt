package com.xunting

import android.app.Application
import android.util.Log
import com.xunting.data.db.AutoBackupManager
import com.xunting.data.db.BackupManager
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.data.scanner.LocalMediaScanner
import com.xunting.domain.deletion.LocalMediaDeletionRepository
import com.xunting.domain.scheduler.SlotScheduler
import com.xunting.media.PlaybackHub
import com.xunting.remote.CloudAuthAlertDto
import com.xunting.remote.DeviceEnv
import com.xunting.remote.DeviceEnvironmentDetector
import com.xunting.remote.DeviceTelemetryBuilder
import com.xunting.remote.HomeNetworkFingerprint
import com.xunting.remote.LocalFallbackServer
import com.xunting.domain.schedule.ListeningPlanRepository
import com.xunting.remote.MqttBridgeService
import com.xunting.remote.PublicIpResolver
import com.xunting.remote.RemoteCommandRouter
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.CloudAuthAlertMonitor
import com.xunting.sync.DownloadManager
import com.xunting.sync.DownloadQueueService
import com.xunting.sync.OpenListBootstrapManager
import com.xunting.sync.OpenListBootstrapPolicy
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessManager
import com.xunting.sync.OpenListStorageItem
import com.xunting.sync.WebDavClient
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.drop
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/**
 * 全局应用入口与轻量级依赖容器
 */
class XuntingApplication : Application() {

    val appScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * 本次进程启动是否为全新安装后的首次启动：
     * 在任何 DataStore 写入之前判断 `xunting_prefs.preferences_pb` 是否已存在——不存在即全新安装，
     * 覆盖升级 / 普通重启都会保留该文件，用于「首次启动权限向导」只对全新安装弹一次。
     */
    @Volatile
    var isFreshInstallAtLaunch: Boolean = false
        private set

    lateinit var database: XuntingDatabase
        private set
    lateinit var preferences: XuntingPreferences
        private set
    lateinit var mediaScanner: LocalMediaScanner
        private set
    lateinit var localMediaDeletionRepository: LocalMediaDeletionRepository
        private set
    lateinit var slotScheduler: SlotScheduler
        private set
    lateinit var scheduleSnapshotRepository: com.xunting.domain.schedule.ScheduleSnapshotRepository
        private set
    lateinit var backupManager: BackupManager
        private set
    lateinit var autoBackupManager: AutoBackupManager
        private set
    lateinit var telemetryBuilder: DeviceTelemetryBuilder
        private set
    lateinit var deviceEnvironmentDetector: DeviceEnvironmentDetector
        private set
    lateinit var publicIpResolver: PublicIpResolver
        private set
    lateinit var commandRouter: RemoteCommandRouter
        private set
    lateinit var mqttBridge: MqttBridgeService
        private set
    lateinit var localFallbackServer: LocalFallbackServer
        private set
    lateinit var webDavClient: WebDavClient
        private set
    lateinit var localLibraryRepository: com.xunting.domain.library.LocalLibraryRepository
        private set
    lateinit var downloadManager: DownloadManager
        private set
    lateinit var cacheLruEvictor: CacheLruEvictor
        private set
    lateinit var openListProcessManager: OpenListProcessManager
        private set
    lateinit var openListApiClient: OpenListLocalApiClient
        private set
    lateinit var openListBootstrap: OpenListBootstrapManager
        private set
    lateinit var cloudAuthAlertMonitor: CloudAuthAlertMonitor
        private set

    override fun onCreate() {
        super.onCreate()
        // 必须在任何 DataStore 写入之前判断，用于区分「全新安装」与「老用户覆盖升级」
        isFreshInstallAtLaunch = runCatching {
            !java.io.File(filesDir, "datastore/xunting_prefs.preferences_pb").exists()
        }.getOrDefault(false)
        database = XuntingDatabase.getInstance(this)
        preferences = XuntingPreferences(this)
        mediaScanner = LocalMediaScanner(database, appScope)
        localLibraryRepository = com.xunting.domain.library.LocalLibraryRepository(
            dataSource = com.xunting.domain.library.RoomLocalLibraryDataSource(database),
            rootDirProvider = { java.io.File(preferences.getSettings().rootDirPath) }
        )
        localMediaDeletionRepository = LocalMediaDeletionRepository(
            db = database,
            prefs = preferences
        ) { affectedTrackIds ->
            // 删除前若正在播放目标曲目，先停止并释放播放器占用，避免继续读取已删除的文件
            val service = PlaybackHub.activeService
            if (service != null) {
                withContext(Dispatchers.Main.immediate) { service.releaseForLocalDeletion(affectedTrackIds) }
            }
        }
        slotScheduler = SlotScheduler(this, database, preferences)
        scheduleSnapshotRepository = com.xunting.domain.schedule.ScheduleSnapshotRepository(
            db = database,
            prefs = preferences,
            scheduler = slotScheduler,
            scope = appScope
        )
        backupManager = BackupManager(database, preferences)
        autoBackupManager = AutoBackupManager(
            backupManager = backupManager,
            prefs = preferences,
            scope = appScope
        )
        openListApiClient = OpenListLocalApiClient()
        cloudAuthAlertMonitor = CloudAuthAlertMonitor(
            scope = appScope,
            isOpenListReady = {
                ::openListProcessManager.isInitialized &&
                    openListProcessManager.isAliveNow() &&
                    openListProcessManager.state.value.phase == OpenListPhase.RUNNING
            },
            inspectStorages = { inspectOpenListStoragesSilently() },
            onAlertsChanged = { notifyRemoteChannels(pushSchedules = false) }
        )
        openListProcessManager = OpenListProcessManager(
            context = this,
            scope = appScope,
            onAliveChanged = { alive ->
                notifyRemoteChannels(pushSchedules = false)
                if (alive) triggerCloudAuthActiveInspectAsync()
            }
        )
        webDavClient = WebDavClient(database) { preferences.getSettings().rootDirPath }
        openListBootstrap = OpenListBootstrapManager(
            preferences = preferences,
            database = database,
            processManager = openListProcessManager,
            apiClient = openListApiClient,
            webDavClient = webDavClient
        )
        // 显式刷新网盘目录时穿透本机 OpenList 30 分钟缓存；日常浏览保持命中缓存
        webDavClient.onForceRefreshLocalOpenList = { source, remotePath ->
            openListBootstrap.refreshDirectoryCache(source, remotePath)
        }
        // 根目录 WebDAV 500 时核对挂载数，区分「未挂载空态」与真实服务报错
        webDavClient.onQueryLocalStorageCount = { source ->
            if (OpenListBootstrapPolicy.isLocalOpenListUrl(source.baseUrl)) {
                openListBootstrap.queryLocalStorageCount()
            } else {
                null
            }
        }
        // 被动钩子：WebDAV 访问或下载重试耗尽遇到 401/403 时触发凭证失效核验
        webDavClient.onAuthHttpError = { remotePath, code ->
            cloudAuthAlertMonitor.onAuthFailureExhausted(remotePath, "HTTP $code")
        }
        DownloadQueueService.onDownloadAuthFailureExhausted = { remotePath, code ->
            cloudAuthAlertMonitor.onAuthFailureExhausted(remotePath, "HTTP $code")
        }
        cacheLruEvictor = CacheLruEvictor(this, database, preferences)
        downloadManager = DownloadManager(this, database, preferences, webDavClient, appScope)
        publicIpResolver = PublicIpResolver(
            context = this,
            scope = appScope,
            prefs = preferences,
            onNetworkTelemetryChanged = { notifyRemoteChannels(pushSchedules = false) }
        )
        deviceEnvironmentDetector = DeviceEnvironmentDetector(this)
        deviceEnvironmentDetector.start()
        telemetryBuilder = DeviceTelemetryBuilder(
            context = this,
            db = database,
            prefs = preferences,
            slotScheduler = slotScheduler,
            openListProcessManager = openListProcessManager,
            cacheLruEvictor = cacheLruEvictor,
            publicIpResolver = publicIpResolver,
            deviceEnvironmentDetector = deviceEnvironmentDetector,
            expiredCloudProvidersProvider = {
                cloudAuthAlertMonitor.alerts.value.map {
                    CloudAuthAlertDto(provider = it.providerKey, label = it.providerLabel, reason = it.reason)
                }
            }
        )

        commandRouter = RemoteCommandRouter(
            context = this,
            db = database,
            prefs = preferences,
            scanner = mediaScanner,
            localMediaDeletionRepository = localMediaDeletionRepository,
            localLibraryRepository = localLibraryRepository,
            telemetryBuilder = telemetryBuilder,
            deviceEnvironmentDetector = deviceEnvironmentDetector,
            webDavClient = webDavClient,
            downloadManager = downloadManager,
            cacheLruEvictor = cacheLruEvictor,
            onStateMutated = { pushSchedules ->
                // 指令显式要求推送排课快照时立即推送；快照流仍会做最终兜底广播
                notifyRemoteChannels(pushSchedules = pushSchedules)
            }
        )

        mqttBridge = MqttBridgeService(
            context = this,
            scope = appScope,
            prefs = preferences,
            telemetryBuilder = telemetryBuilder,
            commandRouter = commandRouter
        )

        localFallbackServer = LocalFallbackServer(
            context = this,
            scope = appScope,
            prefs = preferences,
            telemetryBuilder = telemetryBuilder,
            commandRouter = commandRouter,
            onLocalFileIndexed = { rootDir, file ->
                mediaScanner.indexUploadedLocalFile(rootDir.absolutePath, file)
            },
            onLocalDirectoryIndexed = { rootDir, relativeDirPath ->
                mediaScanner.ensureLocalDirectoryIndexed(rootDir.absolutePath, relativeDirPath)
            }
        )

        // 本机 OpenList 独立自举协程：不受其它启动步骤异常影响；全新安装首次自动拉起服务、
        // 托管管理员密码并写入本机 WebDAV 源；老用户仅复用既有凭据不覆盖其密码/挂载。
        appScope.launch(Dispatchers.IO) {
            runCatching {
                openListBootstrap.markFreshDataDirPendingIfNeeded()
                openListBootstrap.ensureInitialized().onFailure { err ->
                    Log.w("XuntingApplication", "OpenList 后台自举未完成: ${err.message}")
                }
            }.onFailure { err ->
                Log.w("XuntingApplication", "OpenList 后台自举异常", err)
            }
        }

        appScope.launch(Dispatchers.IO) {
            preferences.ensureDeviceId()
            // 旧默认 workers.dev / 空公网远控地址一次性平滑迁移至新默认域名；自定义地址保持不变
            runCatching { preferences.migrateLegacyPublicWebBaseUrlIfNeeded() }
            // 全新安装立即生成并持久化随机 4 位非弱 PIN，老用户已有 PIN 保持不变
            preferences.ensurePin()
            XuntingDatabase.seedDefaults(database)
            // 启动时幂等补齐 4 条模式星期配置（含旧库升级的 CUSTOM 空星期）
            ListeningPlanRepository(database).ensureDefaultConfigs()
            // 排课 v2 启动期一次性 DataStore「长假接管」幂等对账（含 HOLIDAY 空表防静音兜底）
            runCatching {
                com.xunting.domain.schedule.ScheduleV2StartupReconciler.reconcileIfNeeded(
                    com.xunting.domain.schedule.RoomScheduleV2ReconcileStore(database, preferences)
                )
            }.onFailure { err ->
                Log.w("XuntingApplication", "启动期排课 v2 状态对账异常", err)
            }
            XuntingDatabase.clearCorruptedFlagsOnce(database, preferences)
            slotScheduler.scheduleNext()
            openListProcessManager.ensureStarted()
            downloadManager.engine.recoverOnStartup()
            publicIpResolver.start()
            mqttBridge.start()
            localFallbackServer.observePreferenceAndManageLifecycle()
        }

        // 单源广播：任何 App/Web/闹钟导致的排课快照变化，都会自动推送到 Ktor SSE 与 MQTT，并触发受守卫保护的外置自动备份
        appScope.launch {
            scheduleSnapshotRepository.snapshotFlow
                .drop(1)
                .collect {
                    notifyRemoteChannels(pushSchedules = true)
                    autoBackupManager.requestAutoBackup("schedule_changed")
                }
        }

        // 居家网络配置变化时刷新环境判定（含备份恢复、远端 SET_CURRENT_NETWORK_AS_HOME）
        appScope.launch {
            preferences.settingsFlow
                .map { settings ->
                    HomeNetworkFingerprint(
                        ssid = settings.homeWifiSsid,
                        bssid = settings.homeWifiBssid,
                        gatewayIp = settings.homeGatewayIp,
                        subnetPrefix = settings.homeSubnetPrefix
                    )
                }
                .distinctUntilChanged()
                .collect { fingerprint ->
                    deviceEnvironmentDetector.updateHomeFingerprint(fingerprint)
                }
        }

        // 网络环境或关键展示字段变化时，立即推送遥测状态，不等慢心跳
        appScope.launch {
            deviceEnvironmentDetector.snapshot
                .map { it.displayKey }
                .distinctUntilChanged()
                .drop(1)
                .collect {
                    localFallbackServer.refreshLanUrl()
                    notifyRemoteChannels(pushSchedules = false)
                    // 网络从离线恢复为任意在线环境时触发低频主动巡检（30 分钟冷却内自动跳过）
                    if (deviceEnvironmentDetector.snapshot.value.env != DeviceEnv.OFFLINE) {
                        triggerCloudAuthActiveInspectAsync()
                    }
                }
        }
    }

    override fun onTerminate() {
        if (::mqttBridge.isInitialized) {
            mqttBridge.stop()
        }
        super.onTerminate()
    }

    /**
     * 轻量只读探测本机 OpenList 存储列表：
     * 不调用 ensureStarted()/delay() 等重型启动逻辑，仅在 OpenList 已存活时尝试登录并读取存储状态。
     */
    private suspend fun inspectOpenListStoragesSilently(): Result<List<OpenListStorageItem>> =
        withContext(Dispatchers.IO) {
            runCatching {
                if (openListBootstrap.isRateLimitCircuitOpen()) {
                    error(com.xunting.sync.OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE)
                }
                if (!openListProcessManager.isAliveNow()) {
                    error("OpenList 未运行")
                }
                val sources = database.cloudSourceDao().getAll()
                val storedPwd = preferences.getSettings().openListAdminPassword
                val candidates = buildList<Pair<String, String>> {
                    sources.forEach { source ->
                        val base = source.baseUrl.lowercase()
                        val isLocal = base.contains("127.0.0.1") || base.contains("localhost")
                        if (isLocal) {
                            val user = source.username?.trim().orEmpty().ifBlank { "admin" }
                            val pwd = source.password.orEmpty()
                            if (pwd.isNotBlank()) add(user to pwd)
                        }
                    }
                    // 仅在已保存随机管理员口令时尝试，严禁回退不安全的 admin/admin 默认密码
                    if (storedPwd.isNotBlank()) {
                        add("admin" to storedPwd)
                    }
                }.distinct()

                var lastError: Throwable? = null
                for ((user, pwd) in candidates) {
                    val loginRes = openListApiClient.login(user, pwd)
                    val token = loginRes.getOrNull()
                    if (token != null) {
                        return@runCatching openListApiClient.listStorages(token).getOrThrow()
                    }
                    lastError = loginRes.exceptionOrNull()
                    if (openListBootstrap.noteRateLimitObserved(lastError)) {
                        throw IllegalStateException(com.xunting.sync.OpenListBootstrapPolicy.RATE_LIMIT_MESSAGE)
                    }
                }
                throw lastError ?: IllegalStateException("无法登录本地 OpenList")
            }
        }

    /** 旁路触发低频主动巡检：检查是否存在网盘源后交由监控器做 30 分钟冷却保护 */
    fun triggerCloudAuthActiveInspectAsync() {
        if (!::cloudAuthAlertMonitor.isInitialized) return
        appScope.launch(Dispatchers.IO) {
            val hasCloudSources = runCatching {
                database.cloudSourceDao().getAll().any {
                    com.xunting.sync.OpenListBootstrapPolicy.isSourceCredentialReady(it)
                }
            }.getOrDefault(false)
            cloudAuthAlertMonitor.triggerActiveInspectAsync(hasCloudSources)
        }
    }

    fun notifyRemoteChannels(pushSchedules: Boolean = false) {
        if (::mqttBridge.isInitialized) {
            mqttBridge.notifyStateChanged(pushSchedules)
        }
        if (::localFallbackServer.isInitialized) {
            localFallbackServer.notifyStateChanged(pushSchedules)
        }
    }
}
