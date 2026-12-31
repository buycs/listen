package com.xunting.data.db

import android.content.Context
import android.util.Log
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.TypeConverters
import androidx.room.migration.Migration
import androidx.room.withTransaction
import androidx.sqlite.db.SupportSQLiteDatabase
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.schedule.LegacyScheduleMigrationInput
import com.xunting.domain.schedule.LegacyScheduleMigrator
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleDaysOfWeekConverters
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

@Database(
    entities = [
        FolderEntity::class,
        TrackEntity::class,
        StrategyStateEntity::class,
        CloudSourceEntity::class,
        DownloadTaskEntity::class,
        PlayLogEntity::class,
        // 调度与共享进度模型（v16 起：REGULAR/HOLIDAY 两套课表 + days_of_week）
        ModeWeekdayConfigEntity::class,
        ListeningPlanEntity::class,
        ScheduleSlotEntity::class,
        ScheduleStepEntity::class,
        ContinueDailySnapshotEntity::class
    ],
    version = 16,
    exportSchema = true
)
@TypeConverters(ScheduleDaysOfWeekConverters::class)
abstract class XuntingDatabase : RoomDatabase() {
    abstract fun folderDao(): FolderDao
    abstract fun trackDao(): TrackDao
    abstract fun strategyStateDao(): StrategyStateDao
    abstract fun cloudSourceDao(): CloudSourceDao
    abstract fun downloadTaskDao(): DownloadTaskDao
    abstract fun playLogDao(): PlayLogDao

    // 新调度模型
    abstract fun modeWeekdayConfigDao(): ModeWeekdayConfigDao
    abstract fun listeningPlanDao(): ListeningPlanDao
    abstract fun scheduleSlotDao(): ScheduleSlotDao
    abstract fun scheduleStepDao(): ScheduleStepDao
    abstract fun continueDailySnapshotDao(): ContinueDailySnapshotDao

    companion object {
        private const val DB_NAME = "xunting.db"
        private const val TAG = "XuntingDatabase"

        @Volatile
        private var INSTANCE: XuntingDatabase? = null

        fun getInstance(context: Context): XuntingDatabase {
            return INSTANCE ?: synchronized(this) {
                INSTANCE ?: buildDatabase(context.applicationContext).also { INSTANCE = it }
            }
        }

        private val seedMutex = Mutex()

        /** 多孩角色标签：schedule_steps 与 play_logs 新增 role_ids_json，旧数据默认回退 "[]" */
        val MIGRATION_13_14 = object : Migration(13, 14) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE schedule_steps ADD COLUMN role_ids_json TEXT NOT NULL DEFAULT '[]'"
                )
                db.execSQL(
                    "ALTER TABLE play_logs ADD COLUMN role_ids_json TEXT NOT NULL DEFAULT '[]'"
                )
            }
        }

        /**
         * 资源库来源双隔离 + 下载任务状态机升级：
         * - folders/tracks/listening_plans 新增显式 source（LOCAL/NETDISK）；
         * - folders 唯一键改为 (source, relative_path)，允许本地与网盘同层级目录物理隔离；
         * - download_tasks 补齐任务字段并迁移旧 PENDING/PAUSED/DONE 状态。
         */
        val MIGRATION_14_15 = object : Migration(14, 15) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE folders ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'")
                db.execSQL("ALTER TABLE tracks ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'")
                db.execSQL("ALTER TABLE listening_plans ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'")

                // 旧曲目来源：有 remote_path 的均为网盘元数据/缓存；无 remote_path 的为纯本地
                db.execSQL("UPDATE tracks SET source = 'NETDISK' WHERE remote_path IS NOT NULL AND TRIM(remote_path) != ''")
                // 旧目录来源：含任一纯本地曲目的混合目录归 LOCAL；无本地曲目但带网盘元数据的归 NETDISK
                db.execSQL(
                    """
                    UPDATE folders SET source = 'NETDISK'
                    WHERE NOT EXISTS (
                        SELECT 1 FROM tracks t WHERE t.folder_id = folders.id AND t.source = 'LOCAL'
                    ) AND (
                        source_id IS NOT NULL OR (remote_path IS NOT NULL AND TRIM(remote_path) != '')
                    )
                    """.trimIndent()
                )
                // 旧计划来源：优先按目录来源归类（兼容正反斜杠与首尾斜杠）；混合目录（已归 LOCAL）保持 LOCAL
                db.execSQL(
                    """
                    UPDATE listening_plans SET source = 'NETDISK'
                    WHERE EXISTS (
                        SELECT 1 FROM folders f
                        WHERE f.source = 'NETDISK'
                          AND TRIM(REPLACE(f.relative_path, '\', '/'), '/') =
                              TRIM(REPLACE(listening_plans.source_uri, '\', '/'), '/')
                    )
                    """.trimIndent()
                )
                db.execSQL("DROP INDEX IF EXISTS `index_folders_relative_path`")
                db.execSQL(
                    "CREATE UNIQUE INDEX IF NOT EXISTS `index_folders_source_relative_path` ON `folders` (`source`, `relative_path`)"
                )

                // 下载任务新字段与状态机迁移
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN title TEXT NOT NULL DEFAULT ''")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN completed_files INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN total_files INTEGER NOT NULL DEFAULT 1")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN speed_bytes_per_sec INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE download_tasks ADD COLUMN updated_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE download_tasks SET status = 'QUEUED' WHERE status IN ('PENDING', 'PAUSED')")
                db.execSQL("UPDATE download_tasks SET status = 'COMPLETED' WHERE status = 'DONE'")
                db.execSQL("UPDATE download_tasks SET title = remote_path WHERE title = ''")
                db.execSQL("UPDATE download_tasks SET updated_at = created_at WHERE updated_at = 0")
            }
        }

        /**
         * 排课重构（v15 -> v16）：两套课表（REGULAR / HOLIDAY）+ 时段级 `days_of_week`。
         * - 复用唯一纯逻辑迁移器 [LegacyScheduleMigrator.migrate]，严禁维护第二套 SQL 迁移逻辑；
         * - 兼容缺失 `days_of_week` 列及异常空值兜底 `[1..7]`；
         * - 先读出全部数据再重建 `schedule_slots` 与 `schedule_steps`（移除 UNIQUE(mode, start_time)），
         *   防止重建父表时触发外键 ON DELETE CASCADE 误删步骤。
         */
        val MIGRATION_15_16 = object : Migration(15, 16) {
            override fun migrate(db: SupportSQLiteDatabase) {
                val hasDaysColumn = hasColumn(db, "schedule_slots", "days_of_week")

                // 1. 读取旧周映射配置
                val weekdayConfigs = mutableListOf<ModeWeekdayConfigEntity>()
                db.query("SELECT mode, weekdays_mask FROM mode_weekday_configs").use { cursor ->
                    while (cursor.moveToNext()) {
                        val modeName = cursor.getString(0) ?: continue
                        val mode = runCatching { ScheduleMode.valueOf(modeName) }.getOrNull() ?: continue
                        val mask = cursor.getInt(1)
                        weekdayConfigs += ModeWeekdayConfigEntity(mode = mode, weekdaysMask = mask)
                    }
                }

                // 2. 读取旧时段（兼容缺失 days_of_week 列）
                val slotQuery = if (hasDaysColumn) {
                    "SELECT id, mode, start_time, label, enabled, speaker_vol_override, headset_vol_override, days_of_week FROM schedule_slots ORDER BY id ASC"
                } else {
                    "SELECT id, mode, start_time, label, enabled, speaker_vol_override, headset_vol_override FROM schedule_slots ORDER BY id ASC"
                }
                val oldSlots = mutableListOf<ScheduleSlotEntity>()
                db.query(slotQuery).use { cursor ->
                    while (cursor.moveToNext()) {
                        val id = cursor.getLong(0)
                        val modeName = cursor.getString(1) ?: continue
                        val mode = runCatching { ScheduleMode.valueOf(modeName) }.getOrNull() ?: continue
                        val startTime = cursor.getString(2) ?: "08:00"
                        val label = cursor.getString(3) ?: ""
                        val enabled = cursor.getInt(4) != 0
                        val speakerVol = if (cursor.isNull(5)) null else cursor.getInt(5)
                        val headsetVol = if (cursor.isNull(6)) null else cursor.getInt(6)
                        val days = if (hasDaysColumn && !cursor.isNull(7)) {
                            ScheduleDaysOfWeek.parseStorageString(cursor.getString(7))
                        } else {
                            ScheduleDaysOfWeek.ALL_DAYS
                        }
                        oldSlots += ScheduleSlotEntity(
                            id = id,
                            mode = mode,
                            startTime = startTime,
                            label = label,
                            enabled = enabled,
                            speakerVolOverride = speakerVol,
                            headsetVolOverride = headsetVol,
                            daysOfWeek = days
                        )
                    }
                }

                // 3. 读取旧步骤
                val oldSteps = mutableListOf<ScheduleStepEntity>()
                db.query(
                    """
                    SELECT id, slot_id, order_index, plan_id, stop_type, repeat_count,
                           duration_limit_min, max_duration_min, speed, enabled,
                           mode_params_json, role_ids_json
                    FROM schedule_steps
                    ORDER BY id ASC
                    """.trimIndent()
                ).use { cursor ->
                    while (cursor.moveToNext()) {
                        oldSteps += ScheduleStepEntity(
                            id = cursor.getLong(0),
                            slotId = cursor.getLong(1),
                            orderIndex = cursor.getInt(2),
                            planId = cursor.getLong(3),
                            stopType = cursor.getString(4) ?: StepStopType.BY_DURATION,
                            repeatCount = cursor.getInt(5),
                            durationLimitMin = cursor.getInt(6),
                            maxDurationMin = if (cursor.isNull(7)) null else cursor.getInt(7),
                            speed = if (cursor.isNull(8)) null else cursor.getFloat(8),
                            enabled = cursor.getInt(9) != 0,
                            modeParamsJson = if (cursor.isNull(10)) null else cursor.getString(10),
                            roleIdsJson = if (cursor.isNull(11)) "[]" else (cursor.getString(11) ?: "[]")
                        )
                    }
                }

                // 4. 调用唯一统一迁移器执行语义转换（长假接管开关存于 DataStore，不改表结构）
                val migrated = LegacyScheduleMigrator.migrate(
                    LegacyScheduleMigrationInput(
                        slots = oldSlots,
                        steps = oldSteps,
                        weekdayConfigs = weekdayConfigs,
                        legacyLongHolidayEnabled = false
                    )
                )

                // 5. 先删除子表再重建父表，杜绝外键 ON DELETE CASCADE 误删步骤
                db.execSQL("DROP TABLE IF EXISTS schedule_steps")
                db.execSQL("DROP TABLE IF EXISTS schedule_slots")

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `schedule_slots` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `mode` TEXT NOT NULL,
                        `start_time` TEXT NOT NULL,
                        `label` TEXT NOT NULL,
                        `enabled` INTEGER NOT NULL,
                        `speaker_vol_override` INTEGER,
                        `headset_vol_override` INTEGER,
                        `days_of_week` TEXT NOT NULL DEFAULT '1,2,3,4,5,6,7'
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_schedule_slots_mode_start_time` ON `schedule_slots` (`mode`, `start_time`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_schedule_slots_mode` ON `schedule_slots` (`mode`)"
                )

                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS `schedule_steps` (
                        `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        `slot_id` INTEGER NOT NULL,
                        `order_index` INTEGER NOT NULL,
                        `plan_id` INTEGER NOT NULL,
                        `stop_type` TEXT NOT NULL,
                        `repeat_count` INTEGER NOT NULL,
                        `duration_limit_min` INTEGER NOT NULL,
                        `max_duration_min` INTEGER,
                        `speed` REAL,
                        `enabled` INTEGER NOT NULL,
                        `mode_params_json` TEXT,
                        `role_ids_json` TEXT NOT NULL DEFAULT '[]',
                        FOREIGN KEY(`slot_id`) REFERENCES `schedule_slots`(`id`)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """.trimIndent()
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_schedule_steps_slot_id` ON `schedule_steps` (`slot_id`)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_schedule_steps_plan_id` ON `schedule_steps` (`plan_id`)"
                )

                // 6. 参数化写入迁移结果
                val converters = ScheduleDaysOfWeekConverters()
                migrated.slots.forEach { slot ->
                    db.execSQL(
                        """
                        INSERT INTO schedule_slots (
                            id, mode, start_time, label, enabled,
                            speaker_vol_override, headset_vol_override, days_of_week
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any?>(
                            slot.id,
                            slot.mode.name,
                            slot.startTime,
                            slot.label,
                            if (slot.enabled) 1 else 0,
                            slot.speakerVolOverride,
                            slot.headsetVolOverride,
                            converters.fromDaysList(slot.daysOfWeek)
                        )
                    )
                }
                migrated.steps.forEach { step ->
                    db.execSQL(
                        """
                        INSERT INTO schedule_steps (
                            id, slot_id, order_index, plan_id, stop_type, repeat_count,
                            duration_limit_min, max_duration_min, speed, enabled,
                            mode_params_json, role_ids_json
                        ) VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)
                        """.trimIndent(),
                        arrayOf<Any?>(
                            step.id,
                            step.slotId,
                            step.orderIndex,
                            step.planId,
                            step.stopType,
                            step.repeatCount,
                            step.durationLimitMin,
                            step.maxDurationMin,
                            step.speed,
                            if (step.enabled) 1 else 0,
                            step.modeParamsJson,
                            step.roleIdsJson
                        )
                    )
                }

                // 7. 防呆兜底：任何异常空值一律修正为每天
                db.execSQL(
                    "UPDATE schedule_slots SET days_of_week = '${ScheduleDaysOfWeek.ALL_CSV}' WHERE days_of_week IS NULL OR TRIM(days_of_week) = ''"
                )
            }

            private fun hasColumn(db: SupportSQLiteDatabase, table: String, column: String): Boolean {
                db.query("PRAGMA table_info(`$table`)").use { cursor ->
                    val nameIdx = cursor.getColumnIndex("name")
                    while (cursor.moveToNext()) {
                        val colName = if (nameIdx >= 0) cursor.getString(nameIdx) else cursor.getString(1)
                        if (colName.equals(column, ignoreCase = true)) return true
                    }
                }
                return false
            }
        }

        /** 账本按单次收听合并更新：新增 ended_at 与 completed（历史日志已入账并累加过 play_count，迁移为已完成） */
        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE play_logs ADD COLUMN ended_at INTEGER NOT NULL DEFAULT 0")
                db.execSQL("ALTER TABLE play_logs ADD COLUMN completed INTEGER NOT NULL DEFAULT 0")
                db.execSQL("UPDATE play_logs SET completed = 1")
            }
        }

        /** 步骤倍速改为可空：null 表示跟随目录默认，旧数据中的 1.0 按“未覆写”迁移为 NULL */
        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS schedule_steps_new (
                        id INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                        slot_id INTEGER NOT NULL,
                        order_index INTEGER NOT NULL,
                        plan_id INTEGER NOT NULL,
                        stop_type TEXT NOT NULL,
                        repeat_count INTEGER NOT NULL,
                        duration_limit_min INTEGER NOT NULL,
                        max_duration_min INTEGER,
                        speed REAL,
                        enabled INTEGER NOT NULL,
                        mode_params_json TEXT,
                        FOREIGN KEY(slot_id) REFERENCES schedule_slots(id)
                            ON UPDATE NO ACTION ON DELETE CASCADE
                    )
                    """
                )
                db.execSQL(
                    """
                    INSERT INTO schedule_steps_new (
                        id, slot_id, order_index, plan_id, stop_type, repeat_count,
                        duration_limit_min, max_duration_min, speed, enabled, mode_params_json
                    )
                    SELECT id, slot_id, order_index, plan_id, stop_type, repeat_count,
                           duration_limit_min, max_duration_min,
                           CASE WHEN speed IS NULL OR ABS(speed - 1.0) < 0.001 THEN NULL ELSE speed END,
                           enabled, mode_params_json
                    FROM schedule_steps
                    """
                )
                db.execSQL("DROP TABLE schedule_steps")
                db.execSQL("ALTER TABLE schedule_steps_new RENAME TO schedule_steps")
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_schedule_steps_slot_id ON schedule_steps(slot_id)"
                )
                db.execSQL(
                    "CREATE INDEX IF NOT EXISTS index_schedule_steps_plan_id ON schedule_steps(plan_id)"
                )
            }
        }

        /** 当日接力快照与步骤级精听参数 */
        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE listening_plans ADD COLUMN continue_daily INTEGER NOT NULL DEFAULT 0"
                )
                db.execSQL("ALTER TABLE schedule_steps ADD COLUMN mode_params_json TEXT")
                db.execSQL(
                    """
                    CREATE TABLE IF NOT EXISTS continue_daily_snapshots (
                        plan_id INTEGER NOT NULL PRIMARY KEY,
                        snapshot_date TEXT NOT NULL,
                        units_json TEXT NOT NULL,
                        updated_at INTEGER NOT NULL DEFAULT 0
                    )
                    """
                )
            }
        }

        /** 滑动窗口每 N 天推进 */
        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE listening_plans ADD COLUMN advance_every_n_days INTEGER NOT NULL DEFAULT 1"
                )
                db.execSQL(
                    "ALTER TABLE listening_plans ADD COLUMN window_played_days INTEGER NOT NULL DEFAULT 0"
                )
            }
        }

        /** 步骤安全兜底时长 */
        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE schedule_steps ADD COLUMN max_duration_min INTEGER")
            }
        }

        /** 时间槽音量覆盖 */
        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL("ALTER TABLE schedule_slots ADD COLUMN speaker_vol_override INTEGER")
                db.execSQL("ALTER TABLE schedule_slots ADD COLUMN headset_vol_override INTEGER")
            }
        }

        /** 计划内容选择：整目录 / 按序号 / 勾选音频 */
        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE listening_plans ADD COLUMN target_type TEXT NOT NULL DEFAULT 'FOLDER'"
                )
                db.execSQL("ALTER TABLE listening_plans ADD COLUMN range_start INTEGER")
                db.execSQL("ALTER TABLE listening_plans ADD COLUMN range_end INTEGER")
                db.execSQL("ALTER TABLE listening_plans ADD COLUMN track_ids_json TEXT")
            }
        }

        /** 步骤结束条件拆分：旧数据有按分钟的归为按时长，否则归为整体轮数 */
        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(db: SupportSQLiteDatabase) {
                db.execSQL(
                    "ALTER TABLE schedule_steps ADD COLUMN stop_type TEXT NOT NULL DEFAULT 'BY_DURATION'"
                )
                db.execSQL(
                    "UPDATE schedule_steps SET stop_type = 'BY_ROUNDS' WHERE duration_limit_min <= 0"
                )
            }
        }

        /**
         * 一次性修正：旧版把任何播放错误（包括与音频文件无关的瞬时运行时错误）都标记为「疑似损坏」，
         * 历史标记不可信，升级后全部清零；确有问题的文件会在下次播放失败时被重新标记
         */
        suspend fun clearCorruptedFlagsOnce(database: XuntingDatabase, prefs: XuntingPreferences) {
            if (prefs.isCorruptedFlagResetDone()) return
            runCatching {
                val cleared = database.withTransaction { database.trackDao().clearAllCorruptedFlags() }
                prefs.markCorruptedFlagResetDone()
                Log.i(TAG, "已清零 $cleared 个「疑似损坏」标记")
            }.onFailure { Log.w(TAG, "清零「疑似损坏」标记失败", it) }
        }

        private fun buildDatabase(appContext: Context): XuntingDatabase {
            return Room.databaseBuilder(appContext, XuntingDatabase::class.java, DB_NAME)
                .addMigrations(
                    MIGRATION_5_6,
                    MIGRATION_6_7,
                    MIGRATION_7_8,
                    MIGRATION_8_9,
                    MIGRATION_9_10,
                    MIGRATION_10_11,
                    MIGRATION_11_12,
                    MIGRATION_12_13,
                    MIGRATION_13_14,
                    MIGRATION_14_15,
                    MIGRATION_15_16
                )
                .build()
        }

        /**
         * 首次启动时串行幂等预置默认本机 OpenList WebDAV 源
         */
        suspend fun seedDefaults(database: XuntingDatabase) = seedMutex.withLock {
            database.withTransaction {
                val cloudSourceDao = database.cloudSourceDao()
                if (cloudSourceDao.getAll().isEmpty()) {
                    cloudSourceDao.insert(
                        CloudSourceEntity(
                            type = "WEBDAV",
                            name = "本机 OpenList",
                            baseUrl = "http://127.0.0.1:5244/dav",
                            username = "",
                            password = "",
                            enabled = 1
                        )
                    )
                }
            }
        }
    }
}
