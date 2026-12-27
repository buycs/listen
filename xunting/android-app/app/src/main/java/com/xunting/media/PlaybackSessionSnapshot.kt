package com.xunting.media

import androidx.media3.common.Player
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.domain.compiler.CompiledSlotStep
import kotlinx.serialization.Serializable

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
    val activeRoleIdsJson: String = "[]"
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
            activeRoleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(activeRoleIdsJson)
        )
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
        snapshotIndex: Int = 0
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
