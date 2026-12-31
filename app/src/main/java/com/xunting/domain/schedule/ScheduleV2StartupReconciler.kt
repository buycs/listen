package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.XuntingDatabase
import com.xunting.data.prefs.XuntingPreferences

/**
 * 启动期 DataStore「长假接管」→「假期模式开关」幂等对账存储抽象（零 Android 依赖，便于纯 JVM 单测）。
 */
interface ScheduleV2ReconcileStore {
    suspend fun isMigrated(): Boolean
    suspend fun markMigrated()
    suspend fun readLegacyLongHoliday(): Boolean
    suspend fun writeHolidayMode(enabled: Boolean)
    suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity>
    suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity>
    suspend fun writeHolidaySlots(bundles: List<IncomingSlotBundle>): ScheduleBatchWriteResult
}

/** 启动期对账结果 */
data class ScheduleV2ReconcileResult(
    val alreadyMigrated: Boolean,
    val holidayModeEnabled: Boolean,
    val antiMuteFallbackCopiedSlots: Int
)

/**
 * 启动期排课 v2 状态幂等对账器（补齐 `MIGRATION_15_16` 无法直接读取 DataStore 的盲区）：
 * 1. 通过持久化标记 `schedule_v2_control_migrated` 保证仅执行一次，重复启动零写入副作用；
 * 2. 若升级前「长假接管」开启：
 *    - 确保 `isHolidayMode = true`（`HOLIDAY` 生效）；
 *    - 防静音兜底：若 `HOLIDAY` 课表为空，则将 `REGULAR` 中已有时段按 `daysOfWeek = [1..7]`
 *      确定性合并去重后拷贝一份至 `HOLIDAY`（保留全部步骤不丢失），避免升级后突然静音；
 * 3. 若升级前「长假接管」关闭：确保 `isHolidayMode = false`（`REGULAR` 生效）；
 * 4. 完成后标记 `schedule_v2_control_migrated = true`。
 */
object ScheduleV2StartupReconciler {

    suspend fun reconcileIfNeeded(store: ScheduleV2ReconcileStore): ScheduleV2ReconcileResult {
        if (store.isMigrated()) {
            return ScheduleV2ReconcileResult(
                alreadyMigrated = true,
                holidayModeEnabled = store.readLegacyLongHoliday(),
                antiMuteFallbackCopiedSlots = 0
            )
        }

        val legacyLongHoliday = store.readLegacyLongHoliday()
        var copiedCount = 0

        if (legacyLongHoliday) {
            store.writeHolidayMode(true)
            val existingHoliday = store.getSlotsByMode(ScheduleMode.HOLIDAY)
            if (existingHoliday.isEmpty()) {
                val regularSlots = ScheduleDaysOfWeek.sortSlots(store.getSlotsByMode(ScheduleMode.REGULAR))
                if (regularSlots.isNotEmpty()) {
                    // 按规范化 HH:mm 合并同时间的多条常规时段（防止拷贝为 [1..7] 后在批内发生同时间星期冲突）
                    val groupedByTime = regularSlots.groupBy {
                        ScheduleDaysOfWeek.normalizeTimeOrNull(it.startTime) ?: it.startTime.trim()
                    }
                    val bundles = mutableListOf<IncomingSlotBundle>()
                    for ((timeKey, group) in groupedByTime.toSortedMap()) {
                        val ordered = group.sortedWith(
                            compareBy<ScheduleSlotEntity>({ if (it.enabled) 0 else 1 }, { it.id })
                        )
                        val primary = ordered.first()
                        val anyEnabled = ordered.any { it.enabled }
                        val mergedSteps = mutableListOf<ScheduleStepEntity>()
                        var nextOrder = 0
                        for (slot in ordered) {
                            val steps = store.getStepsBySlot(slot.id).sortedBy { it.orderIndex }
                            for (step in steps) {
                                mergedSteps += step.copy(id = 0L, slotId = 0L, orderIndex = nextOrder++)
                            }
                        }
                        bundles += IncomingSlotBundle(
                            slot = primary.copy(
                                id = 0L,
                                mode = ScheduleMode.HOLIDAY,
                                startTime = timeKey,
                                enabled = anyEnabled,
                                daysOfWeek = ScheduleDaysOfWeek.ALL_DAYS
                            ),
                            steps = mergedSteps
                        )
                    }
                    val writeRes = store.writeHolidaySlots(bundles)
                    copiedCount = writeRes.insertedSlots
                }
            }
        } else {
            store.writeHolidayMode(false)
        }

        store.markMigrated()
        return ScheduleV2ReconcileResult(
            alreadyMigrated = false,
            holidayModeEnabled = legacyLongHoliday,
            antiMuteFallbackCopiedSlots = copiedCount
        )
    }
}

/** 生产环境 Room + DataStore 适配器 */
class RoomScheduleV2ReconcileStore(
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences
) : ScheduleV2ReconcileStore {
    private val controlRepo = ScheduleControlRepository(prefs)
    private val planRepo = ListeningPlanRepository(db)

    override suspend fun isMigrated(): Boolean = prefs.isScheduleV2ControlMigrated()

    override suspend fun markMigrated() = prefs.markScheduleV2ControlMigrated()

    override suspend fun readLegacyLongHoliday(): Boolean = prefs.readLongHoliday()

    override suspend fun writeHolidayMode(enabled: Boolean) = controlRepo.setHolidayMode(enabled)

    override suspend fun getSlotsByMode(mode: ScheduleMode): List<ScheduleSlotEntity> =
        db.scheduleSlotDao().getByMode(mode)

    override suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity> =
        db.scheduleStepDao().getBySlot(slotId)

    override suspend fun writeHolidaySlots(bundles: List<IncomingSlotBundle>): ScheduleBatchWriteResult =
        planRepo.writeSlots(
            targetMode = ScheduleMode.HOLIDAY,
            incomingBundles = bundles,
            strategy = ScheduleWriteStrategy.OVERWRITE_TARGET
        )
}
