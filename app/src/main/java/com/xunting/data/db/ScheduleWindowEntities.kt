package com.xunting.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.ForeignKey
import androidx.room.Index
import androidx.room.PrimaryKey
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleTable
import kotlinx.serialization.Serializable

/**
 * 排课模式与共享进度模型：
 * - 新版（v2）双课表容器：REGULAR（常规课表，由每条时段 daysOfWeek 控制星期）/ HOLIDAY（假期课表）；
 * - 保留旧版四模式（SCHOOL_DAY / REST_DAY / CUSTOM / LONG_HOLIDAY）仅作历史反序列化、统一迁移器输入与过渡编译。
 */

/** 排课容器枚举（新代码统一使用 REGULAR / HOLIDAY；旧枚举仅用于兼容迁移） */
@Serializable
enum class ScheduleMode {
    SCHOOL_DAY,
    REST_DAY,
    CUSTOM,
    LONG_HOLIDAY,
    REGULAR,
    HOLIDAY;

    /** 映射为新版两套课表枚举；旧版四模式返回 null */
    fun toScheduleTableOrNull(): ScheduleTable? = when (this) {
        REGULAR -> ScheduleTable.REGULAR
        HOLIDAY -> ScheduleTable.HOLIDAY
        else -> null
    }

    /** 是否为待迁移的旧版四模式 */
    fun isLegacyMode(): Boolean =
        this == SCHOOL_DAY || this == REST_DAY || this == CUSTOM || this == LONG_HOLIDAY

    companion object {
        /** 新版两套课表 */
        val DUAL_TABLES: List<ScheduleMode> = listOf(REGULAR, HOLIDAY)

        /** 旧版四模式（仅用于迁移与历史单测兼容） */
        val LEGACY_MODES: List<ScheduleMode> = listOf(SCHOOL_DAY, REST_DAY, CUSTOM, LONG_HOLIDAY)
    }
}

/**
 * 模式星期配置：固定 4 行，主键 mode；上学日/休息日/自定义三方互斥，长假期独立。
 */
@Entity(tableName = "mode_weekday_configs")
@Serializable
data class ModeWeekdayConfigEntity(
    @PrimaryKey
    val mode: ScheduleMode,
    @ColumnInfo(name = "weekdays_mask")
    val weekdaysMask: Int
)

/**
 * 共享熏听计划：进度与播放模式参数的唯一真相源。
 */
@Entity(tableName = "listening_plans")
@Serializable
data class ListeningPlanEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val name: String,
    @ColumnInfo(name = "source_uri")
    val sourceUri: String,
    /** 显式来源：LOCAL 纯本地离线 / NETDISK 网盘（播放时允许优先读完整本地镜像缓存） */
    @ColumnInfo(name = "source", defaultValue = "'LOCAL'")
    val source: String = com.xunting.data.model.LibrarySource.LOCAL,
    /** 播放内容：整个目录 / 按序号范围 / 勾选指定音频 */
    @ColumnInfo(name = "target_type")
    val targetType: String = TargetType.FOLDER,
    @ColumnInfo(name = "range_start")
    val rangeStart: Int? = null,
    @ColumnInfo(name = "range_end")
    val rangeEnd: Int? = null,
    /** 勾选音频的 id 列表（JSON 数组，按播放顺序） */
    @ColumnInfo(name = "track_ids_json")
    val trackIdsJson: String? = null,
    @ColumnInfo(name = "play_mode")
    val playMode: String = PlaybackMode.ALL,
    @ColumnInfo(name = "window_size")
    val windowSize: Int = 3,
    @ColumnInfo(name = "step_size")
    val stepSize: Int = 1,
    @ColumnInfo(name = "window_advance")
    val windowAdvance: String = WindowAdvance.DAILY,
    /** 滑动窗口按日推进时，每 N 个实际播放日推进 1 步 */
    @ColumnInfo(name = "advance_every_n_days")
    val advanceEveryNDays: Int = 1,
    /** 当前窗口已累计的实际播放天数（用于 N 天推进） */
    @ColumnInfo(name = "window_played_days")
    val windowPlayedDays: Int = 0,
    /** 当日未播完时，下一次触发同一计划是否接力剩余队列 */
    @ColumnInfo(name = "continue_daily")
    val continueDaily: Boolean = false,
    @ColumnInfo(name = "old_track_repeat")
    val oldTrackRepeat: Int = 1,
    @ColumnInfo(name = "new_track_repeat")
    val newTrackRepeat: Int = 1,
    @ColumnInfo(name = "cursor_index")
    val cursorIndex: Int = 0,
    @ColumnInfo(name = "position_ms")
    val positionMs: Long = 0L,
    @ColumnInfo(name = "ebbinghaus_day_index")
    val ebbinghausDayIndex: Int = 0,
    /** 艾宾浩斯等模式的附加参数（JSON，沿用旧 ModeParams 结构） */
    @ColumnInfo(name = "mode_params_json")
    val modeParamsJson: String? = null,
    @ColumnInfo(name = "last_played_date")
    val lastPlayedDate: String? = null,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L
)

/**
 * 时间槽：某课表下的一个触发时刻；
 * - 移除旧版 UNIQUE(mode, start_time) 限制，允许同课表内同 HH:mm 但 daysOfWeek 互斥的时段共存；
 * - 业务层由 ScheduleMutationKernel 统一执行精确星期交集冲突校验与扣减。
 */
@Entity(
    tableName = "schedule_slots",
    indices = [
        Index(value = ["mode", "start_time"]),
        Index(value = ["mode"])
    ]
)
@Serializable
data class ScheduleSlotEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    val mode: ScheduleMode,
    @ColumnInfo(name = "start_time")
    val startTime: String,
    val label: String = "",
    val enabled: Boolean = true,
    /** 本时间槽的外放音量覆盖（0-100，null = 跟随全局） */
    @ColumnInfo(name = "speaker_vol_override")
    val speakerVolOverride: Int? = null,
    /** 本时间槽的耳机音量上限覆盖（0-100，null = 跟随全局） */
    @ColumnInfo(name = "headset_vol_override")
    val headsetVolOverride: Int? = null,
    /** ISO 生效星期集合（1=周一 ... 7=周日），持久化为去重升序逗号串，默认全周兜底 */
    @ColumnInfo(name = "days_of_week", defaultValue = "'1,2,3,4,5,6,7'")
    val daysOfWeek: List<Int> = ScheduleDaysOfWeek.ALL_DAYS
)

/**
 * 串播步骤：隶属时间槽，指向共享计划；删除时间槽时级联删除。
 */
@Entity(
    tableName = "schedule_steps",
    foreignKeys = [
        ForeignKey(
            entity = ScheduleSlotEntity::class,
            parentColumns = ["id"],
            childColumns = ["slot_id"],
            onDelete = ForeignKey.CASCADE
        )
    ],
    indices = [
        Index(value = ["slot_id"]),
        Index(value = ["plan_id"])
    ]
)
@Serializable
data class ScheduleStepEntity(
    @PrimaryKey(autoGenerate = true)
    val id: Long = 0,
    @ColumnInfo(name = "slot_id")
    val slotId: Long,
    @ColumnInfo(name = "order_index")
    val orderIndex: Int,
    @ColumnInfo(name = "plan_id")
    val planId: Long,
    /** 结束条件：整体轮数 / 单曲遍数 / 按时长（互斥，见 StepStopType） */
    @ColumnInfo(name = "stop_type")
    val stopType: String = StepStopType.BY_DURATION,
    @ColumnInfo(name = "repeat_count")
    val repeatCount: Int = 1,
    @ColumnInfo(name = "duration_limit_min")
    val durationLimitMin: Int = 0,
    /** 按轮数/单曲遍数结束时的安全兜底时长（分钟，null = 不限） */
    @ColumnInfo(name = "max_duration_min")
    val maxDurationMin: Int? = null,
    /** 步骤倍速；null = 跟随目录默认倍速，非 null 为显式覆写（1.0 也是显式原速） */
    val speed: Float? = null,
    val enabled: Boolean = true,
    /** 步骤级精听参数（stepSpeeds / gapMs，沿用旧 ModeParams 结构） */
    @ColumnInfo(name = "mode_params_json")
    val modeParamsJson: String? = null,
    /** 步骤关联的听众角色标签（JSON 字符串数组，如 ["r_1","r_2"]；空为 "[]"） */
    @ColumnInfo(name = "role_ids_json", defaultValue = "'[]'")
    val roleIdsJson: String = "[]"
)

/**
 * 当日接力快照：按计划保存今日剩余播放队列（planId 主键，跨步骤共享）。
 */
@Entity(tableName = "continue_daily_snapshots")
@Serializable
data class ContinueDailySnapshotEntity(
    @PrimaryKey
    @ColumnInfo(name = "plan_id")
    val planId: Long,
    @ColumnInfo(name = "snapshot_date")
    val snapshotDate: String,
    @ColumnInfo(name = "units_json")
    val unitsJson: String,
    @ColumnInfo(name = "updated_at")
    val updatedAt: Long = 0L
)
