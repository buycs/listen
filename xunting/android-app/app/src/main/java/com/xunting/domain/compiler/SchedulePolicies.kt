package com.xunting.domain.compiler

import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.StopType
import com.xunting.data.db.WindowAdvance
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json

/**
 * 当日接力策略：
 * - 统一收口为仅在「滑动窗口 + 按日推进（DAILY）」时生效，
 * - 运行时自动忽略旧库中其他模式遗留的 continueDaily = true，免迁移安全兼容。
 */
object ContinueDailyPolicy {
    fun eligible(
        continueDaily: Boolean,
        playMode: String,
        windowAdvance: String = WindowAdvance.DAILY
    ): Boolean = continueDaily &&
        playMode == PlaybackMode.SLIDING_WINDOW &&
        windowAdvance == WindowAdvance.DAILY

    fun isFresh(snapshotDate: String?, today: String): Boolean =
        snapshotDate != null && snapshotDate == today

    fun shouldRestore(
        continueDaily: Boolean,
        playMode: String,
        snapshotDate: String?,
        today: String,
        unitCount: Int,
        windowAdvance: String = WindowAdvance.DAILY
    ): Boolean = eligible(continueDaily, playMode, windowAdvance) &&
        isFresh(snapshotDate, today) &&
        unitCount > 0
}

/** 当日接力恢复结果：包含重映射+追加后的完整单元队列，以及首单元原始断点（供高水位初始化） */
data class ContinueDailyMergedUnits(
    val units: List<CompiledPlayUnit>,
    val originFirstPositionMs: Long
)

/**
 * 当日接力晚场重映射与接尾续播编排器（纯逻辑，可单测）：
 * 1. 将早场剩余快照单元的 sourceStepId / stepOrder / stopType / stopValue / maxDurationMin / speed / gapAfterMs
 *    全部重映射为当前晚场步骤的配置，消除早晚场参数串味与 activeSlotSteps 查空问题；
 * 2. 若早场首单元带毫秒断点，按计划级 resumeRewindMs 回退（钳制 >= 0），并返回原始断点用于高水位保护；
 * 3. 将晚场自身编译的循环队列追加在早场剩余尾巴之后（受 MAX_UNITS 保护），实现无缝续播。
 */
object ContinueDailyComposer {
    fun remapAndAppend(
        restoredUnits: List<CompiledPlayUnit>,
        tailUnits: List<CompiledPlayUnit>,
        step: ScheduleStepEntity,
        folderDefaultSpeed: Float?,
        stepParams: ModeParams,
        resumeRewindMs: Long,
        maxUnits: Int = PlanTrackComposer.MAX_UNITS
    ): ContinueDailyMergedUnits {
        val baseSpeed = StepAdvancedPolicy.baseSpeed(step.speed, folderDefaultSpeed)
        val gapMs = StepAdvancedPolicy.gapMs(stepParams)
        val stopType = StepStopMapping.toStopType(step.stopType)
        val stopValue = StepStopMapping.stopValue(step.stopType, step.repeatCount, step.durationLimitMin)
        val maxDurationMin = StepStopMapping.maxDurationMin(step.stopType, step.durationLimitMin, step.maxDurationMin)

        val originFirstPosMs = restoredUnits.firstOrNull()?.startPositionMs?.coerceAtLeast(0L) ?: 0L
        val safeRewind = resumeRewindMs.coerceAtLeast(0L)
        val rewoundFirstPosMs = if (originFirstPosMs > 0L) {
            (originFirstPosMs - safeRewind).coerceAtLeast(0L)
        } else {
            0L
        }

        val normalizedRoleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
        val occurrence = mutableMapOf<Long, Int>()
        val remappedRestored = restoredUnits.mapIndexed { idx, unit ->
            val repeatIdx = occurrence.getOrDefault(unit.trackId, 0)
            occurrence[unit.trackId] = repeatIdx + 1
            unit.copy(
                speed = StepAdvancedPolicy.resolveSpeed(stepParams, repeatIdx, baseSpeed),
                gapAfterMs = gapMs,
                startPositionMs = if (idx == 0) rewoundFirstPosMs else 0L,
                stepOrder = step.orderIndex,
                sourceStepId = step.id,
                stopType = stopType,
                stopValue = stopValue,
                maxDurationMin = maxDurationMin,
                roleIdsJson = normalizedRoleIdsJson
            )
        }

        val combined = ArrayList<CompiledPlayUnit>(minOf(remappedRestored.size + tailUnits.size, maxUnits))
        for (u in remappedRestored) {
            if (combined.size >= maxUnits) break
            combined += u
        }
        for (u in tailUnits) {
            if (combined.size >= maxUnits) break
            combined += u.copy(startPositionMs = 0L)
        }
        return ContinueDailyMergedUnits(
            units = combined,
            originFirstPositionMs = originFirstPosMs
        )
    }
}

/** 当日接力快照的序列化格式（独立出来便于单测覆盖保存/恢复）。 */
object ContinueDailyCodec {
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun encode(units: List<CompiledPlayUnit>): String = json.encodeToString(units)

    fun decode(raw: String): List<CompiledPlayUnit>? =
        runCatching { json.decodeFromString<List<CompiledPlayUnit>>(raw) }
            .getOrNull()
            ?.takeIf { it.isNotEmpty() }
}

/** 步骤结束条件 → 播放器停止类型/停止值的唯一映射。 */
object StepStopMapping {
    fun toStopType(stepStopType: String): String = when (stepStopType) {
        StepStopType.BY_DURATION -> StopType.BY_DURATION_SOFT
        StepStopType.BY_DURATION_HARD -> StopType.BY_DURATION_HARD
        StepStopType.BY_TOTAL_PLAYS -> StopType.BY_TOTAL_PLAYS
        else -> StopType.BY_ROUNDS
    }

    fun stopValue(stepStopType: String, repeatCount: Int, durationLimitMin: Int): Int =
        when (stepStopType) {
            StepStopType.BY_DURATION, StepStopType.BY_DURATION_HARD ->
                durationLimitMin.coerceAtLeast(1)
            StepStopType.BY_TOTAL_PLAYS -> repeatCount.coerceAtLeast(1)
            else -> 1
        }

    fun maxDurationMin(
        stepStopType: String,
        durationLimitMin: Int,
        maxDurationMin: Int?
    ): Int? = when (stepStopType) {
        StepStopType.BY_DURATION -> durationLimitMin.takeIf { it > 0 }
        StepStopType.BY_DURATION_HARD -> null
        else -> maxDurationMin?.takeIf { it > 0 }
    }
}

/** 步骤级精听参数：阶梯倍速取用与曲间停顿。 */
object StepAdvancedPolicy {
    /** 步骤显式倍速优先；null 才回落到目录默认，1.0 是显式原速而不是“未设置” */
    fun baseSpeed(stepSpeed: Float?, folderDefaultSpeed: Float?): Float =
        (stepSpeed ?: folderDefaultSpeed ?: 1.0f).coerceIn(0.5f, 2.0f)

    fun resolveSpeed(params: ModeParams, repeatIndex: Int, fallback: Float): Float {
        if (params.stepSpeeds.isEmpty()) return fallback
        return params.stepSpeeds[repeatIndex.coerceIn(0, params.stepSpeeds.lastIndex)]
            .coerceIn(0.5f, 2.0f)
    }

    fun gapMs(params: ModeParams): Long = params.gapMs.coerceAtLeast(0L)
}
