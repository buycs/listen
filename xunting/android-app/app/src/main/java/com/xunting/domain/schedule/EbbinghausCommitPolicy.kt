package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.TargetType
import com.xunting.data.model.LibrarySource
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PendingEbbinghausAdvance
import com.xunting.domain.compiler.PlanTrackSelection
import kotlinx.serialization.json.Json
import java.time.Instant
import java.time.ZoneId

/**
 * 艾宾浩斯「内存预演 + 达标提交」纯逻辑策略（无 Android 依赖，便于纯 JVM 单测）：
 * - 常规门槛：当前艾宾浩斯步骤累计真实出声播放 >= 35 秒；
 * - 短音频豁免（口径 2-A）：整步最后一首自然播完且已进入 STATE_READY 时，
 *   按已知墙钟总时长的 80%（夹紧在 [3s, 35s]）校验防拖尾 Seek 假完播；
 *   极短音频（< 3s）仅要求真实播放 > 0ms；未知时长（<= 0）兜底要求 >= 3s。
 */
object EbbinghausCommitPolicy {

    const val COMMIT_THRESHOLD_MS = 35_000L
    const val SHORT_AUDIO_MIN_ELAPSED_MS = 3_000L
    const val SHORT_AUDIO_COMPLETION_RATIO = 0.8

    private val defaultIntervals = listOf(1, 2, 4, 7, 15)
    private val json = Json { ignoreUnknownKeys = true }

    /**
     * 计算艾宾浩斯计划的配置指纹（乐观锁）：
     * - 覆盖 playMode、规范化 source/sourceUri、选曲范围、以及核心艾宾浩斯算法参数；
     * - 刻意排除 name 与 updatedAt，避免听课途中仅改计划名误杀正常打卡。
     */
    fun computeConfigFingerprint(plan: ListeningPlanEntity): String {
        val normSource = LibrarySource.normalize(plan.source)
        val normUri = plan.sourceUri.trim('/')
        val selectionPart = when (plan.targetType) {
            TargetType.TRACK_RANGE ->
                "RANGE:${plan.rangeStart ?: ""}:${plan.rangeEnd ?: ""}"
            TargetType.SPECIFIC_TRACKS ->
                "SPECIFIC:${PlanTrackSelection.parseIds(plan.trackIdsJson).joinToString(",")}"
            else -> "FOLDER"
        }
        val params = plan.modeParamsJson
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { json.decodeFromString<ModeParams>(it) }.getOrNull() }
            ?: ModeParams()
        val dailyNew = params.dailyNew.coerceAtLeast(1)
        val intervals = params.intervals
            .filter { it > 0 }
            .distinct()
            .sorted()
            .ifEmpty { defaultIntervals }
            .joinToString(",")
        val reviewRepeat = params.reviewRepeat.coerceAtLeast(1)
        val newRepeat = (params.newRepeat ?: 1).coerceAtLeast(1)
        return buildString {
            append(plan.playMode)
            append('|')
            append(normSource)
            append('|')
            append(normUri)
            append('|')
            append(selectionPart)
            append('|')
            append("dn=").append(dailyNew)
            append(";iv=").append(intervals)
            append(";rr=").append(reviewRepeat)
            append(";nr=").append(newRepeat)
        }
    }

    /** 播放轮询中判定是否达到有效累计时长门槛 */
    fun shouldCommitOnProgress(
        stepPlayElapsedMs: Long,
        currentTrackId: Long?,
        compiledTrackIds: Set<Long>,
        thresholdMs: Long = COMMIT_THRESHOLD_MS
    ): Boolean {
        if (stepPlayElapsedMs < thresholdMs) return false
        if (compiledTrackIds.isNotEmpty()) {
            if (currentTrackId == null || currentTrackId !in compiledTrackIds) return false
        }
        return true
    }

    /** 整步最后一首自然播完时判定是否达标（含短音频豁免、未知时长兜底与防拖尾 Seek 保护） */
    fun shouldCommitOnNaturalStepEnd(
        stepPlayElapsedMs: Long,
        stepReachedReady: Boolean,
        knownStepWallDurationMs: Long,
        isLastUnitOfStep: Boolean,
        finishedTrackId: Long?,
        compiledTrackIds: Set<Long>,
        thresholdMs: Long = COMMIT_THRESHOLD_MS
    ): Boolean {
        if (!isLastUnitOfStep || !stepReachedReady) return false
        if (compiledTrackIds.isNotEmpty()) {
            if (finishedTrackId == null || finishedTrackId !in compiledTrackIds) return false
        }
        if (stepPlayElapsedMs >= thresholdMs) return true
        return when {
            knownStepWallDurationMs <= 0L ->
                stepPlayElapsedMs >= SHORT_AUDIO_MIN_ELAPSED_MS
            knownStepWallDurationMs < SHORT_AUDIO_MIN_ELAPSED_MS ->
                stepPlayElapsedMs > 0L
            else -> {
                val requiredMs = minOf(
                    thresholdMs,
                    (knownStepWallDurationMs * SHORT_AUDIO_COMPLETION_RATIO)
                        .toLong()
                        .coerceAtLeast(SHORT_AUDIO_MIN_ELAPSED_MS)
                )
                stepPlayElapsedMs >= requiredMs
            }
        }
    }

    /** 冷启动恢复会话时校验重新编译出的艾宾浩斯待提交载荷是否与旧快照同日且曲目一致 */
    fun canAttachRestoredPending(
        pending: PendingEbbinghausAdvance?,
        restoredStepUnits: List<CompiledPlayUnit>,
        snapshotSavedAtMs: Long,
        nowTodayIso: String,
        zone: ZoneId = ZoneId.systemDefault()
    ): Boolean {
        if (pending == null || restoredStepUnits.isEmpty()) return false
        if (snapshotSavedAtMs > 0L) {
            val savedDateIso = Instant.ofEpochMilli(snapshotSavedAtMs).atZone(zone).toLocalDate().toString()
            if (savedDateIso != nowTodayIso) return false
        }
        if (pending.compiledTrackIds.isNotEmpty()) {
            if (!restoredStepUnits.all { it.trackId in pending.compiledTrackIds }) return false
        }
        return true
    }
}
