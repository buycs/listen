package com.xunting.media

import androidx.room.withTransaction
import com.xunting.data.db.PlayLogEntity
import com.xunting.data.db.XuntingDatabase
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.time.Instant
import java.time.ZoneId

/**
 * 单次收听账本绑定状态（持久化进 PlaybackSessionSnapshot，用于强杀重启后续写同一条 play_logs）
 */
data class PlayLogSessionState(
    val activePlayLogId: Long? = null,
    val trackId: Long? = null,
    val dateStr: String? = null,
    val accumulatedSec: Int = 0,
    val countedCompleted: Boolean = false,
    val roleIdsJson: String = "[]"
)

/**
 * 账本存储抽象：便于纯 JVM 单测替换为内存实现
 */
interface PlayLogLedgerStore {
    suspend fun insertPlayLog(log: PlayLogEntity): Long
    suspend fun getPlayLog(id: Long): PlayLogEntity?
    suspend fun incrementDuration(id: Long, deltaSec: Int, endedAtMs: Long)
    suspend fun findLatestUnfinishedInDay(trackId: Long, dayStartMs: Long, dayEndMs: Long): PlayLogEntity?
    suspend fun markCompletedOnce(logId: Long, trackId: Long, folderId: Long, endedAtMs: Long): Boolean
    /** 账本单条记录改标角色标签（非所有存储实现都必须支持） */
    suspend fun updateRoleIds(logId: Long, roleIdsJson: String) {}
}

/**
 * Room 账本存储实现：完播标记与 play_count 累加放在同一事务中，保证幂等不重计
 */
class RoomPlayLogLedgerStore(
    private val db: XuntingDatabase,
    private val onLedgerChanged: () -> Unit = {}
) : PlayLogLedgerStore {

    override suspend fun insertPlayLog(log: PlayLogEntity): Long {
        val id = db.playLogDao().insert(log)
        onLedgerChanged()
        return id
    }

    override suspend fun getPlayLog(id: Long): PlayLogEntity? =
        db.playLogDao().getById(id)

    override suspend fun incrementDuration(id: Long, deltaSec: Int, endedAtMs: Long) {
        db.playLogDao().incrementDurationAndTouchEndedAt(id, deltaSec, endedAtMs)
        onLedgerChanged()
    }

    override suspend fun findLatestUnfinishedInDay(
        trackId: Long,
        dayStartMs: Long,
        dayEndMs: Long
    ): PlayLogEntity? = db.playLogDao().findLatestUnfinishedInDay(trackId, dayStartMs, dayEndMs)

    override suspend fun markCompletedOnce(
        logId: Long,
        trackId: Long,
        folderId: Long,
        endedAtMs: Long
    ): Boolean {
        val changed = db.withTransaction {
            val row = db.playLogDao().getById(logId) ?: return@withTransaction false
            if (row.completed == 1) return@withTransaction false
            db.playLogDao().markCompleted(logId, endedAtMs)
            db.trackDao().incrementPlayCount(row.trackId)
            db.folderDao().incrementPlayCount(folderId)
            true
        }
        if (changed) onLedgerChanged()
        return changed
    }

    override suspend fun updateRoleIds(logId: Long, roleIdsJson: String) {
        val normalized = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(roleIdsJson)
        if (db.playLogDao().updateRoleIds(logId, normalized) > 0) onLedgerChanged()
    }
}

/**
 * 账本「按单次收听过程合并更新」协调器：
 * - 曲目有效播放 >= 5 秒后插入一条 play_logs，并把 id 绑定到单次收听；
 * - 暂停/失焦/蓝牙断开/缓冲/崩溃重启续播时，只要同曲目、同本地自然日、上一遍未完结且非从 00:00 重开，
 *   一律 UPDATE 累加时长与 endedAt，绝不 INSERT 碎条；
 * - 播放中每累计 30 秒未落盘有效时长立即增量 UPDATE，并重置未落盘计数器防重复累加；
 * - 跨零点自动把昨天的部分结算到昨天记录，零点后另起今天的新记录；
 * - 完播按 STATE_ENDED / 进度 >= 90% / 合并后累计有效时长判定，completed 与 play_count 仅计一次。
 */
class PlayLogSessionRecorder(
    private val store: PlayLogLedgerStore,
    private val zone: ZoneId = ZoneId.systemDefault(),
    private val clock: () -> Long = { System.currentTimeMillis() },
    private val onStateChanged: () -> Unit = {}
) {

    companion object {
        /** 入账最小有效播放阈值（秒） */
        const val MIN_EFFECTIVE_PLAY_SEC = 5
        /** 播放中周期增量落盘间隔（秒） */
        const val PERIODIC_FLUSH_SEC = 30
        const val PERIODIC_FLUSH_MS = PERIODIC_FLUSH_SEC * 1_000L
        /** 无 activePlayLogId 时断点续播兜底认领的起播位置阈值 */
        const val FALLBACK_RESUME_POSITION_MS = 15_000L
        /** 起播位置不超过该阈值视为从 00:00 开新一遍 */
        const val NEW_PASS_START_POSITION_MS = 1_000L
        /** 完播进度阈值 */
        const val COMPLETION_PROGRESS_RATIO = 0.9
    }

    private data class ActivePass(
        var trackId: Long,
        var folderId: Long,
        var rootFolderName: String,
        var scheduleId: Long?,
        var speed: Float,
        var dateStr: String,
        var dayStartMs: Long,
        var dayEndMs: Long,
        var playedAtMs: Long,
        var durationMs: Long,
        var logId: Long? = null,
        var persistedSec: Int = 0,
        var pendingMs: Long = 0L,
        var countedCompleted: Boolean = false,
        var completed: Boolean = false,
        var lastPositionMs: Long = 0L,
        var lastDurationMs: Long = 0L,
        var roleIdsJson: String = "[]"
    )

    private data class DayBounds(
        val dateStr: String,
        val startMs: Long,
        val endMs: Long
    )

    private val mutex = Mutex()
    private var pass: ActivePass? = null

    /** 实时对外暴露的账本绑定状态（供播放现场快照读取） */
    @Volatile
    var state: PlayLogSessionState = PlayLogSessionState()
        private set

    /** 当前这一遍是否已建立有效账本记录（或累计达到 5 秒门槛） */
    fun hasEffectiveLog(): Boolean {
        val snapshot = state
        return snapshot.activePlayLogId != null || snapshot.accumulatedSec >= MIN_EFFECTIVE_PLAY_SEC
    }

    /**
     * 曲目开始播放 / 从断点恢复 / 流重连重载时调用：
     * 根据同曲目、同自然日、未完结、非 00:00 重开等条件决定续写同一条还是开启新一遍。
     */
    suspend fun onTrackStarted(
        trackId: Long,
        folderId: Long,
        rootFolderName: String,
        scheduleId: Long?,
        speed: Float,
        startPositionMs: Long,
        durationMs: Long,
        nowMs: Long = clock(),
        restoredState: PlayLogSessionState? = null,
        roleIdsJson: String = "[]"
    ) = mutex.withLock {
        val safeSpeed = speed.coerceIn(0.5f, 2.0f)
        val safeStartPos = startPositionMs.coerceAtLeast(0L)
        val fromBeginning = safeStartPos <= NEW_PASS_START_POSITION_MS
        val today = dayBounds(nowMs)
        val requestedRoleIdsJson =
            com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(roleIdsJson)

        // 1. 内存中已绑定当前一遍：同曲同自然日且非从头开始且未完结 -> 直接续写
        val current = pass
        if (current != null) {
            if (current.trackId == trackId && current.dateStr == today.dateStr &&
                !fromBeginning && !current.completed
            ) {
                val row = current.logId?.let { store.getPlayLog(it) }
                val canContinue = if (current.logId == null) {
                    true
                } else {
                    row != null && row.completed == 0 && row.trackId == trackId &&
                        row.playedAt in today.startMs until today.endMs
                }
                if (canContinue) {
                    current.folderId = folderId
                    current.rootFolderName = rootFolderName
                    current.scheduleId = scheduleId
                    current.speed = safeSpeed
                    if (durationMs > 0L) current.durationMs = durationMs
                    current.lastPositionMs = safeStartPos
                    publishState()
                    return@withLock
                }
                // 记录已完结或丢失，不再续写
                pass = null
            } else {
                // 切歌 / 跨自然日 / 从头重听：先结算旧一遍尾数，再开启新的一遍
                finalizePassWithoutEnding(
                    current,
                    nowMs = nowMs,
                    allowCompletion = current.trackId != trackId || fromBeginning
                )
                pass = null
            }
        }

        // 2. 尝试恢复持久化快照中的 activePlayLogId 或执行 >15s 断点兜底认领
        if (!fromBeginning) {
            val restored = restoredState
            val restoredMatchesToday = restored != null &&
                (restored.trackId == null || restored.trackId == trackId) &&
                (restored.dateStr == null || restored.dateStr == today.dateStr)
            var blockFallbackClaim = false

            if (restored != null && restoredMatchesToday && restored.activePlayLogId != null) {
                val row = store.getPlayLog(restored.activePlayLogId)
                if (row != null && row.trackId == trackId && row.completed == 0 &&
                    row.playedAt in today.startMs until today.endMs
                ) {
                    val reconciledSec = reconcileSnapshotDuration(row, restored, nowMs)
                    pass = ActivePass(
                        trackId = trackId,
                        folderId = folderId,
                        rootFolderName = rootFolderName,
                        scheduleId = scheduleId,
                        speed = safeSpeed,
                        dateStr = today.dateStr,
                        dayStartMs = today.startMs,
                        dayEndMs = today.endMs,
                        playedAtMs = row.playedAt,
                        durationMs = durationMs,
                        logId = row.id,
                        persistedSec = reconciledSec,
                        pendingMs = 0L,
                        countedCompleted = false,
                        completed = false,
                        lastPositionMs = safeStartPos,
                        lastDurationMs = durationMs,
                        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(row.roleIdsJson)
                    )
                    publishState()
                    return@withLock
                }
                if (row != null && row.completed == 1) {
                    // 快照绑定的记录已经完结：重听必须新起一条，不能误认领其它未完结记录
                    blockFallbackClaim = true
                }
            }

            if (!blockFallbackClaim && safeStartPos > FALLBACK_RESUME_POSITION_MS) {
                val row = store.findLatestUnfinishedInDay(trackId, today.startMs, today.endMs)
                if (row != null && row.trackId == trackId && row.completed == 0) {
                    val matchedRestored = if (restored != null && restoredMatchesToday &&
                        restored.trackId == trackId && restored.dateStr == today.dateStr
                    ) {
                        restored
                    } else {
                        null
                    }
                    val reconciledSec = reconcileSnapshotDuration(row, matchedRestored, nowMs)
                    pass = ActivePass(
                        trackId = trackId,
                        folderId = folderId,
                        rootFolderName = rootFolderName,
                        scheduleId = scheduleId,
                        speed = safeSpeed,
                        dateStr = today.dateStr,
                        dayStartMs = today.startMs,
                        dayEndMs = today.endMs,
                        playedAtMs = row.playedAt,
                        durationMs = durationMs,
                        logId = row.id,
                        persistedSec = reconciledSec,
                        pendingMs = 0L,
                        countedCompleted = false,
                        completed = false,
                        lastPositionMs = safeStartPos,
                        lastDurationMs = durationMs,
                        roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(row.roleIdsJson)
                    )
                    publishState()
                    return@withLock
                }
            }
        }

        // 3. 开启新的一遍：旧快照中未建条的累计秒数可安全带入，避免强杀丢秒
        val restored = restoredState
        val carryPendingMs = if (!fromBeginning && restored != null &&
            restored.trackId == trackId && restored.dateStr == today.dateStr &&
            restored.activePlayLogId == null
        ) {
            restored.accumulatedSec.coerceAtLeast(0) * 1_000L
        } else {
            0L
        }
        val restoredSnapshotRoleIdsJson = if (!fromBeginning && restored != null &&
            restored.activePlayLogId == null && restored.trackId == trackId &&
            restored.dateStr == today.dateStr
        ) {
            com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(restored.roleIdsJson)
        } else {
            "[]"
        }
        val effectiveRoleIdsJson = if (requestedRoleIdsJson != "[]") {
            requestedRoleIdsJson
        } else if (restoredSnapshotRoleIdsJson != "[]") {
            restoredSnapshotRoleIdsJson
        } else {
            "[]"
        }
        val newPass = ActivePass(
            trackId = trackId,
            folderId = folderId,
            rootFolderName = rootFolderName,
            scheduleId = scheduleId,
            speed = safeSpeed,
            dateStr = today.dateStr,
            dayStartMs = today.startMs,
            dayEndMs = today.endMs,
            playedAtMs = nowMs,
            durationMs = durationMs,
            logId = null,
            persistedSec = 0,
            pendingMs = carryPendingMs,
            countedCompleted = false,
            completed = false,
            lastPositionMs = safeStartPos,
            lastDurationMs = durationMs,
            roleIdsJson = effectiveRoleIdsJson
        )
        pass = newPass
        ensureLogCreatedIfNeeded(newPass, nowMs)
        publishState()
    }

    /**
     * 播放中 250ms 轮询增量：累加未落盘有效毫秒，跨零点自动拆分，满 30 秒立即增量 UPDATE。
     */
    suspend fun onPlayingDelta(
        deltaMs: Long,
        nowMs: Long = clock(),
        positionMs: Long,
        durationMs: Long
    ) = mutex.withLock {
        var active = pass ?: return@withLock
        if (durationMs > 0L) {
            active.durationMs = durationMs
            active.lastDurationMs = durationMs
        }
        active.lastPositionMs = positionMs.coerceAtLeast(0L)
        val safeDelta = deltaMs.coerceAtLeast(0L)

        if (safeDelta > 0L) {
            val tickStartMs = nowMs - safeDelta
            if (nowMs >= active.dayEndMs) {
                val boundaryMs = active.dayEndMs
                val beforeMs = (boundaryMs - tickStartMs).coerceIn(0L, safeDelta)
                val afterMs = safeDelta - beforeMs
                if (beforeMs > 0L) active.pendingMs += beforeMs
                // 昨天的部分立即结算在昨天那条记录中，严禁跨零点合并
                flushPendingToStore(active, nowMs = boundaryMs, endedAtMs = boundaryMs)
                val today = dayBounds(nowMs)
                val newPlayedAtMs = maxOf(today.startMs, tickStartMs)
                val nextPass = ActivePass(
                    trackId = active.trackId,
                    folderId = active.folderId,
                    rootFolderName = active.rootFolderName,
                    scheduleId = active.scheduleId,
                    speed = active.speed,
                    dateStr = today.dateStr,
                    dayStartMs = today.startMs,
                    dayEndMs = today.endMs,
                    playedAtMs = newPlayedAtMs,
                    durationMs = active.durationMs,
                    logId = null,
                    persistedSec = 0,
                    pendingMs = afterMs,
                    countedCompleted = false,
                    completed = false,
                    lastPositionMs = active.lastPositionMs,
                    lastDurationMs = active.lastDurationMs,
                    roleIdsJson = active.roleIdsJson
                )
                pass = nextPass
                active = nextPass
                ensureLogCreatedIfNeeded(active, nowMs)
                publishState()
                return@withLock
            }
            active.pendingMs += safeDelta
        }

        val hadLog = active.logId != null
        if (!hadLog) {
            ensureLogCreatedIfNeeded(active, nowMs)
        }
        if (active.logId != null && active.pendingMs >= PERIODIC_FLUSH_MS) {
            flushPendingToStore(active, nowMs = nowMs, endedAtMs = nowMs)
            publishState()
        } else if (active.logId != null && !hadLog) {
            // 刚建立单次记录：立即通知上层刷新持久化快照中的 activePlayLogId
            publishState()
        } else {
            updateState()
        }
    }

    /**
     * 结算尾数并落盘：
     * - clearBinding=false 用于暂停/失焦/蓝牙断开/服务销毁前（保留绑定，续播继续合并）；
     * - clearBinding=true 用于切歌/自然播完（清空 activePlayLogId 与快照绑定）；
     * - ended=true 或切歌时满足进度 >= 90% / 累计时长门槛则标记完播并仅 +1 playCount。
     */
    suspend fun settle(
        ended: Boolean,
        positionMs: Long,
        durationMs: Long,
        nowMs: Long = clock(),
        clearBinding: Boolean
    ) = mutex.withLock {
        val active = pass ?: return@withLock
        if (durationMs > 0L) {
            active.durationMs = durationMs
            active.lastDurationMs = durationMs
        }
        active.lastPositionMs = positionMs.coerceAtLeast(0L)
        flushPendingToStore(active, nowMs = nowMs, endedAtMs = nowMs)

        if (active.logId != null && !active.completed) {
            val effectiveDurationMs = if (active.lastDurationMs > 0L) {
                active.lastDurationMs
            } else {
                active.durationMs
            }
            val shouldComplete = ended ||
                isProgressComplete(active.lastPositionMs, effectiveDurationMs) ||
                isDurationComplete(active.persistedSec, effectiveDurationMs, active.speed)
            if (shouldComplete) {
                completePassOnce(active, nowMs)
            }
        }

        if (clearBinding) {
            pass = null
        }
        publishState()
    }

    /** 仅测试/诊断使用：当前是否绑定 activePlayLogId */
    fun activePlayLogId(): Long? = state.activePlayLogId

    private suspend fun ensureLogCreatedIfNeeded(active: ActivePass, nowMs: Long) {
        if (active.logId != null) return
        val totalMs = active.persistedSec * 1_000L + active.pendingMs
        val totalSec = (totalMs / 1_000L).toInt()
        if (totalSec < MIN_EFFECTIVE_PLAY_SEC) return
        val id = store.insertPlayLog(
            PlayLogEntity(
                trackId = active.trackId,
                rootFolderName = active.rootFolderName,
                scheduleId = active.scheduleId,
                playedAt = active.playedAtMs,
                effectiveDurationSec = totalSec,
                speedUsed = active.speed,
                endedAt = nowMs,
                completed = 0,
                roleIdsJson = active.roleIdsJson
            )
        )
        active.logId = id
        active.persistedSec = totalSec
        active.pendingMs = (totalMs - totalSec * 1_000L).coerceAtLeast(0L)
    }

    private suspend fun flushPendingToStore(active: ActivePass, nowMs: Long, endedAtMs: Long) {
        if (active.logId == null) {
            ensureLogCreatedIfNeeded(active, nowMs)
            // 插入时已写入全部整秒时长与 endedAt
            return
        }
        val deltaSec = (active.pendingMs / 1_000L).toInt()
        if (deltaSec > 0) {
            store.incrementDuration(active.logId!!, deltaSec, endedAtMs)
            active.persistedSec += deltaSec
            active.pendingMs -= deltaSec * 1_000L
        } else if (endedAtMs > 0L) {
            // 不足 1 秒也刷新 endedAt，时长增量 0 不改变账本秒数
            store.incrementDuration(active.logId!!, 0, endedAtMs)
        }
    }

    private suspend fun finalizePassWithoutEnding(
        active: ActivePass,
        nowMs: Long,
        allowCompletion: Boolean
    ) {
        flushPendingToStore(active, nowMs = nowMs, endedAtMs = nowMs)
        if (!allowCompletion || active.logId == null || active.completed) return
        val effectiveDurationMs = if (active.lastDurationMs > 0L) {
            active.lastDurationMs
        } else {
            active.durationMs
        }
        val shouldComplete = isProgressComplete(active.lastPositionMs, effectiveDurationMs) ||
            isDurationComplete(active.persistedSec, effectiveDurationMs, active.speed)
        if (shouldComplete) {
            completePassOnce(active, nowMs)
        }
    }

    private suspend fun reconcileSnapshotDuration(
        row: PlayLogEntity,
        restored: PlayLogSessionState?,
        nowMs: Long
    ): Int {
        val persisted = row.effectiveDurationSec.coerceAtLeast(0)
        val snapshotTotal = restored?.accumulatedSec?.coerceAtLeast(0) ?: 0
        if (snapshotTotal > persisted) {
            val delta = snapshotTotal - persisted
            store.incrementDuration(row.id, delta, nowMs)
            return snapshotTotal
        }
        return persisted
    }

    private suspend fun completePassOnce(active: ActivePass, nowMs: Long) {
        val logId = active.logId ?: return
        if (!active.countedCompleted) {
            // markCompletedOnce 内部事务幂等：若 DB 已完成则返回 false，绝不二次 +1 playCount
            store.markCompletedOnce(logId, active.trackId, active.folderId, nowMs)
            active.countedCompleted = true
        }
        active.completed = true
    }

    private fun isProgressComplete(positionMs: Long, durationMs: Long): Boolean {
        if (durationMs <= 0L) return false
        return positionMs.toDouble() >= durationMs.toDouble() * COMPLETION_PROGRESS_RATIO
    }

    private fun isDurationComplete(accumulatedSec: Int, durationMs: Long, speed: Float): Boolean {
        if (durationMs <= 0L || accumulatedSec <= 0) return false
        val expectedWallSec = (durationMs / 1_000.0) / speed.coerceIn(0.5f, 2.0f)
        val threshold = kotlin.math.ceil(expectedWallSec * COMPLETION_PROGRESS_RATIO).toInt()
        return accumulatedSec >= threshold
    }

    private fun dayBounds(ms: Long): DayBounds {
        val date = Instant.ofEpochMilli(ms).atZone(zone).toLocalDate()
        return DayBounds(
            dateStr = date.toString(),
            startMs = date.atStartOfDay(zone).toInstant().toEpochMilli(),
            endMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        )
    }

    private fun updateState() {
        val active = pass
        state = PlayLogSessionState(
            activePlayLogId = active?.logId,
            trackId = active?.trackId,
            dateStr = active?.dateStr,
            accumulatedSec = active?.let {
                it.persistedSec + (it.pendingMs / 1_000L).toInt()
            } ?: 0,
            countedCompleted = active?.countedCompleted ?: false,
            roleIdsJson = active?.roleIdsJson ?: "[]"
        )
    }

    private fun publishState() {
        updateState()
        onStateChanged()
    }
}
