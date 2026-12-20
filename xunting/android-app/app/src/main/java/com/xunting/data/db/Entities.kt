package com.xunting.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.Index
import androidx.room.PrimaryKey
import kotlinx.serialization.Serializable

/**
 * 1. 多层树形目录表（任何含音频的目录均可作为可播放专辑节点）
 */
@Serializable
@Entity(
    tableName = "folders",
    indices = [
        Index(value = ["source", "relative_path"], unique = true),
        Index(value = ["parent_id"])
    ]
)
data class FolderEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "parent_id")
    val parentId: Long? = null,
    val name: String,
    @ColumnInfo(name = "relative_path")
    val relativePath: String,
    @ColumnInfo(name = "is_album")
    val isAlbum: Int = 0,
    @ColumnInfo(name = "source", defaultValue = "'LOCAL'")
    val source: String = com.xunting.data.model.LibrarySource.LOCAL,
    @ColumnInfo(name = "source_id")
    val sourceId: Long? = null,
    @ColumnInfo(name = "remote_path")
    val remotePath: String? = null,
    @ColumnInfo(name = "last_track_index")
    val lastTrackIndex: Int = 0,
    @ColumnInfo(name = "last_position_ms")
    val lastPositionMs: Long = 0L,
    @ColumnInfo(name = "default_speed")
    val defaultSpeed: Float? = null,
    @ColumnInfo(name = "total_play_count")
    val totalPlayCount: Int = 0
)

/**
 * 2. 音频曲目表
 */
@Serializable
@Entity(
    tableName = "tracks",
    indices = [
        Index(value = ["folder_id"]),
        Index(value = ["local_path"])
    ]
)
data class TrackEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "folder_id")
    val folderId: Long,
    val title: String,
    @ColumnInfo(name = "file_name")
    val fileName: String,
    @ColumnInfo(name = "source", defaultValue = "'LOCAL'")
    val source: String = com.xunting.data.model.LibrarySource.LOCAL,
    @ColumnInfo(name = "local_path")
    val localPath: String? = null,
    @ColumnInfo(name = "remote_path")
    val remotePath: String? = null,
    @ColumnInfo(name = "is_cached")
    val isCached: Int = 0,
    @ColumnInfo(name = "file_size")
    val fileSize: Long = 0L,
    @ColumnInfo(name = "sort_order")
    val sortOrder: Int = 0,
    @ColumnInfo(name = "duration_ms")
    val durationMs: Long = 0L,
    val format: String? = null,
    @ColumnInfo(name = "play_count")
    val playCount: Int = 0,
    @ColumnInfo(name = "is_corrupted")
    val isCorrupted: Int = 0
)

/**
 * 7. 策略运行状态表（隔离滑动窗口、艾宾浩斯与当日接力进度）
 */
@Serializable
@Entity(tableName = "strategy_states")
data class StrategyStateEntity(
    @PrimaryKey
    @ColumnInfo(name = "schedule_item_id")
    val scheduleItemId: Long,
    @ColumnInfo(name = "cursor_index")
    val cursorIndex: Int = 0,
    @ColumnInfo(name = "last_advance_date")
    val lastAdvanceDate: String? = null,
    @ColumnInfo(name = "ebbinghaus_history_json")
    val ebbinghausHistoryJson: String? = null,
    @ColumnInfo(name = "daily_queue_snapshot_json")
    val dailyQueueSnapshotJson: String? = null,
    @ColumnInfo(name = "daily_snapshot_date")
    val dailySnapshotDate: String? = null
)

/**
 * 8. 网盘源配置表（默认指向本机 OpenList WebDAV）
 */
@Serializable
@Entity(tableName = "cloud_sources")
data class CloudSourceEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val type: String = "WEBDAV",
    val name: String,
    @ColumnInfo(name = "base_url")
    val baseUrl: String,
    val username: String? = null,
    val password: String? = null,
    val enabled: Int = 1
)

/**
 * 9. 持久化下载队列表
 */
@Serializable
@Entity(
    tableName = "download_tasks",
    indices = [
        Index(value = ["status", "priority"]),
        Index(value = ["track_id"])
    ]
)
data class DownloadTaskEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "source_id")
    val sourceId: Long,
    @ColumnInfo(name = "track_id")
    val trackId: Long,
    @ColumnInfo(name = "title", defaultValue = "''")
    val title: String = "",
    @ColumnInfo(name = "remote_path")
    val remotePath: String,
    @ColumnInfo(name = "local_target_path")
    val localTargetPath: String,
    @ColumnInfo(name = "expected_size")
    val expectedSize: Long = 0L,
    @ColumnInfo(name = "downloaded_bytes")
    val downloadedBytes: Long = 0L,
    val priority: Int = 0,
    val status: String = DownloadStatus.QUEUED,
    @ColumnInfo(name = "retry_count")
    val retryCount: Int = 0,
    @ColumnInfo(name = "error_msg")
    val errorMsg: String? = null,
    @ColumnInfo(name = "completed_files", defaultValue = "0")
    val completedFiles: Int = 0,
    @ColumnInfo(name = "total_files", defaultValue = "1")
    val totalFiles: Int = 1,
    @ColumnInfo(name = "speed_bytes_per_sec", defaultValue = "0")
    val speedBytesPerSec: Long = 0L,
    @ColumnInfo(name = "updated_at", defaultValue = "0")
    val updatedAt: Long = 0L,
    @ColumnInfo(name = "created_at")
    val createdAt: Long = System.currentTimeMillis()
)

/**
 * 10. 熏听流水账本表
 */
@Serializable
@Entity(
    tableName = "play_logs",
    indices = [
        Index(value = ["played_at"]),
        Index(value = ["root_folder_name"]),
        Index(value = ["track_id"])
    ]
)
data class PlayLogEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "track_id")
    val trackId: Long,
    @ColumnInfo(name = "root_folder_name")
    val rootFolderName: String,
    @ColumnInfo(name = "schedule_id")
    val scheduleId: Long? = null,
    @ColumnInfo(name = "played_at")
    val playedAt: Long,
    @ColumnInfo(name = "effective_duration_sec")
    val effectiveDurationSec: Int,
    @ColumnInfo(name = "speed_used")
    val speedUsed: Float = 1.0f,
    /** 最近一次累计刷新时间（毫秒时间戳）；新记账会随 UPDATE 刷新 */
    @ColumnInfo(name = "ended_at")
    val endedAt: Long = 0L,
    /**
     * 是否已完播：0 = 本遍未完结（允许同日断点续播合并），1 = 已完播/历史账本。
     * 默认值 1 仅用于兼容旧备份 JSON 中缺失该字段的历史日志（旧逻辑入账时已累加 play_count），
     * 新记账由 PlayLogSessionRecorder 显式写入 0/1。
     */
    val completed: Int = 1,
    /** 多孩角色标签（JSON 字符串数组，如 ["r_1","r_2"]；空为 "[]"） */
    @ColumnInfo(name = "role_ids_json", defaultValue = "'[]'")
    val roleIdsJson: String = "[]"
)
