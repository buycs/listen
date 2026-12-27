package com.xunting.data.db

import android.util.Log
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.diagnostics.DiagnosticsSanitizer
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.io.File
import java.time.LocalDate
import java.time.ZoneId

/**
 * 外置共享自动备份的待恢复摘要（用于重装授权并完成首次扫描后弹窗确认）
 */
data class PendingRestoreSummary(
    val backupFilePath: String,
    val exportedAtMs: Long,
    val planCount: Int,
    val slotCount: Int,
    val progressFolderCount: Int,
    val progressTrackCount: Int,
    val playLogCount: Int,
    val todayMinutes: Int
)

/**
 * 写入与恢复硬守卫（纯算法，便于 JUnit 单测 100% 覆盖防空库反写边界）
 */
object AutoBackupGuard {
    private val fingerprintJson = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** 是否存在有效播放账本或任意进度（断点 / 播放次数 / 计划游标 / 策略态 / 队列快照） */
    fun hasPlayProgressOrLogs(payload: XuntingBackupPayload): Boolean {
        if (payload.playLogs.isNotEmpty()) return true
        if (payload.folders.any { it.lastTrackIndex > 0 || it.lastPositionMs > 0L || it.totalPlayCount > 0 }) return true
        if (payload.tracks.any { it.playCount > 0 }) return true
        if (payload.plans.any { it.cursorIndex > 0 || it.positionMs > 0L || it.windowPlayedDays > 0 || it.ebbinghausDayIndex > 0 }) return true
        if (payload.strategyStates.any {
                it.cursorIndex > 0 ||
                    !it.lastAdvanceDate.isNullOrBlank() ||
                    !it.ebbinghausHistoryJson.isNullOrBlank() ||
                    !it.dailyQueueSnapshotJson.isNullOrBlank()
            }
        ) return true
        if (payload.continueDailySnapshots.isNotEmpty()) return true
        if (!payload.preferences?.playbackQueueSnapshotJson.isNullOrBlank()) return true
        return false
    }

    /** 是否存在值得落盘备份的用户有效数据（含账本、进度、用户创建的计划/时间槽/自定义目录倍速） */
    fun hasMeaningfulUserData(payload: XuntingBackupPayload): Boolean {
        if (hasPlayProgressOrLogs(payload)) return true
        if (payload.plans.isNotEmpty()) return true
        if (payload.slots.isNotEmpty()) return true
        if (payload.steps.isNotEmpty()) return true
        if (payload.folders.any { it.defaultSpeed != null || !it.remotePath.isNullOrBlank() }) return true
        return false
    }

    /**
     * 核心防空库覆写硬门禁：
     * 1. 重装后尚未完成恢复决策（pendingRestoreDecision == true）时，绝对禁止覆写；
     * 2. 当前库无任何有效进度、账本或课表数据时，绝对禁止覆写；
     * 3. 若磁盘上已存在含播放账本或进度的备份，而当前库内 play_logs 为空且所有 play_count / last_position_ms / 计划游标均为 0，
     *    绝对禁止用空进度库把有效进度备份覆盖掉！
     */
    fun canOverwriteBackup(
        pendingRestoreDecision: Boolean,
        currentPayload: XuntingBackupPayload,
        existingDiskPayload: XuntingBackupPayload?
    ): Boolean {
        if (pendingRestoreDecision) return false
        if (!hasMeaningfulUserData(currentPayload)) return false
        if (existingDiskPayload != null &&
            hasPlayProgressOrLogs(existingDiskPayload) &&
            !hasPlayProgressOrLogs(currentPayload)
        ) {
            return false
        }
        return true
    }

    /** 生成忽略 exportedAt 时间戳的内容指纹，避免无实际变更时重复写盘 */
    fun contentFingerprint(payload: XuntingBackupPayload): String {
        return fingerprintJson.encodeToString(payload.copy(exportedAt = 0L))
    }

    /** 从备份载荷中汇总用于弹窗展示的关键信息 */
    fun summarize(
        payload: XuntingBackupPayload,
        backupFilePath: String,
        todayStartEpochMs: Long = LocalDate.now().atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli()
    ): PendingRestoreSummary {
        val todaySec = payload.playLogs
            .filter { it.playedAt >= todayStartEpochMs }
            .sumOf { it.effectiveDurationSec.coerceAtLeast(0) }
        return PendingRestoreSummary(
            backupFilePath = backupFilePath,
            exportedAtMs = payload.exportedAt,
            planCount = payload.plans.size,
            slotCount = payload.slots.size,
            progressFolderCount = payload.folders.count { it.lastTrackIndex > 0 || it.lastPositionMs > 0L || it.totalPlayCount > 0 },
            progressTrackCount = payload.tracks.count { it.playCount > 0 },
            playLogCount = payload.playLogs.size,
            todayMinutes = todaySec / 60
        )
    }
}

/**
 * 卸载不丢的外置共享自动备份与重装恢复管理器：
 * - 严格落盘到真外置共享目录 `/sdcard/Xunting/_backup/auto_backup_latest.json`（随 `rootDirPath` 解析，严禁写入私有目录）；
 * - 写入前强制经过 `AutoBackupGuard` 硬守卫与原子重命名，彻底杜绝空库反写覆盖。
 */
class AutoBackupManager(
    private val backupManager: BackupManager,
    private val prefs: XuntingPreferences,
    private val scope: CoroutineScope,
    private val backupDirProvider: suspend () -> File = {
        val root = runCatching { prefs.getSettings().rootDirPath }.getOrDefault(DEFAULT_ROOT_DIR)
            .ifBlank { DEFAULT_ROOT_DIR }
        File(root, BACKUP_SUBDIR)
    }
) {
    companion object {
        private const val TAG = "AutoBackupManager"
        const val DEFAULT_ROOT_DIR = "/sdcard/Xunting"
        const val BACKUP_SUBDIR = "_backup"
        const val LATEST_FILE_NAME = "auto_backup_latest.json"
        const val PREV_FILE_NAME = "auto_backup_prev.json"
        private const val DEBOUNCE_MS = 2_000L
    }

    private val ioMutex = Mutex()
    private var debounceJob: Job? = null

    @Volatile
    private var lastWrittenFingerprint: String? = null

    @Volatile
    private var pendingRestoreLock: Boolean = true

    suspend fun latestBackupFile(): File = File(backupDirProvider(), LATEST_FILE_NAME)

    /**
     * 仅当存在有效变更时请求节流自动备份（2 秒防抖合并高频写入）。
     * 整个执行过程包在 [AutoBackupSentry.guard] 里：外置存储读写 / 目录创建 / 重命名任一环节异常都只记录脱敏日志并跳过本次备份，
     * 协程本身不会带着未捕获异常结束，避免打崩进程、影响主播放服务与闹钟调度。
     */
    fun requestAutoBackup(reason: String) {
        debounceJob?.cancel()
        debounceJob = scope.launch(Dispatchers.IO) {
            delay(DEBOUNCE_MS)
            when (val outcome = AutoBackupSentry.guard { performAutoBackupInternal(reason = reason, force = false) }) {
                is AutoBackupSentry.Outcome.Done -> Unit
                is AutoBackupSentry.Outcome.Failed ->
                    Log.w(TAG, "自动备份失败已安全跳过($reason)，留待下次重试：${outcome.diagnostic}")
            }
        }
    }

    /** 立即执行一次受守卫保护的备份（供设置页手动“立即备份”或关键落盘使用）；异常收敛为 Result.failure，协程取消照常传播 */
    suspend fun backupNow(reason: String = "manual", force: Boolean = false): Result<File?> =
        withContext(Dispatchers.IO) {
            when (val outcome = AutoBackupSentry.guard { performAutoBackupInternal(reason = reason, force = force) }) {
                is AutoBackupSentry.Outcome.Done -> Result.success(outcome.value)
                is AutoBackupSentry.Outcome.Failed -> {
                    Log.w(TAG, "手动备份失败($reason)：${outcome.diagnostic}")
                    Result.failure(IllegalStateException("外置备份写入失败：${outcome.diagnostic}"))
                }
            }
        }

    /**
     * 在「存储权限已授予 + 首次本地扫描入库完成」之后调用：
     * - 检查 `/sdcard/Xunting/_backup/auto_backup_latest.json` 是否存在有效备份；
     * - 若当前已处于重装待决策态、磁盘备份有效、且当前库无有效进度/账本，返回待恢复摘要供 UI 弹窗确认；
     * - 若磁盘无备份或当前库已有进度，自动解除待恢复锁，恢复正常自动备份。
     */
    suspend fun inspectPendingRestoreAfterScan(): PendingRestoreSummary? = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            val resolved = runCatching { prefs.isAutoBackupRestoreResolved() }.getOrDefault(false)
            if (resolved) {
                pendingRestoreLock = false
                return@withLock null
            }

            val file = runCatching { latestBackupFile() }.getOrNull() ?: return@withLock null
            // 外置存储暂不可读（权限被收回 / 存储未就绪）：保持现状跳过本次检查，不改动待恢复决策
            val fileLength = runCatching { if (file.exists() && file.isFile) file.length() else -1L }
                .getOrElse {
                    Log.w(TAG, "外置备份暂不可读，跳过待恢复检查: ${AutoBackupSentry.describe(it)}")
                    return@withLock null
                }
            if (fileLength <= 2L) {
                pendingRestoreLock = false
                runCatching { prefs.setAutoBackupRestoreResolved(true) }
                return@withLock null
            }

            val diskPayload = readDiskPayload(file)
            if (diskPayload == null || !AutoBackupGuard.hasMeaningfulUserData(diskPayload)) {
                pendingRestoreLock = false
                runCatching { prefs.setAutoBackupRestoreResolved(true) }
                return@withLock null
            }

            val currentPayload = runCatching { backupManager.exportPayload() }.getOrNull()
            if (currentPayload != null && AutoBackupGuard.hasPlayProgressOrLogs(currentPayload)) {
                // 本机已有真实播放进度/账本（非空库重装场景），不再弹窗打扰并解除锁
                pendingRestoreLock = false
                runCatching { prefs.setAutoBackupRestoreResolved(true) }
                return@withLock null
            }

            // 命中「重装空库 + 存在有效外置备份」：保持锁定禁止自动覆写，返回摘要给 UI 弹窗确认
            pendingRestoreLock = true
            AutoBackupGuard.summarize(diskPayload, file.absolutePath)
        }
    }

    /** 检查外置备份文件概要（供设置页随时查看/手动恢复，不受 resolved 标记限制） */
    suspend fun inspectLatestBackupInfo(): PendingRestoreSummary? = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            // 外置存储暂不可读时按「暂无备份」处理，不向调用方抛异常
            val file = runCatching { latestBackupFile() }.getOrNull() ?: return@withLock null
            val readable = runCatching { file.exists() && file.isFile && file.length() > 2L }.getOrDefault(false)
            if (!readable) return@withLock null
            val payload = readDiskPayload(file) ?: return@withLock null
            AutoBackupGuard.summarize(payload, file.absolutePath)
        }
    }

    /** 执行外置自动备份恢复（跨自增 ID 精准回填所有本地+网盘进度、计划、账本与 DataStore 状态） */
    suspend fun restoreLatestBackup(): Result<PendingRestoreSummary> = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            try {
                val file = latestBackupFile()
                require(file.exists() && file.isFile) { "未找到外置备份文件：${file.absolutePath}" }
                val raw = file.readText(Charsets.UTF_8)
                val parsed = backupManager.parseAndValidate(raw, strict = false)
                backupManager.importPayload(parsed)
                pendingRestoreLock = false
                prefs.setAutoBackupRestoreResolved(true)
                val sanitizedCurrent = PortableBackupSanitizer.sanitize(
                    backupManager.exportPayload(),
                    BackupExportProfile.LOCAL_AUTO
                )
                lastWrittenFingerprint = AutoBackupGuard.contentFingerprint(sanitizedCurrent)
                Log.i(TAG, "已从外置共享备份成功恢复进度: ${file.absolutePath}")
                Result.success(AutoBackupGuard.summarize(parsed, file.absolutePath))
            } catch (ce: CancellationException) {
                throw ce
            } catch (t: Throwable) {
                Result.failure(t)
            }
        }
    }

    /** 取消正在防抖等待的自动备份任务，防止手动覆盖恢复期间竞态写盘 */
    fun cancelPendingAutoBackup() {
        debounceJob?.cancel()
    }

    /** 外部手动恢复完成后同步自动备份状态锁与内容指纹，避免被旧数据或待恢复锁误触发 */
    suspend fun onExternalRestoreCompleted() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            debounceJob?.cancel()
            pendingRestoreLock = false
            runCatching { prefs.setAutoBackupRestoreResolved(true) }
            val current = runCatching { backupManager.exportPayload() }.getOrNull()
            if (current != null) {
                val sanitized = PortableBackupSanitizer.sanitize(current, BackupExportProfile.LOCAL_AUTO)
                lastWrittenFingerprint = AutoBackupGuard.contentFingerprint(sanitized)
            }
        }
    }

    /** 用户明确选择「暂不恢复（全新开始）」：解除决策锁，但空库硬守卫仍保护原备份直至产生真实新进度 */
    suspend fun dismissPendingRestore() = withContext(Dispatchers.IO) {
        ioMutex.withLock {
            pendingRestoreLock = false
            runCatching { prefs.setAutoBackupRestoreResolved(true) }
        }
    }

    private suspend fun performAutoBackupInternal(reason: String, force: Boolean): File? {
        return ioMutex.withLock {
            val resolved = runCatching { prefs.isAutoBackupRestoreResolved() }.getOrDefault(false)
            val file = latestBackupFile()
            val existingDiskPayload = if (file.exists() && file.isFile) readDiskPayload(file) else null

            // 如果重装尚未决策且外置存在有效备份，强制锁定绝不覆写
            val pendingDecision = !resolved && existingDiskPayload != null &&
                AutoBackupGuard.hasMeaningfulUserData(existingDiskPayload)
            pendingRestoreLock = pendingDecision

            val currentPayload = backupManager.exportPayload()
            if (!force && !AutoBackupGuard.canOverwriteBackup(pendingDecision, currentPayload, existingDiskPayload)) {
                Log.d(TAG, "跳过自动备份($reason)：命中防空库/待恢复守卫 (pending=$pendingDecision)")
                return@withLock null
            }
            if (force && pendingDecision) {
                Log.w(TAG, "拒绝强制备份($reason)：存在未决策的外置有效备份，请先恢复或忽略")
                return@withLock null
            }

            val sanitizedPayload = PortableBackupSanitizer.sanitize(currentPayload, BackupExportProfile.LOCAL_AUTO)
            val fingerprint = AutoBackupGuard.contentFingerprint(sanitizedPayload)
            if (!force && fingerprint == lastWrittenFingerprint && file.exists()) {
                return@withLock file
            }

            val dir = file.parentFile ?: return@withLock null
            // 先探一次目录可用性，外置存储未就绪时省去一次编码；真正的目录创建与异常收敛在写入器内完成
            if (!runCatching { dir.exists() || dir.mkdirs() }.getOrDefault(false)) {
                Log.w(TAG, "跳过自动备份($reason)：无法创建外置备份目录（可能尚未授予存储权限）: " +
                    DiagnosticsSanitizer.maskFilePaths(dir.absolutePath))
                return@withLock null
            }

            val rawJson = backupManager.encodePayload(currentPayload, BackupExportProfile.LOCAL_AUTO)
            if (rawJson.length < 32) {
                Log.w(TAG, "拒绝写入异常空备份内容")
                return@withLock null
            }

            // 目录创建、清理残留 .tmp、写入、保留上一版、原子重命名全链路的 IO / 安全异常都在写入器内收敛为
            // 「跳过本次备份」，原备份文件不受影响；日志只含脱敏原因，不含本地路径
            when (val result = AtomicBackupFileWriter.write(
                dir = dir,
                fileName = LATEST_FILE_NAME,
                content = rawJson,
                prevFileName = PREV_FILE_NAME,
                log = { message -> Log.w(TAG, "外置备份附带步骤($reason)：$message") }
            )) {
                is BackupWriteResult.Written -> {
                    lastWrittenFingerprint = fingerprint
                    if (!resolved) {
                        runCatching { prefs.setAutoBackupRestoreResolved(true) }
                    }
                    Log.i(TAG, "外置自动备份写入成功($reason): ${DiagnosticsSanitizer.maskFilePaths(file.absolutePath)} (${result.bytes} bytes)")
                    file
                }
                is BackupWriteResult.DirectoryUnavailable -> {
                    // 尚未授予存储权限或外置存储未挂载：安全跳过，留待下次触发重试
                    Log.w(TAG, "跳过自动备份($reason)：外置备份目录不可用 ${result.diagnostic}")
                    null
                }
                is BackupWriteResult.Skipped -> {
                    // EPERM / 临时文件被占用或残留：安全跳过本次备份，不影响主播放服务与闹钟调度，留待下次触发重试
                    val leftover = if (result.tmpLeftover) "，临时文件残留待下次清理" else ""
                    Log.w(TAG, "跳过自动备份($reason)：外置写入失败[${result.stage}] ${result.diagnostic}$leftover")
                    null
                }
            }
        }
    }

    private fun readDiskPayload(file: File): XuntingBackupPayload? {
        return runCatching {
            val raw = file.readText(Charsets.UTF_8)
            backupManager.parseAndValidatePayload(raw)
        }.getOrNull()
    }
}
