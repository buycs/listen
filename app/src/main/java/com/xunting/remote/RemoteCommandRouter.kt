package com.xunting.remote

import android.content.Context
import android.content.Intent
import androidx.core.content.ContextCompat
import androidx.room.withTransaction
import com.xunting.XuntingApplication
import com.xunting.data.db.CloudSourceEntity
import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.TargetType
import com.xunting.data.db.DownloadStatus
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import com.xunting.data.model.LibrarySource
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.data.scanner.LocalMediaScanner
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.deletion.LocalMediaDeletionRepository
import com.xunting.domain.library.LocalLibraryRepository
import com.xunting.domain.library.NetdiskCachePolicy
import com.xunting.domain.library.visibleLocalFolderIds
import com.xunting.domain.schedule.ListeningPlanRepository
import com.xunting.domain.schedule.PlanBinding
import com.xunting.domain.schedule.PlanEditResetTier
import com.xunting.domain.schedule.ScheduleControlRepository
import com.xunting.media.PlaybackHub
import com.xunting.media.XuntingPlaybackService
import com.xunting.media.invalidatePlaybackSnapshotForPlan
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.CloudCachePlanner
import com.xunting.sync.DownloadManager
import com.xunting.sync.OpenListDirectoryRefreshPolicy
import com.xunting.sync.toDto
import com.xunting.sync.WebDavClient
import com.xunting.sync.WebDavEntry
import com.xunting.sync.WebDavXmlParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.decodeFromJsonElement
import kotlinx.serialization.json.encodeToJsonElement
import kotlinx.serialization.json.floatOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

@Serializable
data class LocalDirListingDto(
    val parentFolder: FolderEntity?,
    val folders: List<FolderEntity>,
    val tracks: List<TrackEntity>,
    val source: String = LibrarySource.LOCAL
)

/** 计划编辑器用：某目录下的全部曲目（含未下载的网盘曲目） */
@Serializable
data class FolderTracksDto(
    val folderId: Long,
    val tracks: List<TrackEntity>,
    val source: String = LibrarySource.LOCAL
)

@Serializable
data class IdleCacheItemDto(
    val trackId: Long,
    val title: String,
    val fileName: String,
    val localPath: String,
    val fileSizeBytes: Long
)

@Serializable
data class IdleCacheListingDto(
    val items: List<IdleCacheItemDto>,
    val totalBytes: Long
)

@Serializable
data class SubjectStatDto(
    val subject: String,
    val minutes: Int
)

@Serializable
data class TopTrackDto(
    val trackId: Long,
    val title: String,
    val playCount: Int
)

@Serializable
data class DailyStatDto(
    val date: String,
    val minutes: Int,
    val bySubject: List<SubjectStatDto> = emptyList()
)

@Serializable
data class MonthlyStatDto(
    val month: String,
    val minutes: Int
)

@Serializable
data class TimeOfDayStatDto(
    val bucket: String,
    val minutes: Int
)

@Serializable
data class PeriodStatsDto(
    val minutes: Int,
    val bySubject: List<SubjectStatDto> = emptyList(),
    val timeOfDay: List<TimeOfDayStatDto> = emptyList()
)

@Serializable
data class AlbumStatDto(
    val folderId: Long,
    val name: String,
    val path: String,
    val trackCount: Int,
    val listenedCount: Int,
    val totalPlays: Int,
    val avgPlays: Float,
    val lastPlayedAt: Long? = null
)

@Serializable
data class TodayAlbumDto(
    val name: String,
    val minutes: Int,
    val playCount: Int
)

@Serializable
data class PlayRecordDto(
    val logId: Long,
    val playedAt: Long,
    val trackId: Long,
    val title: String,
    val folderName: String,
    val durationSec: Int,
    val speed: Float,
    val scheduleId: Long? = null,
    val slotName: String? = null,
    /** 该条流水绑定的听众角色 ID 列表（空数组表示未指定） */
    val roleIds: List<String> = emptyList()
)

@Serializable
data class SlotHitDto(
    val slotId: Long,
    val slotName: String,
    val hitDays: Int,
    val startTime: String = "",
    val expectedDays: Int = 7,
    val mode: String = ""
)

@Serializable
data class ScheduleHealthDto(
    val autoMinutes: Int,
    val manualMinutes: Int,
    val slotHits: List<SlotHitDto> = emptyList()
)

/** 多孩场景下一次查库附带的单角色完整统计包（与 StatsResponseDto 单角色字段同构） */
@Serializable
data class RoleStatsBundleDto(
    val todayMinutes: Int,
    val weekMinutes: Int,
    val totalMinutes: Int,
    val todayBySubject: List<SubjectStatDto>,
    val weekBySubject: List<SubjectStatDto>,
    val daily: List<DailyStatDto> = emptyList(),
    val monthly: List<MonthlyStatDto> = emptyList(),
    val todayStats: PeriodStatsDto? = null,
    val todayAlbums: List<TodayAlbumDto> = emptyList(),
    val todayRecords: List<PlayRecordDto> = emptyList(),
    val scheduleHealth: ScheduleHealthDto? = null,
    val weekStats: PeriodStatsDto? = null,
    val monthStats: PeriodStatsDto? = null,
    val allStats: PeriodStatsDto? = null,
    val albums: List<AlbumStatDto> = emptyList(),
    val topTracks: List<TopTrackDto> = emptyList(),
    val dailyTargetMinutes: Int = XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES
)

@Serializable
data class StatsResponseDto(
    val todayMinutes: Int,
    val weekMinutes: Int,
    val totalMinutes: Int,
    val todayBySubject: List<SubjectStatDto>,
    val weekBySubject: List<SubjectStatDto>,
    val topTracks: List<TopTrackDto>,
    // 新增字段全部可选，旧 Web 自动忽略；均由 play_logs 现算，不落库
    val daily: List<DailyStatDto> = emptyList(),
    val monthly: List<MonthlyStatDto> = emptyList(),
    val todayStats: PeriodStatsDto? = null,
    val todayAlbums: List<TodayAlbumDto> = emptyList(),
    val todayRecords: List<PlayRecordDto> = emptyList(),
    val scheduleHealth: ScheduleHealthDto? = null,
    val weekStats: PeriodStatsDto? = null,
    val monthStats: PeriodStatsDto? = null,
    val allStats: PeriodStatsDto? = null,
    val albums: List<AlbumStatDto> = emptyList(),
    /** 每日目标熏听分钟数（按筛选角色返回该角色目标；全部/未指定返回全局目标） */
    val dailyTargetMinutes: Int = XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES,
    /** 全局每日目标（始终等于 App 本地全局目标，不随角色筛选变化） */
    val globalDailyTargetMinutes: Int = dailyTargetMinutes,
    /** 当前全部多孩角色配置 */
    val roles: List<com.xunting.data.model.ChildRole> = emptyList(),
    /** 今日各角色已听分钟数（按角色 ID 独立累加，例 {"r_1":45,"r_2":30}） */
    val todayRoleMinutes: Map<String, Int> = emptyMap(),
    /** 今日设备实际播放总秒数（每条记录只计 1 次，多角色共听不翻倍；不随角色筛选变化） */
    val todayTotalSeconds: Int = 0,
    /** 今日未归入任何有效角色的播放秒数（未绑定角色的步骤产生） */
    val todayUnassignedSeconds: Int = 0,
    /** 多孩且查询全部(ALL)时，单次查库内存分组附带の各角色统计包，供 Web 端切孩子 0ms 秒切 */
    val byRole: Map<String, RoleStatsBundleDto>? = null
)

@Serializable
data class PreviewUnitSummaryDto(
    val trackId: Long,
    val title: String,
    val speed: Float,
    val stepOrder: Int
)

@Serializable
data class CloudDirListingDto(
    val source: CloudSourceEntity,
    val currentPath: String,
    val entries: List<WebDavEntry>
)

@Serializable
data class EnqueueDownloadPayload(
    val sourceId: Long? = null,
    val remoteDirPath: String? = null,
    val recursive: Boolean = false,
    val syncOnly: Boolean = false,
    val entries: List<WebDavEntry> = emptyList()
)

@Serializable
data class AdvanceWindowResponseDto(
    val scheduleId: Long,
    val delta: Int,
    val updatedCursors: Map<Long, Int>,
    val totalUnits: Int,
    val estimatedMinutes: Int,
    val previewUnits: List<PreviewUnitSummaryDto>
)

/** 临时暂停远控指令的纯 Kotlin 参数校验与解析（便于纯 JVM 单测直接覆盖） */
object TempPauseCommandPolicy {
    const val MIN_TEMP_PAUSE_MINUTES = 1
    const val MAX_TEMP_PAUSE_MINUTES = 60

    /** 解析 TEMP_PAUSE 的 minutes：缺失或越界时抛出明确参数错误 */
    fun parseTempPauseMinutes(payload: JsonObject?): Int {
        val minutes = (payload?.get("minutes") as? JsonPrimitive)?.intOrNull
            ?: throw IllegalArgumentException("缺少临时暂停分钟数 minutes")
        if (minutes !in MIN_TEMP_PAUSE_MINUTES..MAX_TEMP_PAUSE_MINUTES) {
            throw IllegalArgumentException("临时暂停分钟数需在 1~60 之间")
        }
        return minutes
    }

    /** 解析 allowToggleOff（缺省为 false） */
    fun parseAllowToggleOff(payload: JsonObject?): Boolean =
        (payload?.get("allowToggleOff") as? JsonPrimitive)?.booleanOrNull ?: false

    /** 解析 CANCEL_TEMP_PAUSE 的 resume（缺省为 true，即立即恢复播放） */
    fun parseCancelResumeImmediately(payload: JsonObject?): Boolean =
        (payload?.get("resume") as? JsonPrimitive)?.booleanOrNull ?: true
}

/** 临时暂停恢复状态快照（解耦 Android 播放服务状态，供指令分发单测使用） */
internal data class TempPauseStateSnapshot(
    val tempPauseResumeAtMs: Long? = null,
    val tempPauseMinutes: Int = 0
)

/**
 * 临时暂停 / 取消临时暂停统一分发：
 * 仅负责参数校验、回调调用与响应 JSON 构建，不直接依赖 Android 播放服务，便于纯 JVM 单测覆盖。
 */
internal suspend fun dispatchTempPauseAction(
    action: String,
    payload: JsonObject?,
    onTempPause: suspend (minutes: Int, allowToggleOff: Boolean) -> Boolean,
    onCancelTempPause: suspend (resume: Boolean) -> Unit,
    stateProvider: () -> TempPauseStateSnapshot = { TempPauseStateSnapshot() },
    onStateMutated: (Boolean) -> Unit = {}
): JsonElement {
    return when (action.uppercase()) {
        "TEMP_PAUSE" -> {
            val minutes = TempPauseCommandPolicy.parseTempPauseMinutes(payload)
            val allowToggleOff = TempPauseCommandPolicy.parseAllowToggleOff(payload)
            val started = onTempPause(minutes, allowToggleOff)
            // 播放服务返回 false 表示当前未在播放，交由统一 catch 转成 ok=false 错误响应
            if (!started) throw IllegalStateException("当前未在播放，无法开启临时暂停")
            onStateMutated(false)
            val state = stateProvider()
            buildJsonObject {
                put("active", state.tempPauseResumeAtMs != null)
                state.tempPauseResumeAtMs?.let { put("tempPauseUntilMs", it) }
                if (state.tempPauseResumeAtMs != null && state.tempPauseMinutes > 0) {
                    put("tempPauseMinutes", state.tempPauseMinutes)
                }
            }
        }
        "CANCEL_TEMP_PAUSE" -> {
            val resume = TempPauseCommandPolicy.parseCancelResumeImmediately(payload)
            onCancelTempPause(resume)
            onStateMutated(false)
            buildJsonObject {
                put("active", false)
                put("resumed", resume)
            }
        }
        else -> throw IllegalArgumentException("未知临时暂停指令: $action")
    }
}

/**
 * 远程清空播放队列分发入口（供 RemoteCommandRouter 与 JVM 单测共用，大小写兼容 CLEAR_QUEUE / clear_queue）。
 */
internal suspend fun dispatchClearQueueAction(
    action: String,
    onClearQueue: suspend () -> Unit,
    onStateMutated: (pushSchedules: Boolean) -> Unit
) {
    require(action.trim().uppercase() == "CLEAR_QUEUE") { "未知指令: $action" }
    onClearQueue()
    onStateMutated(false)
}

/**
 * 规格书 6.3 统一指令分发中心（MQTT 与本地 Ktor 服务共用同一套逻辑）
 */
class RemoteCommandRouter(
    private val context: Context,
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences,
    private val scanner: LocalMediaScanner,
    private val localMediaDeletionRepository: LocalMediaDeletionRepository,
    private val localLibraryRepository: LocalLibraryRepository,
    private val telemetryBuilder: DeviceTelemetryBuilder,
    private val deviceEnvironmentDetector: DeviceEnvironmentDetector,
    private val webDavClient: WebDavClient,
    private val downloadManager: DownloadManager,
    private val cacheLruEvictor: CacheLruEvictor? = null,
    private val onStateMutated: (pushSchedules: Boolean) -> Unit
) {
    private val pinRateLimiter = PinRateLimiter()

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun handleRawJson(rawJson: String): RemoteCommandResponse {
        val req = runCatching { json.decodeFromString<RemoteCommandRequest>(rawJson) }
            .getOrElse {
                return RemoteCommandResponse(reqId = "", ok = false, error = "JSON 解析失败: ${it.message}")
            }
        return handle(req)
    }

    suspend fun handle(req: RemoteCommandRequest): RemoteCommandResponse {
        val settings = prefs.getSettings()
        when (val verdict = pinRateLimiter.verifyPin(settings.pin, req.pin, allowBlankExpected = true)) {
            PinVerifyResult.Allowed -> Unit
            is PinVerifyResult.RateLimited -> {
                return RemoteCommandResponse(
                    reqId = req.reqId,
                    ok = false,
                    action = req.action,
                    error = PinRateLimiter.lockedMessage(verdict.remainingSec)
                )
            }
            is PinVerifyResult.Invalid -> {
                return RemoteCommandResponse(
                    reqId = req.reqId,
                    ok = false,
                    action = req.action,
                    error = "PIN_INVALID"
                )
            }
        }

        // 跨版本防脏写护栏：旧版客户端（无 scheduleSchemaVersion 或 < 2）的排课写命令与 SET_WEEKDAYS 直接拒绝且零 DB 改动；
        // 播控、音量、进度、查询、网盘/文件等非排课命令 100% 透传不受影响。
        ScheduleRemoteVersionGuard.check(req)?.let { return it }

        // 排课 v2 核心写命令统一路由至纯 Kotlin 分发器（返回结构化冲突与扣减统计）
        val scheduleV2Dispatcher = ScheduleV2RemoteDispatcher(roomScheduleV2Port())
        if (scheduleV2Dispatcher.handles(req.action)) {
            return scheduleV2Dispatcher.dispatch(req)
        }

        val p = req.payload
        return try {
            val dataElement = when (req.action.uppercase()) {
                "GET_STATUS" -> json.encodeToJsonElement(telemetryBuilder.buildStatusSnapshot())

                // ===== 播控类 =====
                "PLAY_TRACK" -> {
                    val trackId = p?.long("trackId") ?: error("缺少 trackId")
                    val source = p?.str("source")?.takeIf { it.isNotBlank() }
                        ?.let { LibrarySource.normalize(it) }
                    withPlaybackService { it.playTrack(trackId, source) }
                    onStateMutated(false)
                    null
                }
                "PLAY_FOLDER" -> {
                    val folderId = p?.long("folderId") ?: error("缺少 folderId")
                    val startIndex = p.int("startIndex")
                    val requestedSource = p?.str("source")?.takeIf { it.isNotBlank() }
                        ?.let { LibrarySource.normalize(it) }
                    val folderSource = withContext(Dispatchers.IO) {
                        val folder = db.folderDao().getById(folderId) ?: error("目录不存在")
                        val actualSource = LibrarySource.normalize(folder.source)
                        if (requestedSource != null && requestedSource != actualSource) {
                            error("来源不匹配，已阻止跨库播放")
                        }
                        val root = File(prefs.getSettings().rootDirPath)
                        val rawTracks = db.trackDao().getByFolderAndSource(folderId, actualSource)
                        val playable = if (actualSource == LibrarySource.LOCAL) {
                            rawTracks.filter {
                                com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root)
                            }
                        } else {
                            com.xunting.domain.library.LocalLibraryPolicy.filterNetdiskTracks(rawTracks)
                        }
                        if (playable.isEmpty()) {
                            if (actualSource == LibrarySource.NETDISK) {
                                error("该目录下暂无直属音视频，请进入子目录操作")
                            } else {
                                error("该目录下暂无音频")
                            }
                        }
                        actualSource
                    }
                    withPlaybackService { it.playFolder(folderId, startIndex, folderSource) }
                    onStateMutated(false)
                    null
                }
                "PAUSE_RESUME" -> {
                    withPlaybackService { it.togglePlayPause() }
                    onStateMutated(false)
                    null
                }
                "CLEAR_ALERT" -> {
                    PlaybackHub.clearAlert()
                    onStateMutated(false)
                    null
                }
                "NEXT_TRACK" -> {
                    withPlaybackService { it.nextTrack() }
                    onStateMutated(false)
                    null
                }
                "PREV_TRACK" -> {
                    withPlaybackService { it.previousTrack() }
                    onStateMutated(false)
                    null
                }
                // ===== 网页播放列表与定时停止 =====
                "PLAY_QUEUE_INDEX" -> {
                    val index = p?.int("index") ?: error("缺少 index")
                    withPlaybackService { it.playQueueItemAt(index) }
                    onStateMutated(false)
                    null
                }
                "CLEAR_QUEUE" -> {
                    dispatchClearQueueAction(
                        action = req.action,
                        onClearQueue = { withPlaybackService { it.clearQueue() } },
                        onStateMutated = onStateMutated
                    )
                    null
                }
                "SET_SLEEP_TIMER" -> {
                    val minutes = p?.int("minutes") ?: error("缺少 minutes")
                    withPlaybackService { it.setSleepTimer(minutes) }
                    onStateMutated(false)
                    null
                }
                "SET_SLEEP_TIMER_FINISH_TRACK" -> {
                    withPlaybackService { it.setSleepTimerFinishCurrentTrack() }
                    onStateMutated(false)
                    null
                }
                "CANCEL_SLEEP_TIMER" -> {
                    withPlaybackService { it.cancelSleepTimer() }
                    onStateMutated(false)
                    null
                }
                "REWIND" -> {
                    val sec = p?.int("seconds") ?: 10
                    withPlaybackService { it.rewindByMs(sec.toLong() * 1000L) }
                    onStateMutated(false)
                    null
                }
                "SEEK" -> {
                    val posMs = p?.long("posMs") ?: 0L
                    withPlaybackService { it.seekToMs(posMs) }
                    onStateMutated(false)
                    null
                }
                "SET_SPEED" -> {
                    val speed = p?.float("speed") ?: 1.0f
                    withPlaybackService { it.setManualSpeed(speed) }
                    onStateMutated(false)
                    null
                }
                "SET_VOLUME" -> {
                    val vol = p?.int("volume") ?: 50
                    withPlaybackService { it.setVolumePercent(vol) }
                    onStateMutated(false)
                    null
                }
                "SET_AB_LOOP" -> {
                    val active = p?.bool("active") ?: false
                    val aMs = p?.long("aMs") ?: 0L
                    val bMs = p?.long("bMs") ?: 0L
                    if (p?.bool("toggle") == true) {
                        withPlaybackService { it.toggleAbLoopPoint() }
                    } else {
                        withPlaybackService { it.setAbLoop(active, aMs, bMs) }
                    }
                    onStateMutated(false)
                    null
                }
                "TEMP_PAUSE", "CANCEL_TEMP_PAUSE" -> {
                    dispatchTempPauseAction(
                        action = req.action,
                        payload = p,
                        onTempPause = { minutes, allowToggleOff ->
                            var activated = false
                            withPlaybackService { activated = it.pauseTemporarily(minutes, allowToggleOff) }
                            activated
                        },
                        onCancelTempPause = { resume ->
                            withPlaybackService { svc ->
                                // resume=true：恢复播放并补偿步骤计时；resume=false：取消临停闹钟并保持暂停
                                if (resume) svc.resumePlayback() else svc.pausePlayback()
                            }
                        },
                        stateProvider = {
                            val state = PlaybackHub.state.value
                            TempPauseStateSnapshot(
                                tempPauseResumeAtMs = state.tempPauseResumeAtMs,
                                tempPauseMinutes = state.tempPauseMinutes
                            )
                        },
                        onStateMutated = onStateMutated
                    )
                }

                // ===== 课表与场景调度 =====

                // ===== 三模式排课（新模型，Web 排课页使用） =====
                "GET_SCHEDULE_STATE" -> json.encodeToJsonElement(telemetryBuilder.buildScheduleState())

                "START_SLOT" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    withPlaybackService { it.startSlotNow(slotId) }
                    onStateMutated(false)
                    null
                }

                "START_STEP" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    val stepId = p?.long("stepId") ?: error("缺少 stepId")
                    withPlaybackService { it.startStepNow(slotId, stepId) }
                    onStateMutated(false)
                    null
                }

                "SET_SCHEDULE_PAUSED" -> {
                    val paused = p?.bool("isPaused") ?: false
                    val until = p?.epochSecOrNull("pausedUntilEpochSec")
                    withContext(Dispatchers.IO) {
                        ScheduleControlRepository(prefs).setPaused(paused, until)
                        val appCtx = context.applicationContext as XuntingApplication
                        if (paused) appCtx.slotScheduler.cancelAlarm()
                        appCtx.slotScheduler.scheduleNext()
                    }
                    if (paused) withPlaybackService { it.pauseIfAutoSchedule() }
                    onStateMutated(true)
                    null
                }

                "SET_LONG_HOLIDAY" -> {
                    val enabled = p?.bool("enabled") ?: false
                    withContext(Dispatchers.IO) {
                        ScheduleControlRepository(prefs).setLongHoliday(enabled)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "SET_WEEKDAYS" -> {
                    val mode = parseScheduleMode(p?.str("mode") ?: error("缺少 mode"))
                    val mask = p?.int("mask") ?: error("缺少 mask")
                    withContext(Dispatchers.IO) {
                        // SCHOOL_DAY / REST_DAY / CUSTOM 三方互斥在 ListeningPlanRepository 事务内统一处理
                        ListeningPlanRepository(db).updateWeekdays(mode, mask)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "SET_CUSTOM_MODE_NAME" -> {
                    val rawName = p?.str("name") ?: ""
                    val saved = withContext(Dispatchers.IO) {
                        prefs.setCustomModeName(rawName)
                    }
                    val app = context.applicationContext as? XuntingApplication
                    app?.notifyRemoteChannels(pushSchedules = true)
                    app?.autoBackupManager?.requestAutoBackup("custom_mode_name")
                    json.encodeToJsonElement(mapOf("name" to saved))
                }

                "UPSERT_SLOT" -> {
                    val id = p?.long("id") ?: 0L
                    val mode = parseScheduleMode(p?.str("mode") ?: error("缺少 mode"))
                    val startTime = p?.str("startTime")?.trim() ?: error("缺少 startTime")
                    val label = p?.str("label") ?: ""
                    val enabled = p?.bool("enabled") ?: true
                    val speakerOverride = p?.get("speakerVolOverride")
                        ?.jsonPrimitive?.intOrNull?.coerceIn(0, 100)
                    val headsetOverride = p?.get("headsetVolOverride")
                        ?.jsonPrimitive?.intOrNull?.coerceIn(0, 100)
                    val parsedDaysOfWeek = (p?.get("daysOfWeek") as? kotlinx.serialization.json.JsonArray)
                        ?.mapNotNull { it.jsonPrimitive.intOrNull }
                    if (!Regex("^([01]\\d|2[0-3]):[0-5]\\d$").matches(startTime)) {
                        error("时间格式应为 HH:mm")
                    }
                    val savedId = withContext(Dispatchers.IO) {
                        val existing = if (id > 0L) db.scheduleSlotDao().getById(id) else null
                        val effectiveDays = parsedDaysOfWeek
                            ?: existing?.daysOfWeek
                            ?: com.xunting.domain.schedule.ScheduleDaysOfWeek.ALL_DAYS
                        ListeningPlanRepository(db).upsertSlot(
                            slotId = id,
                            mode = mode,
                            startTime = startTime,
                            daysOfWeek = effectiveDays,
                            label = label,
                            enabled = enabled,
                            speakerVolOverride = speakerOverride,
                            headsetVolOverride = headsetOverride
                        )
                    }
                    withContext(Dispatchers.IO) {
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    precacheSlotAsync(savedId)
                    onStateMutated(true)
                    json.encodeToJsonElement(mapOf("slotId" to savedId))
                }

                "PREVIEW_STEP" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    val stopType = p?.str("stopType") ?: StepStopType.BY_DURATION
                    val repeatCount = p?.int("repeatCount") ?: 1
                    val durationLimitMin = p?.int("durationLimitMin") ?: 20
                    val speed = p?.float("speed")?.coerceIn(0.5f, 2.0f)
                    val preview = withContext(Dispatchers.IO) {
                        com.xunting.domain.compiler.StepPreviewBuilder(db).build(
                            planId = planId,
                            stopType = stopType,
                            repeatCount = repeatCount,
                            durationLimitMin = durationLimitMin,
                            speed = speed
                        )
                    }
                    preview?.let { json.encodeToJsonElement(it) }
                }

                "SET_SLOT_ENABLED" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    val enabled = p?.bool("enabled") ?: true
                    withContext(Dispatchers.IO) {
                        val slot = db.scheduleSlotDao().getById(slotId) ?: error("时间槽不存在")
                        db.scheduleSlotDao().update(slot.copy(enabled = enabled))
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "DELETE_PLAN" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    withContext(Dispatchers.IO) {
                        ListeningPlanRepository(db).deletePlan(planId)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "DELETE_SLOT" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    withContext(Dispatchers.IO) {
                        ListeningPlanRepository(db).deleteSlot(slotId)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "UPSERT_STEP" -> {
                    val id = p?.long("id") ?: 0L
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    val repeatCount = p?.int("repeatCount") ?: 1
                    val durationLimitMin = p?.int("durationLimitMin") ?: 20
                    val maxDurationMin = p?.int("maxDurationMin")?.takeIf { it > 0 }
                    val requestedStopType = p?.str("stopType") ?: StepStopType.BY_DURATION
                    val speed = p?.float("speed")?.coerceIn(0.5f, 2.0f)
                    val enabled = p?.bool("enabled") ?: true
                    val modeParamsJson = p?.str("modeParamsJson")
                    // 可选 roleIds 数组；字段缺失时编辑保留原标签、新建默认空
                    val hasRoleIdsField = p?.containsKey("roleIds") == true
                    val parsedRoleIdsJson = if (hasRoleIdsField) {
                        val roleIds = p?.get("roleIds")?.jsonArray
                            ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                            .orEmpty()
                        ChildRolePolicy.encodeRoleIds(roleIds)
                    } else {
                        null
                    }
                    val savedId = withContext(Dispatchers.IO) {
                        val dao = db.scheduleStepDao()
                        // 所有播放模式均已放开全部 5 种结束条件（含顺序续播使用到点即停/轮数/每首/总首数）
                        val stopType = requestedStopType.takeIf { it in StepStopType.ALL }
                            ?: StepStopType.BY_DURATION
                        val isDuration = stopType == StepStopType.BY_DURATION ||
                            stopType == StepStopType.BY_DURATION_HARD
                        val effectiveRepeat = if (isDuration) 1 else repeatCount.coerceAtLeast(1)
                        val effectiveDuration = if (isDuration) durationLimitMin.coerceAtLeast(1) else 0
                        val effectiveMaxDuration = if (isDuration) null else maxDurationMin
                        if (id > 0L) {
                            val existing = dao.getById(id) ?: error("步骤不存在")
                            dao.update(
                                existing.copy(
                                    slotId = slotId,
                                    planId = planId,
                                    stopType = stopType,
                                    repeatCount = effectiveRepeat,
                                    durationLimitMin = effectiveDuration,
                                    maxDurationMin = effectiveMaxDuration,
                                    speed = speed,
                                    enabled = enabled,
                                    modeParamsJson = modeParamsJson,
                                    roleIdsJson = parsedRoleIdsJson ?: existing.roleIdsJson
                                )
                            )
                            id
                        } else {
                            dao.insert(
                                ScheduleStepEntity(
                                    slotId = slotId,
                                    orderIndex = PlanBinding.nextOrderIndex(dao.getBySlot(slotId)),
                                    planId = planId,
                                    stopType = stopType,
                                    repeatCount = effectiveRepeat,
                                    durationLimitMin = effectiveDuration,
                                    maxDurationMin = effectiveMaxDuration,
                                    speed = speed,
                                    enabled = enabled,
                                    modeParamsJson = modeParamsJson,
                                    roleIdsJson = parsedRoleIdsJson ?: "[]"
                                )
                            )
                        }
                    }
                    withContext(Dispatchers.IO) {
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    precacheSlotAsync(slotId)
                    onStateMutated(true)
                    json.encodeToJsonElement(mapOf("stepId" to savedId))
                }

                "DELETE_STEP" -> {
                    val stepId = p?.long("stepId") ?: error("缺少 stepId")
                    withContext(Dispatchers.IO) {
                        ListeningPlanRepository(db).deleteStep(stepId)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                    }
                    onStateMutated(true)
                    null
                }

                "MOVE_STEP" -> {
                    val stepId = p?.long("stepId") ?: error("缺少 stepId")
                    val up = p?.bool("up") ?: true
                    withContext(Dispatchers.IO) {
                        val dao = db.scheduleStepDao()
                        val step = dao.getById(stepId) ?: return@withContext
                        val siblings = dao.getBySlot(step.slotId)
                        val index = siblings.indexOfFirst { it.id == stepId }
                        val target = if (up) index - 1 else index + 1
                        if (index >= 0 && target in siblings.indices) {
                            val other = siblings[target]
                            dao.update(step.copy(orderIndex = other.orderIndex))
                            dao.update(other.copy(orderIndex = step.orderIndex))
                        }
                    }
                    onStateMutated(true)
                    null
                }

                "COPY_SLOT" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    val targetMode = parseScheduleMode(p?.str("targetMode") ?: error("缺少 targetMode"))
                    val overwrite = p?.bool("overwrite") ?: false
                    val targetId = withContext(Dispatchers.IO) {
                        val id = ListeningPlanRepository(db).copySlot(slotId, targetMode, overwrite)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                        id
                    }
                    precacheSlotAsync(targetId)
                    onStateMutated(true)
                    json.encodeToJsonElement(mapOf("slotId" to targetId))
                }

                "COPY_MODE" -> {
                    // 兼容旧入参 sourceMode / targetMode（别名 from / to）；新增 slotIds / strategy / conflictPolicy 可选
                    val request = resolveCopyModeRequest(p)
                    val result = withContext(Dispatchers.IO) {
                        val res = ListeningPlanRepository(db).copySlots(request)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                        res
                    }
                    result.targetSlotIds.forEach { precacheSlotAsync(it) }
                    onStateMutated(true)
                    (context.applicationContext as? XuntingApplication)
                        ?.autoBackupManager?.requestAutoBackup("copy_mode")
                    buildCopyModeResultJson(result, request)
                }

                "BATCH_DELETE_SLOTS" -> {
                    val parsed = resolveBatchDeleteSlotsPayload(p)
                    val deleted = withContext(Dispatchers.IO) {
                        val count = ListeningPlanRepository(db).deleteSlots(parsed.mode, parsed.slotIds)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                        count
                    }
                    onStateMutated(true)
                    if (deleted > 0) {
                        (context.applicationContext as? XuntingApplication)
                            ?.autoBackupManager?.requestAutoBackup("batch_delete_slots")
                    }
                    buildJsonObject {
                        put("mode", parsed.mode.name)
                        put("deletedSlots", deleted)
                    }
                }

                "CLEAR_MODE" -> {
                    val mode = resolveClearModePayload(p)
                    val deleted = withContext(Dispatchers.IO) {
                        val count = ListeningPlanRepository(db).clearMode(mode)
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                        count
                    }
                    onStateMutated(true)
                    if (deleted > 0) {
                        (context.applicationContext as? XuntingApplication)
                            ?.autoBackupManager?.requestAutoBackup("clear_mode")
                    }
                    buildJsonObject {
                        put("mode", mode.name)
                        put("deletedSlots", deleted)
                    }
                }

                "UPSERT_PLAN" -> {
                    val planId = p?.long("id") ?: error("缺少 id")
                    withContext(Dispatchers.IO) {
                        val dao = db.listeningPlanDao()
                        val existing = dao.getById(planId) ?: error("计划不存在")
                        val targetType = p?.str("targetType")
                            ?.takeIf { it in setOf(TargetType.FOLDER, TargetType.TRACK_RANGE, TargetType.SPECIFIC_TRACKS) }
                            ?: existing.targetType
                        val trackIds = p?.get("trackIds")?.jsonArray
                            ?.mapNotNull { it.jsonPrimitive.longOrNull }
                            ?: com.xunting.domain.compiler.PlanTrackSelection.parseIds(existing.trackIdsJson)
                        val rawModeParams = p?.str("modeParamsJson")
                            ?.takeIf { it.isNotBlank() && it != "null" }
                        // resumeEnabled 严格按可空解析：仅当请求体显式携带时才按方案 B 映射 playMode，避免未刷新旧版 Web 误关续播
                        val hasResumeEnabled = p?.containsKey("resumeEnabled") == true
                        val explicitResumeEnabled = if (hasResumeEnabled) p?.bool("resumeEnabled") else null
                        val hasLoopAtEnd = p?.containsKey("loopAtEnd") == true
                        val explicitLoopAtEnd = if (hasLoopAtEnd) p?.bool("loopAtEnd") else null
                        val hasDirectModeFields = p?.containsKey("dailyNew") == true ||
                            p?.containsKey("intervals") == true ||
                            p?.containsKey("reviewRepeat") == true ||
                            p?.containsKey("newRepeat") == true ||
                            p?.containsKey("targetRounds") == true ||
                            p?.containsKey("resumeRewindSec") == true ||
                            hasLoopAtEnd ||
                            hasResumeEnabled
                        // 局部安全合并 modeParamsJson：先合并 incoming JSON 中实际出现的键，再叠加独立字段，绝不冲掉其他模式参数
                        val mergedModeParams = when {
                            rawModeParams != null || hasDirectModeFields -> {
                                val afterJsonMerge = if (rawModeParams != null) {
                                    PlanModeParams.encode(
                                        PlanModeParams.mergeJson(existing.modeParamsJson, rawModeParams)
                                    )
                                } else {
                                    existing.modeParamsJson
                                }
                                PlanModeParams.merge(
                                    existingRaw = afterJsonMerge,
                                    dailyNew = p?.int("dailyNew"),
                                    intervalsRaw = p?.get("intervals")?.asParamText(),
                                    reviewRepeat = p?.int("reviewRepeat"),
                                    newRepeat = p?.int("newRepeat"),
                                    targetRounds = p?.int("targetRounds"),
                                    resumeRewindSec = p?.int("resumeRewindSec"),
                                    loopAtEnd = explicitLoopAtEnd,
                                    resumeEnabled = explicitResumeEnabled
                                )
                            }
                            else -> null
                        }
                        val rawPlayMode = p?.str("playMode") ?: existing.playMode
                        val nextPlayMode = resolvePlanPlayModeWithResume(rawPlayMode, explicitResumeEnabled)
                        val nextWindowAdvance = p?.str("windowAdvance") ?: existing.windowAdvance
                        // continueDaily 已由统一滑窗游标取代，统一写回 false 并清理旧快照
                        val effectiveContinueDaily = false
                        val edited = existing.copy(
                            name = p?.str("name")?.ifBlank { existing.name } ?: existing.name,
                            targetType = targetType,
                            rangeStart = if (targetType == TargetType.TRACK_RANGE) {
                                p?.int("rangeStart") ?: existing.rangeStart
                            } else {
                                null
                            },
                            rangeEnd = if (targetType == TargetType.TRACK_RANGE) {
                                p?.int("rangeEnd") ?: existing.rangeEnd
                            } else {
                                null
                            },
                            trackIdsJson = if (targetType == TargetType.SPECIFIC_TRACKS) {
                                com.xunting.domain.compiler.PlanTrackSelection.encodeIds(trackIds)
                            } else {
                                null
                            },
                            playMode = nextPlayMode,
                            windowSize = (p?.int("windowSize") ?: existing.windowSize).coerceAtLeast(1),
                            stepSize = (p?.int("stepSize") ?: existing.stepSize).coerceAtLeast(1),
                            windowAdvance = nextWindowAdvance,
                            advanceEveryNDays = (p?.int("advanceEveryNDays") ?: existing.advanceEveryNDays)
                                .coerceAtLeast(1),
                            // 已播天数为只读进度，不采纳客户端回传（编辑器已改为只读展示），统一由 applyPlanEdit 按库内值与规则归零
                            windowPlayedDays = existing.windowPlayedDays,
                            continueDaily = effectiveContinueDaily,
                            oldTrackRepeat = PlanModeParams.repeat(p?.int("oldTrackRepeat"), existing.oldTrackRepeat),
                            newTrackRepeat = PlanModeParams.repeat(p?.int("newTrackRepeat"), existing.newTrackRepeat),
                            modeParamsJson = mergedModeParams?.let(PlanModeParams::encode)
                                ?: existing.modeParamsJson,
                            cursorIndex = (p?.int("cursorIndex") ?: existing.cursorIndex).coerceAtLeast(0),
                            ebbinghausDayIndex = (p?.int("ebbinghausDayIndex") ?: existing.ebbinghausDayIndex).coerceAtLeast(0)
                        )
                        val saveResult = ListeningPlanRepository(db).savePlanEditWithResult(edited)
                        if (saveResult != null && saveResult.tier != PlanEditResetTier.TIER_4_NAME_OR_NOOP) {
                            invalidatePlaybackSnapshotForPlan(db, prefs, planId)
                        }
                        db.continueDailySnapshotDao().deleteByPlan(planId)
                    }
                    precachePlanAsync(planId)
                    onStateMutated(true)
                    null
                }

                "CHANGE_PLAN_SOURCE" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    val stepId = p?.long("stepId") ?: 0L
                    val sourceUri = p?.str("sourceUri")?.trim() ?: error("缺少 sourceUri")
                    val requestedSource = p?.str("source")?.takeIf { it.isNotBlank() }
                        ?.let { LibrarySource.normalize(it) }
                    val targetPlanId = withContext(Dispatchers.IO) {
                        val folder = findFolderForSource(sourceUri, requestedSource)
                            ?: error("目录不存在")
                        val folderSource = LibrarySource.normalize(folder.source)
                        val root = File(prefs.getSettings().rootDirPath)
                        val rawTracks = db.trackDao().getByFolderAndSource(folder.id, folderSource)
                        val playable = if (folderSource == LibrarySource.LOCAL) {
                            rawTracks.filter {
                                com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root)
                            }
                        } else {
                            com.xunting.domain.library.LocalLibraryPolicy.filterNetdiskTracks(rawTracks)
                        }
                        if (playable.isEmpty()) {
                            if (folderSource == LibrarySource.NETDISK) {
                                error("该目录下暂无直属音视频，请进入子目录操作")
                            } else {
                                error("该目录下暂无音频")
                            }
                        }
                        val repository = ListeningPlanRepository(db)
                        val effectiveId = if (stepId > 0L) {
                            repository.changeStepSource(stepId, folder.relativePath, folderSource)
                                ?: error("步骤或计划不存在")
                        } else {
                            repository.changePlanSource(planId, folder.relativePath, folderSource)
                                ?: error("计划不存在")
                            planId
                        }
                        (context.applicationContext as XuntingApplication).slotScheduler.scheduleNext()
                        effectiveId
                    }
                    precachePlanAsync(targetPlanId)
                    onStateMutated(true)
                    null
                }

                "RESET_EBBINGHAUS_PROGRESS" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    withContext(Dispatchers.IO) {
                        ListeningPlanRepository(db).resetEbbinghausProgress(planId)
                            ?: error("计划不存在")
                    }
                    onStateMutated(true)
                    null
                }

                "RESET_SLIDING_PROGRESS" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    withContext(Dispatchers.IO) {
                        ListeningPlanRepository(db).resetSlidingWindowProgress(planId)
                            ?: error("计划不存在")
                        invalidatePlaybackSnapshotForPlan(db, prefs, planId)
                    }
                    onStateMutated(true)
                    null
                }

                "ADVANCE_PLAN" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    val delta = (p?.int("delta") ?: 1).coerceIn(-20, 20)
                    withContext(Dispatchers.IO) {
                        val dao = db.listeningPlanDao()
                        val plan = dao.getById(planId) ?: error("计划不存在")
                        ListeningPlanRepository(db).markManualProgressChange(
                            planId,
                            plan.cursorIndex + delta
                        )
                    }
                    onStateMutated(true)
                    null
                }

                "CREATE_PLAN" -> {
                    val name = p?.str("name")?.trim().orEmpty()
                    val sourceUri = p?.str("sourceUri")?.trim() ?: error("缺少 sourceUri")
                    val rawModeParams = p?.str("modeParamsJson")
                        ?.takeIf { it.isNotBlank() && it != "null" }
                    val hasEbbinghausFields = p?.containsKey("dailyNew") == true ||
                        p?.containsKey("intervals") == true ||
                        p?.containsKey("reviewRepeat") == true ||
                        p?.containsKey("newRepeat") == true
                    val modeParams = when {
                        rawModeParams != null -> PlanModeParams.normalize(PlanModeParams.parse(rawModeParams))
                        hasEbbinghausFields -> PlanModeParams.merge(
                            existingRaw = null,
                            dailyNew = p?.int("dailyNew"),
                            intervalsRaw = p?.get("intervals")?.asParamText(),
                            reviewRepeat = p?.int("reviewRepeat"),
                            newRepeat = p?.int("newRepeat")
                        )
                        else -> null
                    }
                    val planId = withContext(Dispatchers.IO) {
                        val requestedSource = p?.str("source")?.takeIf { it.isNotBlank() }
                            ?.let { LibrarySource.normalize(it) }
                        val folder = findFolderForSource(sourceUri, requestedSource)
                            ?: error("目录不存在")
                        val folderSource = LibrarySource.normalize(folder.source)
                        val root = File(prefs.getSettings().rootDirPath)
                        val rawTracks = db.trackDao().getByFolderAndSource(folder.id, folderSource)
                        val playable = if (folderSource == LibrarySource.LOCAL) {
                            rawTracks.filter {
                                com.xunting.domain.library.LocalLibraryPolicy.isPlayableLocalTrack(it, root)
                            }
                        } else {
                            com.xunting.domain.library.LocalLibraryPolicy.filterNetdiskTracks(rawTracks)
                        }
                        if (playable.isEmpty()) {
                            if (folderSource == LibrarySource.NETDISK) {
                                error("该目录下暂无直属音视频，请进入子目录操作")
                            } else {
                                error("该目录下暂无音频")
                            }
                        }
                        db.listeningPlanDao().insert(
                            ListeningPlanEntity(
                                name = name.ifBlank { folder.name },
                                sourceUri = folder.relativePath,
                                source = folderSource,
                                playMode = p?.str("playMode") ?: PlaybackMode.ALL,
                                windowSize = (p?.int("windowSize") ?: 3).coerceAtLeast(1),
                                stepSize = (p?.int("stepSize") ?: 1).coerceAtLeast(1),
                                windowAdvance = p?.str("windowAdvance") ?: "DAILY",
                                advanceEveryNDays = (p?.int("advanceEveryNDays") ?: 1).coerceAtLeast(1),
                                oldTrackRepeat = PlanModeParams.repeat(p?.int("oldTrackRepeat")),
                                newTrackRepeat = PlanModeParams.repeat(p?.int("newTrackRepeat")),
                                modeParamsJson = modeParams?.let(PlanModeParams::encode)
                            )
                        )
                    }
                    onStateMutated(true)
                    json.encodeToJsonElement(mapOf("planId" to planId))
                }

                "LIST_PLAN_TRACKS" -> {
                    val planId = p?.long("planId") ?: error("缺少 planId")
                    val list = withContext(Dispatchers.IO) {
                        val plan = db.listeningPlanDao().getById(planId) ?: error("计划不存在")
                        val planSource = LibrarySource.normalize(plan.source)
                        val folder = db.folderDao().getBySourceAndRelativePath(
                            planSource,
                            plan.sourceUri.trim('/')
                        ) ?: error("目录不存在")
                        com.xunting.domain.compiler.PlanTrackSelection
                            .playable(db.trackDao().getByFolderAndSource(folder.id, planSource))
                            .mapIndexed { index, track ->
                                com.xunting.remote.PlanTrackDto(
                                    id = track.id,
                                    index = index + 1,
                                    title = track.title,
                                    durationMs = track.durationMs
                                )
                            }
                    }
                    json.encodeToJsonElement(list)
                }

                "LIST_PLAN_FOLDERS" -> {
                    val albums = withContext(Dispatchers.IO) {
                        db.folderDao().getBySource(LibrarySource.LOCAL).filter { it.isAlbum == 1 }
                    }
                    json.encodeToJsonElement(
                        albums.map {
                            mapOf(
                                "id" to it.id.toString(),
                                "path" to it.relativePath,
                                "name" to it.name,
                                "source" to LibrarySource.LOCAL
                            )
                        }
                    )
                }
                "SET_FOLDER_SPEED" -> {
                    val folderId = p?.long("folderId") ?: error("缺少 folderId")
                    val speed = p.float("speed")
                    withContext(Dispatchers.IO) {
                        db.folderDao().updateDefaultSpeed(folderId, speed)
                    }
                    onStateMutated(true)
                    null
                }

                // ===== 本地目录浏览与扫描 =====
                "LIST_LOCAL_DIR" -> {
                    val parentId = p?.long("parentId")?.takeIf { it > 0L }
                    val listing = withContext(Dispatchers.IO) {
                        val data = localLibraryRepository.listDirectory(parentId)
                        LocalDirListingDto(
                            parentFolder = data.parent,
                            folders = data.folders,
                            tracks = data.tracks,
                            source = LibrarySource.LOCAL
                        )
                    }
                    json.encodeToJsonElement(listing)
                }
                // 计划编辑器用：返回目录下的指定来源全部曲目（LOCAL 纯本地；NETDISK 含未下载网盘曲目）
                "LIST_FOLDER_TRACKS" -> {
                    val folderId = p?.long("folderId") ?: error("缺少 folderId")
                    val folder = withContext(Dispatchers.IO) { db.folderDao().getById(folderId) }
                        ?: error("目录不存在")
                    val requestedSource = p?.str("source")?.takeIf { it.isNotBlank() }
                        ?.let { LibrarySource.normalize(it) }
                    val source = requestedSource ?: LibrarySource.normalize(folder.source)
                    val tracks = withContext(Dispatchers.IO) {
                        db.trackDao().getByFolderAndSource(folderId, source)
                    }
                    json.encodeToJsonElement(FolderTracksDto(folderId = folderId, tracks = tracks, source = source))
                }
                "SCAN_LOCAL_DIR" -> {
                    val res = scanner.scanRoot(settings.rootDirPath)
                    onStateMutated(true)
                    json.encodeToJsonElement(
                        mapOf(
                            "foldersFound" to res.foldersFound,
                            "tracksFound" to res.tracksFound
                        )
                    )
                }

                // ===== 本地文件安全删除（仅删本机本地文件，绝不删除网盘源文件） =====
                "PREVIEW_DELETE_LOCAL_TRACK" -> {
                    val trackId = p?.long("trackId") ?: error("缺少 trackId")
                    val preview = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.previewTrack(trackId)
                    } ?: error("曲目不存在或已被删除")
                    json.encodeToJsonElement(preview)
                }
                "DELETE_LOCAL_TRACK" -> {
                    val trackId = p?.long("trackId") ?: error("缺少 trackId")
                    val result = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.deleteTrack(trackId)
                    }
                    cacheLruEvictor?.invalidateStatsCache()
                    onStateMutated(true)
                    json.encodeToJsonElement(result)
                }
                "PREVIEW_DELETE_LOCAL_FOLDER" -> {
                    val folderId = p?.long("folderId") ?: error("缺少 folderId")
                    val preview = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.previewFolder(folderId)
                    } ?: error("目录不存在或已被删除")
                    json.encodeToJsonElement(preview)
                }
                "DELETE_LOCAL_FOLDER" -> {
                    val folderId = p?.long("folderId") ?: error("缺少 folderId")
                    val result = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.deleteFolder(folderId)
                    }
                    cacheLruEvictor?.invalidateStatsCache()
                    onStateMutated(true)
                    json.encodeToJsonElement(result)
                }
                "PREVIEW_DELETE_LOCAL_PATH" -> {
                    val rawPath = p?.str("path")?.takeIf { it.isNotBlank() }
                        ?: error("缺少 path")
                    val preview = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.previewPath(rawPath)
                    } ?: error("目标不存在或路径非法")
                    json.encodeToJsonElement(preview)
                }
                "DELETE_LOCAL_PATH" -> {
                    val rawPath = p?.str("path")?.takeIf { it.isNotBlank() }
                        ?: error("缺少 path")
                    val result = withContext(Dispatchers.IO) {
                        localMediaDeletionRepository.deletePath(rawPath)
                    }
                    if (!result.success && result.deletedFiles == 0) {
                        error(result.errors.firstOrNull() ?: "删除失败")
                    }
                    cacheLruEvictor?.invalidateStatsCache()
                    onStateMutated(true)
                    json.encodeToJsonElement(result)
                }

                // ===== M3: OpenList WebDAV 网盘浏览、试听边播边存与断点下载队列 =====
                "GET_CLOUD_SOURCES" -> {
                    val sources = withContext(Dispatchers.IO) { db.cloudSourceDao().getAll() }
                    json.encodeToJsonElement(sources)
                }
                "UPSERT_CLOUD_SOURCE" -> {
                    val baseUrl = p?.str("baseUrl")?.trim()?.ifBlank { null } ?: "http://127.0.0.1:5244/dav"
                    val name = p?.str("name")?.trim()?.ifBlank { null } ?: "本机 OpenList"
                    val username = p?.str("username")?.trim() ?: ""
                    val password = p?.str("password") ?: ""
                    val sourceId = p?.long("id") ?: 0L
                    val saved = withContext(Dispatchers.IO) {
                        val existing = if (sourceId > 0L) db.cloudSourceDao().getById(sourceId)
                        else db.cloudSourceDao().getAll().firstOrNull()
                        if (existing != null) {
                            val updated = existing.copy(
                                name = name,
                                baseUrl = baseUrl,
                                username = username,
                                password = password,
                                enabled = 1
                            )
                            db.cloudSourceDao().update(updated)
                            updated
                        } else {
                            val id = db.cloudSourceDao().insert(
                                CloudSourceEntity(
                                    name = name,
                                    baseUrl = baseUrl,
                                    username = username,
                                    password = password,
                                    enabled = 1
                                )
                            )
                            db.cloudSourceDao().getById(id)!!
                        }
                    }
                    json.encodeToJsonElement(saved)
                }
                "LIST_CLOUD_DIR" -> {
                    val sourceId = p?.long("sourceId")
                    val remotePath = WebDavXmlParser.normalizeRemotePath(p?.str("remotePath") ?: "/")
                    val forceRefresh = OpenListDirectoryRefreshPolicy.parseForceRefresh(p)
                    val source = withContext(Dispatchers.IO) {
                        sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到已配置的 OpenList 网盘源")
                    val entries = webDavClient.listDirectory(source, remotePath, forceRefresh = forceRefresh)
                    json.encodeToJsonElement(CloudDirListingDto(source, remotePath, entries))
                }
                "GET_NETDISK_CACHE_STATUS" -> {
                    val single = p?.str("remotePath")?.takeIf { it.isNotBlank() }
                    val multi = p?.get("remotePaths")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.contentOrNull }
                        ?.filter { it.isNotBlank() }
                        .orEmpty()
                    val paths = (if (single != null) listOf(single) else multi).distinct()
                    val statuses = withContext(Dispatchers.IO) {
                        val root = File(prefs.getSettings().rootDirPath)
                        paths.associateWith { raw ->
                            val normalized = WebDavXmlParser.normalizeRemotePath(raw)
                            val track = db.trackDao().getBySourceAndRemotePath(
                                LibrarySource.NETDISK,
                                normalized
                            )
                            NetdiskCachePolicy.isLocallyCached(root, normalized, track)
                        }
                    }
                    if (single != null) {
                        json.encodeToJsonElement(mapOf("remotePath" to single, "cached" to (statuses[single] ?: false)))
                    } else {
                        json.encodeToJsonElement(mapOf("statuses" to statuses))
                    }
                }
                "SYNC_CLOUD_PLAN_FOLDER" -> {
                    val remotePath = p?.str("remotePath") ?: error("缺少 remotePath")
                    val source = withContext(Dispatchers.IO) { webDavClient.getDefaultSource() }
                        ?: error("未找到已配置的 OpenList 网盘源")
                    val folder = webDavClient.syncPlanFolder(source, remotePath)
                    onStateMutated(true)
                    json.encodeToJsonElement(
                        buildJsonObject {
                            put("folderPath", folder?.relativePath ?: "")
                            put("folderName", folder?.name ?: "")
                            put("folderId", folder?.id ?: 0L)
                            put("source", LibrarySource.NETDISK)
                        }
                    )
                }
                "PLAY_CLOUD_TRACK" -> {
                    val sourceId = p?.long("sourceId")
                    val remotePath = WebDavXmlParser.normalizeRemotePath(p?.str("remotePath") ?: error("缺少 remotePath"))
                    val name = p?.str("name")?.ifBlank { null } ?: remotePath.substringAfterLast('/')
                    val fileSize = p?.long("fileSize") ?: 0L
                    val source = withContext(Dispatchers.IO) {
                        sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到 OpenList 网盘源")
                    val entry = WebDavEntry(
                        name = name,
                        remotePath = remotePath,
                        isDirectory = false,
                        fileSize = fileSize
                    )
                    val track = webDavClient.syncSingleCloudFileToDb(source, entry)
                    withPlaybackService { it.playTrack(track.id, source = LibrarySource.NETDISK) }
                    onStateMutated(true)
                    json.encodeToJsonElement(mapOf("trackId" to track.id, "source" to LibrarySource.NETDISK))
                }
                "PLAY_CLOUD_DIR" -> {
                    val sourceId = p?.long("sourceId")
                    val remotePath = WebDavXmlParser.normalizeRemotePath(p?.str("remotePath") ?: error("缺少 remotePath"))
                    val source = withContext(Dispatchers.IO) {
                        sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到 OpenList 网盘源")
                    val tracks = withContext(Dispatchers.IO) {
                        webDavClient.syncCloudFolderToDb(source, remotePath, recursive = false)
                    }
                    val playable = tracks.filter {
                        com.xunting.domain.library.LocalLibraryPolicy.isPlayableNetdiskTrack(it)
                    }
                    if (playable.isEmpty()) error("该目录下暂无直属音视频，请进入子目录操作")
                    val folderId = playable.first().folderId
                    withPlaybackService {
                        it.playFolder(folderId, source = LibrarySource.NETDISK)
                    }
                    onStateMutated(false)
                    json.encodeToJsonElement(
                        mapOf(
                            "folderId" to folderId,
                            "source" to LibrarySource.NETDISK,
                            "trackCount" to playable.size
                        )
                    )
                }
                "PREVIEW_CACHE_CLOUD_DIR" -> {
                    val sourceId = p?.long("sourceId")
                    val remotePath = WebDavXmlParser.normalizeRemotePath(
                        p?.str("remotePath") ?: error("缺少 remotePath")
                    )
                    val source = withContext(Dispatchers.IO) {
                        sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到已配置的 OpenList 网盘源")
                    val preview = withContext(Dispatchers.IO) {
                        downloadManager.previewCloudCacheDir(
                            source = source,
                            remotePath = remotePath,
                            maxDepth = p?.int("maxDepth"),
                            maxFiles = p?.int("maxFiles")
                        )
                    }
                    json.encodeToJsonElement(preview)
                }
                "CACHE_CLOUD_DIR" -> {
                    val sourceId = p?.long("sourceId")
                    val remotePath = WebDavXmlParser.normalizeRemotePath(
                        p?.str("remotePath") ?: error("缺少 remotePath")
                    )
                    val recursive = p?.bool("recursive") ?: true
                    val maxDepth = p?.int("maxDepth") ?: CloudCachePlanner.HARD_MAX_DEPTH
                    val maxFiles = p?.int("maxFiles") ?: CloudCachePlanner.HARD_MAX_FILES
                    val source = withContext(Dispatchers.IO) {
                        sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到已配置的 OpenList 网盘源")
                    val result = withContext(Dispatchers.IO) {
                        downloadManager.cacheCloudDir(
                            source = source,
                            remotePath = remotePath,
                            recursive = recursive,
                            maxDepth = maxDepth,
                            maxFiles = maxFiles
                        )
                    }
                    onStateMutated(true)
                    json.encodeToJsonElement(result)
                }
                "ENQUEUE_DOWNLOAD" -> {
                    val dto = json.decodeFromJsonElement<EnqueueDownloadPayload>(
                        p ?: error("缺少下载参数")
                    )
                    val source = withContext(Dispatchers.IO) {
                        dto.sourceId?.let { db.cloudSourceDao().getById(it) } ?: webDavClient.getDefaultSource()
                    } ?: error("未找到 OpenList 网盘源")

                    val recursiveDirs = buildList {
                        dto.remoteDirPath?.takeIf { it.isNotBlank() }?.let {
                            add(WebDavXmlParser.normalizeRemotePath(it))
                        }
                        dto.entries.filter { it.isDirectory }.forEach {
                            add(WebDavXmlParser.normalizeRemotePath(it.remotePath))
                        }
                    }.distinct()
                    if (dto.recursive && !dto.syncOnly && recursiveDirs.isNotEmpty() &&
                        dto.entries.all { it.isDirectory }
                    ) {
                        // 兼容旧 ENQUEUE_DOWNLOAD 递归参数：统一收口到受控递归上限（3 层 / 200 文件）
                        var scannedTotal = 0
                        var skippedTotal = 0
                        var pendingTotal = 0
                        var enqueuedTotal = 0
                        val messages = mutableListOf<String>()
                        for (dirPath in recursiveDirs) {
                            val res = withContext(Dispatchers.IO) {
                                downloadManager.cacheCloudDir(
                                    source = source,
                                    remotePath = dirPath,
                                    recursive = true,
                                    maxDepth = CloudCachePlanner.HARD_MAX_DEPTH,
                                    maxFiles = CloudCachePlanner.HARD_MAX_FILES
                                )
                            }
                            scannedTotal += res.scannedMediaFiles
                            skippedTotal += res.alreadyCachedCount
                            pendingTotal += res.pendingCount
                            enqueuedTotal += res.enqueuedCount
                            if (res.message.isNotBlank()) messages.add(res.message)
                        }
                        val primaryDir = recursiveDirs.first()
                        val primaryFolderId = db.folderDao().getBySourceAndRelativePath(
                            LibrarySource.NETDISK,
                            primaryDir.trim('/')
                        )?.id
                        val folderPath = primaryFolderId
                            ?.let { db.folderDao().getById(it)?.relativePath }
                            .orEmpty()
                        onStateMutated(true)
                        json.encodeToJsonElement(
                            buildJsonObject {
                                put("syncedCount", scannedTotal)
                                put("enqueuedCount", enqueuedTotal)
                                put("alreadyCachedCount", skippedTotal)
                                put("pendingCount", pendingTotal)
                                put("folderId", primaryFolderId ?: 0L)
                                put("folderPath", folderPath)
                                put("message", messages.distinct().joinToString("；"))
                            }
                        )
                    } else {
                        val tracksToQueue = mutableListOf<TrackEntity>()
                        var primaryFolderId: Long? = null
                        if (!dto.remoteDirPath.isNullOrBlank()) {
                            val synced = webDavClient.syncCloudFolderToDb(source, dto.remoteDirPath, recursive = false)
                            tracksToQueue.addAll(synced)
                            primaryFolderId = synced.firstOrNull()?.folderId
                                ?: db.folderDao().getBySourceAndRelativePath(
                                    LibrarySource.NETDISK,
                                    dto.remoteDirPath.trim('/')
                                )?.id
                        }
                        for (entry in dto.entries) {
                            if (entry.isDirectory) {
                                val synced = webDavClient.syncCloudFolderToDb(source, entry.remotePath, recursive = false)
                                tracksToQueue.addAll(synced)
                                if (primaryFolderId == null) {
                                    primaryFolderId = synced.firstOrNull()?.folderId
                                        ?: db.folderDao().getBySourceAndRelativePath(
                                            LibrarySource.NETDISK,
                                            entry.remotePath.trim('/')
                                        )?.id
                                }
                            } else {
                                val t = webDavClient.syncSingleCloudFileToDb(source, entry)
                                tracksToQueue.add(t)
                                if (primaryFolderId == null) primaryFolderId = t.folderId
                            }
                        }
                        val enqueued = if (dto.syncOnly) 0 else {
                            downloadManager.enqueueTracks(
                                tracks = tracksToQueue.distinctBy { it.id },
                                priority = DownloadManager.PRIORITY_MANUAL,
                                sourceIdOverride = source.id
                            )
                        }
                        val folderPath = primaryFolderId
                            ?.let { db.folderDao().getById(it)?.relativePath }
                            .orEmpty()
                        onStateMutated(true)
                        json.encodeToJsonElement(
                            buildJsonObject {
                                put("syncedCount", tracksToQueue.size)
                                put("enqueuedCount", enqueued)
                                put("folderId", primaryFolderId ?: 0L)
                                put("folderPath", folderPath)
                            }
                        )
                    }
                }
                "PACK_SCHEDULE_OFFLINE" -> {
                    val slotId = p?.long("slotId") ?: error("缺少 slotId")
                    val queued = downloadManager.packScheduleOffline(slotId)
                    onStateMutated(false)
                    json.encodeToJsonElement(mapOf("enqueuedCount" to queued))
                }
                "LIST_DOWNLOADS" -> {
                    val tasks = withContext(Dispatchers.IO) {
                        downloadManager.listTasks().map { it.toDto() }
                    }
                    json.encodeToJsonElement(tasks)
                }
                "LIST_DOWNLOAD_TASKS" -> {
                    val summary = withContext(Dispatchers.IO) { downloadManager.listTaskSummary() }
                    json.encodeToJsonElement(summary)
                }
                "CANCEL_ALL_DOWNLOAD_TASKS" -> {
                    val cancelledCount = withContext(Dispatchers.IO) {
                        downloadManager.cancelAllActiveDownloads()
                    }
                    onStateMutated(false)
                    json.encodeToJsonElement(
                        buildJsonObject {
                            put("cancelledCount", cancelledCount)
                            put("terminatedCount", cancelledCount)
                        }
                    )
                }
                "CANCEL_DOWNLOAD_TASK" -> {
                    val taskId = p?.long("taskId") ?: error("缺少 taskId")
                    val result = withContext(Dispatchers.IO) { downloadManager.cancelTask(taskId) }
                    onStateMutated(false)
                    json.encodeToJsonElement(result)
                }
                "RETRY_DOWNLOAD_TASK" -> {
                    val taskId = p?.long("taskId") ?: error("缺少 taskId")
                    val task = withContext(Dispatchers.IO) { downloadManager.retryTask(taskId) }
                        ?: error("任务不存在")
                    onStateMutated(false)
                    json.encodeToJsonElement(task.toDto())
                }
                "DELETE_DOWNLOAD_TASK" -> {
                    val taskId = p?.long("taskId") ?: error("缺少 taskId")
                    val result = withContext(Dispatchers.IO) { downloadManager.deleteTask(taskId) }
                    onStateMutated(false)
                    json.encodeToJsonElement(result)
                }
                "PAUSE_DOWNLOADS" -> {
                    downloadManager.pauseAllDownloads()
                    onStateMutated(false)
                    null
                }
                "RESUME_DOWNLOADS" -> {
                    downloadManager.resumeAndRetryDownloads(retryFailed = false)
                    onStateMutated(false)
                    null
                }
                "RETRY_FAILED_DOWNLOADS" -> {
                    downloadManager.resumeAndRetryDownloads(retryFailed = true)
                    onStateMutated(false)
                    null
                }
                "CLEAR_DONE_DOWNLOADS", "CLEAR_FINISHED_DOWNLOADS" -> {
                    val cleared = withContext(Dispatchers.IO) { downloadManager.clearFinishedTasks() }
                    onStateMutated(false)
                    json.encodeToJsonElement(mapOf("clearedCount" to cleared))
                }

                // ===== 闲置缓存扫描与清理（只删未被启用课表引用的本地文件，保留进度与账本） =====
                "LIST_IDLE_CACHE" -> {
                    val idle = computeIdleCacheListing()
                    json.encodeToJsonElement(idle)
                }
                "CLEAN_IDLE_CACHE" -> {
                    val targetIds = p?.get("trackIds")?.jsonArray
                        ?.mapNotNull { it.jsonPrimitive.longOrNull }
                        ?.toSet()
                    val idle = computeIdleCacheListing()
                    val toDelete = if (targetIds.isNullOrEmpty()) idle.items else idle.items.filter { it.trackId in targetIds }
                    var deletedCount = 0
                    var freedBytes = 0L
                    withContext(Dispatchers.IO) {
                        for (item in toDelete) {
                            val file = File(item.localPath)
                            val ok = if (file.exists()) file.delete() else true
                            if (ok) {
                                db.trackDao().clearLocalCacheFlag(item.trackId)
                                deletedCount++
                                freedBytes += item.fileSizeBytes
                            }
                        }
                    }
                    cacheLruEvictor?.invalidateStatsCache()
                    onStateMutated(true)
                    json.encodeToJsonElement(
                        mapOf(
                            "deletedCount" to deletedCount.toLong(),
                            "freedBytes" to freedBytes
                        )
                    )
                }

                // ===== 多孩角色管理与账本分角色标签 =====
                "UPSERT_ROLE" -> {
                    val currentRoles = withContext(Dispatchers.IO) { prefs.readChildRoles() }
                    val requestedId = p?.str("id")?.trim().orEmpty()
                    val existing = requestedId
                        .takeIf { it.isNotEmpty() }
                        ?.let { id -> currentRoles.firstOrNull { it.id == id } }
                    val name = p?.str("name") ?: error("缺少 name")
                    val colorHex = p?.str("colorHex")?.trim()?.takeIf { it.isNotEmpty() }
                        ?: existing?.colorHex
                        ?: ChildRolePolicy.nextPresetColor(currentRoles.size)
                    val targetMinutes = p?.int("dailyTargetMinutes")
                        ?: existing?.dailyTargetMinutes
                        ?: settings.dailyTargetMinutes
                    val saved = withContext(Dispatchers.IO) {
                        prefs.upsertChildRole(
                            ChildRole(
                                id = requestedId,
                                name = name,
                                colorHex = colorHex,
                                dailyTargetMinutes = targetMinutes
                            )
                        )
                    }
                    val roles = withContext(Dispatchers.IO) { prefs.readChildRoles() }
                    notifyRoleMutation("remote_upsert_role")
                    json.encodeToJsonElement(
                        RoleUpsertResponseDto(
                            role = saved,
                            roles = roles,
                            globalDailyTargetMinutes = settings.dailyTargetMinutes
                        )
                    )
                }
                "DELETE_ROLE" -> {
                    val id = p?.str("id")?.trim()?.takeIf { it.isNotEmpty() } ?: error("缺少 id")
                    // 仅删角色配置，绝不删除任何历史 play_logs
                    val roles = withContext(Dispatchers.IO) { prefs.deleteChildRole(id) }
                    notifyRoleMutation("remote_delete_role")
                    json.encodeToJsonElement(RolesResponseDto(roles = roles))
                }
                "SAVE_ROLES" -> {
                    val rawRoles = p?.get("roles")?.jsonArray ?: error("缺少 roles")
                    val incoming = rawRoles.map { element ->
                        runCatching { json.decodeFromJsonElement<ChildRole>(element) }
                            .getOrElse { error("角色参数格式无效: ${it.message}") }
                    }
                    val roles = withContext(Dispatchers.IO) { prefs.saveChildRoles(incoming) }
                    notifyRoleMutation("remote_save_roles")
                    json.encodeToJsonElement(RolesResponseDto(roles = roles))
                }
                "UPDATE_PLAY_LOG_ROLES" -> {
                    val logId = p?.long("logId") ?: error("缺少 logId")
                    val rawRoleIds = p?.get("roleIds")?.jsonArray ?: error("缺少 roleIds")
                    val roleIds = ChildRolePolicy.normalizeRoleIds(
                        rawRoleIds.mapNotNull { (it as? JsonPrimitive)?.contentOrNull }
                    )
                    withContext(Dispatchers.IO) {
                        db.playLogDao().getById(logId) ?: error("账本记录不存在")
                        db.playLogDao().updateRoleIds(logId, ChildRolePolicy.encodeRoleIds(roleIds))
                    }
                    val app = context.applicationContext as? XuntingApplication
                    app?.notifyRemoteChannels(pushSchedules = false)
                    app?.autoBackupManager?.requestAutoBackup("remote_play_log_roles")
                    json.encodeToJsonElement(
                        UpdatePlayLogRolesResponseDto(logId = logId, roleIds = roleIds)
                    )
                }

                // ===== 账本统计与全量 JSON 备份 =====
                "GET_STATS" -> {
                    val roleId = p?.str("roleId")?.trim()?.takeIf { it.isNotEmpty() }
                    val stats = computeStats(roleId)
                    json.encodeToJsonElement(stats)
                }
                "SET_DAILY_TARGET_MINUTES", "SET_DAILY_TARGET" -> {
                    val raw = p?.int("dailyTargetMinutes")
                        ?: p?.int("minutes")
                        ?: error("缺少 dailyTargetMinutes")
                    val saved = withContext(Dispatchers.IO) {
                        prefs.setDailyTargetMinutes(raw)
                    }
                    onStateMutated(false)
                    (context.applicationContext as? XuntingApplication)?.autoBackupManager?.requestAutoBackup("remote_daily_target")
                    json.encodeToJsonElement(
                        mapOf(
                            "dailyTargetMinutes" to saved,
                            "globalDailyTargetMinutes" to saved
                        )
                    )
                }
                "GET_DAY_LOGS" -> {
                    val dateStr = p?.str("date")?.trim()?.takeIf { it.isNotBlank() }
                        ?: error("缺少 date（格式 YYYY-MM-DD）")
                    val roleId = p?.str("roleId")?.trim()?.takeIf { it.isNotEmpty() }
                    val records = computeDayLogs(dateStr, roleId)
                    json.encodeToJsonElement(records)
                }
                "DELETE_PLAY_LOG" -> {
                    val logId = p?.long("logId") ?: error("缺少 logId")
                    val deleted = deletePlayLogSafely(logId)
                    onStateMutated(false)
                    if (deleted) {
                        (context.applicationContext as? XuntingApplication)?.autoBackupManager?.requestAutoBackup("remote_delete_play_log")
                    }
                    json.encodeToJsonElement(mapOf("deleted" to deleted))
                }

                // ===== 远端调整设备安全设置 =====
                "UPDATE_SETTINGS" -> {
                    withContext(Dispatchers.IO) {
                        p?.int("headsetMaxVol")?.let { prefs.setHeadsetMaxVolPercent(it) }
                        p?.int("speakerDefaultVol")?.let { prefs.setSpeakerDefaultVolPercent(it) }
                        p?.int("scheduleHeadsetVol")?.let { prefs.setScheduleHeadsetVolPercent(it) }
                        p?.int("softStopMaxOvertimeMin")?.let { prefs.setSoftStopMaxOvertimeMin(it) }
                        p?.bool("loudnessNorm")?.let { prefs.setLoudnessNormEnabled(it) }
                        p?.bool("btSpeakerKeepAlive")?.let { prefs.setBtSpeakerKeepAliveEnabled(it) }
                        p?.int("cacheLimitMb")?.let { prefs.setCacheLimitMb(it) }
                        p?.int("dailyTargetMinutes")?.let { prefs.setDailyTargetMinutes(it) }
                    }
                    onStateMutated(false)
                    null
                }

                "EVICT_CACHE_LRU" -> {
                    val evictor = cacheLruEvictor ?: error("缓存清理器未初始化")
                    val result = evictor.evictIfNeeded()
                    evictor.invalidateStatsCache()
                    onStateMutated(false)
                    json.encodeToJsonElement(result)
                }

                // ===== 网络环境：把当前连接的 Wi-Fi 设为居家网络 =====
                "SET_CURRENT_NETWORK_AS_HOME" -> {
                    val fingerprint = deviceEnvironmentDetector.captureCurrentWifiFingerprint()
                        ?: error("播放端当前未连接 Wi-Fi，无法设为居家网络")
                    withContext(Dispatchers.IO) {
                        prefs.setHomeNetworkFingerprint(
                            ssid = fingerprint.ssid,
                            bssid = fingerprint.bssid,
                            gatewayIp = fingerprint.gatewayIp,
                            subnetPrefix = fingerprint.subnetPrefix
                        )
                    }
                    deviceEnvironmentDetector.updateHomeFingerprint(
                        HomeNetworkFingerprint(
                            ssid = fingerprint.ssid,
                            bssid = fingerprint.bssid,
                            gatewayIp = fingerprint.gatewayIp,
                            subnetPrefix = fingerprint.subnetPrefix
                        )
                    )
                    val app = context.applicationContext as? XuntingApplication
                    app?.notifyRemoteChannels(pushSchedules = false)
                    app?.autoBackupManager?.requestAutoBackup("home_network")
                    val snapshot = deviceEnvironmentDetector.snapshot.value
                    buildJsonObject {
                        put("deviceEnv", snapshot.env.name)
                        put("deviceNetworkLabel", snapshot.label)
                        put("currentWifiSsid", snapshot.currentWifiSsid)
                        put("currentSubnet", snapshot.currentSubnet)
                        put("isHomeNetworkConfigured", snapshot.isHomeNetworkConfigured)
                    }
                }

                else -> error("未知指令: ${req.action}")
            }

            RemoteCommandResponse(
                reqId = req.reqId,
                ok = true,
                action = req.action,
                data = dataElement
            )
        } catch (conflict: com.xunting.domain.schedule.ScheduleSlotConflictException) {
            buildSlotConflictErrorResponse(req.reqId, req.action, conflict.conflict)
        } catch (t: Throwable) {
            RemoteCommandResponse(
                reqId = req.reqId,
                ok = false,
                action = req.action,
                error = t.message ?: "执行失败"
            )
        }
    }

    /** 生产环境排课 v2 远控端口适配器（复用 ListeningPlanRepository 统一内核） */
    private fun roomScheduleV2Port(): ScheduleV2RemotePort = object : ScheduleV2RemotePort {
        private val repo = ListeningPlanRepository(db)

        override suspend fun setHolidayMode(enabled: Boolean) {
            withContext(Dispatchers.IO) {
                ScheduleControlRepository(prefs).setHolidayMode(enabled)
            }
        }

        override suspend fun getSlotById(slotId: Long): ScheduleSlotEntity? =
            withContext(Dispatchers.IO) { db.scheduleSlotDao().getById(slotId) }

        override suspend fun upsertSlot(
            slotId: Long,
            table: com.xunting.domain.schedule.ScheduleTable,
            startTime: String,
            daysOfWeek: List<Int>,
            label: String,
            enabled: Boolean,
            speakerVolOverride: Int?,
            headsetVolOverride: Int?
        ): Long = withContext(Dispatchers.IO) {
            repo.upsertSlot(
                slotId = slotId,
                mode = table.toScheduleMode(),
                startTime = startTime,
                daysOfWeek = daysOfWeek,
                label = label,
                enabled = enabled,
                speakerVolOverride = speakerVolOverride,
                headsetVolOverride = headsetVolOverride
            )
        }

        override suspend fun copyTable(
            sourceTable: com.xunting.domain.schedule.ScheduleTable,
            targetTable: com.xunting.domain.schedule.ScheduleTable,
            slotIds: List<Long>?,
            strategy: com.xunting.domain.schedule.ScheduleWriteStrategy,
            conflictPolicy: com.xunting.domain.schedule.ScheduleMergeConflictPolicy
        ) = withContext(Dispatchers.IO) {
            repo.copyTable(
                sourceTable = sourceTable,
                targetTable = targetTable,
                slotIds = slotIds,
                strategy = strategy,
                conflictPolicy = conflictPolicy
            )
        }

        override suspend fun writeSlots(
            targetTable: com.xunting.domain.schedule.ScheduleTable,
            bundles: List<com.xunting.domain.schedule.IncomingSlotBundle>,
            strategy: com.xunting.domain.schedule.ScheduleWriteStrategy,
            conflictPolicy: com.xunting.domain.schedule.ScheduleMergeConflictPolicy
        ) = withContext(Dispatchers.IO) {
            repo.writeSlots(
                targetMode = targetTable.toScheduleMode(),
                incomingBundles = bundles,
                strategy = strategy,
                conflictPolicy = conflictPolicy
            )
        }

        override suspend fun deleteSlots(
            table: com.xunting.domain.schedule.ScheduleTable,
            slotIds: List<Long>
        ): Int = withContext(Dispatchers.IO) {
            repo.deleteSlots(table.toScheduleMode(), slotIds)
        }

        override suspend fun clearTable(table: com.xunting.domain.schedule.ScheduleTable): Int =
            withContext(Dispatchers.IO) {
                repo.clearMode(table.toScheduleMode())
            }

        override suspend fun onScheduleChanged(
            recalculateAlarm: Boolean,
            precacheSlotIds: List<Long>,
            backupReason: String?
        ) {
            val app = context.applicationContext as? XuntingApplication
            if (recalculateAlarm && app != null) {
                withContext(Dispatchers.IO) { app.slotScheduler.scheduleNext() }
            }
            precacheSlotIds.forEach { precacheSlotAsync(it) }
            onStateMutated(true)
            if (backupReason != null) {
                app?.autoBackupManager?.requestAutoBackup(backupReason)
            }
        }
    }

    /** 保存后异步预缓存，不阻塞接口响应 */
    /** 显式来源优先定位目录；兼容旧调用方缺省 source 时按 LOCAL 优先、其次 NETDISK（不靠路径前缀猜测） */
    private suspend fun findFolderForSource(sourceUri: String, source: String?): FolderEntity? {
        val rel = sourceUri.trim('/')
        if (source != null) {
            return db.folderDao().getBySourceAndRelativePath(LibrarySource.normalize(source), rel)
        }
        return db.folderDao().getBySourceAndRelativePath(LibrarySource.LOCAL, rel)
            ?: db.folderDao().getBySourceAndRelativePath(LibrarySource.NETDISK, rel)
    }

    private fun precacheSlotAsync(slotId: Long) {
        (context.applicationContext as XuntingApplication).appScope.launch(Dispatchers.IO) {
            runCatching { downloadManager.packScheduleOffline(slotId) }
        }
    }

    private fun precachePlanAsync(planId: Long) {
        (context.applicationContext as XuntingApplication).appScope.launch(Dispatchers.IO) {
            runCatching { downloadManager.packSlotsForPlan(planId) }
        }
    }

    private suspend fun withPlaybackService(block: (XuntingPlaybackService) -> Unit) {
        val current = PlaybackHub.activeService
        if (current != null) {
            withContext(Dispatchers.Main.immediate) { block(current) }
            return
        }
        val intent = Intent(context, XuntingPlaybackService::class.java)
        ContextCompat.startForegroundService(context, intent)
        repeat(20) {
            delay(100L)
            val svc = PlaybackHub.activeService
            if (svc != null) {
                withContext(Dispatchers.Main.immediate) { block(svc) }
                return
            }
        }
        error("播放服务启动超时")
    }

    /**
     * 找出未被任何「已启用计划」引用的本地已缓存音频文件
     */
    private suspend fun computeIdleCacheListing(): IdleCacheListingDto = withContext(Dispatchers.IO) {
        val trackDao = db.trackDao()
        val referencedTrackIds = HashSet<Long>()

        // 新调度模型：被任一「启用的时间槽 → 步骤 → 计划」引用的目录曲目都算被引用
        val enabledSlotIds = db.scheduleSlotDao().getAll().filter { it.enabled }.map { it.id }.toSet()
        val planIds = db.scheduleStepDao().getAll()
            .filter { it.enabled && it.slotId in enabledSlotIds }
            .map { it.planId }
            .toSet()
        db.listeningPlanDao().getAll()
            .filter { it.id in planIds }
            .forEach { plan ->
                if (LibrarySource.normalize(plan.source) != LibrarySource.NETDISK) return@forEach
                val folder = db.folderDao().getBySourceAndRelativePath(
                    LibrarySource.NETDISK,
                    plan.sourceUri.trim('/')
                ) ?: return@forEach
                trackDao.getByFolderAndSource(folder.id, LibrarySource.NETDISK).forEach { referencedTrackIds.add(it.id) }
            }

        val cached = trackDao.getAllCachedTracks()
        val idle = cached
            .filter { it.id !in referencedTrackIds && !it.localPath.isNullOrBlank() }
            .map {
                IdleCacheItemDto(
                    trackId = it.id,
                    title = it.title,
                    fileName = it.fileName,
                    localPath = it.localPath!!,
                    fileSizeBytes = it.fileSize
                )
            }
        IdleCacheListingDto(items = idle, totalBytes = idle.sumOf { it.fileSizeBytes })
    }

    /** 角色或账本标签变更：立即刷新远端状态/排课快照并触发防抖外置备份 */
    private fun notifyRoleMutation(reason: String) {
        val app = context.applicationContext as? XuntingApplication
        app?.notifyRemoteChannels(pushSchedules = false)
        app?.autoBackupManager?.requestAutoBackup(reason)
    }

    /** 供局域网 HTTP /api/stats 复用的分角色统计查询 */
    suspend fun computeStatsForApi(roleId: String? = null): StatsResponseDto = computeStats(roleId)

    /** 供局域网 HTTP /api/day-logs 复用的分角色单日流水查询 */
    suspend fun computeDayLogsForApi(dateStr: String, roleId: String? = null): List<PlayRecordDto> =
        computeDayLogs(dateStr, roleId)

    private suspend fun computeStats(roleFilter: String? = null): StatsResponseDto = withContext(Dispatchers.IO) {
        val settings = prefs.getSettings()
        val control = com.xunting.domain.schedule.ScheduleControlRepository(prefs).read()
        val planRepo = com.xunting.domain.schedule.ListeningPlanRepository(db)
        planRepo.ensureDefaultConfigs()
        val configs = planRepo.loadConfigs()
        val activeStepSlotIds = db.scheduleStepDao().getAll()
            .asSequence()
            .filter { it.enabled }
            .map { it.slotId }
            .toSet()
        StatsAggregator.compute(
            logs = db.playLogDao().getAll(),
            tracks = db.trackDao().getAllTracks(),
            folders = db.folderDao().getAllFolders(),
            slots = db.scheduleSlotDao().getAll(),
            now = java.time.LocalDateTime.now(),
            zone = java.time.ZoneId.systemDefault(),
            dailyTargetMinutes = settings.dailyTargetMinutes,
            roleFilter = roleFilter,
            roles = settings.childRoles,
            scheduleControl = control,
            modeWeekdayConfigs = configs,
            activeStepSlotIds = activeStepSlotIds
        )
    }

    private suspend fun computeDayLogs(
        dateStr: String,
        roleFilter: String? = null
    ): List<PlayRecordDto> = withContext(Dispatchers.IO) {
        val date = runCatching { java.time.LocalDate.parse(dateStr) }
            .getOrElse { error("日期格式无效：$dateStr，应为 YYYY-MM-DD") }
        val zone = java.time.ZoneId.systemDefault()
        val startMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val logs = db.playLogDao().getBetween(startMs, endMs)
        val settings = prefs.getSettings()
        StatsAggregator.buildDayRecords(
            logs = logs,
            tracks = db.trackDao().getAllTracks(),
            folders = db.folderDao().getAllFolders(),
            slots = db.scheduleSlotDao().getAll(),
            date = date,
            zone = zone,
            roleFilter = roleFilter,
            roles = settings.childRoles
        )
    }

    /** 删除单条误播/空放记录，并安全将对应曲目 playCount 减 1（不低于 0） */
    private suspend fun deletePlayLogSafely(logId: Long): Boolean = withContext(Dispatchers.IO) {
        db.withTransaction {
            val existing = db.playLogDao().getById(logId) ?: return@withTransaction false
            val affected = db.playLogDao().deleteById(logId)
            if (affected > 0) {
                // 只有已完播（completed == 1）的记录才累加过 play_count；未完结合并记录删除时不得误减
                if (existing.completed == 1) {
                    db.trackDao().decrementPlayCountSafely(existing.trackId)
                }
                true
            } else {
                false
            }
        }
    }

        private fun JsonObject.long(key: String): Long? = get(key)?.jsonPrimitive?.longOrNull
    private fun JsonObject.int(key: String): Int? = get(key)?.jsonPrimitive?.intOrNull
    private fun JsonObject.float(key: String): Float? = get(key)?.jsonPrimitive?.floatOrNull
    private fun JsonObject.bool(key: String): Boolean? = get(key)?.jsonPrimitive?.booleanOrNull
    private fun JsonObject.str(key: String): String? = get(key)?.jsonPrimitive?.content

    /** 兼容字符串 "1,2,4" 与 JSON 数组 [1,2,4] 两种 intervals 入参 */
    private fun JsonElement?.asParamText(): String? = when (this) {
        is JsonArray -> toString()
        is JsonPrimitive -> content
        else -> null
    }

    private fun parseScheduleMode(raw: String): ScheduleMode = parseScheduleModeName(raw)
}
