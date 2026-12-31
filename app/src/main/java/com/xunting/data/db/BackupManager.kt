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
    /** 假期模式开关（v2 语义字段；导出时与 scheduleLongHoliday 同步写入，导入时优先读取此字段并回退 scheduleLongHoliday） */
    val holidayModeEnabled: Boolean? = null,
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
 * 备份载荷（schemaVersion = 3，保持与历史既有断言及旧版 App 向下兼容；
 * 新增可选字段 exportProfile / modules / credentials 均带默认值 null，解析同时支持 v2..v4）。
 * - v2 中表示“未覆写”的 1.0 倍速迁移为 null；
 * - v2/v3 缺失 `modules` / `credentials` / `exportProfile` 时自动按内容推导。
 */
@Serializable
data class XuntingBackupPayload(
    val schemaVersion: Int = CURRENT_SCHEMA_VERSION,
    /** 排课结构版本号（默认 1 = 旧版四模式+周映射；新版导出显式写入 2 = 两套课表 + daysOfWeek） */
    val scheduleSchemaVersion: Int = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_LEGACY,
    val exportedAt: Long = System.currentTimeMillis(),
    val exportProfile: String? = null,
    val modules: List<String>? = null,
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
    val preferences: BackupPreferencesSnapshot? = null,
    val credentials: BackupCredentialsSnapshot? = null
) {
    companion object {
        const val CURRENT_SCHEMA_VERSION = 3
        const val MAX_SUPPORTED_SCHEMA_VERSION = 4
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
 * 备份导入本地路径边界守卫（纯 JVM 可测）：
 * - 来源为 `REMOTE_URL` 或导出配置为 `SHARE` 时强制剥离 `localPath`；
 * - 来源为 `LOCAL_FILE` 且提供了曲库根目录时，校验 `canonicalFile` 严格位于曲库根目录之内且文件真实存在，
 *   防止伪造路径探测或越界引用本机任意目录。
 */
object BackupLocalPathGuard {
    fun shouldStripAllLocalPaths(
        sourceType: BackupSourceType,
        exportProfile: String?
    ): Boolean {
        if (sourceType == BackupSourceType.REMOTE_URL) return true
        return exportProfile?.trim().equals(BackupExportProfile.SHARE.name, ignoreCase = true)
    }

    fun sanitizeImportedLocalPath(
        rawPath: String?,
        sourceType: BackupSourceType,
        exportProfile: String?,
        rootDir: File?,
        fileExists: (File) -> Boolean = { it.exists() }
    ): String? {
        val trimmed = rawPath?.trim().orEmpty()
        if (trimmed.isEmpty()) return null
        if (shouldStripAllLocalPaths(sourceType, exportProfile)) return null
        val root = rootDir ?: return null
        return runCatching {
            val rootCanon = root.canonicalFile
            val targetCanon = File(trimmed).canonicalFile
            val rootPrefix = rootCanon.path.trimEnd(File.separatorChar) + File.separator
            if (!targetCanon.path.startsWith(rootPrefix)) return@runCatching null
            if (!fileExists(targetCanon)) return@runCatching null
            targetCanon.path
        }.getOrNull()
    }
}

/**
 * 备份与分享的排课 v2 兼容路由：
 * - 自动识别旧版（scheduleSchemaVersion < 2 或存在旧四模式时段）与新版载荷；
 * - 旧版统一委派给唯一迁移器 [com.xunting.domain.schedule.LegacyScheduleMigrator]；
 * - 新版仅做 `startTime` 与 `daysOfWeek` 规范化及稳定排序。
 */
data class NormalizedBackupSchedule(
    val payload: XuntingBackupPayload,
    val migratedFromLegacy: Boolean,
    val slotIdMap: Map<Long, Long>,
    val stepIdMap: Map<Long, Long>,
    val antiMuteFallbackCopiedSlots: Int = 0,
    val holidayCollisionMergedCount: Int = 0
)

object BackupScheduleCompatibility {
    fun isLegacySchedule(payload: XuntingBackupPayload): Boolean =
        payload.scheduleSchemaVersion < com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2 ||
            com.xunting.domain.schedule.LegacyScheduleMigrator.hasLegacySlots(payload.slots)

    fun normalizeToV2(payload: XuntingBackupPayload): NormalizedBackupSchedule {
        val prefs = payload.preferences
        val effectiveHoliday = prefs?.holidayModeEnabled ?: prefs?.scheduleLongHoliday ?: false
        if (isLegacySchedule(payload)) {
            val migrated = com.xunting.domain.schedule.LegacyScheduleMigrator.migrate(
                com.xunting.domain.schedule.LegacyScheduleMigrationInput(
                    slots = payload.slots,
                    steps = payload.steps,
                    weekdayConfigs = payload.weekdayConfigs,
                    legacyLongHolidayEnabled = effectiveHoliday
                )
            )
            val updatedPrefs = prefs?.copy(
                scheduleLongHoliday = migrated.holidayModeEnabled,
                holidayModeEnabled = migrated.holidayModeEnabled
            )
            return NormalizedBackupSchedule(
                payload = payload.copy(
                    scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
                    slots = migrated.slots,
                    steps = migrated.steps,
                    preferences = updatedPrefs
                ),
                migratedFromLegacy = true,
                slotIdMap = migrated.slotIdMap,
                stepIdMap = migrated.stepIdMap,
                antiMuteFallbackCopiedSlots = migrated.antiMuteFallbackCopiedSlots,
                holidayCollisionMergedCount = migrated.holidayCollisionMergedCount
            )
        }

        // 新版 v2：仅规范化 startTime / daysOfWeek 并稳定排序（保持原有 ID 不变）
        val sortedSlots = com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(
            payload.slots.map { slot ->
                slot.copy(
                    startTime = com.xunting.domain.schedule.ScheduleDaysOfWeek.normalizeTimeOrNull(slot.startTime)
                        ?: slot.startTime.trim(),
                    daysOfWeek = com.xunting.domain.schedule.ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek)
                )
            }
        )
        val slotIdMap = sortedSlots.associate { it.id to it.id }
        val stepIdMap = payload.steps.associate { it.id to it.id }
        val updatedPrefs = prefs?.copy(
            scheduleLongHoliday = effectiveHoliday,
            holidayModeEnabled = effectiveHoliday
        )
        return NormalizedBackupSchedule(
            payload = payload.copy(
                scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
                slots = sortedSlots,
                preferences = updatedPrefs
            ),
            migratedFromLegacy = false,
            slotIdMap = slotIdMap,
            stepIdMap = stepIdMap
        )
    }
}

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
        localFileExists: (String) -> Boolean = { path -> File(path).exists() },
        sourceType: BackupSourceType = BackupSourceType.LOCAL_FILE,
        rootDir: File? = null
    ): BackupMergePlan {
        // 统一路由至唯一迁移器（旧版四模式/周映射自动无损转换为 REGULAR/HOLIDAY + daysOfWeek）
        val normalizedSchedule = BackupScheduleCompatibility.normalizeToV2(backup)
        val backupV2 = normalizedSchedule.payload
        // 1. 合并网盘源（按 type + baseUrl 去重保留）
        val mergedSources = existing.cloudSources.toMutableList()
        var nextSourceId = (mergedSources.maxOfOrNull { it.id } ?: 0L) + 1L
        val sourceIdMap = mutableMapOf<Long, Long>()
        for (src in backupV2.cloudSources) {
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
                val stripAll = BackupLocalPathGuard.shouldStripAllLocalPaths(sourceType, backup.exportProfile)
                val resolvedLocal = when {
                    oldLocal == null || stripAll -> null
                    rootDir != null -> BackupLocalPathGuard.sanitizeImportedLocalPath(
                        rawPath = oldLocal,
                        sourceType = sourceType,
                        exportProfile = backup.exportProfile,
                        rootDir = rootDir,
                        fileExists = { f -> localFileExists(f.path) }
                    )
                    else -> oldLocal.takeIf { localFileExists(it) }
                }
                val restored = oldTrack.copy(
                    id = assignedId,
                    folderId = mappedFolderId,
                    source = trackSource,
                    localPath = resolvedLocal,
                    isCached = if (resolvedLocal != null) 1 else 0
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

        // 5. 重映射时间槽与步骤（使用统一迁移后的 v2 两套课表时段与步骤，并将旧 ID 经迁移映射表闭环）
        val slotIdMap = mutableMapOf<Long, Long>()
        val migratedSlotToNewSlot = mutableMapOf<Long, Long>()
        var nextSlotId = 1L
        val restoredSlots = backupV2.slots.map { slot ->
            val newId = if (slot.id > 0L && slot.id !in migratedSlotToNewSlot.values) slot.id else nextSlotId++
            if (newId >= nextSlotId) nextSlotId = newId + 1L
            migratedSlotToNewSlot[slot.id] = newId
            slotIdMap[slot.id] = newId
            slot.copy(
                id = newId,
                daysOfWeek = com.xunting.domain.schedule.ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek)
            )
        }
        // 将旧版碰撞合并时的 oldSlotId -> primaryMigratedSlotId 串联映射到最终 newSlotId
        normalizedSchedule.slotIdMap.forEach { (oldId, migratedId) ->
            migratedSlotToNewSlot[migratedId]?.let { finalId -> slotIdMap[oldId] = finalId }
        }

        val stepIdMap = mutableMapOf<Long, Long>()
        val migratedStepToNewStep = mutableMapOf<Long, Long>()
        var nextStepId = 1L
        val restoredSteps = backupV2.steps.mapNotNull { step ->
            val mappedSlotId = migratedSlotToNewSlot[step.slotId] ?: return@mapNotNull null
            val mappedPlanId = planIdMap[step.planId] ?: return@mapNotNull null
            val newId = if (step.id > 0L && step.id !in migratedStepToNewStep.values) step.id else nextStepId++
            if (newId >= nextStepId) nextStepId = newId + 1L
            migratedStepToNewStep[step.id] = newId
            stepIdMap[step.id] = newId
            step.copy(
                id = newId,
                slotId = mappedSlotId,
                planId = mappedPlanId,
                roleIdsJson = com.xunting.data.model.ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
            )
        }
        normalizedSchedule.stepIdMap.forEach { (oldId, migratedId) ->
            migratedStepToNewStep[migratedId]?.let { finalId -> stepIdMap[oldId] = finalId }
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
        val restoredPrefs = backupV2.preferences?.let { prefs ->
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

    internal fun remapTrackIdsJson(rawJson: String?, trackIdMap: Map<Long, Long>): String? {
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

    internal fun remapCompiledUnitsJson(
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
        if (schemaVersion > XuntingBackupPayload.MAX_SUPPORTED_SCHEMA_VERSION) {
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
            scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
            folders = db.folderDao().getAllFolders(),
            tracks = db.trackDao().getAllTracks(),
            plans = db.listeningPlanDao().getAll(),
            slots = com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(db.scheduleSlotDao().getAll()),
            steps = db.scheduleStepDao().getAll(),
            weekdayConfigs = db.modeWeekdayConfigDao().getAll(),
            strategyStates = db.strategyStateDao().getAll(),
            cloudSources = db.cloudSourceDao().getAll(),
            playLogs = db.playLogDao().getAll(),
            continueDailySnapshots = db.continueDailySnapshotDao().getAll(),
            preferences = prefs?.exportBackupPreferencesSnapshot()
        )
    }

    /** 统计本机各备份模块当前条目数（供导出弹层实时展示） */
    suspend fun inspectLocalModuleCounts(): LocalBackupModuleCounts {
        val settings = prefs?.getSettings()
        val cloudSources = db.cloudSourceDao().getAll()
        val hasCredentials = cloudSources.any {
            !it.username.isNullOrBlank() || !it.password.isNullOrBlank()
        } || settings != null && (
            settings.openListAdminPassword.isNotBlank() ||
                settings.mqttUsername.isNotBlank() ||
                settings.mqttPassword.isNotBlank() ||
                settings.mqttTlsUrl.isNotBlank() ||
                settings.mqttWssUrl.isNotBlank() ||
                settings.remoteAesKey.isNotBlank() ||
                settings.pin.isNotBlank() ||
                settings.isHomeNetworkConfigured
            )
        return LocalBackupModuleCounts(
            planCount = db.listeningPlanDao().getAll().size,
            slotCount = db.scheduleSlotDao().getAll().size,
            stepCount = db.scheduleStepDao().getAll().size,
            playLogCount = db.playLogDao().getAll().size,
            roleCount = settings?.childRoles?.size ?: 0,
            hasCredentials = hasCredentials
        )
    }

    /**
     * 按模块化选项组装导出载荷（v4）：
     * - 未勾选/不允许导出凭据模块时，严禁写入 credentials 与网盘账密；
     * - 分享配置强制彻底脱敏并剔除曲目 localPath 与实时队列快照。
     */
    suspend fun exportModularPayload(options: BackupExportOptions): XuntingBackupPayload {
        val full = exportPayload()
        val includePlans = BackupModule.PLANS in options.modules
        val includeSchedules = BackupModule.SCHEDULES in options.modules
        val includePlayLogs = BackupModule.PLAY_LOGS in options.modules
        val includePrefs = BackupModule.PREFERENCES in options.modules
        val allowCredentials = options.profile == BackupExportProfile.LOCAL_WITH_CREDENTIALS &&
            BackupModule.CREDENTIALS in options.modules
        val needMediaMeta = includePlans || includePlayLogs

        val credentials = if (allowCredentials) {
            prefs?.exportBackupCredentialsSnapshot(full.cloudSources)
                ?: BackupCredentialsSnapshot(cloudSourceCredentials = full.cloudSources)
        } else {
            null
        }
        val declaredModules = buildList {
            BackupModule.NON_SENSITIVE_MODULES.forEach { if (it in options.modules) add(it.wireName) }
            if (allowCredentials) add(BackupModule.CREDENTIALS.wireName)
        }
        val assembled = XuntingBackupPayload(
            schemaVersion = XuntingBackupPayload.CURRENT_SCHEMA_VERSION,
            scheduleSchemaVersion = com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2,
            exportedAt = System.currentTimeMillis(),
            exportProfile = options.profile.name,
            modules = declaredModules,
            folders = if (needMediaMeta) full.folders else emptyList(),
            tracks = if (needMediaMeta) full.tracks else emptyList(),
            plans = if (includePlans) full.plans else emptyList(),
            slots = if (includeSchedules) full.slots else emptyList(),
            steps = if (includeSchedules) full.steps else emptyList(),
            weekdayConfigs = if (includeSchedules) full.weekdayConfigs else emptyList(),
            strategyStates = if (includePlans) full.strategyStates else emptyList(),
            cloudSources = if (needMediaMeta || allowCredentials) full.cloudSources else emptyList(),
            playLogs = if (includePlayLogs) full.playLogs else emptyList(),
            continueDailySnapshots = if (includePlans) full.continueDailySnapshots else emptyList(),
            preferences = if (includePrefs) full.preferences else null,
            credentials = credentials
        )
        return PortableBackupSanitizer.sanitize(assembled, options.profile)
    }

    /** 按模块化选项序列化 JSON；非凭据导出模式强制执行凭据泄露兜底自检 */
    suspend fun exportModularJson(options: BackupExportOptions): String {
        val rawFull = exportPayload()
        val sanitizedPayload = exportModularPayload(options)
        val text = json.encodeToString(sanitizedPayload)
        if (options.profile != BackupExportProfile.LOCAL_WITH_CREDENTIALS) {
            val leaks = PortableBackupSanitizer.findCredentialLeaks(text, collectCredentialValues(rawFull))
            check(leaks.isEmpty()) { "备份内容校验未通过（${leaks.joinToString("、")}），已取消导出" }
        }
        return text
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
        if (profile != BackupExportProfile.LOCAL_WITH_CREDENTIALS) {
            val leaks = PortableBackupSanitizer.findCredentialLeaks(text, collectCredentialValues(payload))
            check(leaks.isEmpty()) { "备份内容校验未通过（${leaks.joinToString("、")}），已取消导出" }
        }
        return text
    }

    /** 默认按 [BackupExportProfile.LOCAL_AUTO] 脱敏口径导出，防止任何调用方误落盘明文凭据 */
    suspend fun exportJson(profile: BackupExportProfile = BackupExportProfile.LOCAL_AUTO): String =
        encodePayload(exportPayload(), profile)

    /** 统一导入校验入口：底层共用 [BackupPayloadCodec.parse]，兼容 v2/v3/v4 及老版本未脱敏备份 */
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

    /** 解析校验并生成模块化恢复预览（本地恢复与网络恢复共用） */
    fun previewForManualRestore(
        rawJson: String,
        sourceType: BackupSourceType,
        sourceLabel: String
    ): Pair<XuntingBackupPayload, ModularBackupPreview> {
        val payload = parseAndValidateForManualRestore(rawJson)
        return payload to ModularBackupPreview.from(payload, sourceType, sourceLabel)
    }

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
            settings?.homeWifiSsid?.takeIf { it.isNotBlank() }?.let { put("居家 Wi-Fi", it) }
            settings?.homeWifiBssid?.takeIf { it.isNotBlank() }?.let { put("居家 BSSID", it) }
            settings?.homeGatewayIp?.takeIf { it.isNotBlank() }?.let { put("居家网关 IP", it) }
            settings?.homeSubnetPrefix?.takeIf { it.isNotBlank() }?.let { put("居家子网", it) }
        }
    }

    /**
     * 模块化双模式恢复入口（事务级原子提交）：
     * - [BackupRestoreMode.APPEND_MERGE]：严格按顺序入库并重映射所有外键，重名/撞时间自动兜底，不覆盖本机星期配置与凭据；
     * - [BackupRestoreMode.OVERWRITE]：仅清空并替换勾选模块；未包含/未勾选凭据模块时，100% 保护本机网盘账密、远控参数与居家网络。
     */
    suspend fun importModularPayload(
        payload: XuntingBackupPayload,
        options: BackupRestoreOptions
    ): BackupRestoreResult {
        val preview = ModularBackupPreview.from(payload, BackupSourceType.LOCAL_FILE, "")
        BackupSelectionPolicy.validateRestoreSelection(preview, options.mode, options.selectedModules)

        val selected = options.selectedModules
        val importPrefs = BackupModule.PREFERENCES in selected
        val importCredentials = BackupModule.CREDENTIALS in selected
        val extractedCreds = if (importCredentials) BackupModuleDetector.extractCredentials(payload) else null

        val rootDir = prefs?.getSettings()?.rootDirPath
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { File(it) }

        if (options.mode == BackupRestoreMode.APPEND_MERGE) {
            val result = db.withTransaction {
                BackupAppendMerger.executeAppend(
                    backup = payload,
                    selectedModules = selected,
                    store = roomAppendStore(),
                    sourceType = options.sourceType,
                    rootDir = rootDir
                )
            }
            if (importPrefs && payload.preferences != null) {
                prefs?.applyBackupPreferencesModular(payload.preferences, BackupRestoreMode.APPEND_MERGE)
            }
            if (importCredentials && extractedCreds != null) {
                prefs?.applyBackupCredentialsSnapshot(extractedCreds)
            }
            return BackupRestoreResult(
                mode = BackupRestoreMode.APPEND_MERGE,
                restoredModules = selected,
                planCount = result.planCount,
                slotCount = result.slotCount,
                stepCount = result.stepCount,
                playLogCount = result.playLogCount,
                renamedPlanCount = result.renamedPlanCount,
                conflictedSlotCount = result.conflictedSlotCount,
                skippedDuplicateLogCount = result.skippedDuplicateLogCount
            )
        }

        // OVERWRITE 模式：仅覆盖所选模块，且严格保护未被勾选的敏感凭据
        val importPlans = BackupModule.PLANS in selected
        val importSchedules = BackupModule.SCHEDULES in selected
        val importPlayLogs = BackupModule.PLAY_LOGS in selected
        val safeBackup = if (importCredentials) {
            payload
        } else {
            PortableBackupSanitizer.sanitize(payload, BackupExportProfile.LOCAL_SANITIZED)
        }
        var restoredPrefs: BackupPreferencesSnapshot? = null
        var planCount = 0
        var slotCount = 0
        var stepCount = 0
        var playLogCount = 0

        db.withTransaction {
            val existing = ExistingLibraryState(
                folders = db.folderDao().getAllFolders(),
                tracks = db.trackDao().getAllTracks(),
                cloudSources = db.cloudSourceDao().getAll()
            )
            val mergePlan = BackupMergePlanner.planMerge(
                backup = safeBackup,
                existing = existing,
                sourceType = options.sourceType,
                rootDir = rootDir
            )
            restoredPrefs = mergePlan.preferences

            // 未勾选凭据模块时，严禁覆写或清空本机网盘源已有账密
            if (importPlans || importSchedules || importPlayLogs) {
                if (importCredentials && extractedCreds != null) {
                    val credMerged = mergeCloudCredentials(existing.cloudSources, extractedCreds.cloudSourceCredentials)
                    db.cloudSourceDao().deleteAll()
                    if (credMerged.isNotEmpty()) db.cloudSourceDao().insertAll(credMerged)
                } else if (mergePlan.cloudSources.isNotEmpty()) {
                    // 仅补齐本机缺少的非敏感源骨架，已有源保持原样不动
                    val existingKeys = existing.cloudSources.mapTo(mutableSetOf()) {
                        it.type.trim().uppercase() to it.baseUrl.trimEnd('/').lowercase()
                    }
                    val missingSources = mergePlan.cloudSources.filter {
                        (it.type.trim().uppercase() to it.baseUrl.trimEnd('/').lowercase()) !in existingKeys
                    }.map { it.copy(username = null, password = null) }
                    missingSources.forEach { db.cloudSourceDao().insert(it) }
                }
            } else if (importCredentials && extractedCreds != null) {
                val credMerged = mergeCloudCredentials(existing.cloudSources, extractedCreds.cloudSourceCredentials)
                db.cloudSourceDao().deleteAll()
                if (credMerged.isNotEmpty()) db.cloudSourceDao().insertAll(credMerged)
            }

            if (importPlans || importPlayLogs) {
                db.trackDao().deleteAll()
                db.folderDao().deleteAll()
                if (mergePlan.folders.isNotEmpty()) db.folderDao().insertAll(mergePlan.folders)
                if (mergePlan.tracks.isNotEmpty()) db.trackDao().insertAll(mergePlan.tracks)
            }

            if (importPlans) {
                db.continueDailySnapshotDao().deleteAll()
                db.strategyStateDao().deleteAll()
                db.listeningPlanDao().deleteAll()
                if (mergePlan.plans.isNotEmpty()) db.listeningPlanDao().insertAll(mergePlan.plans)
                if (mergePlan.strategyStates.isNotEmpty()) db.strategyStateDao().insertAll(mergePlan.strategyStates)
                planCount = mergePlan.plans.size
            }

            if (importSchedules) {
                db.modeWeekdayConfigDao().deleteAll()
                if (mergePlan.weekdayConfigs.isNotEmpty()) db.modeWeekdayConfigDao().insertIgnore(mergePlan.weekdayConfigs)
                val validPlanIds = if (importPlans) {
                    mergePlan.plans.mapTo(mutableSetOf()) { it.id }
                } else {
                    db.listeningPlanDao().getAll().mapTo(mutableSetOf()) { it.id }
                }
                val validSteps = mergePlan.steps.filter { it.planId in validPlanIds }
                val stepsBySlot = validSteps.groupBy { it.slotId }
                val mutationStore = roomScheduleMutationStore()
                for (tableMode in ScheduleMode.DUAL_TABLES) {
                    val bundles = mergePlan.slots
                        .filter { it.mode == tableMode }
                        .map { slot ->
                            com.xunting.domain.schedule.IncomingSlotBundle(
                                slot = slot,
                                steps = stepsBySlot[slot.id].orEmpty()
                            )
                        }
                    val writeRes = com.xunting.domain.schedule.ScheduleMutationKernel.writeSlots(
                        store = mutationStore,
                        targetMode = tableMode,
                        incomingBundles = bundles,
                        strategy = com.xunting.domain.schedule.ScheduleWriteStrategy.OVERWRITE_TARGET
                    )
                    slotCount += writeRes.insertedSlots
                    stepCount += writeRes.insertedSteps
                }
            }

            // 当日接力快照必须在步骤入库后重建（保证与计划和步骤 ID 一致）
            if (importPlans && mergePlan.continueDailySnapshots.isNotEmpty()) {
                db.continueDailySnapshotDao().insertAll(mergePlan.continueDailySnapshots)
            }

            if (importPlayLogs) {
                db.playLogDao().deleteAll()
                val existingSlotIds = db.scheduleSlotDao().getAll().mapTo(mutableSetOf()) { it.id }
                val safeLogs = mergePlan.playLogs.map { log ->
                    log.copy(scheduleId = log.scheduleId?.takeIf { it in existingSlotIds })
                }
                if (safeLogs.isNotEmpty()) db.playLogDao().insertAll(safeLogs)
                playLogCount = safeLogs.size
            }
        }

        if (importSchedules) {
            db.modeWeekdayConfigDao().insertIgnore(
                com.xunting.domain.schedule.ScheduleModeResolver.missingDefaults(db.modeWeekdayConfigDao().getAll())
            )
        }
        if (importPrefs) {
            restoredPrefs?.let { prefs?.applyBackupPreferencesModular(it, BackupRestoreMode.OVERWRITE) }
        }
        if (importCredentials && extractedCreds != null) {
            prefs?.applyBackupCredentialsSnapshot(extractedCreds)
        }
        return BackupRestoreResult(
            mode = BackupRestoreMode.OVERWRITE,
            restoredModules = selected,
            planCount = planCount,
            slotCount = slotCount,
            stepCount = stepCount,
            playLogCount = playLogCount
        )
    }

    /** 合并网盘源凭据：仅用导入的非空账密更新同源记录或新增缺失源，不清空本机已有凭据 */
    private fun mergeCloudCredentials(
        existing: List<CloudSourceEntity>,
        incoming: List<CloudSourceEntity>
    ): List<CloudSourceEntity> {
        val merged = existing.toMutableList()
        var nextId = (merged.maxOfOrNull { it.id } ?: 0L) + 1L
        for (src in incoming) {
            val idx = merged.indexOfFirst {
                it.type.equals(src.type, ignoreCase = true) &&
                    it.baseUrl.trimEnd('/').equals(src.baseUrl.trimEnd('/'), ignoreCase = true)
            }
            if (idx >= 0) {
                val cur = merged[idx]
                merged[idx] = cur.copy(
                    name = src.name.ifBlank { cur.name },
                    username = src.username?.takeIf { it.isNotBlank() } ?: cur.username,
                    password = src.password?.takeIf { it.isNotBlank() } ?: cur.password,
                    enabled = src.enabled
                )
            } else {
                val assignedId = if (src.id > 0L && merged.none { it.id == src.id }) src.id else nextId++
                if (assignedId >= nextId) nextId = assignedId + 1L
                merged.add(src.copy(id = assignedId))
            }
        }
        return merged
    }

    /** 生产 Room DAO 版精准冲突与扣减内核适配器（必须在 db.withTransaction 内调用） */
    private fun roomScheduleMutationStore() = object : com.xunting.domain.schedule.ScheduleMutationStore {
        override suspend fun getSlotsByMode(mode: ScheduleMode) = db.scheduleSlotDao().getByMode(mode)
        override suspend fun getStepsBySlot(slotId: Long) = db.scheduleStepDao().getBySlot(slotId)
        override suspend fun insertSlot(slot: ScheduleSlotEntity) = db.scheduleSlotDao().insert(slot)
        override suspend fun updateSlot(slot: ScheduleSlotEntity) = db.scheduleSlotDao().update(slot)
        override suspend fun deleteSlot(slotId: Long) = db.scheduleSlotDao().deleteById(slotId)
        override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> =
            steps.map { db.scheduleStepDao().insert(it) }
        override suspend fun deleteStepsBySlot(slotId: Long) = db.scheduleStepDao().deleteBySlot(slotId)
    }

    /** 生产 Room DAO 版追加合并存储适配器（必须在 db.withTransaction 内调用） */
    private fun roomAppendStore(): BackupAppendStore = object : BackupAppendStore {
        override suspend fun getAllCloudSources() = db.cloudSourceDao().getAll()
        override suspend fun getAllFolders() = db.folderDao().getAllFolders()
        override suspend fun getAllTracks() = db.trackDao().getAllTracks()
        override suspend fun getAllPlans() = db.listeningPlanDao().getAll()
        override suspend fun getAllSlots() = db.scheduleSlotDao().getAll()
        override suspend fun getStepsBySlot(slotId: Long) = db.scheduleStepDao().getBySlot(slotId)
        override suspend fun getAllPlayLogs() = db.playLogDao().getAll()

        override suspend fun insertCloudSource(entity: CloudSourceEntity) = db.cloudSourceDao().insert(entity)
        override suspend fun updateCloudSource(entity: CloudSourceEntity) = db.cloudSourceDao().update(entity)
        override suspend fun insertFolder(entity: FolderEntity) = db.folderDao().insert(entity)
        override suspend fun insertTrack(entity: TrackEntity) = db.trackDao().insert(entity)
        override suspend fun insertPlan(entity: ListeningPlanEntity) = db.listeningPlanDao().insert(entity)
        override suspend fun upsertStrategyState(entity: StrategyStateEntity) = db.strategyStateDao().upsert(entity)
        override suspend fun insertIgnoreWeekdayConfigs(rows: List<ModeWeekdayConfigEntity>) =
            db.modeWeekdayConfigDao().insertIgnore(rows)
        override suspend fun insertSlot(entity: ScheduleSlotEntity) = db.scheduleSlotDao().insert(entity)
        override suspend fun updateSlot(entity: ScheduleSlotEntity) = db.scheduleSlotDao().update(entity)
        override suspend fun deleteSlot(slotId: Long) = db.scheduleSlotDao().deleteById(slotId)
        override suspend fun insertStep(entity: ScheduleStepEntity) = db.scheduleStepDao().insert(entity)
        override suspend fun deleteStepsBySlot(slotId: Long) = db.scheduleStepDao().deleteBySlot(slotId)
        override suspend fun upsertContinueSnapshot(entity: ContinueDailySnapshotEntity) =
            db.continueDailySnapshotDao().upsert(entity)
        override suspend fun insertPlayLog(entity: PlayLogEntity) = db.playLogDao().insert(entity)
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
        val rootDir = prefs?.getSettings()?.rootDirPath
            ?.trim()
            ?.takeIf { it.isNotEmpty() }
            ?.let { File(it) }
        var restoredPrefs: BackupPreferencesSnapshot? = null
        db.withTransaction {
            val existing = ExistingLibraryState(
                folders = db.folderDao().getAllFolders(),
                tracks = db.trackDao().getAllTracks(),
                cloudSources = db.cloudSourceDao().getAll()
            )
            val plan = BackupMergePlanner.planMerge(
                backup = payload,
                existing = existing,
                sourceType = BackupSourceType.LOCAL_FILE,
                rootDir = rootDir
            )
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
            val stepsBySlot = plan.steps.groupBy { it.slotId }
            val mutationStore = roomScheduleMutationStore()
            for (tableMode in ScheduleMode.DUAL_TABLES) {
                val bundles = plan.slots
                    .filter { it.mode == tableMode }
                    .map { slot ->
                        com.xunting.domain.schedule.IncomingSlotBundle(
                            slot = slot,
                            steps = stepsBySlot[slot.id].orEmpty()
                        )
                    }
                if (bundles.isNotEmpty()) {
                    com.xunting.domain.schedule.ScheduleMutationKernel.writeSlots(
                        store = mutationStore,
                        targetMode = tableMode,
                        incomingBundles = bundles,
                        strategy = com.xunting.domain.schedule.ScheduleWriteStrategy.OVERWRITE_TARGET
                    )
                }
            }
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
