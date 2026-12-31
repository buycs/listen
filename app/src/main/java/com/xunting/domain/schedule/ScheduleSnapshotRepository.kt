package com.xunting.domain.schedule

import com.xunting.data.db.ContinueDailySnapshotEntity
import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ModeWeekdayConfigEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.AppSettings
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.scheduler.SlotScheduler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.FlowPreview
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.debounce
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.stateIn
import java.time.LocalDateTime

/** 排课与控制状态统一快照（与播放进度完全隔离） */
data class ScheduleSnapshot(
    val control: ScheduleControlState = ScheduleControlState(),
    val configs: Map<ScheduleMode, Int> = emptyMap(),
    val slots: List<ScheduleSlotEntity> = emptyList(),
    val stepsBySlot: Map<Long, List<ScheduleStepEntity>> = emptyMap(),
    val plans: List<ListeningPlanEntity> = emptyList(),
    val continueDailySnapshots: List<ContinueDailySnapshotEntity> = emptyList(),
    val nextTriggerAt: LocalDateTime? = null,
    val nextSlotId: Long? = null,
    val settings: AppSettings = AppSettings(),
    val customModeName: String = XuntingPreferences.DEFAULT_CUSTOM_MODE_NAME,
    val scheduleSchemaVersion: Int = SCHEDULE_SCHEMA_VERSION_V2
) {
    /**
     * 高频字段（positionMs / updatedAt）不参与变更判定，
     * 避免 SEQ 心跳每 15 秒触发排课页与远端广播。
     * 自定义模式改名与 CUSTOM 星期配置（configs）均参与判定，保证双端立即同步。
     */
    fun contentKey(): ScheduleContentKey = ScheduleContentKey(
        control = control,
        configs = configs,
        slots = slots,
        stepsBySlot = stepsBySlot,
        plans = plans.map { it.copy(positionMs = 0L, updatedAt = 0L) },
        continueDailySnapshots = continueDailySnapshots,
        nextTriggerAt = nextTriggerAt,
        nextSlotId = nextSlotId,
        settings = settings,
        customModeName = customModeName,
        roles = settings.childRoles,
        scheduleSchemaVersion = scheduleSchemaVersion
    )
}

data class ScheduleContentKey(
    val control: ScheduleControlState,
    val configs: Map<ScheduleMode, Int>,
    val slots: List<ScheduleSlotEntity>,
    val stepsBySlot: Map<Long, List<ScheduleStepEntity>>,
    val plans: List<ListeningPlanEntity>,
    val continueDailySnapshots: List<ContinueDailySnapshotEntity>,
    val nextTriggerAt: LocalDateTime?,
    val nextSlotId: Long?,
    val settings: AppSettings,
    val customModeName: String,
    /** 多孩角色配置变更需立即触发双端同步 */
    val roles: List<com.xunting.data.model.ChildRole> = emptyList(),
    val scheduleSchemaVersion: Int = SCHEDULE_SCHEMA_VERSION_V2
)

private data class ScheduleDbBundle(
    val configs: List<ModeWeekdayConfigEntity>,
    val plans: List<ListeningPlanEntity>,
    val snapshots: List<ContinueDailySnapshotEntity>,
    val slots: List<ScheduleSlotEntity>,
    val steps: List<ScheduleStepEntity>
)

/**
 * 可注入数据源的聚合器（生产环境由 Room/DataStore 驱动，单测可直接喂 Flow）。
 */
@OptIn(FlowPreview::class)
class ScheduleSnapshotAggregator(
    configsFlow: Flow<List<ModeWeekdayConfigEntity>>,
    plansFlow: Flow<List<ListeningPlanEntity>>,
    snapshotsFlow: Flow<List<ContinueDailySnapshotEntity>>,
    slotsFlow: Flow<List<ScheduleSlotEntity>>,
    stepsFlow: Flow<List<ScheduleStepEntity>>,
    controlFlow: Flow<ScheduleControlState>,
    nextTriggerFlow: Flow<ScheduledSlotTrigger?>,
    settingsFlow: Flow<AppSettings>,
    ticker: Flow<Unit>,
    scope: CoroutineScope
) {
    private val dbFlow = combine(
        configsFlow, plansFlow, snapshotsFlow, slotsFlow, stepsFlow
    ) { configs, plans, snapshots, slots, steps ->
        ScheduleDbBundle(configs, plans, snapshots, slots, steps)
    }

    val snapshotFlow: StateFlow<ScheduleSnapshot> = combine(
        dbFlow,
        controlFlow,
        nextTriggerFlow,
        settingsFlow,
        ticker
    ) { db, control, nextTrigger, settings, _ ->
        // 旧库升级尚未落库 CUSTOM 行时也先合并默认四模式配置，保证快照与 UI 立即完整
        val mergedConfigs = LinkedHashMap<ScheduleMode, Int>()
        ScheduleModeResolver.defaultConfigs().forEach { mergedConfigs[it.mode] = it.weekdaysMask }
        db.configs.forEach { mergedConfigs[it.mode] = it.weekdaysMask }
        ScheduleSnapshot(
            control = control.clearedIfExpired(System.currentTimeMillis() / 1000L),
            configs = mergedConfigs,
            slots = db.slots,
            stepsBySlot = db.steps.groupBy { it.slotId },
            plans = db.plans,
            continueDailySnapshots = db.snapshots,
            nextTriggerAt = nextTrigger?.triggerAt,
            nextSlotId = nextTrigger?.slot?.id,
            settings = settings,
            customModeName = settings.customModeName
        )
    }
        .debounce(150L)
        .distinctUntilChanged { old, new -> old.contentKey() == new.contentKey() }
        .stateIn(scope, SharingStarted.Eagerly, ScheduleSnapshot())
}

/**
 * 单源响应式排课聚合流：
 * 5 张 Room 表 + DataStore 控制状态 + 单链闹钟 + 全局音量设置。
 * debounce(150) 合并多表事务写入；contentKey 过滤播放进度心跳。
 */
@OptIn(FlowPreview::class)
class ScheduleSnapshotRepository(
    db: XuntingDatabase,
    prefs: XuntingPreferences,
    scheduler: SlotScheduler,
    scope: CoroutineScope
) {
    private val controlRepository = ScheduleControlRepository(prefs)

    /** 暂停到期不会产生 DataStore 写入，用低频 ticker 让 UI/广播状态自然刷新 */
    private val clockTicker: Flow<Unit> = flow {
        while (true) {
            emit(Unit)
            delay(30_000L)
        }
    }

    private val aggregator = ScheduleSnapshotAggregator(
        configsFlow = db.modeWeekdayConfigDao().observeAll(),
        plansFlow = db.listeningPlanDao().observeAll(),
        snapshotsFlow = db.continueDailySnapshotDao().observeAll(),
        slotsFlow = db.scheduleSlotDao().observeAll(),
        stepsFlow = db.scheduleStepDao().observeAll(),
        controlFlow = controlRepository.observe(),
        nextTriggerFlow = scheduler.nextTrigger,
        settingsFlow = prefs.settingsFlow,
        ticker = clockTicker,
        scope = scope
    )

    val snapshotFlow: StateFlow<ScheduleSnapshot> = aggregator.snapshotFlow
}
