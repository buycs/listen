package com.xunting.remote

import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.os.BatteryManager
import android.os.Environment
import android.os.StatFs
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.TargetType
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.scheduler.SlotScheduler
import com.xunting.media.PlaybackHub
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.OpenListProcessManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import java.net.Inet4Address
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.UUID
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.roundToInt

data class BatteryInfo(val percent: Int, val charging: Boolean, val tempC: Double)

/**
 * 设备体检遥测与 status 快照构建器
 */
class DeviceTelemetryBuilder(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val slotScheduler: SlotScheduler,
    private val openListProcessManager: OpenListProcessManager,
    private val cacheLruEvictor: CacheLruEvictor? = null,
    private val publicIpResolver: PublicIpResolver? = null,
    private val deviceEnvironmentDetector: DeviceEnvironmentDetector? = null,
    /** 已失效网盘授权告警提供器（默认空列表，保持既有调用方向后兼容） */
    private val expiredCloudProvidersProvider: () -> List<CloudAuthAlertDto> = { emptyList() },
    /** 进程级唯一启动标识（重启后变化，供 Web 端重置旧版本号防锁死） */
    private val bootId: String = UUID.randomUUID().toString().replace("-", "").take(12)
) {
    companion object {
        private const val NEXT_TRIGGER_CACHE_TTL_MS = 15_000L

        /** 计算播放队列摘要哈希（空队列返回空串；非空取 SHA-256 前 16 位 hex） */
        internal fun computeQueueHash(queue: List<QueueItemDto>): String {
            if (queue.isEmpty()) return ""
            val digest = MessageDigest.getInstance("SHA-256")
            digest.update(queue.size.toString().toByteArray(Charsets.UTF_8))
            digest.update('|'.code.toByte())
            for (item in queue) {
                digest.update(item.trackId.toString().toByteArray(Charsets.UTF_8))
                digest.update(':'.code.toByte())
                digest.update(item.stepOrder.toString().toByteArray(Charsets.UTF_8))
                digest.update(':'.code.toByte())
                digest.update(item.durationMs.toString().toByteArray(Charsets.UTF_8))
                digest.update(':'.code.toByte())
                digest.update(item.title.toByteArray(Charsets.UTF_8))
                digest.update('\n'.code.toByte())
            }
            val bytes = digest.digest()
            val hex = CharArray(16)
            val alphabet = "0123456789abcdef"
            for (i in 0 until 8) {
                val v = bytes[i].toInt() and 0xFF
                hex[i * 2] = alphabet[v ushr 4]
                hex[i * 2 + 1] = alphabet[v and 0x0F]
            }
            return String(hex)
        }
    }

    private val json = Json { ignoreUnknownKeys = true }
    private val statusRev = AtomicLong(0L)
    private val scheduleRev = AtomicLong(0L)

    @Volatile
    private var cachedNextTriggerKey: String = ""

    @Volatile
    private var cachedNextTriggerReady: String = "0/0"

    @Volatile
    private var cachedNextTriggerAtMs: Long = 0L

    /**
     * 构建状态快照。
     * @param omitQueueIfHashMatches 非空且与当前队列哈希一致时省略 queue 明细并置 queueUnchanged=true；
     *                               默认 null（GET_STATUS 等主动拉取始终返回完整 queue）。
     */
    suspend fun buildStatusSnapshot(omitQueueIfHashMatches: String? = null): StatusSnapshot = withContext(Dispatchers.IO) {
        val nowMs = System.currentTimeMillis()
        val settings = prefs.getSettings()
        val control = com.xunting.domain.schedule.ScheduleControlRepository(prefs).read(nowMs / 1000L)
        val pb = PlaybackHub.state.value
        val nextSlot = slotScheduler.nextTrigger.value ?: slotScheduler.scheduleNext()
        val tasks = db.downloadTaskDao().getAll()
        val activeTask = tasks.firstOrNull { it.status == DownloadStatus.DOWNLOADING }

        val nextTriggerDto = nextSlot?.let { trigger ->
            val epochSec = trigger.triggerAt
                .atZone(java.time.ZoneId.systemDefault())
                .toInstant()
                .toEpochMilli() / 1000L
            val triggerKey = "${trigger.slot.id}|$epochSec"
            val ready = if (activeTask == null &&
                triggerKey == cachedNextTriggerKey &&
                nowMs - cachedNextTriggerAtMs in 0L until NEXT_TRIGGER_CACHE_TTL_MS
            ) {
                cachedNextTriggerReady
            } else {
                val steps = db.scheduleStepDao().getBySlot(trigger.slot.id).filter { it.enabled }
                var cached = 0
                var total = 0
                steps.forEach { step ->
                    val plan = db.listeningPlanDao().getById(step.planId) ?: return@forEach
                    val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
                    val folder = db.folderDao().getBySourceAndRelativePath(
                        planSource,
                        plan.sourceUri.trim('/')
                    ) ?: return@forEach
                    val tracks = db.trackDao().getByFolderAndSource(folder.id, planSource)
                    total += tracks.size
                    cached += tracks.count { it.isCached == 1 }
                }
                "$cached/$total".also { value ->
                    cachedNextTriggerKey = triggerKey
                    cachedNextTriggerReady = value
                    cachedNextTriggerAtMs = nowMs
                }
            }
            NextTriggerDto(
                scheduleId = trigger.slot.id,
                scheduleName = trigger.slot.label.ifBlank { "时段 ${trigger.slot.startTime}" },
                label = com.xunting.domain.schedule.ScheduleModeResolver.displayName(
                    trigger.slot.mode,
                    settings.customModeName
                ),
                epochSec = epochSec,
                cachedReady = ready
            )
        }

        val pendingCount = tasks.count { it.status == DownloadStatus.QUEUED }
        val failedCount = tasks.count { it.status == DownloadStatus.FAILED }
        val dlPercent = if (activeTask != null && activeTask.expectedSize > 0L) {
            ((activeTask.downloadedBytes * 100.0) / activeTask.expectedSize).roundToInt().coerceIn(0, 100)
        } else {
            0
        }

        val battery = readBatteryTelemetry()
        val freeGb = readFreeStorageGb()
        val totalGb = readTotalStorageGb()
        val openListAlive = openListProcessManager.isAliveNow()
        val wifiConnected = isWifiConnected()
        val localIp = if (settings.localWebEnabled && wifiConnected) getLocalWifiIpv4() else null
        val lanUrl = if (settings.localWebEnabled && wifiConnected && !localIp.isNullOrBlank()) {
            "http://$localIp:${LocalFallbackServer.DEFAULT_PORT}"
        } else {
            ""
        }
        val publicIp = publicIpResolver?.currentPublicIp().orEmpty()
        val environment = deviceEnvironmentDetector?.snapshot?.value ?: DeviceEnvironmentSnapshot()
        val audioChannel = PlaybackHub.audioOutputChannel.value

        val cacheUsedMb = runCatching { cacheLruEvictor?.inspectStats()?.usedMb ?: 0 }.getOrDefault(0)

        // 今日各角色已听分钟数：按今日所有有效账本独立累加每个角色
        val todayDate = java.time.LocalDate.now()
        val zone = java.time.ZoneId.systemDefault()
        val todayStartMs = todayDate.atStartOfDay(zone).toInstant().toEpochMilli()
        val tomorrowStartMs = todayDate.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val todayLogs = db.playLogDao().getBetween(todayStartMs, tomorrowStartMs)
        val todayRoleMinutes = StatsAggregator.computeTodayRoleMinutes(
            logs = todayLogs,
            roles = settings.childRoles,
            startMs = todayStartMs,
            endMs = tomorrowStartMs
        )
        // 今日总计（每条记录只计一次）与未分配秒数：供 App 首页与 Web 首页的多孩「今日总计」行使用
        val todaySummary = StatsAggregator.computeTodayListeningSummary(
            logs = todayLogs,
            roles = settings.childRoles,
            startMs = todayStartMs,
            endMs = tomorrowStartMs
        )

        val fullQueue = pb.queue.map {
            QueueItemDto(
                trackId = it.trackId,
                title = it.title,
                speed = it.speed,
                stepOrder = it.stepOrder,
                durationMs = it.durationMs
            )
        }
        val queueHash = computeQueueHash(fullQueue)
        val shouldOmitQueue = !omitQueueIfHashMatches.isNullOrEmpty() &&
            fullQueue.isNotEmpty() &&
            omitQueueIfHashMatches == queueHash

        StatusSnapshot(
            ts = nowMs / 1000L,
            playing = pb.playing,
            track = pb.activeTrack?.let {
                TrackStatusDto(
                    id = it.id,
                    title = it.title,
                    folder = it.folderPath,
                    posMs = it.positionMs,
                    durMs = it.durationMs
                )
            },
            speed = pb.speed,
            abLoop = AbLoopDto(pb.abLoop.active, pb.abLoop.aMs, pb.abLoop.bMs),
            volume = VolumeDto(
                current = pb.audioOutput.currentVolumePercent,
                outputType = pb.audioOutput.outputType.name,
                deviceName = pb.audioOutput.deviceName,
                loudnessNorm = settings.loudnessNormEnabled
            ),
            globalPausedUntil = settings.globalPausedUntilEpochSec,
            activeScheduleName = pb.activeScheduleName,
            queueIndex = pb.queueIndex,
            queueTotal = pb.queueTotal,
            queue = if (shouldOmitQueue) emptyList() else fullQueue,
            sleepTimerEndAtMs = pb.sleepTimerEndAtMs,
            sleepTimerStopAfterTrack = pb.sleepTimerStopAfterTrack,
            softStopPendingFinish = pb.softStopPendingFinish,
            lastAlert = pb.lastAlertMessage,
            nextTrigger = nextTriggerDto,
            download = DownloadStatusDto(
                active = activeTask != null,
                fileName = activeTask?.localTargetPath?.substringAfterLast('/') ?: "",
                percent = dlPercent,
                pendingCount = pendingCount,
                failedCount = failedCount
            ),
            health = HealthTelemetryDto(
                batteryPct = battery.percent,
                charging = battery.charging,
                batteryTempC = battery.tempC,
                freeStorageGb = freeGb,
                totalStorageGb = totalGb,
                openListAlive = openListAlive,
                localWebEnabled = settings.localWebEnabled,
                localWebUrl = lanUrl,
                lanUrl = lanUrl,
                // 局域网直连页经状态推送实时同步「切回外出」目标地址（不回退局域网地址，两者皆空时留空由 Web 用内置默认兜底）
                remoteUrl = com.xunting.data.prefs.XuntingPreferences.resolveEffectivePublicWebUrl(
                    configured = settings.publicWebBaseUrl
                ),
                publicIp = publicIp,
                expiredCloudProviders = runCatching { expiredCloudProvidersProvider() }
                    .getOrDefault(emptyList())
            ),
            settings = SettingsSummaryDto(
                headsetMaxVol = settings.headsetMaxVolPercent,
                speakerDefaultVol = settings.speakerDefaultVolPercent,
                scheduleHeadsetVol = settings.scheduleHeadsetVolPercent,
                softStopMaxOvertimeMin = settings.softStopMaxOvertimeMin,
                loudnessNorm = settings.loudnessNormEnabled,
                btSpeakerKeepAlive = settings.btSpeakerKeepAliveEnabled,
                rootDirPath = settings.rootDirPath,
                cacheLimitMb = settings.cacheLimitMb,
                cacheUsedMb = cacheUsedMb,
                dailyTargetMinutes = settings.dailyTargetMinutes,
                globalDailyTargetMinutes = settings.dailyTargetMinutes
            ),
            customModeName = settings.customModeName,
            roles = settings.childRoles,
            todayRoleMinutes = todayRoleMinutes,
            todayTotalSeconds = todaySummary.totalSeconds,
            todayUnassignedSeconds = todaySummary.unassignedSeconds,
            deviceEnv = environment.env.name,
                deviceNetworkLabel = environment.label,
            currentWifiSsid = environment.currentWifiSsid,
            currentSubnet = environment.currentSubnet,
            isHomeNetworkConfigured = environment.isHomeNetworkConfigured,
            audioOutputType = audioChannel.type.name,
            audioOutputLabel = audioChannel.label,
            audioOutputDeviceName = audioChannel.deviceName,
            tempPauseUntilMs = pb.tempPauseResumeAtMs,
            tempPauseMinutes = pb.tempPauseMinutes.takeIf {
                pb.tempPauseResumeAtMs != null && it > 0
            },
            tsMs = nowMs,
            rev = statusRev.incrementAndGet(),
            scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
            isHolidayMode = control.isHolidayMode,
            activeScheduleTable = control.activeScheduleTable.name,
            bootId = bootId,
            queueHash = queueHash,
            queueUnchanged = shouldOmitQueue
        )
    }

    /** 新调度模型快照：Web 排课页读写用 */
    suspend fun buildScheduleState(): ScheduleStateDto = withContext(Dispatchers.IO) {
        val controlRepo = com.xunting.domain.schedule.ScheduleControlRepository(prefs)
        val planRepo = com.xunting.domain.schedule.ListeningPlanRepository(db)
        planRepo.ensureDefaultConfigs()
        val control = controlRepo.read()
        val configs = planRepo.loadConfigs()
        val customModeName = prefs.getSettings().customModeName

        val allSlots = db.scheduleSlotDao().getAll()
        val dualSlots = allSlots.filter { it.mode in com.xunting.data.db.ScheduleMode.DUAL_TABLES }
        val sortedDualSlots =
            com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(
                dualSlots.filter { it.mode == com.xunting.data.db.ScheduleMode.REGULAR }
            ) + com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(
                dualSlots.filter { it.mode == com.xunting.data.db.ScheduleMode.HOLIDAY }
            )
        val stepsBySlot = db.scheduleStepDao().getAll().groupBy { it.slotId }
        val strategyStatesByPlan = db.strategyStateDao().getAll().associateBy { it.scheduleItemId }
        val allFolders = db.folderDao().getAllFolders()
        val folderBySourceAndPath = allFolders.associateBy {
            com.xunting.data.model.LibrarySource.normalize(it.source) to it.relativePath.trim('/')
        }
        val tracksCacheByFolderAndSource = HashMap<Pair<Long, String>, List<com.xunting.data.db.TrackEntity>>()
        val plans = db.listeningPlanDao().getAll().map { plan ->
            val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
            val folder = folderBySourceAndPath[planSource to plan.sourceUri.trim('/')]
            val folderTracks = folder?.let { f ->
                tracksCacheByFolderAndSource.getOrPut(f.id to planSource) {
                    db.trackDao().getByFolderAndSource(f.id, planSource)
                }
            } ?: emptyList()
            val totalTrackCount = com.xunting.domain.compiler.PlanTrackSelection.playable(folderTracks).size
            val selectedTracks = folder?.let {
                com.xunting.domain.compiler.PlanTrackSelection.apply(plan, folderTracks)
            } ?: emptyList()
            val parsedParams = com.xunting.domain.compiler.PlanModeParams.parse(plan.modeParamsJson)
            val roundsRuntime = com.xunting.domain.schedule.SlidingRoundsCodec.decode(
                strategyStatesByPlan[plan.id]?.dailyQueueSnapshotJson
            )
            ListeningPlanDto(
                id = plan.id,
                name = plan.name,
                sourceUri = plan.sourceUri,
                source = planSource,
                targetType = plan.targetType,
                rangeStart = plan.rangeStart,
                rangeEnd = plan.rangeEnd,
                trackIds = com.xunting.domain.compiler.PlanTrackSelection.parseIds(plan.trackIdsJson),
                totalTrackCount = totalTrackCount,
                playMode = plan.playMode,
                windowSize = plan.windowSize,
                stepSize = plan.stepSize,
                windowAdvance = plan.windowAdvance,
                advanceEveryNDays = plan.advanceEveryNDays,
                windowPlayedDays = plan.windowPlayedDays,
                continueDaily = plan.continueDaily,
                oldTrackRepeat = plan.oldTrackRepeat,
                newTrackRepeat = plan.newTrackRepeat,
                cursorIndex = plan.cursorIndex,
                positionMs = plan.positionMs,
                ebbinghausDayIndex = plan.ebbinghausDayIndex,
                lastPlayedDate = plan.lastPlayedDate,
                trackCount = selectedTracks.size,
                modeParamsJson = plan.modeParamsJson,
                targetRounds = parsedParams.targetRounds,
                currentRound = roundsRuntime.currentRound,
                trackIndexInWindow = roundsRuntime.trackIndexInWindow,
                windowCursorIndex = roundsRuntime.windowCursorIndex,
                resumeRewindSec = parsedParams.resumeRewindSec,
                loopAtEnd = parsedParams.loopAtEnd,
                resumeEnabled = when (plan.playMode) {
                    com.xunting.data.db.PlaybackMode.SLIDING_WINDOW ->
                        com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(plan.modeParamsJson)
                    else -> plan.playMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME
                },
                ebbinghausLastAdvanceDate = strategyStatesByPlan[plan.id]?.lastAdvanceDate
            )
        }

        val eligibleSlots = sortedDualSlots.filter { slot ->
            slot.enabled && stepsBySlot[slot.id].orEmpty().any { it.enabled }
        }
        val next = com.xunting.domain.schedule.ScheduleModeResolver.findNextTriggerV2(
            now = java.time.LocalDateTime.now(),
            control = control,
            allSlots = eligibleSlots
        )
        val activeTable = com.xunting.domain.schedule.ScheduleModeResolver.resolveActiveTable(control)

        val localFolderIds = db.trackDao().getFolderIdsWithLocalFiles().toSet()
        val playableAlbumIds = allFolders
            .filter { it.isAlbum == 1 && it.id in localFolderIds }
            .map { it.id }
            .toSet()
        val visibleFolderIds = com.xunting.domain.library.visibleLocalFolderIds(allFolders, localFolderIds)

        ScheduleStateDto(
            control = ScheduleControlDto(
                isPaused = control.isPaused,
                pausedUntilEpochSec = control.pausedUntilEpochSec,
                isLongHoliday = control.isHolidayMode,
                lastFiredTriggerAt = control.lastFiredTriggerAt,
                isHolidayMode = control.isHolidayMode,
                activeScheduleTable = control.activeScheduleTable.name
            ),
            weekdays = configs.mapKeys { it.key.name },
            slots = sortedDualSlots.map { slot ->
                ScheduleSlotDto(
                    id = slot.id,
                    mode = slot.mode.name,
                    startTime = slot.startTime,
                    label = slot.label,
                    enabled = slot.enabled,
                    speakerVolOverride = slot.speakerVolOverride,
                    headsetVolOverride = slot.headsetVolOverride,
                    daysOfWeek = com.xunting.domain.schedule.ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek),
                    steps = stepsBySlot[slot.id].orEmpty()
                        .sortedBy { it.orderIndex }
                        .map { step ->
                            ScheduleStepDto(
                                id = step.id,
                                planId = step.planId,
                                orderIndex = step.orderIndex,
                                stopType = step.stopType,
                                repeatCount = step.repeatCount,
                                durationLimitMin = step.durationLimitMin,
                                maxDurationMin = step.maxDurationMin,
                                speed = step.speed,
                                enabled = step.enabled,
                                modeParamsJson = step.modeParamsJson,
                                roleIds = com.xunting.data.model.ChildRolePolicy.parseRoleIds(step.roleIdsJson)
                            )
                        }
                )
            },
            plans = plans,
            folders = allFolders.filter { it.id in visibleFolderIds }.map { folder ->
                PlanFolderDto(
                    id = folder.id,
                    parentId = folder.parentId,
                    name = folder.name,
                    path = folder.relativePath,
                    source = com.xunting.data.model.LibrarySource.LOCAL,
                    isAlbum = folder.isAlbum == 1,
                    playable = folder.id in playableAlbumIds
                )
            },
            activeModeToday = activeTable?.name,
            nextAlarmAt = next?.triggerAt?.toString(),
            customModeName = customModeName,
            isHolidayMode = control.isHolidayMode,
            activeScheduleTable = control.activeScheduleTable.name,
            tsMs = System.currentTimeMillis(),
            rev = scheduleRev.incrementAndGet(),
            scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
            bootId = bootId
        )
    }

    private fun readBatteryTelemetry(): BatteryInfo {
        val intent = runCatching {
            context.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED))
        }.getOrNull()
        if (intent == null) return BatteryInfo(100, false, 25.0)
        val level = intent.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = intent.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val pct = if (level >= 0) ((level * 100.0) / scale).roundToInt().coerceIn(0, 100) else 100
        val status = intent.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING ||
            status == BatteryManager.BATTERY_STATUS_FULL
        val tempTenths = intent.getIntExtra(BatteryManager.EXTRA_TEMPERATURE, 250)
        val tempC = (tempTenths / 10.0 * 10).roundToInt() / 10.0
        return BatteryInfo(pct, charging, tempC)
    }

    fun readFreeStorageGb(): Double {
        return runCatching {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val freeBytes = stat.availableBytes
            ((freeBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)) * 10.0).roundToInt() / 10.0
        }.getOrDefault(0.0)
    }

    /** 读取设备外置存储总容量（GB，保留 1 位小数），异常时回退 0.0 */
    fun readTotalStorageGb(): Double {
        return runCatching {
            val stat = StatFs(Environment.getExternalStorageDirectory().path)
            val totalBytes = stat.totalBytes
            ((totalBytes.toDouble() / (1024.0 * 1024.0 * 1024.0)) * 10.0).roundToInt() / 10.0
        }.getOrDefault(0.0)
    }

    /** 判断播放端当前是否已连接真实局域网（Wi-Fi / 以太网，排除纯 VPN 与蜂窝网络） */
    fun isWifiConnected(): Boolean {
        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull()
        if (cm != null) {
            val active = runCatching { cm.activeNetwork }.getOrNull()
            val activeCaps = active?.let { runCatching { cm.getNetworkCapabilities(it) }.getOrNull() }
            if (isRealLanTransport(activeCaps)) {
                return true
            }
            @Suppress("DEPRECATION")
            val allNetworks = runCatching { cm.allNetworks }.getOrNull().orEmpty()
            if (allNetworks.any { net ->
                val caps = runCatching { cm.getNetworkCapabilities(net) }.getOrNull()
                isRealLanTransport(caps)
            }) {
                return true
            }
            return false
        }
        return !getLocalWifiIpv4().isNullOrBlank()
    }

    private fun isRealLanTransport(caps: NetworkCapabilities?): Boolean {
        if (caps == null) return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_VPN)) return false
        if (caps.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)) return false
        return caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) ||
            caps.hasTransport(NetworkCapabilities.TRANSPORT_ETHERNET)
    }

    /**
     * 获取真实局域网（Wi-Fi / 有线以太网）的 RFC 1918 IPv4 地址：
     * 1. 优先经由 ConnectivityManager 读取非 VPN / 非蜂窝的 Wi-Fi 与以太网 LinkProperties；
     * 2. 回退遍历 NetworkInterface，统一交由 LanIpResolver 过滤虚拟隧道与蜂窝网卡。
     */
    fun getLocalWifiIpv4(): String? {
        val cm = runCatching {
            context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
        }.getOrNull()
        if (cm != null) {
            val cmCandidates = runCatching {
                val networks = buildList {
                    cm.activeNetwork?.let { add(it) }
                    @Suppress("DEPRECATION")
                    cm.allNetworks?.forEach { if (!contains(it)) add(it) }
                }
                networks.mapNotNull { net ->
                    val caps = cm.getNetworkCapabilities(net)
                    if (!isRealLanTransport(caps)) return@mapNotNull null
                    val lp = cm.getLinkProperties(net) ?: return@mapNotNull null
                    val ifaceName = lp.interfaceName.orEmpty()
                    val ips = lp.linkAddresses
                        .mapNotNull { it.address as? Inet4Address }
                        .mapNotNull { it.hostAddress }
                    LanInterfaceCandidate(
                        name = ifaceName,
                        ipv4Addresses = ips
                    )
                }
            }.getOrDefault(emptyList())
            val selected = LanIpResolver.selectBestLanIpv4(cmCandidates)
            if (!selected.isNullOrBlank()) return selected
        }

        return runCatching {
            val interfaces = NetworkInterface.getNetworkInterfaces()?.toList().orEmpty()
            val candidates = interfaces.map { nif ->
                val ips = nif.inetAddresses.toList()
                    .filterIsInstance<Inet4Address>()
                    .filterNot { it.isLoopbackAddress }
                    .mapNotNull { it.hostAddress }
                LanInterfaceCandidate(
                    name = nif.name.orEmpty(),
                    isUp = nif.isUp,
                    isLoopback = nif.isLoopback,
                    isVirtual = nif.isVirtual,
                    isPointToPoint = nif.isPointToPoint,
                    ipv4Addresses = ips
                )
            }
            LanIpResolver.selectBestLanIpv4(candidates)
        }.getOrNull()
    }
}
