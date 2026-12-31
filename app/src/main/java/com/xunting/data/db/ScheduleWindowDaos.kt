package com.xunting.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Update
import kotlinx.coroutines.flow.Flow

/**
 * 三模式调度与共享进度模型的 DAO（SPEC_SCHEDULE_WINDOW.md 第 1 节）。
 */

@Dao
interface ModeWeekdayConfigDao {
    @Query("SELECT * FROM mode_weekday_configs")
    suspend fun getAll(): List<ModeWeekdayConfigEntity>

    @Query("SELECT * FROM mode_weekday_configs")
    fun observeAll(): Flow<List<ModeWeekdayConfigEntity>>

    @Query("SELECT * FROM mode_weekday_configs WHERE mode = :mode")
    suspend fun get(mode: ScheduleMode): ModeWeekdayConfigEntity?

    /** 幂等预置：已存在的模式不会被覆盖 */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnore(rows: List<ModeWeekdayConfigEntity>)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(row: ModeWeekdayConfigEntity)

    @Query("UPDATE mode_weekday_configs SET weekdays_mask = :mask WHERE mode = :mode")
    suspend fun updateMask(mode: ScheduleMode, mask: Int)

    @Query("DELETE FROM mode_weekday_configs")
    suspend fun deleteAll()
}

@Dao
interface ListeningPlanDao {
    @Query("SELECT * FROM listening_plans ORDER BY updated_at DESC")
    suspend fun getAll(): List<ListeningPlanEntity>

    @Query("SELECT * FROM listening_plans ORDER BY updated_at DESC")
    fun observeAll(): Flow<List<ListeningPlanEntity>>

    @Query("SELECT * FROM listening_plans WHERE id = :id")
    suspend fun getById(id: Long): ListeningPlanEntity?

    @Insert
    suspend fun insert(plan: ListeningPlanEntity): Long

    @Insert
    suspend fun insertAll(plans: List<ListeningPlanEntity>)

    @Update
    suspend fun update(plan: ListeningPlanEntity)

    @Query("DELETE FROM listening_plans WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("SELECT COUNT(*) FROM schedule_steps WHERE plan_id = :planId")
    suspend fun countReferences(planId: Long): Int

    @Query("DELETE FROM listening_plans")
    suspend fun deleteAll()
}

@Dao
interface ContinueDailySnapshotDao {
    @Query("SELECT * FROM continue_daily_snapshots")
    suspend fun getAll(): List<ContinueDailySnapshotEntity>

    @Query("SELECT * FROM continue_daily_snapshots WHERE plan_id = :planId")
    suspend fun getByPlan(planId: Long): ContinueDailySnapshotEntity?

    @Query("SELECT * FROM continue_daily_snapshots")
    fun observeAll(): Flow<List<ContinueDailySnapshotEntity>>

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(snapshot: ContinueDailySnapshotEntity)

    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun insertAll(snapshots: List<ContinueDailySnapshotEntity>)

    @Query("DELETE FROM continue_daily_snapshots WHERE plan_id = :planId")
    suspend fun deleteByPlan(planId: Long)

    @Query("DELETE FROM continue_daily_snapshots")
    suspend fun deleteAll()
}

@Dao
interface ScheduleSlotDao {
    @Query("SELECT * FROM schedule_slots ORDER BY mode ASC, start_time ASC")
    suspend fun getAll(): List<ScheduleSlotEntity>

    @Query("SELECT * FROM schedule_slots ORDER BY mode ASC, start_time ASC")
    fun observeAll(): Flow<List<ScheduleSlotEntity>>

    @Query("SELECT * FROM schedule_slots WHERE mode = :mode ORDER BY start_time ASC")
    suspend fun getByMode(mode: ScheduleMode): List<ScheduleSlotEntity>

    @Query("SELECT * FROM schedule_slots WHERE mode = :mode AND start_time = :startTime LIMIT 1")
    suspend fun find(mode: ScheduleMode, startTime: String): ScheduleSlotEntity?

    /** 同课表同时间可能存在多条星期互斥时段，按 id 升序返回全部匹配项 */
    @Query("SELECT * FROM schedule_slots WHERE mode = :mode AND start_time = :startTime ORDER BY id ASC")
    suspend fun findByModeAndStartTime(mode: ScheduleMode, startTime: String): List<ScheduleSlotEntity>

    @Query("SELECT * FROM schedule_slots WHERE id = :id")
    suspend fun getById(id: Long): ScheduleSlotEntity?

    @Insert
    suspend fun insert(slot: ScheduleSlotEntity): Long

    @Insert
    suspend fun insertAll(slots: List<ScheduleSlotEntity>)

    @Update
    suspend fun update(slot: ScheduleSlotEntity)

    @Query("DELETE FROM schedule_slots WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM schedule_slots")
    suspend fun deleteAll()
}

@Dao
interface ScheduleStepDao {
    @Query("SELECT * FROM schedule_steps ORDER BY slot_id ASC, order_index ASC")
    suspend fun getAll(): List<ScheduleStepEntity>

    @Query("SELECT * FROM schedule_steps ORDER BY slot_id ASC, order_index ASC")
    fun observeAll(): Flow<List<ScheduleStepEntity>>

    @Query("SELECT * FROM schedule_steps WHERE slot_id = :slotId ORDER BY order_index ASC")
    suspend fun getBySlot(slotId: Long): List<ScheduleStepEntity>

    @Query("SELECT * FROM schedule_steps WHERE id = :id")
    suspend fun getById(id: Long): ScheduleStepEntity?

    @Insert
    suspend fun insert(step: ScheduleStepEntity): Long

    @Insert
    suspend fun insertAll(steps: List<ScheduleStepEntity>)

    @Update
    suspend fun update(step: ScheduleStepEntity)

    @Query("UPDATE schedule_steps SET slot_id = :slotId, order_index = :orderIndex WHERE id = :id")
    suspend fun move(id: Long, slotId: Long, orderIndex: Int)

    @Query("DELETE FROM schedule_steps WHERE id = :id")
    suspend fun deleteById(id: Long)

    @Query("DELETE FROM schedule_steps WHERE slot_id = :slotId")
    suspend fun deleteBySlot(slotId: Long)

    @Query("DELETE FROM schedule_steps WHERE plan_id = :planId")
    suspend fun deleteByPlan(planId: Long)

    @Query("SELECT COUNT(*) FROM schedule_steps WHERE plan_id = :planId")
    suspend fun countByPlan(planId: Long): Int

    @Query("DELETE FROM schedule_steps")
    suspend fun deleteAll()
}
