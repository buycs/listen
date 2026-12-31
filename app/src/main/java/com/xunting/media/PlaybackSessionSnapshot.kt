package com.xunting.media

import androidx.media3.common.Player
import com.xunting.data.db.WindowAdvance
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.domain.compiler.CompiledSlotStep
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

/** 滑窗步骤在快照生成时刻的关键配置（用于冷启动恢复时检测推进方式/结构/目标遍数变更） */
@Serializable
data class SlidingStepSnapshotConfig(
    val planId: Long,
    val windowAdvance: String,
    val targetRounds: Int = 1,
    val windowSize: Int = 3,
    val stepSize: Int = 1
)

/**
 * 统一实时播放现场快照（同时覆盖「手动点播」与「定时计划播放」）：
 * - 向后兼容旧版 PlaybackQueueSnapshot 的 JSON 字段（units / index / positionMs / speed / savedAt）；
 * - 新增定时计划元数据（activeScheduleName / activeSlotId / activeStepId / activeSlotManual / 音量约束 / planStepIds），
 *   保证崩溃、系统杀后台或手动重启后能原样还原曲目、队列位置（如 2/4）与精确毫秒进度（如 04:18）。
 */
@Serializable
data class PlaybackSessionSnapshot(
    val units: List<CompiledPlayUnit> = emptyList(),
    val index: Int = 0,
    val positionMs: Long = 0L,
    val speed: Float? = null,
    val savedAt: Long = System.currentTimeMillis(),
    val activeScheduleName: String? = null,
    val activeSlotId: Long? = null,
    val activeStepId: Long = -1L,
    val activeSlotManual: Boolean = false,
    val speakerDefaultVol: Int? = null,
    val headsetMaxVol: Int? = null,
    val planStepIds: List<Long> = emptyList(),
    // 单次收听账本绑定：崩溃/强杀重启后据此续写同一条 play_logs，避免裂出碎条
    val activePlayLogId: Long? = null,
    val activePlayLogTrackId: Long? = null,
    val activePlayLogDateStr: String? = null,
    val activePlayLogAccumulatedSec: Int = 0,
    val activePlayLogCountedCompleted: Boolean = false,
    /** 当前账本绑定的听众角色标签（强杀重启恢复后续写同一条记录时保持角色标签） */
    val activeRoleIdsJson: String = "[]",
    /** 滑窗步骤快照时刻的配置映射（stepId -> config；旧快照缺省为空） */
    val slidingStepConfigs: Map<Long, SlidingStepSnapshotConfig> = emptyMap()
)

/**
 * 实时播放现场快照读写与冷启动恢复门禁策略（纯函数，便于单测验证强杀重启与竞态防护）
 */
object PlaybackSessionSnapshotPolicy {

    const val SAVE_INTERVAL_MS = 5_000L
    const val MAX_RESTORE_AGE_MS = 7L * 24L * 60L * 60L * 1000L

    /**
     * 写盘门禁：
     * - 冷启动恢复中（isRestoringSession == true）绝对禁止写入，防止 STATE_IDLE / position == 0 覆写旧快照；
     * - 空队列或非法索引绝对禁止写入。
     */
    fun canPersistSnapshot(
        isRestoringSession: Boolean,
        units: List<CompiledPlayUnit>,
        currentIndex: Int
    ): Boolean {
        if (isRestoringSession) return false
        if (units.isEmpty()) return false
        return currentIndex in units.indices
    }

    /**
     * 计算安全落盘的毫秒进度：
     * - 播放器尚未到达 STATE_READY（或刚 prepare 时返回 0ms）绝不把已记录的 lastKnownPositionMs 覆写成 0。
     */
    fun resolveSafePositionToPersist(
        playbackState: Int,
        playerPositionMs: Long,
        lastKnownPositionMs: Long,
        durationMs: Long
    ): Long {
        val raw = when {
            playbackState == Player.STATE_READY && playerPositionMs > 0L -> playerPositionMs
            playerPositionMs > 0L -> playerPositionMs
            else -> lastKnownPositionMs.coerceAtLeast(0L)
        }
        return if (durationMs > 0L) raw.coerceIn(0L, durationMs) else raw.coerceAtLeast(0L)
    }

    /**
     * 计算首页 UI / 通知栏 / 远控展示的当前毫秒位置：
     * - 冷启动暂停态刚 prepare 尚未就绪时优先展示 lastKnownPositionMs，避免界面短暂跳回 00:00。
     */
    fun resolveDisplayPositionMs(
        playbackState: Int,
        playerPositionMs: Long,
        lastKnownPositionMs: Long,
        durationMs: Long
    ): Long {
        val pos = if (playbackState == Player.STATE_READY && (playerPositionMs > 0L || lastKnownPositionMs <= 0L)) {
            playerPositionMs.coerceAtLeast(0L)
        } else {
            maxOf(playerPositionMs.coerceAtLeast(0L), lastKnownPositionMs.coerceAtLeast(0L))
        }
        return if (durationMs > 0L) pos.coerceIn(0L, durationMs) else pos
    }

    /** 判断持久化快照是否完整且在有效恢复期内 */
    fun isSnapshotValid(
        snapshot: PlaybackSessionSnapshot?,
        nowMs: Long = System.currentTimeMillis(),
        maxAgeMs: Long = MAX_RESTORE_AGE_MS
    ): Boolean {
        if (snapshot == null || snapshot.units.isEmpty()) return false
        if (snapshot.index !in snapshot.units.indices) return false
        if (snapshot.savedAt > 0L && (nowMs - snapshot.savedAt) > maxAgeMs) return false
        return true
    }

    /** 构造用于落盘的统一实时快照（同时覆盖手动点播与定时计划播放） */
    fun createSnapshot(
        units: List<CompiledPlayUnit>,
        currentIndex: Int,
        playbackState: Int,
        playerPositionMs: Long,
        lastKnownPositionMs: Long,
        durationMs: Long,
        manualSpeedOverride: Float?,
        activeScheduleName: String?,
        activeSlotId: Long?,
        activeStepId: Long,
        activeSlotManual: Boolean,
        speakerDefaultVol: Int?,
        headsetMaxVol: Int?,
        planStepIds: List<Long>,
        activePlayLogId: Long? = null,
        activePlayLogTrackId: Long? = null,
        activePlayLogDateStr: String? = null,
        activePlayLogAccumulatedSec: Int = 0,
        activePlayLogCountedCompleted: Boolean = false,
        activeRoleIdsJson: String = "[]",
        slidingStepConfigs: Map<Long, SlidingStepSnapshotConfig> = emptyMap(),
        nowMs: Long = System.currentTimeMillis()
    ): PlaybackSessionSnapshot? {
        if (units.isEmpty() || currentIndex !in units.indices) return null
        val safePos = resolveSafePositionToPersist(
            playbackState = playbackState,
            playerPositionMs = playerPositionMs,
            lastKnownPositionMs = lastKnownPositionMs,
            durationMs = durationMs
        )
        return PlaybackSessionSnapshot(
            units = units,
            index = currentIndex,
            positionMs = safePos,
            speed = manualSpeedOverride?.coerceIn(0.5f, 2.0f),
            savedAt = nowMs,
            activeScheduleName = activeScheduleName?.takeIf { it.isNotBlank() },
            activeSlotId = activeSlotId,
            activeStepId = activeStepId,
            activeSlotManual = activeSlotManual,
            speakerDefaultVol = speakerDefaultVol,
            headsetMaxVol = headsetMaxVol,
            planStepIds = planStepIds,
            activePlayLogId = activePlayLogId,
            activePlayLogTrackId = activePlayLogTrackId,
            activePlayLogDateStr = activePlayLogDateStr,
            activePlayLogAccumulatedSec = activePlayLogAccumulatedSec,
            activePlayLogCountedCompleted = activePlayLogCountedCompleted,
            activeRoleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(activeRoleIdsJson),
            slidingStepConfigs = slidingStepConfigs
        )
    }

    /** 判断恢复快照是否引用了指定 planId（用于改配置或重置进度后主动失效旧快照） */
    fun referencesPlan(
        snapshot: PlaybackSessionSnapshot,
        planId: Long,
        planStepIds: Set<Long>
    ): Boolean =
        snapshot.slidingStepConfigs.values.any { it.planId == planId } ||
            (planStepIds.isNotEmpty() && (
                snapshot.planStepIds.any { it in planStepIds } ||
                    snapshot.units.any { it.sourceStepId in planStepIds }
                ))
}

/** 若磁盘上的实时播放恢复快照引用了指定 planId，立即清理以防冷启动恢复旧队列与旧遍数 */
suspend fun invalidatePlaybackSnapshotForPlan(
    db: XuntingDatabase,
    prefs: XuntingPreferences,
    planId: Long
) {
    val raw = prefs.readPlaybackQueueSnapshot() ?: return
    val json = Json { ignoreUnknownKeys = true }
    val snapshot = runCatching { json.decodeFromString<PlaybackSessionSnapshot>(raw) }.getOrNull() ?: return
    val stepIds = db.scheduleStepDao().getAll()
        .asSequence()
        .filter { it.planId == planId }
        .map { it.id }
        .toSet()
    if (PlaybackSessionSnapshotPolicy.referencesPlan(snapshot, planId, stepIds)) {
        runCatching { prefs.clearPlaybackQueueSnapshot() }
    }
}

/**
 * 冷启动恢复过期判定（纯函数）：
 * 快照里的滑窗步骤若已跨日（库内挂起 DAILY 待推进）或库内 cursor_index 已漂移（手调 / 其它会话写入），
 * 则该快照整体作废，改用按当前库状态重新编译的队列，禁止沿用旧窗口继续播或借心跳反写旧游标。
 */
object PlaybackRestoreStalenessPolicy {

    fun isStale(
        snapshotUnits: List<CompiledPlayUnit>,
        freshBindings: Collection<CompiledSlotStep>,
        snapshotIndex: Int = 0,
        snapshotStepConfigs: Map<Long, SlidingStepSnapshotConfig> = emptyMap()
    ): Boolean {
        val snapshotSlidingStepIds = snapshotUnits
            .filter { it.slidingRoundMark != null }
            .map { it.sourceStepId }
            .toSet()
        val freshByStepId = freshBindings.associateBy { it.stepId }
        // 快照中的滑窗步骤已被删除或切出滑窗模式：快照作废
        if (snapshotSlidingStepIds.any { stepId ->
                val fresh = freshByStepId[stepId]
                fresh == null || fresh.playMode != com.xunting.data.db.PlaybackMode.SLIDING_WINDOW
            }
        ) {
            return true
        }
        val snapshotStepIds = snapshotUnits.map { it.sourceStepId }.toSet()
        val slidingBindings = freshBindings.filter {
            it.playMode == com.xunting.data.db.PlaybackMode.SLIDING_WINDOW && it.stepId in snapshotStepIds
        }
        if (slidingBindings.isEmpty()) return false
        // 任一滑窗步骤存在跨日待推进：快照锚定的是上个播放日的窗口
        if (slidingBindings.any { it.pendingDailyAdvance != null }) return true
        // 校验滑窗配置是否变更（推进方式 / 窗口大小 / 步长 / BY_ROUNDS 目标遍数）
        if (slidingBindings.any { binding ->
                val cfg = snapshotStepConfigs[binding.stepId] ?: return@any false
                cfg.windowAdvance != binding.windowAdvance ||
                    cfg.windowSize != binding.windowSize ||
                    cfg.stepSize != binding.stepSize ||
                    (binding.windowAdvance == WindowAdvance.BY_ROUNDS && cfg.targetRounds != binding.targetRounds)
            }
        ) {
            return true
        }
        // 校验每个滑窗步骤在 snapshotIndex 处对应的预期窗口游标是否与当前库内游标一致
        return slidingBindings.any { binding ->
            val stepUnits = snapshotUnits.withIndex()
                .filter { it.value.sourceStepId == binding.stepId && it.value.slidingRoundMark != null }
            if (stepUnits.isEmpty()) return@any false
            val expectedCursor = stepUnits.firstOrNull { it.index == snapshotIndex }
                ?.value?.slidingRoundMark?.cursorIndex
                ?: if (stepUnits.last().index < snapshotIndex) {
                    stepUnits.last().value.slidingRoundMark!!.nextCursorIndex
                } else {
                    stepUnits.first().value.slidingRoundMark!!.cursorIndex
                }
            expectedCursor != binding.baseCursorIndex
        }
    }
}
