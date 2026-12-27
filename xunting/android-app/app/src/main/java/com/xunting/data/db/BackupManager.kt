package com.xunting.data.db

import androidx.room.withTransaction
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.domain.compiler.CompiledPlayUnit
import com.xunting.media.PlaybackSessionSnapshot
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.intOrNull
import java.io.File

/**
 * DataStore 关键进度与配置快照（随备份一起导出与恢复，不覆盖本机设备 ID 与加密密钥）
 */
@Serializable
data class BackupPreferencesSnapshot(
    val dailyTargetMinutes: Int = XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES,
    val playbackQueueSnapshotJson: String? = null,
    val schedulePaused: Boolean = false,
    val schedulePausedUntilEpochSec: Long = 0L,
    val scheduleLastFiredAt: String? = null,
    val scheduleLongHoliday: Boolean = false,
    /** 自定义模式展示名（旧版备份缺省回退“自定义”） */
    val customModeName: String = XuntingPreferences.DEFAULT_CUSTOM_MODE_NAME,
    val globalPausedUntilEpochSec: Long = 0L,
    val speakerDefaultVolPercent: Int = 50,
    val scheduleHeadsetVolPercent: Int = 60,
    val headsetMaxVolPercent: Int = 45,
    val loudnessNormEnabled: Boolean = true,
    val softStopMaxOvertimeMin: Int = 10,
    /** 多孩角色配置 JSON（旧版备份无此字段时回退 "[]"） */
    val childRolesJson: String = "[]",
    /** 居家网络指纹（旧版备份无这些字段时回退空字符串，向下兼容） */
    val homeWifiSsid: String = "",
    val homeWifiBssid: String = "",
    val homeGatewayIp: String = "",
    val homeSubnetPrefix: String = ""
)

/**
 * 备份载荷（schemaVersion = 3，对应可空步骤倍速；新增可选字段带默认值，完全兼容旧 v2/v3 备份）。
 * 仍接受 v2 备份：导入时把 v2 中表示“未覆写”的 1.0 倍速迁移为 null。
 */
@Serializable
data class XuntingBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    val exportedAt: Long = System.currentTimeMillis(),
    val folders: List<FolderEntity> = emptyList(),
    val tracks: List<TrackEntity> = emptyList(),
    val plans: List<ListeningPlanEntity> = emptyList(),
    val slots: List<ScheduleSlotEntity> = emptyList(),
    val steps: List<ScheduleStepEntity> = emptyList(),
    val weekdayConfigs: List<ModeWeekdayConfigEntity> = emptyList(),
    val strategyStates: List<StrategyStateEntity> = emptyList(),
    val cloudSources: List<CloudSourceEntity> = emptyList(),
    val playLogs: List<PlayLogEntity> = emptyList(),
    val continueDailySnapshots: List<ContinueDailySnapshotEntity> = emptyList(),
    val preferences: BackupPreferencesSnapshot? = null
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 3
        const val MIN_SUPPORTED_SCHEMA_VERSION = 2
    }
}

/** v2 备份里的步骤倍速 1.0 是“未覆写”标记，导入时转成 null。 */
internal object BackupSpeedCompat {
    fun normalizeV2(steps: List<ScheduleStepEntity>): List<ScheduleStepEntity> =
        steps.map { step ->
            val speed = step.speed
            if (speed != null && kotlin.math.abs(speed - 1.0f) < 0.001f) {
                step.copy(speed = null)
            } else {
                step
            }
        }
}

/**
 * 当前数据库已扫描出的现有实体状态（用于重装后按 relativePath / fileName 合并恢复）
 */
data class ExistingLibraryState(
    val folders: List<FolderEntity> = emptyList(),
    val tracks: List<TrackEntity> = emptyList(),
    val cloudSources: List<CloudSourceEntity> = emptyList()
)

/**
 * 合并恢复规划结果（确定性、无 Room 依赖，可直接单测验证跨自增 ID 映射）
 */
data class BackupMergePlan(
    val cloudSources: List<CloudSourceEntity>,
    val folders: List<FolderEntity>,
    val tracks: List<TrackEntity>,
    val plans: List<ListeningPlanEntity>,
    val slots: List<ScheduleSlotEntity>,
    val steps: List<ScheduleStepEntity>,
    val weekdayConfigs: List<ModeWeekdayConfigEntity>,
    val strategyStates: List<StrategyStateEntity>,
    val playLogs: List<PlayLogEntity>,
    val continueDailySnapshots: List<ContinueDailySnapshotEntity>,
    val preferences: BackupPreferencesSnapshot?,
    val folderIdMap: Map<Long, Long>,
    val trackIdMap: Map<Long, Long>,
    val planIdMap: Map<Long, Long>,
    val slotIdMap: Map<Long, Long>
)

/**
 * 跨自增 ID 的语义合并恢复规划器：
 * - 目录严格按 relativePath 映射：命中当前新扫描出的本地目录时保留新自增 ID 与磁盘结构，回填备份进度；
 *   未命中（例如网盘 OpenList 目录或未下载目录）时重建进库，绝不丢弃网盘元数据与进度；
 * - 曲目严格按 (folderRelativePath, fileName)（次选 remotePath）映射：命中新扫描曲目时保留新自增 ID 与真实 localPath，
 *   回填 playCount / durationMs / remotePath；未命中时重建网盘/历史曲目；
 * - 全量重映射 listening_plans.trackIdsJson、strategy_states、schedule_slots、schedule_steps、
 *   continue_daily_snapshots.unitsJson、play_logs.trackId/scheduleId 以及 DataStore 手动播放队列快照。
 */
object BackupMergePlanner {
    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    private fun normalizeRelPath(path: String): String =
        path.trim().replace('\\', '/').trim('/')

    private fun normalizeRemotePath(path: String?): String? =
        path?.trim()?.takeIf { it.isNotEmpty() }

    /** 兼容旧备份缺失 source 字段：仅依据 remotePath/sourceId 元数据归类，不按路径前缀猜测 */
    private fun normalizedFolderSource(folder: FolderEntity): String {
        val explicit = folder.source.trim().uppercase()
        return when (explicit) {
            com.xunting.data.model.LibrarySource.NETDISK -> com.xunting.data.model.LibrarySource.NETDISK
            com.xunting.data.model.LibrarySource.LOCAL ->
                if (!folder.remotePath.isNullOrBlank() || folder.sourceId != null) {
                    com.xunting.data.model.LibrarySource.NETDISK
                } else com.xunting.data.model.LibrarySource.LOCAL
            else -> if (!folder.remotePath.isNullOrBlank() || folder.sourceId != null) {
                com.xunting.data.model.LibrarySource.NETDISK
            } else com.xunting.data.model.LibrarySource.LOCAL
        }
    }

    private fun normalizedTrackSource(track: TrackEntity): String {
        val explicit = track.source.trim().uppercase()
        return when (explicit) {
            com.xunting.data.model.LibrarySource.NETDISK -> com.xunting.data.model.LibrarySource.NETDISK
            com.xunting.data.model.LibrarySource.LOCAL ->
                if (!track.remotePath.isNullOrBlank()) {
                    com.xunting.data.model.LibrarySource.NETDISK
                } else com.xunting.data.model.LibrarySource.LOCAL
            else -> if (!track.remotePath.isNullOrBlank()) {
                com.xunting.data.model.LibrarySource.NETDISK
            } else com.xunting.data.model.LibrarySource.LOCAL
        }
    }

    fun planMerge(
        backup: XuntingBackupPayload,
        existing: ExistingLibraryState,
        localFileExists: (String) -> Boolean = { path -> File(path).exists() }
    ): BackupMergePlan {
        // 1. 合并网盘源（按 type + baseUrl 去重保留）
        val mergedSources = existing.cloudSources.toMutableList()
        var nextSourceId = (mergedSources.maxOfOrNull { it.id } ?: 0L) + 1L
        val sourceIdMap = mutableMapOf<Long, Long>()
        for (src in backup.cloudSources) {
            val matchedIdx = mergedSources.indexOfFirst {
                it.type.equals(src.type, ignoreCase = true) &&
                    it.baseUrl.trimEnd('/').equals(src.baseUrl.trimEnd('/'), ignoreCase = true)
            }
            if (matchedIdx >= 0) {
                val cur = mergedSources[matchedIdx]
                mergedSources[matchedIdx] = cur.copy(
                    name = src.name.ifBlank { cur.name },
                    username = src.username?.takeIf { it.isNotBlank() } ?: cur.username,
                    password = src.password?.takeIf { it.isNotBlank() } ?: cur.password,
                    enabled = src.enabled
                )
                sourceIdMap[src.id] = cur.id
            } else {
                val assignedId = if (src.id > 0L && mergedSources.none { it.id == src.id }) src.id else nextSourceId++
                if (assignedId >= nextSourceId) nextSourceId = assignedId + 1L
                mergedSources.add(src.copy(id = assignedId))
                sourceIdMap[src.id] = assignedId
            }
        }

        // 2. 按 (source, relativePath) 合并目录树：LOCAL 与 NETDISK 同层级目录物理隔离，互不覆盖
        val mergedFoldersById = linkedMapOf<Long, FolderEntity>()
        val folderIdBySourceAndRel = mutableMapOf<Pair<String, String>, Long>()
        for (f in existing.folders) {
            mergedFoldersById[f.id] = f
            folderIdBySourceAndRel[normalizedFolderSource(f) to normalizeRelPath(f.relativePath)] = f.id
        }
        var nextFolderId = (mergedFoldersById.keys.maxOrNull() ?: 0L) + 1L
        val folderIdMap = mutableMapOf<Long, Long>()
        val backupRelPathSources = mutableMapOf<String, MutableSet<String>>()

        // 拓扑排序：先处理父目录再处理子目录，保证重建网盘子目录时 parentId 已映射完成
        val backupFoldersById = backup.folders.associateBy { it.id }
        val orderedBackupFolders = mutableListOf<FolderEntity>()
        val visitedOldFolderIds = mutableSetOf<Long>()
        fun visitFolder(folder: FolderEntity) {
            if (!visitedOldFolderIds.add(folder.id)) return
            val parent = folder.parentId?.let { backupFoldersById[it] }
            if (parent != null) visitFolder(parent)
            orderedBackupFolders.add(folder)
        }
        backup.folders.forEach { visitFolder(it) }

        for (oldFolder in orderedBackupFolders) {
            val normRel = normalizeRelPath(oldFolder.relativePath)
            val folderSource = normalizedFolderSource(oldFolder)
            backupRelPathSources.getOrPut(normRel) { mutableSetOf() }.add(folderSource)
            val existingId = folderIdBySourceAndRel[folderSource to normRel]
            val mappedSourceId = oldFolder.sourceId?.let { sourceIdMap[it] ?: it }
            if (existingId != null) {
                val cur = mergedFoldersById[existingId]!!
                // 保留新扫出来的 id / parentId / name / isAlbum，将备份里的进度与网盘元数据精准回填
                mergedFoldersById[existingId] = cur.copy(
                    source = folderSource,
                    isAlbum = if (cur.isAlbum == 1 || oldFolder.isAlbum == 1) 1 else 0,
                    sourceId = cur.sourceId ?: mappedSourceId,
                    remotePath = cur.remotePath?.takeIf { it.isNotBlank() } ?: normalizeRemotePath(oldFolder.remotePath),
                    lastTrackIndex = oldFolder.lastTrackIndex,
                    lastPositionMs = oldFolder.lastPositionMs,
                    defaultSpeed = oldFolder.defaultSpeed ?: cur.defaultSpeed,
                    totalPlayCount = maxOf(cur.totalPlayCount, oldFolder.totalPlayCount)
                )
                folderIdMap[oldFolder.id] = existingId
            } else {
                val mappedParentId = oldFolder.parentId?.let { folderIdMap[it] }
                val assignedId = if (oldFolder.id > 0L && oldFolder.id !in mergedFoldersById) {
                    oldFolder.id
                } else {
                    nextFolderId++
                }
                if (assignedId >= nextFolderId) nextFolderId = assignedId + 1L
                val restored = oldFolder.copy(
                    id = assignedId,
                    parentId = mappedParentId,
                    source = folderSource,
                    sourceId = mappedSourceId
                )
                mergedFoldersById[assignedId] = restored
                folderIdBySourceAndRel[folderSource to normRel] = assignedId
                folderIdMap[oldFolder.id] = assignedId
            }
        }

        // 3. 按 (folderId, source, fileName) 优先、其次 remotePath 合并曲目（避免 LOCAL/NETDISK 同路径同名串库）
        val mergedTracksById = linkedMapOf<Long, TrackEntity>()
        val existingTrackByFolderAndName = mutableMapOf<Triple<Long, String, String>, Long>()
        val existingTrackByRemote = mutableMapOf<String, Long>()
        for (t in existing.tracks) {
            mergedTracksById[t.id] = t
            val source = normalizedTrackSource(t)
            existingTrackByFolderAndName[Triple(t.folderId, t.fileName, source)] = t.id
            normalizeRemotePath(t.remotePath)?.let { existingTrackByRemote[it] = t.id }
        }
        var nextTrackId = (mergedTracksById.keys.maxOrNull() ?: 0L) + 1L
        val trackIdMap = mutableMapOf<Long, Long>()

        for (oldTrack in backup.tracks) {
            val mappedFolderId = folderIdMap[oldTrack.folderId] ?: continue
            val normRemote = normalizeRemotePath(oldTrack.remotePath)
            val trackSource = normalizedTrackSource(oldTrack)
            val matchedTrackId = existingTrackByFolderAndName[Triple(mappedFolderId, oldTrack.fileName, trackSource)]
                ?: normRemote?.let { existingTrackByRemote[it] }

            if (matchedTrackId != null) {
                val cur = mergedTracksById[matchedTrackId]!!
                // 保留新扫出来的自增 ID 和真实磁盘 localPath / isCached / fileSize / sortOrder，回填进度与时长
                mergedTracksById[matchedTrackId] = cur.copy(
                    source = trackSource,
                    remotePath = cur.remotePath?.takeIf { it.isNotBlank() } ?: normRemote,
                    durationMs = if (cur.durationMs > 0L) cur.durationMs else oldTrack.durationMs,
                    playCount = maxOf(cur.playCount, oldTrack.playCount)
                )
                trackIdMap[oldTrack.id] = matchedTrackId
            } else {
                // 新库尚未扫出该曲目（如网盘曲目或未下载曲目）：必须重建元数据与进度，避免进度丢失
                val assignedId = if (oldTrack.id > 0L && oldTrack.id !in mergedTracksById) {
                    oldTrack.id
                } else {
                    nextTrackId++
                }
                if (assignedId >= nextTrackId) nextTrackId = assignedId + 1L
                val oldLocal = oldTrack.localPath?.takeIf { it.isNotBlank() }
                val localStillExists = oldLocal != null && localFileExists(oldLocal)
                val restored = oldTrack.copy(
                    id = assignedId,
                    folderId = mappedFolderId,
                    source = trackSource,
                    localPath = if (localStillExists) oldLocal else null,
                    isCached = if (localStillExists) 1 else 0
                )
                mergedTracksById[assignedId] = restored
                existingTrackByFolderAndName[Triple(mappedFolderId, restored.fileName, trackSource)] = assignedId
                normRemote?.let { existingTrackByRemote[it] = assignedId }
                trackIdMap[oldTrack.id] = assignedId
            }
        }

        // 4. 重映射共享计划（保留游标/断点与显式来源，更新 SPECIFIC_TRACKS 中的 trackIdsJson）
        val planIdMap = mutableMapOf<Long, Long>()
        var nextPlanId = 1L
        val restoredPlans = backup.plans.map { plan ->
            val newId = if (plan.id > 0L && plan.id !in planIdMap.values) plan.id else nextPlanId++
            if (newId >= nextPlanId) nextPlanId = newId + 1L
            planIdMap[plan.id] = newId
            val rel = normalizeRelPath(plan.sourceUri)
            val explicitSource = plan.source.trim().uppercase()
            val resolvedSource = when {
                explicitSource == com.xunting.data.model.LibrarySource.NETDISK ->
                    com.xunting.data.model.LibrarySource.NETDISK
                explicitSource == com.xunting.data.model.LibrarySource.LOCAL &&
                    backupRelPathSources[rel]?.let {
                        com.xunting.data.model.LibrarySource.NETDISK in it &&
                            com.xunting.data.model.LibrarySource.LOCAL !in it
                    } == true -> com.xunting.data.model.LibrarySource.NETDISK
                backupRelPathSources[rel]?.let {
                    com.xunting.data.model.LibrarySource.NETDISK in it &&
                        com.xunting.data.model.LibrarySource.LOCAL !in it
                } == true -> com.xunting.data.model.LibrarySource.NETDISK
                else -> com.xunting.data.model.LibrarySource.LOCAL
            }
            plan.copy(
                id = newId,
                source = resolvedSource,
                trackIdsJson = remapTrackIdsJson(plan.trackIdsJson, trackIdMap)
            )
        }

        // 5. 重映射时间槽与步骤
        val slotIdMap = mutableMapOf<Long, Long>()
        var nextSlotId = 1L
        val restoredSlots = backup.slots.map { slot ->
            val newId = if (slot.id > 0L && slot.id !in slotIdMap.values) slot.id else nextSlotId++
            if (newId >= nextSlotId) nextSlotId = newId + 1L
            slotIdMap[slot.id] = newId
            slot.copy(id = newId)
        }

        val stepIdMap = mutableMapOf<Long, Long>()
        var nextStepId = 1L
        val restoredSteps = backup.steps.mapNotNull { step ->
            val mappedSlotId = slotIdMap[step.slotId] ?: return@mapNotNull null
            val mappedPlanId = planIdMap[step.planId] ?: return@mapNotNull null
            val newId = if (step.id > 0L && step.id !in stepIdMap.values) step.id else nextStepId++
            if (newId >= nextStepId) nextStepId = newId + 1L
            stepIdMap[step.id] = newId
            step.copy(
                id = newId,
                slotId = mappedSlotId,
                planId = mappedPlanId,
                roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
            )
        }

        // 6. 重映射策略状态表（按 planId 映射，并同步重映射 ebbinghausHistoryJson 内的 trackId 键、丢弃已删除孤儿键）
        val restoredStrategyStates = backup.strategyStates.map { st ->
            st.copy(
                scheduleItemId = planIdMap[st.scheduleItemId] ?: st.scheduleItemId,
                ebbinghausHistoryJson = remapEbbinghausHistoryJson(st.ebbinghausHistoryJson, trackIdMap)
            )
        }

        // 7. 重映射当日接力快照（按 planId 映射，并更新 unitsJson 内的 trackId / folderId / localPath / sourceStepId）
        val restoredContinueSnapshots = backup.continueDailySnapshots.mapNotNull { snap ->
            val mappedPlanId = planIdMap[snap.planId] ?: return@mapNotNull null
            snap.copy(
                planId = mappedPlanId,
                unitsJson = remapCompiledUnitsJson(
                    rawJson = snap.unitsJson,
                    trackIdMap = trackIdMap,
                    folderIdMap = folderIdMap,
                    stepIdMap = stepIdMap,
                    mergedTracksById = mergedTracksById
                )
            )
        }

        // 8. 重映射全量熏听账本 play_logs（按 trackIdMap 与 slotIdMap 更新外键，保证今日分钟数与排行 100% 还原）
        val restoredPlayLogs = backup.playLogs.map { log ->
            log.copy(
                trackId = trackIdMap[log.trackId] ?: log.trackId,
                scheduleId = log.scheduleId?.let { slotIdMap[it] ?: it },
                roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(log.roleIdsJson)
            )
        }

        // 9. 重映射 DataStore 中的统一播放现场快照（手动点播/定时计划的实时曲目、队列位置、进度与倍速）
        val restoredPrefs = backup.preferences?.let { prefs ->
            prefs.copy(
                playbackQueueSnapshotJson = remapPlaybackQueueSnapshotJson(
                    rawJson = prefs.playbackQueueSnapshotJson,
                    trackIdMap = trackIdMap,
                    folderIdMap = folderIdMap,
                    slotIdMap = slotIdMap,
                    stepIdMap = stepIdMap,
                    mergedTracksById = mergedTracksById
                ),
                customModeName = XuntingPreferences.normalizeCustomModeName(prefs.customModeName),
                childRolesJson = com.xunting.data.model.ChildRolePolicy.encodeRolesJson(
                    com.xunting.data.model.ChildRolePolicy.parseRolesJson(prefs.childRolesJson)
                )
            )
        }

        return BackupMergePlan(
            cloudSources = mergedSources,
            folders = mergedFoldersById.values.toList(),
            tracks = mergedTracksById.values.toList(),
            plans = restoredPlans,
            slots = restoredSlots,
            steps = restoredSteps,
            weekdayConfigs = normalizeWeekdayConfigs(backup.weekdayConfigs),
            strategyStates = restoredStrategyStates,
            playLogs = restoredPlayLogs,
            continueDailySnapshots = restoredContinueSnapshots,
            preferences = restoredPrefs,
            folderIdMap = folderIdMap,
            trackIdMap = trackIdMap,
            planIdMap = planIdMap,
            slotIdMap = slotIdMap
        )
    }

    /**
     * 旧版 3 模式备份可能只有 SCHOOL_DAY/REST_DAY/LONG_HOLIDAY 星期记录：
     * 保留原有掩码，仅静默补齐缺失的模式（尤其是 CUSTOM 空星期）。
     */
    fun normalizeWeekdayConfigs(configs: List<ModeWeekdayConfigEntity>): List<ModeWeekdayConfigEntity> {
        val byMode = LinkedHashMap<ScheduleMode, Int>()
        configs.forEach { cfg ->
            byMode[cfg.mode] = cfg.weekdaysMask and com.xunting.domain.schedule.ScheduleModeResolver.ALL_DAYS_MASK
        }
        com.xunting.domain.schedule.ScheduleModeResolver.defaultConfigs().forEach { defaultCfg ->
            if (defaultCfg.mode !in byMode) {
                byMode[defaultCfg.mode] = defaultCfg.weekdaysMask
            }
        }
        return byMode.map { (mode, mask) -> ModeWeekdayConfigEntity(mode = mode, weekdaysMask = mask) }
    }

    private fun remapTrackIdsJson(rawJson: String?, trackIdMap: Map<Long, Long>): String? {
        if (rawJson.isNullOrBlank()) return rawJson
        val oldIds = runCatching { json.decodeFromString<List<Long>>(rawJson) }.getOrNull() ?: return rawJson
        val mapped = oldIds.map { trackIdMap[it] ?: it }
        return json.encodeToString(mapped)
    }

    /**
     * 重映射艾宾浩斯历史记录 JSON（Map<trackId, 学习日序号或老 ISO 日期>）：
     * - 可解析为 Long 的旧 trackId：存在于 trackIdMap 则重映射为新自增 ID；不存在（已删除孤儿音频）直接丢弃，
     *   防止重装扫盘后与新曲目自增 ID 撞车；
     * - 非数字保留键原样保留，值（新序号或老 ISO 日期）原样保留；
     * - 非标准占位 JSON（无法解码为 Map<String, String>）原样透传，保证兼容性。
     */
    internal fun remapEbbinghausHistoryJson(rawJson: String?, trackIdMap: Map<Long, Long>): String? {
        if (rawJson.isNullOrBlank()) return rawJson
        val oldHistory = runCatching { json.decodeFromString<Map<String, String>>(rawJson) }.getOrNull()
            ?: return rawJson
        val mapped = LinkedHashMap<String, String>(oldHistory.size)
        for ((key, value) in oldHistory) {
            val oldTrackId = key.trim().toLongOrNull()
            if (oldTrackId != null) {
                val newTrackId = trackIdMap[oldTrackId] ?: continue
                mapped[newTrackId.toString()] = value
            } else {
                mapped[key] = value
            }
        }
        return json.encodeToString(mapped)
    }

    private fun remapCompiledUnits(
        units: List<CompiledPlayUnit>,
        trackIdMap: Map<Long, Long>,
        folderIdMap: Map<Long, Long>,
        stepIdMap: Map<Long, Long>,
        mergedTracksById: Map<Long, TrackEntity>
    ): List<CompiledPlayUnit> {
        return units.map { unit ->
            val newTrackId = trackIdMap[unit.trackId] ?: unit.trackId
            val newFolderId = folderIdMap[unit.folderId] ?: unit.folderId
            val newStepId = if (unit.sourceStepId > 0L) (stepIdMap[unit.sourceStepId] ?: unit.sourceStepId) else 0L
            val freshTrack = mergedTracksById[newTrackId]
            unit.copy(
                trackId = newTrackId,
                folderId = newFolderId,
                source = freshTrack?.source?.takeIf { it.isNotBlank() } ?: unit.source,
                localPath = freshTrack?.localPath ?: unit.localPath,
                remotePath = freshTrack?.remotePath ?: unit.remotePath,
                sourceStepId = newStepId
            )
        }
    }

    private fun remapCompiledUnitsJson(
        rawJson: String,
        trackIdMap: Map<Long, Long>,
        folderIdMap: Map<Long, Long>,
        stepIdMap: Map<Long, Long>,
        mergedTracksById: Map<Long, TrackEntity>
    ): String {
        val units = runCatching { json.decodeFromString<List<CompiledPlayUnit>>(rawJson) }.getOrNull() ?: return rawJson
        return json.encodeToString(remapCompiledUnits(units, trackIdMap, folderIdMap, stepIdMap, mergedTracksById))
    }

    private fun remapPlaybackQueueSnapshotJson(
        rawJson: String?,
        trackIdMap: Map<Long, Long>,
        folderIdMap: Map<Long, Long>,
        slotIdMap: Map<Long, Long>,
        stepIdMap: Map<Long, Long>,
        mergedTracksById: Map<Long, TrackEntity>
    ): String? {
        if (rawJson.isNullOrBlank()) return rawJson
        val snap = runCatching { json.decodeFromString<PlaybackSessionSnapshot>(rawJson) }.getOrNull() ?: return rawJson
        val remappedUnits = remapCompiledUnits(snap.units, trackIdMap, folderIdMap, stepIdMap, mergedTracksById)
        val remappedSlotId = snap.activeSlotId?.let { slotIdMap[it] ?: it }
        val remappedStepId = if (snap.activeStepId > 0L) (stepIdMap[snap.activeStepId] ?: snap.activeStepId) else snap.activeStepId
        val remappedPlanStepIds = snap.planStepIds.map { stepIdMap[it] ?: it }
        val remappedActivePlayLogTrackId = snap.activePlayLogTrackId?.let { trackIdMap[it] ?: it }
        return json.encodeToString(
            snap.copy(
                units = remappedUnits,
                activeSlotId = remappedSlotId,
                activeStepId = remappedStepId,
                planStepIds = remappedPlanStepIds,
                activePlayLogTrackId = remappedActivePlayLogTrackId
            )
        )
    }
}

/**
 * 纯 JSON 备份解析与版本校验（不依赖 Room，可单测旧版 3 模式备份兼容性）
 */
internal object BackupPayloadCodec {
    /** 单个备份文件允许的最大字符数（正常备份远小于此值，超限说明选错了文件） */
    internal const val MAX_BACKUP_CHARS = 64 * 1024 * 1024

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    /** 统一入口规范化：去 BOM 与首尾空白，并拦截空文件与异常超大文件 */
    fun normalize(rawJson: String): String {
        val text = rawJson.removePrefix("\uFEFF").trim()
        if (text.isEmpty()) throw IllegalArgumentException("备份文件为空")
        if (text.length > MAX_BACKUP_CHARS) throw IllegalArgumentException("备份文件过大，不是本应用的备份")
        return text
    }

    /** 解析为（根对象, 载荷）：先做结构与版本校验，任何一项失败都给出具体原因 */
    fun parse(rawJson: String): Pair<JsonObject, XuntingBackupPayload> {
        val text = normalize(rawJson)
        val rootElement = runCatching { json.parseToJsonElement(text) }
            .getOrElse { throw IllegalArgumentException("不是有效的 JSON 文件（可能已损坏或下载不完整）") }
        if (rootElement !is JsonObject) throw IllegalArgumentException("不是本应用的备份文件")
        // 旧备份没有 schemaVersion 字段，必须明确拦截，不能靠默认值蒙混
        val schemaVersion = (rootElement["schemaVersion"] as? JsonPrimitive)?.intOrNull
            ?: throw IllegalArgumentException("不是本应用的备份文件（缺少版本信息）")
        if (schemaVersion < XuntingBackupPayload.MIN_SUPPORTED_SCHEMA_VERSION) {
            throw IllegalArgumentException("备份版本过旧（v$schemaVersion），请先在原设备升级 App 后重新导出")
        }
        if (schemaVersion > XuntingBackupPayload.CURRENT_SCHEMA_VERSION) {
            throw IllegalArgumentException("备份来自更新版本的 App（v$schemaVersion），请先升级本应用再导入")
        }
        val payload = runCatching { json.decodeFromString<XuntingBackupPayload>(text) }
            .getOrElse { throw IllegalArgumentException("备份文件结构损坏，无法读取") }
        return if (schemaVersion < 3) {
            rootElement to payload.copy(steps = BackupSpeedCompat.normalizeV2(payload.steps))
        } else {
            rootElement to payload
        }
    }

    fun parseAndValidatePayload(rawJson: String): XuntingBackupPayload = parse(rawJson).second
}

/**
 * 全量数据库配置、进度、熏听账本与 DataStore 关键状态的 JSON 导入导出工具
 */
class BackupManager(
    private val db: XuntingDatabase,
    private val prefs: XuntingPreferences? = null
) {
    private val json = Json {
        prettyPrint = true
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    suspend fun exportPayload(): XuntingBackupPayload {
        return XuntingBackupPayload(
            folders = db.folderDao().getAllFolders(),
            tracks = db.trackDao().getAllTracks(),
            plans = db.listeningPlanDao().getAll(),
            slots = db.scheduleSlotDao().getAll(),
            steps = db.scheduleStepDao().getAll(),
            weekdayConfigs = db.modeWeekdayConfigDao().getAll(),
            strategyStates = db.strategyStateDao().getAll(),
            cloudSources = db.cloudSourceDao().getAll(),
            playLogs = db.playLogDao().getAll(),
            continueDailySnapshots = db.continueDailySnapshotDao().getAll(),
            preferences = prefs?.exportBackupPreferencesSnapshot()
        )
    }

    /**
     * 统一导出编码入口：按指定 [profile] 脱敏后序列化，再做一次凭据泄露兜底自检；
     * 未通过则抛出异常，绝不把含凭据的内容写入外置共享目录或交给调用方。
     */
    suspend fun encodePayload(
        payload: XuntingBackupPayload,
        profile: BackupExportProfile = BackupExportProfile.PORTABLE
    ): String {
        val text = json.encodeToString(PortableBackupSanitizer.sanitize(payload, profile))
        val leaks = PortableBackupSanitizer.findCredentialLeaks(text, collectCredentialValues(payload))
        check(leaks.isEmpty()) { "备份内容校验未通过（${leaks.joinToString("、")}），已取消导出" }
        return text
    }

    /** 默认按 [BackupExportProfile.LOCAL_AUTO] 脱敏口径导出，防止任何调用方误落盘明文凭据 */
    suspend fun exportJson(profile: BackupExportProfile = BackupExportProfile.LOCAL_AUTO): String =
        encodePayload(exportPayload(), profile)

    /** 统一导入校验入口：底层共用 [BackupPayloadCodec.parse]，兼容 v2/v3 及老版本未脱敏备份 */
    fun parseAndValidate(rawJson: String, strict: Boolean): XuntingBackupPayload {
        val (root, payload) = BackupPayloadCodec.parse(rawJson)
        if (strict) {
            BackupRestoreValidator.validate(payload, root)
        }
        return payload
    }

    fun parseAndValidatePayload(rawJson: String): XuntingBackupPayload =
        parseAndValidate(rawJson, strict = false)

    /** 手动导出：委托统一编码入口（[BackupExportProfile.PORTABLE]） */
    suspend fun exportPortableJson(): String = exportJson(BackupExportProfile.PORTABLE)

    /** 手动导入专用：在通用解析之上追加本应用签名与空备份校验，失败时数据库零触碰 */
    fun parseAndValidateForManualRestore(rawJson: String): XuntingBackupPayload =
        parseAndValidate(rawJson, strict = true)

    private suspend fun collectCredentialValues(payload: XuntingBackupPayload): Map<String, String> {
        val settings = prefs?.getSettings()
        return buildMap {
            payload.cloudSources.forEachIndexed { index, source ->
                source.username?.takeIf { it.isNotBlank() }?.let { put("网盘源${index + 1}账号", it) }
                source.password?.takeIf { it.isNotBlank() }?.let { put("网盘源${index + 1}密码", it) }
            }
            settings?.mqttUsername?.takeIf { it.isNotBlank() }?.let { put("MQTT 账号", it) }
            settings?.mqttPassword?.takeIf { it.isNotBlank() }?.let { put("MQTT 密码", it) }
            settings?.openListAdminPassword?.takeIf { it.isNotBlank() }?.let { put("OpenList 管理员口令", it) }
            settings?.remoteAesKey?.takeIf { it.isNotBlank() }?.let { put("远程控制 AES 密钥", it) }
        }
    }

    /**
     * 导入并按 relativePath / fileName 精准合并恢复（支持重装后先扫描出全新自增 ID 目录树再恢复）：
     * 接受 schemaVersion 2~3；v1 及更旧备份直接拒绝并给出明确提示。
     */
    suspend fun importJson(rawJson: String) {
        importPayload(parseAndValidatePayload(rawJson))
    }

    /** 对已通过校验的备份载荷执行事务覆盖恢复（校验失败不会走到这里） */
    suspend fun importPayload(payload: XuntingBackupPayload) {
        var restoredPrefs: BackupPreferencesSnapshot? = null
        db.withTransaction {
            val existing = ExistingLibraryState(
                folders = db.folderDao().getAllFolders(),
                tracks = db.trackDao().getAllTracks(),
                cloudSources = db.cloudSourceDao().getAll()
            )
            val plan = BackupMergePlanner.planMerge(backup = payload, existing = existing)
            restoredPrefs = plan.preferences

            db.continueDailySnapshotDao().deleteAll()
            db.playLogDao().deleteAll()
            db.strategyStateDao().deleteAll()
            db.scheduleStepDao().deleteAll()
            db.scheduleSlotDao().deleteAll()
            db.listeningPlanDao().deleteAll()
            db.modeWeekdayConfigDao().deleteAll()
            db.trackDao().deleteAll()
            db.folderDao().deleteAll()
            db.cloudSourceDao().deleteAll()

            if (plan.cloudSources.isNotEmpty()) db.cloudSourceDao().insertAll(plan.cloudSources)
            if (plan.folders.isNotEmpty()) db.folderDao().insertAll(plan.folders)
            if (plan.tracks.isNotEmpty()) db.trackDao().insertAll(plan.tracks)
            if (plan.plans.isNotEmpty()) db.listeningPlanDao().insertAll(plan.plans)
            if (plan.slots.isNotEmpty()) db.scheduleSlotDao().insertAll(plan.slots)
            if (plan.steps.isNotEmpty()) db.scheduleStepDao().insertAll(plan.steps)
            if (plan.weekdayConfigs.isNotEmpty()) db.modeWeekdayConfigDao().insertIgnore(plan.weekdayConfigs)
            if (plan.strategyStates.isNotEmpty()) db.strategyStateDao().insertAll(plan.strategyStates)
            if (plan.continueDailySnapshots.isNotEmpty()) {
                db.continueDailySnapshotDao().insertAll(plan.continueDailySnapshots)
            }
            if (plan.playLogs.isNotEmpty()) db.playLogDao().insertAll(plan.playLogs)
        }
        db.modeWeekdayConfigDao().insertIgnore(
            com.xunting.domain.schedule.ScheduleModeResolver.missingDefaults(db.modeWeekdayConfigDao().getAll())
        )
        restoredPrefs?.let { prefs?.applyBackupPreferencesSnapshot(it) }
    }
}
