package com.xunting.data.db

/**
 * 规格书核心枚举常量定义，统一用于数据库字段与策略引擎
 */
object SlotPolicy {
    const val RESTART = "RESTART"
    const val CONTINUE_DAILY = "CONTINUE_DAILY"
}

object WindowAdvance {
    const val MANUAL = "MANUAL"
    const val DAILY = "DAILY"
    const val PER_TRIGGER = "PER_TRIGGER"
    const val BY_ROUNDS = "BY_ROUNDS"
}

object TargetType {
    const val FOLDER = "FOLDER"
    const val SPECIFIC_TRACKS = "SPECIFIC_TRACKS"
    const val TRACK_RANGE = "TRACK_RANGE"
}

object PlaybackMode {
    /** 顺序全播（原 FIXED_LOOP 已合并到 ALL） */
    const val ALL = "ALL"
    const val SEQ_RESUME = "SEQ_RESUME"
    const val SLIDING_WINDOW = "SLIDING_WINDOW"
    const val SHUFFLE = "SHUFFLE"
    const val EBBINGHAUS = "EBBINGHAUS"
}

object StopType {
    const val BY_ROUNDS = "BY_ROUNDS"
    const val BY_TOTAL_PLAYS = "BY_TOTAL_PLAYS"
    const val BY_DURATION_SOFT = "BY_DURATION_SOFT"
    const val BY_DURATION_HARD = "BY_DURATION_HARD"
}

/**
 * 步骤结束条件（五选一，互斥）：
 * - BY_ROUNDS：整体循环 N 轮
 * - BY_PER_TRACK：每首连播 N 遍，列表过一遍
 * - BY_TOTAL_PLAYS：累计播够 N 首
 * - BY_DURATION：到 N 分钟后播完当前这首再停（软停止）
 * - BY_DURATION_HARD：到 N 分钟立刻停（硬停止）
 */
object StepStopType {
    const val BY_ROUNDS = "BY_ROUNDS"
    const val BY_PER_TRACK = "BY_PER_TRACK"
    const val BY_TOTAL_PLAYS = "BY_TOTAL_PLAYS"
    const val BY_DURATION = "BY_DURATION"
    const val BY_DURATION_HARD = "BY_DURATION_HARD"

    val ALL = setOf(BY_ROUNDS, BY_PER_TRACK, BY_TOTAL_PLAYS, BY_DURATION, BY_DURATION_HARD)
}

object DownloadStatus {
    const val QUEUED = "QUEUED"
    const val DOWNLOADING = "DOWNLOADING"
    const val COMPLETED = "COMPLETED"
    const val FAILED = "FAILED"
    const val CANCELLED = "CANCELLED"

    /** 兼容旧调用方的别名（新代码一律使用 QUEUED/COMPLETED） */
    const val PENDING = QUEUED
    const val DONE = COMPLETED
}
