package com.xunting.remote

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.StrategyStateEntity
import com.xunting.data.model.ChildRole
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyResult
import com.xunting.domain.schedule.CopySlotsRequest
import com.xunting.domain.schedule.CopyStrategy
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.jsonPrimitive
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/** 排课 v2 远控统一错误码与提示文案 */
object ScheduleRemoteErrorCodes {
    const val SCHEDULE_SCHEMA_MISMATCH = "SCHEDULE_SCHEMA_MISMATCH"
    const val SCHEDULE_SLOT_CONFLICT = "SCHEDULE_SLOT_CONFLICT"
    const val SCHEDULE_SCHEMA_MISMATCH_MESSAGE = "网页端或 App 排课版本不一致，请刷新页面或更新 App 后再编辑排课"
}

/**
 * 规格书 6.2 & 6.3 统一 JSON 通信协议（EMQX MQTT 与 Ktor 本地服务完全共用）
 */
@Serializable
data class OnlinePayload(
    val online: Boolean,
    val ts: Long = System.currentTimeMillis() / 1000L
)

@Serializable
data class TrackStatusDto(
    val id: Long,
    val title: String,
    val folder: String,
    val posMs: Long,
    val durMs: Long
)

@Serializable
data class AbLoopDto(
    val active: Boolean,
    val aMs: Long,
    val bMs: Long
)

@Serializable
data class VolumeDto(
    val current: Int,
    val outputType: String,
    val deviceName: String,
    val loudnessNorm: Boolean
)

@Serializable
data class NextTriggerDto(
    val scheduleId: Long,
    val scheduleName: String,
    val label: String,
    val epochSec: Long,
    val cachedReady: String
)

@Serializable
data class DownloadStatusDto(
    val active: Boolean = false,
    val fileName: String = "",
    val percent: Int = 0,
    val pendingCount: Int = 0,
    val failedCount: Int = 0
)

/** 网盘授权失效精简告警（正常时列表为空，不增大常规遥测载荷） */
@Serializable
data class CloudAuthAlertDto(
    val provider: String,
    val label: String,
    val reason: String = ""
)

@Serializable
data class HealthTelemetryDto(
    val batteryPct: Int,
    val charging: Boolean,
    val batteryTempC: Double,
    val freeStorageGb: Double,
    val totalStorageGb: Double = 0.0,
    val openListAlive: Boolean,
    val localWebEnabled: Boolean,
    val localWebUrl: String = "",
    /** 局域网直连地址（已连接 Wi-Fi 且局域网服务开启时上报，否则为空字符串） */
    val lanUrl: String = "",
    /**
     * 当前生效的公网控制页地址（手动填写 > 内置默认公网地址；两者皆空时为空字符串）。
     * 局域网直连页据此同步「切回外出」的目标地址，保证居家模式下随时能一键切回公网。
     */
    val remoteUrl: String = "",
    /** 播放端公网出口 IP（由 /cdn-cgi/trace 异步解析并缓存，获取失败为空字符串） */
    val publicIp: String = "",
    /** 已失效的网盘授权告警列表（正常时为空列表） */
    val expiredCloudProviders: List<CloudAuthAlertDto> = emptyList()
)

@Serializable
data class SettingsSummaryDto(
    val headsetMaxVol: Int,
    val speakerDefaultVol: Int = 50,
    val scheduleHeadsetVol: Int = 45,
    val softStopMaxOvertimeMin: Int,
    val loudnessNorm: Boolean,
    val btSpeakerKeepAlive: Boolean,
    val rootDirPath: String,
    val cacheLimitMb: Int = 5120,
    val cacheUsedMb: Int = 0,
    val dailyTargetMinutes: Int = 60,
    /** 全局每日目标（不随账本角色筛选变化，始终等于 App 本地全局目标） */
    val globalDailyTargetMinutes: Int = dailyTargetMinutes
)

/**
 * status 高频快照（约 1KB）
 */
@Serializable
data class StatusSnapshot(
    val ts: Long,
    val playing: Boolean,
    val track: TrackStatusDto? = null,
    val speed: Float = 1.0f,
    val abLoop: AbLoopDto = AbLoopDto(false, 0L, 0L),
    val volume: VolumeDto,
    val globalPausedUntil: Long = 0L,
    val activeScheduleName: String? = null,
    val queueIndex: Int = 0,
    val queueTotal: Int = 0,
    /** 播放队列（网页播放列表用） */
    val queue: List<QueueItemDto> = emptyList(),
    /** 定时停止：倒计时截止的毫秒时间戳（0 表示未设置） */
    val sleepTimerEndAtMs: Long = 0L,
    /** 定时停止：播完当前这首后停止 */
    val sleepTimerStopAfterTrack: Boolean = false,
    val softStopPendingFinish: Boolean = false,
    val lastAlert: String? = null,
    val nextTrigger: NextTriggerDto? = null,
    val download: DownloadStatusDto = DownloadStatusDto(),
    val health: HealthTelemetryDto,
    val settings: SettingsSummaryDto,
    /** 自定义模式展示名（默认“自定义”，最多 8 字） */
    val customModeName: String = "自定义",
    /** 多孩角色配置列表（默认空；>=2 个角色时启用多角色 UI 与分角色统计） */
    val roles: List<ChildRole> = emptyList(),
    /** 今日各角色已听分钟数（按角色 ID 独立累加，例 {"r_1":45,"r_2":30}） */
    val todayRoleMinutes: Map<String, Int> = emptyMap(),
    /** 今日设备实际播放总秒数（每条记录只计 1 次，多角色共听不翻倍） */
    val todayTotalSeconds: Int = 0,
    /** 今日未归入任何有效角色的播放秒数（未绑定角色的步骤产生） */
    val todayUnassignedSeconds: Int = 0,
    /** 播放端所处网络环境：HOME_WIFI / OUTSIDE_WIFI / CELLULAR / WIFI_UNSET / OFFLINE */
    val deviceEnv: String = "OFFLINE",
    /** 网络环境中文标签：居家Wi-Fi / 外部Wi-Fi / 移动网络 / Wi-Fi(未设家) / 未联网 */
    val deviceNetworkLabel: String = "未联网",
    /** 当前连接 Wi-Fi 的 SSID（清洗后，未连接或系统未授权时为空字符串） */
    val currentWifiSsid: String = "",
    /** 当前连接 Wi-Fi 的网段前缀（如 192.168.124.x，未连接时为空字符串） */
    val currentSubnet: String = "",
    /** 是否已配置居家网络指纹（四个字段任一有效非空即为 true） */
    val isHomeNetworkConfigured: Boolean = false,
    /** 当前声音输出通道：BLUETOOTH_SPEAKER / BLUETOOTH_HEADPHONES / WIRED_HEADSET / PHONE_SPEAKER */
    val audioOutputType: String = "PHONE_SPEAKER",
    /** 当前声音输出通道中文标签：蓝牙音箱 / 蓝牙耳机 / 有线耳机 / 手机外放 */
    val audioOutputLabel: String = "手机外放",
    /** 当前蓝牙音频输出设备名称（非蓝牙输出时为空字符串） */
    val audioOutputDeviceName: String = "",
    /** 临时暂停到期恢复的毫秒时间戳（null 表示未处于临时暂停） */
    val tempPauseUntilMs: Long? = null,
    /** 临时暂停当前激活的分钟数（未激活为 null） */
    val tempPauseMinutes: Int? = null,
    /** 毫秒级快照生成时间戳（兼容旧端缺省 0） */
    val tsMs: Long = 0L,
    /** 进程内单调递增版本号（配合 bootId 防重启锁死，兼容旧端缺省 0） */
    val rev: Long = 0L,
    /** 排课结构/协议版本号（v2 = 两套课表 REGULAR/HOLIDAY + daysOfWeek） */
    val scheduleSchemaVersion: Int = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
    /** 当前假期模式开关（false = REGULAR 生效，true = HOLIDAY 生效） */
    val isHolidayMode: Boolean = false,
    /** 当前实际生效课表（REGULAR / HOLIDAY） */
    val activeScheduleTable: String = com.xunting.domain.schedule.ScheduleTable.REGULAR.name,
    /** 进程启动标识（App 重启后变化，Web 端据此重置本地旧版本号） */
    val bootId: String = "",
    /** 播放队列哈希（用于心跳瘦身与 Web 端兜底校验） */
    val queueHash: String = "",
    /** true 表示心跳确认队列未变化，queue 置空以节省公网流量；Web 端保留本地队列 */
    val queueUnchanged: Boolean = false
)

/** 播放队列条目（网页播放列表用） */
@Serializable
data class QueueItemDto(
    val trackId: Long = 0L,
    val title: String = "",
    val speed: Float = 1.0f,
    val stepOrder: Int = 1,
    val durationMs: Long = 0L
)

/**
 * 新调度模型快照（四模式：上学日 / 休息日 / 自定义 / 长假期 + 时间槽 + 共享计划），Web 排课页使用
 */
@Serializable
data class ScheduleControlDto(
    val isPaused: Boolean = false,
    val pausedUntilEpochSec: Long? = null,
    val isLongHoliday: Boolean = false,
    val lastFiredTriggerAt: String? = null,
    /** v2 假期模式开关（关闭 = REGULAR 生效，开启 = HOLIDAY 生效） */
    val isHolidayMode: Boolean = isLongHoliday,
    /** v2 当前实际生效课表（REGULAR / HOLIDAY） */
    val activeScheduleTable: String = if (isHolidayMode) {
        com.xunting.domain.schedule.ScheduleTable.HOLIDAY.name
    } else {
        com.xunting.domain.schedule.ScheduleTable.REGULAR.name
    }
)

@Serializable
data class ScheduleStepDto(
    val id: Long = 0,
    val planId: Long = 0,
    val orderIndex: Int = 0,
    /** BY_ROUNDS / BY_PER_TRACK / BY_DURATION */
    val stopType: String = "BY_DURATION",
    val repeatCount: Int = 1,
    val durationLimitMin: Int = 0,
    val maxDurationMin: Int? = null,
    /** null = 跟随目录默认倍速；1.0 = 显式原速 */
    val speed: Float? = null,
    val enabled: Boolean = true,
    val modeParamsJson: String? = null,
    /** 步骤绑定的听众角色 ID 列表（可多选，空表示未指定） */
    val roleIds: List<String> = emptyList()
)

/** UPSERT_ROLE 响应：{ role, roles, globalDailyTargetMinutes } */
@Serializable
data class RoleUpsertResponseDto(
    val role: ChildRole,
    val roles: List<ChildRole> = emptyList(),
    val globalDailyTargetMinutes: Int = XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES
)

/** DELETE_ROLE / SAVE_ROLES 响应：{ roles } */
@Serializable
data class RolesResponseDto(
    val roles: List<ChildRole> = emptyList()
)

/** UPDATE_PLAY_LOG_ROLES 响应：{ logId, roleIds } */
@Serializable
data class UpdatePlayLogRolesResponseDto(
    val logId: Long,
    val roleIds: List<String> = emptyList()
)

@Serializable
data class ScheduleSlotDto(
    val id: Long = 0,
    val mode: String,
    val startTime: String,
    val label: String = "",
    val enabled: Boolean = true,
    val speakerVolOverride: Int? = null,
    val headsetVolOverride: Int? = null,
    /** ISO 生效星期集合（1=周一 ... 7=周日） */
    val daysOfWeek: List<Int> = com.xunting.domain.schedule.ScheduleDaysOfWeek.ALL_DAYS,
    val steps: List<ScheduleStepDto> = emptyList()
)

@Serializable
data class ListeningPlanDto(
    val id: Long = 0,
    val name: String = "",
    val sourceUri: String = "",
    /** 显式来源：LOCAL / NETDISK */
    val source: String = "LOCAL",
    /** FOLDER / TRACK_RANGE / SPECIFIC_TRACKS */
    val targetType: String = "FOLDER",
    val rangeStart: Int? = null,
    val rangeEnd: Int? = null,
    val trackIds: List<Long> = emptyList(),
    /** 目录内可播曲目总数（按序号选择时的上限） */
    val totalTrackCount: Int = 0,
    val playMode: String = "ALL",
    val windowSize: Int = 3,
    val stepSize: Int = 1,
    val windowAdvance: String = "DAILY",
    val advanceEveryNDays: Int = 1,
    val windowPlayedDays: Int = 0,
    val continueDaily: Boolean = false,
    val oldTrackRepeat: Int = 1,
    val newTrackRepeat: Int = 1,
    val cursorIndex: Int = 0,
    val positionMs: Long = 0L,
    val ebbinghausDayIndex: Int = 0,
    val lastPlayedDate: String? = null,
    val trackCount: Int = 0,
    val modeParamsJson: String? = null,
    /** 滑窗「遍数（BY_ROUNDS）」目标遍数（默认 1，范围 1..99） */
    val targetRounds: Int = 1,
    /** 滑窗「遍数（BY_ROUNDS）」当前已进行遍数下标（0 起，展示为 currentRound + 1） */
    val currentRound: Int = 0,
    /** 滑窗「遍数（BY_ROUNDS）」当前窗口内曲目下标（0 起） */
    val trackIndexInWindow: Int = 0,
    /** 滑窗运行态归属的窗口游标；与 cursorIndex 不一致时窗内下标不得展示（旧窗口残留），null = 无运行态 */
    val windowCursorIndex: Int? = null,
    /** 计划级续播衔接回退秒数（3..600，默认 3） */
    val resumeRewindSec: Int = 3,
    /** 顺序播放到尾是否折返循环（默认 true，旧 Web 自动忽略） */
    val loopAtEnd: Boolean = true,
    /** 顺序播放是否启用断点续播（方案 B 下等价于 playMode == SEQ_RESUME） */
    val resumeEnabled: Boolean = false,
    /** 艾宾浩斯 strategy_states.lastAdvanceDate（用于 Web 与 App 跨日预览完全同源） */
    val ebbinghausLastAdvanceDate: String? = null
)

@Serializable
data class PlanTrackDto(
    val id: Long = 0,
    /** 目录内序号（1 起） */
    val index: Int = 0,
    val title: String = "",
    val durationMs: Long = 0L
)

@Serializable
data class PlanFolderDto(
    val id: Long = 0,
    val parentId: Long? = null,
    val name: String = "",
    val path: String = "",
    val source: String = "LOCAL",
    val isAlbum: Boolean = false,
    /** 本地有音频文件、可用来新建计划 */
    val playable: Boolean = false
)

@Serializable
data class ScheduleStateDto(    val control: ScheduleControlDto = ScheduleControlDto(),
    /** 键为 SCHOOL_DAY / REST_DAY / CUSTOM / LONG_HOLIDAY，值为 7 位星期掩码（bit0=周一..bit6=周日） */
    val weekdays: Map<String, Int> = emptyMap(),
    val slots: List<ScheduleSlotDto> = emptyList(),
    val plans: List<ListeningPlanDto> = emptyList(),
    /** 全部目录（含中间层级），供新建计划时从根目录逐级点选 */
    val folders: List<PlanFolderDto> = emptyList(),
    val activeModeToday: String? = null,
    val nextAlarmAt: String? = null,
    /** 自定义模式展示名（默认“自定义”，最多 8 字） */
    val customModeName: String = "自定义",
    /** 当前假期模式开关（与 control.isHolidayMode 同源） */
    val isHolidayMode: Boolean = control.isHolidayMode,
    /** 当前实际生效课表（REGULAR / HOLIDAY） */
    val activeScheduleTable: String = control.activeScheduleTable,
    /** 毫秒级快照生成时间戳（兼容旧端缺省 0） */
    val tsMs: Long = 0L,
    /** 进程内单调递增版本号（配合 bootId 防重启锁死，兼容旧端缺省 0） */
    val rev: Long = 0L,
    /** 排课结构/协议版本号（v2 = 两套课表 REGULAR/HOLIDAY + daysOfWeek） */
    val scheduleSchemaVersion: Int = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
    /** 进程启动标识（App 重启后变化，Web 端据此重置本地旧版本号） */
    val bootId: String = ""
)

/**
 * 网页端发出的统一指令信封
 */
@Serializable
data class RemoteCommandRequest(
    val reqId: String = "",
    val pin: String = "",
    val action: String,
    val payload: JsonObject? = null,
    /** 排课写命令版本声明（v2 起必带 >= 2，防旧版缓存客户端脏写；非排课命令不受影响） */
    val scheduleSchemaVersion: Int? = null
)

/**
 * 本机端返回的统一响应信封
 */
@Serializable
data class RemoteCommandResponse(
    val reqId: String,
    val ok: Boolean,
    val action: String = "",
    val error: String? = null,
    val data: JsonElement? = null,
    /** 结构化错误码（如 SCHEDULE_SCHEMA_MISMATCH / SCHEDULE_SLOT_CONFLICT） */
    val errorCode: String? = null
)

/**
 * 扫码零登录配对二维码载荷（本机本地生成 -> 家人手机网页扫码写入 localStorage）
 */
@Serializable
data class PairingQrPayload(
    val v: Int = 1,
    val wss: String,
    val u: String,
    val p: String,
    val d: String,
    val pin: String
)

/**
 * 容错解析秒级时间戳（Long 取值）：
 * - 精确整数（含字符串形式，如 "9223372036854775807"）按 Long 解析；
 * - 网页端 JS Number 无法精确表示 Long.MAX_VALUE，会被舍入成 2^63 再序列化，
 *   数值溢出时夹紧为 Long.MAX_VALUE，避免「无限期暂停」因解析失败退化成 0（即不暂停）；
 * - 其余按 Double 解析后取整，非法内容返回 null。
 */
internal fun JsonObject.epochSecOrNull(key: String): Long? {
    val primitive = this[key]?.jsonPrimitive ?: return null
    primitive.longOrNull?.let { return it }
    val asDouble = primitive.doubleOrNull?.takeIf { it.isFinite() } ?: return null
    return when {
        asDouble >= Long.MAX_VALUE.toDouble() -> Long.MAX_VALUE
        asDouble <= Long.MIN_VALUE.toDouble() -> Long.MIN_VALUE
        else -> asDouble.toLong()
    }
}

/** 解析四模式枚举名（去首尾空白、大小写不敏感）；未知模式抛出明确错误 */
fun parseScheduleModeName(raw: String?): ScheduleMode {
    val clean = raw?.trim().orEmpty()
    require(clean.isNotEmpty()) { "缺少模式" }
    return runCatching { ScheduleMode.valueOf(clean.uppercase()) }
        .getOrElse { throw IllegalArgumentException("未知模式：$raw") }
}

/**
 * 解析 COPY_MODE 入参（MQTT 与局域网 /api/cmd 共用同一套精确字段）：
 * - 主字段：sourceMode / targetMode；兼容别名 from / to
 * - 4 模式（SCHOOL_DAY / REST_DAY / CUSTOM / LONG_HOLIDAY）全部放行
 * - 源模式与目标模式相同明确报错，不进入数据库事务
 */
fun resolveCopyModePayload(payload: JsonObject?): Pair<ScheduleMode, ScheduleMode> {
    val sourceRaw = payload?.stringArg("sourceMode") ?: payload?.stringArg("from")
    val targetRaw = payload?.stringArg("targetMode") ?: payload?.stringArg("to")
    val source = parseScheduleModeName(requireNotNull(sourceRaw) { "缺少 sourceMode" })
    val target = parseScheduleModeName(requireNotNull(targetRaw) { "缺少 targetMode" })
    require(source != target) { "源模式与目标模式不能相同" }
    return source to target
}

/**
 * 扩展 COPY_MODE 入参：
 * - 旧参数（仅 sourceMode/targetMode 或 from/to）缺省为 slotIds=null + OVERWRITE + SKIP，完全向后兼容；
 * - slotIds 可选，仅接受整数数组（JSON null 视为未提供）；
 * - strategy 缺省 OVERWRITE，仅接受 OVERWRITE/MERGE；
 * - conflictPolicy 缺省 SKIP，仅接受 SKIP/REPLACE/APPEND_STEPS。
 */
fun resolveCopyModeRequest(payload: JsonObject?): CopySlotsRequest {
    val (source, target) = resolveCopyModePayload(payload)
    return CopySlotsRequest(
        sourceMode = source,
        targetMode = target,
        slotIds = payload.parseOptionalSlotIds(),
        strategy = payload.parseCopyStrategy(),
        conflictPolicy = payload.parseConflictPolicy()
    )
}

data class BatchDeleteSlotsPayload(
    val mode: ScheduleMode,
    val slotIds: List<Long>
)

/** 解析 BATCH_DELETE_SLOTS：mode 必填；slotIds 必须为非空整数数组 */
fun resolveBatchDeleteSlotsPayload(payload: JsonObject?): BatchDeleteSlotsPayload {
    val modeRaw = payload?.stringArg("mode") ?: throw IllegalArgumentException("缺少 mode")
    val mode = parseScheduleModeName(modeRaw)
    val raw = payload?.get("slotIds") ?: throw IllegalArgumentException("缺少 slotIds")
    if (raw is JsonNull) throw IllegalArgumentException("缺少 slotIds")
    val array = raw as? JsonArray ?: throw IllegalArgumentException("slotIds 必须为非空整数数组")
    if (array.isEmpty()) throw IllegalArgumentException("slotIds 必须为非空整数数组")
    val ids = array.map { parseSlotIdElement(it, "slotIds 必须为非空整数数组") }
    return BatchDeleteSlotsPayload(mode = mode, slotIds = ids)
}

/** 解析 CLEAR_MODE：mode 必填 */
fun resolveClearModePayload(payload: JsonObject?): ScheduleMode {
    val modeRaw = payload?.stringArg("mode") ?: throw IllegalArgumentException("缺少 mode")
    return parseScheduleModeName(modeRaw)
}

/**
 * COPY_MODE 统一响应载荷：
 * - 保留旧版 slotIds 逗号分隔字符串，旧前端可继续读取；
 * - 追加 copiedSlots/skippedSlots/replacedSlots/appendedSlots/copiedSteps 结构化统计。
 */
fun buildCopyModeResultJson(result: CopyResult, request: CopySlotsRequest? = null): JsonObject =
    buildJsonObject {
        put("slotIds", result.targetSlotIds.joinToString(","))
        put("copiedSlots", result.copiedSlots)
        put("skippedSlots", result.skippedSlots)
        put("replacedSlots", result.replacedSlots)
        put("appendedSlots", result.appendedSlots)
        put("copiedSteps", result.copiedSteps)
        if (request != null) {
            put("strategy", request.strategy.name)
            put("conflictPolicy", request.conflictPolicy.name)
        }
    }

private fun JsonObject?.parseOptionalSlotIds(): List<Long>? {
    if (this == null || !containsKey("slotIds")) return null
    val raw = get("slotIds")
    if (raw == null || raw is JsonNull) return null
    val array = raw as? JsonArray ?: throw IllegalArgumentException("slotIds 必须为整数数组")
    return array.map { parseSlotIdElement(it, "slotIds 必须为整数数组") }
}

private fun parseSlotIdElement(element: JsonElement, errorMessage: String): Long {
    if (element is JsonNull) throw IllegalArgumentException(errorMessage)
    val primitive = element as? JsonPrimitive ?: throw IllegalArgumentException(errorMessage)
    if (primitive.isString) throw IllegalArgumentException(errorMessage)
    return primitive.longOrNull ?: throw IllegalArgumentException(errorMessage)
}

private fun JsonObject?.parseCopyStrategy(): CopyStrategy {
    val raw = this?.get("strategy") ?: return CopyStrategy.OVERWRITE
    if (raw is JsonNull) return CopyStrategy.OVERWRITE
    val primitive = raw as? JsonPrimitive
    if (primitive == null || !primitive.isString) throw IllegalArgumentException("strategy 必须为字符串")
    val name = primitive.content.trim().uppercase()
    return CopyStrategy.entries.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("未知复制策略：${primitive.content}")
}

private fun JsonObject?.parseConflictPolicy(): ConflictPolicy {
    val raw = this?.get("conflictPolicy") ?: return ConflictPolicy.SKIP
    if (raw is JsonNull) return ConflictPolicy.SKIP
    val primitive = raw as? JsonPrimitive
    if (primitive == null || !primitive.isString) throw IllegalArgumentException("conflictPolicy 必须为字符串")
    val name = primitive.content.trim().uppercase()
    return ConflictPolicy.entries.firstOrNull { it.name == name }
        ?: throw IllegalArgumentException("未知冲突策略：${primitive.content}")
}

private fun JsonObject.stringArg(key: String): String? =
    (get(key) as? JsonPrimitive)?.contentOrNull?.trim()?.takeIf { it.isNotEmpty() }

/**
 * 方案 B：顺序播放与断点续播的 playMode 写回映射（纯函数，便于单测防旧版 Web 误覆盖）：
 * - explicitResumeEnabled == null（未携带该字段，如旧版 Web 保存）：完整保留 rawPlayMode；
 * - explicitResumeEnabled != null 且 rawPlayMode 为 ALL / SEQ_RESUME：开启映射为 SEQ_RESUME，关闭映射为 ALL；
 * - 其余模式（SLIDING_WINDOW / SHUFFLE / EBBINGHAUS）：保持原样不被改写。
 */
fun resolvePlanPlayModeWithResume(rawPlayMode: String, explicitResumeEnabled: Boolean?): String {
    if (explicitResumeEnabled == null) return rawPlayMode
    return if (rawPlayMode == com.xunting.data.db.PlaybackMode.ALL ||
        rawPlayMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME
    ) {
        if (explicitResumeEnabled) com.xunting.data.db.PlaybackMode.SEQ_RESUME
        else com.xunting.data.db.PlaybackMode.ALL
    } else {
        rawPlayMode
    }
}
