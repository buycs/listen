package com.xunting.domain.scheduler

import android.content.Context
import android.util.Log
import com.xunting.BuildConfig
import com.xunting.diagnostics.DiagnosticsSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

/**
 * 定时唤醒全链路 5 段标准打点阶段：
 * 1. ALARM_SCHEDULED  —— 注册目标时间
 * 2. RECEIVER_FIRED   —— AlarmReceiver / PlaybackControlReceiver 实际被系统唤醒的时间
 * 3. SERVICE_STARTED  —— XuntingPlaybackService 收到指令的时间
 * 4. PLAYER_PREPARED  —— ExoPlayer 队列加载就绪（STATE_READY）的时间
 * 5. AUDIO_PLAYING    —— ExoPlayer 实际开始出声（onIsPlayingChanged(true)）的时间
 */
enum class WakeupStage {
    ALARM_SCHEDULED,
    RECEIVER_FIRED,
    SERVICE_STARTED,
    PLAYER_PREPARED,
    AUDIO_PLAYING
}

/** 单条唤醒打点记录（精确到毫秒） */
data class WakeupTraceRecord(
    val traceId: String,
    val stage: WakeupStage,
    val timestampMs: Long,
    val targetAtMs: Long = 0L,
    val detail: String = ""
)

/** 基于 5 个时间点自动归因延迟环节 */
enum class WakeupDiagnosis {
    ON_TIME,
    ALARM_DELAYED_BY_OS,
    SERVICE_OR_PLAYER_STALLED,
    INCOMPLETE
}

/**
 * 唤醒链路 5 段持久化诊断日志器：
 * - 仅写入应用私有目录 `filesDir/diagnostics/wakeup_trace.log`（零权限依赖，必写成功），
 *   不再向共享外置存储写入未脱敏镜像；
 * - 落盘前统一经 [DiagnosticsSanitizer.sanitizeLogLine] 脱敏，绝不记录真实曲名与敏感信息；
 * - 滚动保留最近 400 行，避免磁盘膨胀。
 */
object WakeupDiagnosticsLogger {
    private const val TAG = "WakeupDiagnostics"
    private const val DIAGNOSTICS_DIR = "diagnostics"
    private const val LOG_FILE_NAME = "wakeup_trace.log"
    private const val MAX_LINES = 400
    const val ALARM_DELAY_THRESHOLD_MS = 15_000L
    const val SERVICE_STALL_THRESHOLD_MS = 10_000L

    private val timeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm:ss.SSS")
    private val writeLock = Any()

    @OptIn(ExperimentalCoroutinesApi::class)
    private val ioScope = CoroutineScope(SupervisorJob() + Dispatchers.IO.limitedParallelism(1))

    fun buildSlotTraceId(slotId: Long, targetAtMs: Long): String = "slot-$slotId-$targetAtMs"

    fun buildTempPauseTraceId(token: Long, targetAtMs: Long): String = "temp-$token-$targetAtMs"

    fun formatLine(record: WakeupTraceRecord, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val tsText = timeFormatter.format(Instant.ofEpochMilli(record.timestampMs).atZone(zoneId))
        val targetPart = if (record.targetAtMs > 0L) {
            val targetText = timeFormatter.format(Instant.ofEpochMilli(record.targetAtMs).atZone(zoneId))
            val driftMs = record.timestampMs - record.targetAtMs
            " target=$targetText(${record.targetAtMs}) driftMs=$driftMs"
        } else {
            ""
        }
        val detailPart = if (record.detail.isNotBlank()) " ${record.detail}" else ""
        return "$tsText | epochMs=${record.timestampMs} | trace=${record.traceId} | ${record.stage.name}$targetPart$detailPart"
    }

    /**
     * 生成落盘/输出使用的脱敏日志行：
     * - 先对 detail 脱敏，再对整行兜底脱敏；
     * - 保留完整时间戳、traceId、阶段名、target、driftMs、mode 与错误码。
     */
    internal fun formatSafeLine(record: WakeupTraceRecord, zoneId: ZoneId = ZoneId.systemDefault()): String {
        val safeDetail = DiagnosticsSanitizer.sanitizeLogLine(record.detail)
        val safeRecord = record.copy(detail = safeDetail)
        return DiagnosticsSanitizer.sanitizeLogLine(formatLine(safeRecord, zoneId))
    }

    /**
     * 对照同一场次的 5 个时间点进行 1 秒归因：
     * - RECEIVER_FIRED 明显晚于 targetAtMs（>15s）：系统未准点发广播（ALARM_DELAYED_BY_OS）
     * - RECEIVER_FIRED 准点，但 SERVICE_STARTED / PLAYER_PREPARED / AUDIO_PLAYING 明显晚于 RECEIVER_FIRED（>10s）：服务或播放器在黑屏下被挂起（SERVICE_OR_PLAYER_STALLED）
     */
    fun diagnose(records: List<WakeupTraceRecord>): WakeupDiagnosis {
        val byStage = records.associateBy { it.stage }
        val scheduled = byStage[WakeupStage.ALARM_SCHEDULED]
        val fired = byStage[WakeupStage.RECEIVER_FIRED] ?: return WakeupDiagnosis.INCOMPLETE
        val playing = byStage[WakeupStage.AUDIO_PLAYING]
        val targetMs = fired.targetAtMs.takeIf { it > 0L } ?: (scheduled?.targetAtMs ?: 0L)

        if (targetMs > 0L && (fired.timestampMs - targetMs) > ALARM_DELAY_THRESHOLD_MS) {
            return WakeupDiagnosis.ALARM_DELAYED_BY_OS
        }
        val serviceStarted = byStage[WakeupStage.SERVICE_STARTED]
        val prepared = byStage[WakeupStage.PLAYER_PREPARED]
        val latestRuntimeMs = listOfNotNull(serviceStarted?.timestampMs, prepared?.timestampMs, playing?.timestampMs)
            .maxOrNull()
            ?: return WakeupDiagnosis.INCOMPLETE
        if ((latestRuntimeMs - fired.timestampMs) > SERVICE_STALL_THRESHOLD_MS) {
            return WakeupDiagnosis.SERVICE_OR_PLAYER_STALLED
        }
        return if (playing != null) WakeupDiagnosis.ON_TIME else WakeupDiagnosis.INCOMPLETE
    }

    fun record(
        context: Context,
        traceId: String,
        stage: WakeupStage,
        targetAtMs: Long = 0L,
        detail: String = "",
        timestampMs: Long = System.currentTimeMillis()
    ) {
        // 调用线程仅做毫秒级时间戳采集与字符串拼装，严禁在主线程/广播接收器做同步磁盘 I/O
        val rec = WakeupTraceRecord(
            traceId = traceId,
            stage = stage,
            timestampMs = timestampMs,
            targetAtMs = targetAtMs,
            detail = detail
        )
        val line = formatSafeLine(rec)
        if (BuildConfig.DEBUG) {
            Log.i(TAG, line)
        }
        val appContext = context.applicationContext
        ioScope.launch {
            synchronized(writeLock) {
                appendLineToFile(File(File(appContext.filesDir, DIAGNOSTICS_DIR), LOG_FILE_NAME), line)
            }
        }
    }

    /**
     * 安全读取应用私有目录 `filesDir/diagnostics/wakeup_trace.log` 末尾 [maxLines] 行。
     * 文件不存在或读取失败时返回空列表，读取结果再次经过脱敏兜底。
     */
    fun readRecentLines(context: Context, maxLines: Int = 80): List<String> {
        if (maxLines <= 0) return emptyList()
        val file = File(File(context.applicationContext.filesDir, DIAGNOSTICS_DIR), LOG_FILE_NAME)
        return readRecentLinesFromFile(file, maxLines)
    }

    internal fun readRecentLinesFromFile(file: File, maxLines: Int = 80): List<String> {
        if (maxLines <= 0) return emptyList()
        if (!file.exists() || !file.isFile) return emptyList()
        return runCatching {
            file.readLines(Charsets.UTF_8)
                .takeLast(maxLines)
                .map { DiagnosticsSanitizer.sanitizeLogLine(it) }
        }.getOrDefault(emptyList())
    }

    internal fun appendLineToFile(file: File, line: String, maxLines: Int = MAX_LINES) {
        runCatching {
            file.parentFile?.let { if (!it.exists()) it.mkdirs() }
            val lines = if (file.exists() && file.length() > 0L) {
                file.readLines(Charsets.UTF_8).toMutableList()
            } else {
                mutableListOf()
            }
            lines.add(line)
            val trimmed = if (lines.size > maxLines) lines.takeLast(maxLines) else lines
            file.writeText(trimmed.joinToString("\n") + "\n", Charsets.UTF_8)
        }.onFailure {
            Log.w(TAG, "写入唤醒诊断日志失败: ${DiagnosticsSanitizer.maskFilePaths(it.message.orEmpty())}")
        }
    }
}
