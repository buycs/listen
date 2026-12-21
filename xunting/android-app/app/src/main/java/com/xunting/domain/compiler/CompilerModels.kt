package com.xunting.domain.compiler

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.StopType
import com.xunting.data.db.StrategyStateEntity
import com.xunting.data.db.TrackEntity
import kotlinx.serialization.Serializable

/**
 * 扩展策略参数（对应 schedule_items.mode_params_json）
 */
@Serializable
data class ModeParams(
    // SLIDING_WINDOW 参数
    val windowSize: Int = 3,
    val stepPerDay: Int = 1,
    val advanceEveryNDays: Int = 1,
    val newTrackRepeat: Int = 3,
    val oldTrackRepeat: Int = 1,
    /** 滑动窗口「遍数（BY_ROUNDS）」模式的目标遍数（默认 1，UI 切换默认 3，范围 1..99） */
    val targetRounds: Int = 1,
    /** 计划级续播衔接回退秒数（3..600 秒，默认 3 秒；仅作用于跨场/跨天续播，不影响临时暂停） */
    val resumeRewindSec: Int = 3,
    /** 顺序播放播到目录末尾时是否折返循环（默认 true，兼容老数据） */
    val loopAtEnd: Boolean = true,
    /** 顺序播放断点续播显式开关（可选，方案 B 下仍以 playMode == SEQ_RESUME 为主） */
    val resumeEnabled: Boolean? = null,
    // EBBINGHAUS 参数
    val dailyNew: Int = 1,
    val intervals: List<Int> = listOf(1, 2, 4, 7, 15),
    val reviewRepeat: Int = 1,
    val newRepeat: Int? = null,
    // 阶梯变速与跟读停顿
    val stepSpeeds: List<Float> = emptyList(),
    val gapMs: Long = 0L
)

/**
 * 编译展开后的扁平播放单元，直接交给 Media3 执行
 */
@Serializable
data class CompiledPlayUnit(
    val trackId: Long,
    val folderId: Long,
    val title: String,
    val folderName: String,
    /** 显式来源：LOCAL / NETDISK；空值仅用于兼容旧快照（按 remotePath 元数据兜底） */
    val source: String = "",
    val localPath: String? = null,
    val remotePath: String? = null,
    val durationMs: Long = 0L,
    val speed: Float = 1.0f,
    val gapAfterMs: Long = 0L,
    /** 起播位置（顺序续播断点用） */
    val startPositionMs: Long = 0L,
    val stepOrder: Int = 1,
    val sourceStepId: Long = 0L,
    val stopType: String = StopType.BY_DURATION_SOFT,
    val stopValue: Int = 0,
    val maxDurationMin: Int? = null,
    val advanceFolderResume: Boolean = false,
    /** 来源步骤的听众角色标签（JSON 数组，手动点播默认 "[]" 归未指定） */
    val roleIdsJson: String = "[]",
    /** 顺序续播时该单元在原目录中的真实 0-based 下标（供折返循环与冷启动快照精准对齐） */
    val resumeTrackIndex: Int? = null,
    /** 滑窗全推进方式通用：每个单元自带当前/下一游标锚点（冷启动快照自洽） */
    val slidingRoundMark: com.xunting.domain.schedule.SlidingRoundUnitMark? = null
) {
    /** 播放解析时使用的显式来源；兼容旧快照空值仅按远端元数据兜底 */
    fun resolvedSource(): String = com.xunting.data.model.LibrarySource.resolve(source, remotePath)

    /**
     * 按当前倍速折算的真实墙钟耗时（含跟读静音停顿）
     */
    fun estimatedWallDurationMs(): Long {
        val safeSpeed = speed.coerceIn(0.5f, 2.0f)
        val audioMs = if (durationMs > 0L) (durationMs / safeSpeed).toLong() else 180_000L
        return audioMs + gapAfterMs.coerceAtLeast(0L)
    }
}

/**
 * 完整计划编译结果
 */
data class CompiledPlan(
    val scheduleId: Long,
    val scheduleName: String,
    val triggerId: Long?,
    val slotPolicy: String,
    val speakerVol: Int,
    val headsetMaxVol: Int,
    val units: List<CompiledPlayUnit>,
    val estimatedWallMs: Long,
    val updatedStates: List<StrategyStateEntity>
)
