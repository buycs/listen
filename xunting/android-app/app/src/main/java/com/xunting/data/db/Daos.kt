package com.xunting.data.db

import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

@Dao
interface FolderDao {
    @Query("SELECT * FROM folders WHERE parent_id IS NULL ORDER BY name ASC")
    fun observeRootFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders WHERE parent_id = :parentId ORDER BY name ASC")
    fun observeChildFolders(parentId: Long): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY relative_path ASC")
    fun observeAllFolders(): Flow<List<FolderEntity>>

    @Query("SELECT * FROM folders ORDER BY relative_path ASC")
    suspend fun getAllFolders(): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE id = :id")
    suspend fun getById(id: Long): FolderEntity?

    @Query("SELECT * FROM folders WHERE relative_path = :relativePath LIMIT 1")
    suspend fun getByRelativePath(relativePath: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE source = :source AND relative_path = :relativePath LIMIT 1")
    suspend fun getBySourceAndRelativePath(source: String, relativePath: String): FolderEntity?

    @Query("SELECT * FROM folders WHERE source = :source ORDER BY relative_path ASC")
    suspend fun getBySource(source: String): List<FolderEntity>

    @Query("SELECT * FROM folders WHERE is_album = 1 ORDER BY relative_path ASC")
    suspend fun getAllAlbums(): List<FolderEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(folder: FolderEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(folders: List<FolderEntity>)

    @Update
    suspend fun update(folder: FolderEntity)

    @Query("UPDATE folders SET last_track_index = :trackIndex, last_position_ms = :positionMs WHERE id = :folderId")
    suspend fun updateResumePoint(folderId: Long, trackIndex: Int, positionMs: Long)

    @Query("UPDATE folders SET default_speed = :speed WHERE id = :folderId")
    suspend fun updateDefaultSpeed(folderId: Long, speed: Float?)

    @Query("UPDATE folders SET total_play_count = total_play_count + 1 WHERE id = :folderId")
    suspend fun incrementPlayCount(folderId: Long)

    @Query("DELETE FROM folders WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM folders WHERE parent_id = :parentId")
    suspend fun countChildren(parentId: Long): Int

    @Query("DELETE FROM folders")
    suspend fun deleteAll()
}

@Dao
interface TrackDao {
    @Query("SELECT * FROM tracks WHERE folder_id = :folderId ORDER BY sort_order ASC")
    fun observeByFolder(folderId: Long): Flow<List<TrackEntity>>

    /** 有本地文件的 LOCAL 曲目所在目录集合（仅 LOCAL 来源，网盘缓存不污染本地目录） */
    @Query("SELECT DISTINCT folder_id FROM tracks WHERE local_path IS NOT NULL AND source = 'LOCAL'")
    fun observeFolderIdsWithLocalFiles(): Flow<List<Long>>

    @Query("SELECT DISTINCT folder_id FROM tracks WHERE local_path IS NOT NULL AND source = 'LOCAL'")
    suspend fun getFolderIdsWithLocalFiles(): List<Long>

    @Query("SELECT * FROM tracks WHERE folder_id = :folderId ORDER BY sort_order ASC")
    suspend fun getByFolder(folderId: Long): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE folder_id = :folderId AND source = :source ORDER BY sort_order ASC")
    suspend fun getByFolderAndSource(folderId: Long, source: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE source = :source ORDER BY folder_id ASC, sort_order ASC")
    suspend fun getBySource(source: String): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE folder_id IN (:folderIds) ORDER BY folder_id ASC, sort_order ASC")
    suspend fun getByFolderIds(folderIds: List<Long>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE id = :id")
    suspend fun getById(id: Long): TrackEntity?

    @Query("SELECT * FROM tracks WHERE id IN (:ids)")
    suspend fun getByIds(ids: List<Long>): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE local_path = :localPath LIMIT 1")
    suspend fun getByLocalPath(localPath: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE remote_path = :remotePath LIMIT 1")
    suspend fun getByRemotePath(remotePath: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE source = :source AND remote_path = :remotePath LIMIT 1")
    suspend fun getBySourceAndRemotePath(source: String, remotePath: String): TrackEntity?

    @Query("SELECT * FROM tracks WHERE duration_ms = 0 AND is_cached = 1 AND local_path IS NOT NULL")
    suspend fun getTracksNeedingDurationProbe(): List<TrackEntity>

    @Query("SELECT * FROM tracks ORDER BY folder_id ASC, sort_order ASC")
    suspend fun getAllTracks(): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE play_count > 0 ORDER BY play_count DESC LIMIT :limit")
    suspend fun getTopPlayedTracks(limit: Int = 20): List<TrackEntity>

    @Query("SELECT * FROM tracks WHERE is_cached = 1 AND local_path IS NOT NULL AND source = 'NETDISK' ORDER BY file_size DESC")
    suspend fun getAllCachedTracks(): List<TrackEntity>

    @Query("UPDATE tracks SET is_cached = 0, local_path = NULL WHERE id = :trackId")
    suspend fun clearLocalCacheFlag(trackId: Long)

    @Query("SELECT COUNT(*) FROM tracks WHERE folder_id = :folderId")
    suspend fun countByFolder(folderId: Long): Int

    @Query("SELECT COUNT(*) FROM tracks WHERE folder_id = :folderId AND is_cached = 1")
    suspend fun countCachedByFolder(folderId: Long): Int

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(track: TrackEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tracks: List<TrackEntity>)

    @Update
    suspend fun update(track: TrackEntity)

    @Query("UPDATE tracks SET duration_ms = :durationMs WHERE id = :trackId")
    suspend fun updateDuration(trackId: Long, durationMs: Long)

    @Query("UPDATE tracks SET play_count = play_count + 1 WHERE id = :trackId")
    suspend fun incrementPlayCount(trackId: Long)

    @Query("UPDATE tracks SET play_count = CASE WHEN play_count > 0 THEN play_count - 1 ELSE 0 END WHERE id = :trackId")
    suspend fun decrementPlayCountSafely(trackId: Long)

    @Query("UPDATE tracks SET is_corrupted = :corrupted WHERE id = :trackId")
    suspend fun markCorrupted(trackId: Long, corrupted: Int)

    @Query("UPDATE tracks SET is_corrupted = 0 WHERE is_corrupted != 0")
    suspend fun clearAllCorruptedFlags(): Int

    @Query("UPDATE tracks SET is_cached = 1, local_path = :localPath, file_size = :fileSize WHERE id = :trackId")
    suspend fun markCached(trackId: Long, localPath: String, fileSize: Long)

    @Query("DELETE FROM tracks WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM tracks WHERE folder_id = :folderId AND local_path IS NOT NULL AND remote_path IS NULL AND source = 'LOCAL' AND id NOT IN (:keepIds)")
    suspend fun deleteMissingLocalTracks(folderId: Long, keepIds: List<Long>)

    @Query("DELETE FROM tracks")
    suspend fun deleteAll()
}

/**
 * 策略运行历史（滑动窗口游标 / 艾宾浩斯学习历史），新模型以 planId 作为关联键。
 */
@Dao
interface StrategyStateDao {
    @Query("SELECT * FROM strategy_states WHERE schedule_item_id = :itemId")
    suspend fun getByItemId(itemId: Long): StrategyStateEntity?

    @Query("SELECT * FROM strategy_states")
    suspend fun getAll(): List<StrategyStateEntity>

    @Query("SELECT * FROM strategy_states")
    fun observeAll(): Flow<List<StrategyStateEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(state: StrategyStateEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(states: List<StrategyStateEntity>)

    @Query("DELETE FROM strategy_states WHERE schedule_item_id = :itemId")
    suspend fun deleteByItemId(itemId: Long)

    @Query("DELETE FROM strategy_states")
    suspend fun deleteAll()
}

@Dao
interface CloudSourceDao {
    @Query("SELECT * FROM cloud_sources ORDER BY id ASC")
    fun observeAll(): Flow<List<CloudSourceEntity>>

    @Query("SELECT * FROM cloud_sources ORDER BY id ASC")
    suspend fun getAll(): List<CloudSourceEntity>

    @Query("SELECT * FROM cloud_sources WHERE id = :id")
    suspend fun getById(id: Long): CloudSourceEntity?

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(source: CloudSourceEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(sources: List<CloudSourceEntity>)

    @Update
    suspend fun update(source: CloudSourceEntity)

    @Delete
    suspend fun delete(source: CloudSourceEntity)

    @Query("DELETE FROM cloud_sources")
    suspend fun deleteAll()
}

@Dao
interface DownloadTaskDao {
    @Query("SELECT * FROM download_tasks ORDER BY priority DESC, created_at ASC")
    fun observeAll(): Flow<List<DownloadTaskEntity>>

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY priority DESC, created_at ASC LIMIT 1")
    suspend fun getNextPending(): DownloadTaskEntity?

    @Query("SELECT * FROM download_tasks WHERE status = 'QUEUED' ORDER BY priority DESC, created_at ASC")
    suspend fun getQueuedTasks(): List<DownloadTaskEntity>

    @Query("SELECT * FROM download_tasks WHERE track_id = :trackId AND status IN ('QUEUED', 'DOWNLOADING') LIMIT 1")
    suspend fun findActiveByTrackId(trackId: Long): DownloadTaskEntity?

    @Query("UPDATE download_tasks SET status = 'QUEUED' WHERE status = 'DOWNLOADING'")
    suspend fun resetInterruptedDownloadingToPending()

    @Query("SELECT * FROM download_tasks WHERE id = :taskId LIMIT 1")
    suspend fun getById(taskId: Long): DownloadTaskEntity?

    @Query("UPDATE download_tasks SET status = 'CANCELLED', error_msg = :reason, speed_bytes_per_sec = 0, updated_at = :updatedAt WHERE status IN ('QUEUED', 'DOWNLOADING')")
    suspend fun pauseAllActive(reason: String?, updatedAt: Long)

    @Query("UPDATE download_tasks SET status = 'QUEUED', error_msg = NULL, updated_at = :updatedAt WHERE status = 'CANCELLED' AND error_msg = '用户暂停'")
    suspend fun resumeAllPaused(updatedAt: Long)

    @Query("UPDATE download_tasks SET downloaded_bytes = :downloadedBytes, expected_size = :expectedSize, updated_at = :updatedAt WHERE id = :taskId")
    suspend fun updateProgress(
        taskId: Long,
        downloadedBytes: Long,
        expectedSize: Long,
        updatedAt: Long
    )

    @Query("UPDATE download_tasks SET downloaded_bytes = :downloadedBytes, expected_size = :expectedSize, speed_bytes_per_sec = :speedBytesPerSec, updated_at = :updatedAt WHERE id = :taskId")
    suspend fun updateProgressWithSpeed(
        taskId: Long,
        downloadedBytes: Long,
        expectedSize: Long,
        speedBytesPerSec: Long,
        updatedAt: Long
    )

    @Query("DELETE FROM download_tasks WHERE status = 'COMPLETED'")
    suspend fun clearCompleted(): Int

    @Query("DELETE FROM download_tasks WHERE status IN ('COMPLETED', 'FAILED', 'CANCELLED')")
    suspend fun clearFinished(): Int

    @Query("DELETE FROM download_tasks WHERE status = 'CANCELLED'")
    suspend fun deleteCancelled(): Int

    @Query("DELETE FROM download_tasks WHERE track_id IN (:trackIds)")
    suspend fun deleteByTrackIds(trackIds: List<Long>)

    @Query("DELETE FROM download_tasks WHERE id = :taskId")
    suspend fun deleteById(taskId: Long): Int

    @Query("SELECT * FROM download_tasks ORDER BY id ASC")
    suspend fun getAll(): List<DownloadTaskEntity>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insert(task: DownloadTaskEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(tasks: List<DownloadTaskEntity>)

    @Update
    suspend fun update(task: DownloadTaskEntity)

    @Query("UPDATE download_tasks SET status = 'QUEUED', retry_count = 0, error_msg = NULL, speed_bytes_per_sec = 0, updated_at = :updatedAt WHERE status = 'FAILED'")
    suspend fun retryAllFailed(updatedAt: Long)

    @Query("DELETE FROM download_tasks")
    suspend fun deleteAll()
}

data class SubjectStatsRow(
    val rootFolderName: String,
    val totalSec: Int
)

@Dao
interface PlayLogDao {
    @Insert
    suspend fun insert(log: PlayLogEntity): Long

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(logs: List<PlayLogEntity>)

    @Query("SELECT * FROM play_logs ORDER BY played_at DESC")
    suspend fun getAll(): List<PlayLogEntity>

    @Query("SELECT * FROM play_logs WHERE id = :id LIMIT 1")
    suspend fun getById(id: Long): PlayLogEntity?

    @Query("SELECT * FROM play_logs WHERE played_at >= :startMs AND played_at < :endMs ORDER BY played_at DESC, id DESC")
    suspend fun getBetween(startMs: Long, endMs: Long): List<PlayLogEntity>

    @Query(
        "SELECT * FROM play_logs WHERE track_id = :trackId AND completed = 0 " +
            "AND played_at >= :dayStartMs AND played_at < :dayEndMs " +
            "ORDER BY played_at DESC, id DESC LIMIT 1"
    )
    suspend fun findLatestUnfinishedInDay(trackId: Long, dayStartMs: Long, dayEndMs: Long): PlayLogEntity?

    /** 单次收听中途增量累加有效时长并刷新 ended_at */
    @Query("UPDATE play_logs SET effective_duration_sec = effective_duration_sec + :deltaSec, ended_at = :endedAtMs WHERE id = :id")
    suspend fun incrementDurationAndTouchEndedAt(id: Long, deltaSec: Int, endedAtMs: Long)

    /** 标记完播（幂等由调用方事务结合 completed 判断保证） */
    @Query("UPDATE play_logs SET completed = 1, ended_at = :endedAtMs WHERE id = :id")
    suspend fun markCompleted(id: Long, endedAtMs: Long)

    /** 账本单条记录手动补标/改标角色标签 */
    @Query("UPDATE play_logs SET role_ids_json = :roleIdsJson WHERE id = :logId")
    suspend fun updateRoleIds(logId: Long, roleIdsJson: String): Int

    /** 实时观察指定时间之后的账本（多角色今日进度用） */
    @Query("SELECT * FROM play_logs WHERE played_at >= :sinceEpochMs ORDER BY played_at DESC")
    fun observeSince(sinceEpochMs: Long): Flow<List<PlayLogEntity>>

    @Query("SELECT * FROM play_logs WHERE played_at >= :sinceEpochMs ORDER BY played_at DESC")
    suspend fun getSince(sinceEpochMs: Long): List<PlayLogEntity>

    @Query("DELETE FROM play_logs WHERE id = :id")
    suspend fun deleteById(id: Long): Int

    @Query("SELECT COALESCE(SUM(effective_duration_sec), 0) FROM play_logs WHERE played_at >= :sinceEpochMs")
    fun observeTotalSecondsSince(sinceEpochMs: Long): Flow<Int>

    @Query(
        "SELECT root_folder_name AS rootFolderName, COALESCE(SUM(effective_duration_sec), 0) AS totalSec " +
            "FROM play_logs WHERE played_at >= :sinceEpochMs GROUP BY root_folder_name ORDER BY totalSec DESC"
    )
    suspend fun getSubjectStatsSince(sinceEpochMs: Long): List<SubjectStatsRow>

    @Query("DELETE FROM play_logs")
    suspend fun deleteAll()
}
