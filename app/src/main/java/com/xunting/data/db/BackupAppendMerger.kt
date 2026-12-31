package com.xunting.data.db

import com.xunting.data.model.ChildRolePolicy
import com.xunting.data.model.LibrarySource
import com.xunting.domain.schedule.ScheduleModeResolver
import java.io.File
import java.time.LocalTime
import java.util.Locale

/**
 * 追加合并模式的数据存储抽象：
 * - 生产环境在 Room `withTransaction` 事务内对接各 DAO；
 * - JVM 单测注入内存自增 Store，100% 复用同一套核心映射与入库顺序逻辑。
 */
interface BackupAppendStore {
    suspend fun getAllCloudSources(): List<CloudSourceEntity>
    suspend fun getAllFolders(): List<FolderEntity>
    suspend fun getAllTracks(): List<TrackEntity>
    suspend fun getAllPlans(): List<ListeningPlanEntity>
    suspend fun getAllSlots(): List<ScheduleSlotEntity>
    suspend fun getStepsBySlot(slotId: Long): List<ScheduleStepEntity>
    suspend fun getAllPlayLogs(): List<PlayLogEntity>

    suspend fun insertCloudSource(entity: CloudSourceEntity): Long
    suspend fun updateCloudSource(entity: CloudSourceEntity)
    suspend fun insertFolder(entity: FolderEntity): Long
    suspend fun insertTrack(entity: TrackEntity): Long
    suspend fun insertPlan(entity: ListeningPlanEntity): Long
    suspend fun upsertStrategyState(entity: StrategyStateEntity)
    suspend fun insertIgnoreWeekdayConfigs(rows: List<ModeWeekdayConfigEntity>)
    suspend fun insertSlot(entity: ScheduleSlotEntity): Long
    suspend fun updateSlot(entity: ScheduleSlotEntity)
    suspend fun deleteSlot(slotId: Long)
    suspend fun insertStep(entity: ScheduleStepEntity): Long
    suspend fun deleteStepsBySlot(slotId: Long)
    suspend fun upsertContinueSnapshot(entity: ContinueDailySnapshotEntity)
    suspend fun insertPlayLog(entity: PlayLogEntity): Long
}

/** 撞开始时间排课冲突消解结果 */
data class SlotConflictResolution(
    val startTime: String,
    val label: String,
    val enabled: Boolean,
    val conflicted: Boolean
)

/** 追加合并执行结果（含完整映射表，便于验收单测与上层提示） */
data class BackupAppendExecutionResult(
    val planCount: Int,
    val slotCount: Int,
    val stepCount: Int,
    val playLogCount: Int,
    val renamedPlanCount: Int,
    val conflictedSlotCount: Int,
    val skippedDuplicateLogCount: Int,
    val folderIdMap: Map<Long, Long>,
    val trackIdMap: Map<Long, Long>,
    val planIdMap: Map<Long, Long>,
    val slotIdMap: Map<Long, Long>,
    val stepIdMap: Map<Long, Long>
)

/**
 * 事务型「追加合并」核心引擎（纯 JVM，无 Android 依赖）：
 * 入库顺序严格保证 ID 重映射闭环：
 * 1. 网盘源非破坏性合入（未选凭据模块时绝不写/清账密）；
 * 2. 目录与曲目非破坏性合入（复用本机 ID，缺失项新自增追加）；
 * 3. 计划库插入生成 `oldPlanId -> newPlanId`（重名自动加 `(导入)` / `(导入 2)`）；
 * 4. 策略状态按 `newPlanId` 与 `trackIdMap` 重映射写入；
 * 5. 星期配置仅 `insertIgnore` 补齐缺失模式（不覆盖本机绑定）；
 * 6. 时间槽插入生成 `oldSlotId -> newSlotId`（撞开始时间顺延空闲分钟 + 强制禁用）；
 * 7. 排课步骤插入生成 `oldStepId -> newStepId`（`planId` 100% 替换为 `newPlanId`）；
 * 8. 当日接力快照在步骤入库后插入（保证 `unitsJson` 内 `sourceStepId` 闭环重映射）；
 * 9. 账本记录追加去重（`trackId` / `scheduleId` 重映射，新自增 ID 避让）。
 */
object BackupAppendMerger {
    private fun normalizeRelPath(path: String): String =
        path.trim().replace('\\', '/').trim('/')

    private fun normalizeRemotePath(path: String?): String? =
        path?.trim()?.takeIf { it.isNotEmpty() }

    private fun normalizedFolderSource(folder: FolderEntity): String {
        val explicit = folder.source.trim().uppercase()
        return when (explicit) {
            LibrarySource.NETDISK -> LibrarySource.NETDISK
            LibrarySource.LOCAL ->
                if (!folder.remotePath.isNullOrBlank() || folder.sourceId != null) {
                    LibrarySource.NETDISK
                } else LibrarySource.LOCAL
            else -> if (!folder.remotePath.isNullOrBlank() || folder.sourceId != null) {
                LibrarySource.NETDISK
            } else LibrarySource.LOCAL
        }
    }

    private fun normalizedTrackSource(track: TrackEntity): String {
        val explicit = track.source.trim().uppercase()
        return when (explicit) {
            LibrarySource.NETDISK -> LibrarySource.NETDISK
            LibrarySource.LOCAL ->
                if (!track.remotePath.isNullOrBlank()) LibrarySource.NETDISK else LibrarySource.LOCAL
            else -> if (!track.remotePath.isNullOrBlank()) LibrarySource.NETDISK else LibrarySource.LOCAL
        }
    }

    /** 重名计划冲突消解：`原名` → `原名 (导入)` → `原名 (导入 2)` → ... */
    fun resolveUniquePlanName(rawName: String, usedNames: MutableSet<String>): Pair<String, Boolean> {
        val base = rawName.trim().ifBlank { "未命名计划" }
        if (usedNames.add(base)) {
            return base to false
        }
        val firstCandidate = "$base (导入)"
        if (usedNames.add(firstCandidate)) {
            return firstCandidate to true
        }
        var index = 2
        while (true) {
            val candidate = "$base (导入 $index)"
            if (usedNames.add(candidate)) {
                return candidate to true
            }
            index++
        }
    }

    /** 规范化时间为 `HH:mm`（兼容 `7:20` 与 `07:20`）；非法格式返回 null */
    fun normalizeStartTime(rawStartTime: String): String? {
        val text = rawStartTime.trim()
        val match = Regex("^(\\d{1,2}):(\\d{2})$").matchEntire(text) ?: return null
        val hour = match.groupValues[1].toIntOrNull() ?: return null
        val minute = match.groupValues[2].toIntOrNull() ?: return null
        if (hour !in 0..23 || minute !in 0..59) return null
        return String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    /**
     * 同模式撞开始时间排课冲突消解（适配 Room `UNIQUE(mode, start_time)` 索引）：
     * - 未冲突：占用原时间，保留原 label 与 enabled；
     * - 已冲突：顺延查找同模式下最近的空闲分钟，强制 `enabled = false`，并在 label 中保留原时间冲突提示。
     */
    fun resolveSlotConflict(
        rawStartTime: String,
        rawLabel: String,
        rawEnabled: Boolean,
        occupiedTimes: MutableSet<String>
    ): SlotConflictResolution? {
        val origTime = normalizeStartTime(rawStartTime) ?: return null
        val cleanLabel = rawLabel.trim()
        if (occupiedTimes.add(origTime)) {
            return SlotConflictResolution(
                startTime = origTime,
                label = cleanLabel,
                enabled = rawEnabled,
                conflicted = false
            )
        }
        val parsed = runCatching { LocalTime.parse(origTime) }.getOrNull() ?: return null
        val baseMinuteOfDay = parsed.hour * 60 + parsed.minute
        for (offset in 1 until 1440) {
            val nextMinuteOfDay = (baseMinuteOfDay + offset) % 1440
            val candidate = String.format(
                Locale.US,
                "%02d:%02d",
                nextMinuteOfDay / 60,
                nextMinuteOfDay % 60
            )
            if (occupiedTimes.add(candidate)) {
                val hint = "原${origTime}撞车已关"
                val mergedLabel = if (cleanLabel.isEmpty()) hint else "$cleanLabel ($hint)"
                return SlotConflictResolution(
                    startTime = candidate,
                    label = mergedLabel,
                    enabled = false,
                    conflicted = true
                )
            }
        }
        return null
    }

    /** 账本幂等去重键 */
    fun playLogDedupKey(
        trackId: Long,
        playedAt: Long,
        effectiveDurationSec: Int,
        rootFolderName: String
    ): String = "$trackId|$playedAt|$effectiveDurationSec|${rootFolderName.trim()}"

    suspend fun executeAppend(
        backup: XuntingBackupPayload,
        selectedModules: Set<BackupModule>,
        store: BackupAppendStore,
        localFileExists: (String) -> Boolean = { path -> File(path).exists() },
        sourceType: BackupSourceType = BackupSourceType.LOCAL_FILE,
        rootDir: File? = null,
        scheduleConflictPolicy: com.xunting.domain.schedule.ScheduleMergeConflictPolicy =
            com.xunting.domain.schedule.ScheduleMergeConflictPolicy.REPLACE
    ): BackupAppendExecutionResult {
        if (selectedModules.isEmpty()) {
            throw IllegalArgumentException("请至少选择一个要恢复的数据模块")
        }
        // 统一路由至唯一迁移器：旧版四模式/周映射备份与分享包在此无损转换为两套课表 + daysOfWeek
        val normalizedSchedule = BackupScheduleCompatibility.normalizeToV2(backup)
        val backupV2 = normalizedSchedule.payload
        val importPlans = BackupModule.PLANS in selectedModules
        val importSchedules = BackupModule.SCHEDULES in selectedModules
        val importPlayLogs = BackupModule.PLAY_LOGS in selectedModules
        val importCredentials = BackupModule.CREDENTIALS in selectedModules

        if (importSchedules && (!importPlans || backupV2.plans.isEmpty())) {
            throw IllegalArgumentException("追加排课需要同时包含并勾选计划库")
        }

        // 1. 非破坏性合入网盘源（未勾 CREDENTIALS 时严禁写入或清空本机已有账密）
        val existingSources = store.getAllCloudSources().toMutableList()
        val sourceIdMap = mutableMapOf<Long, Long>()
        val extractedCreds = if (importCredentials) BackupModuleDetector.extractCredentials(backup) else null
        val credsByKey = extractedCreds?.cloudSourceCredentials.orEmpty().associateBy {
            it.type.trim().uppercase() to it.baseUrl.trimEnd('/').lowercase()
        }

        if (importPlans || importSchedules || importPlayLogs || importCredentials) {
            val candidateSources = if (importCredentials && extractedCreds != null) {
                (backup.cloudSources + extractedCreds.cloudSourceCredentials).distinctBy {
                    it.type.trim().uppercase() to it.baseUrl.trimEnd('/').lowercase()
                }
            } else {
                backup.cloudSources
            }
            for (src in candidateSources) {
                val key = src.type.trim().uppercase() to src.baseUrl.trimEnd('/').lowercase()
                val credSrc = if (importCredentials) credsByKey[key] else null
                val incomingUser = credSrc?.username?.takeIf { it.isNotBlank() }
                val incomingPwd = credSrc?.password?.takeIf { it.isNotBlank() }
                val matched = existingSources.firstOrNull {
                    it.type.equals(src.type, ignoreCase = true) &&
                        it.baseUrl.trimEnd('/').equals(src.baseUrl.trimEnd('/'), ignoreCase = true)
                }
                if (matched != null) {
                    if (importCredentials && (incomingUser != null || incomingPwd != null)) {
                        val updated = matched.copy(
                            name = src.name.ifBlank { matched.name },
                            username = incomingUser ?: matched.username,
                            password = incomingPwd ?: matched.password
                        )
                        store.updateCloudSource(updated)
                        val idx = existingSources.indexOfFirst { it.id == matched.id }
                        if (idx >= 0) existingSources[idx] = updated
                    }
                    if (src.id > 0L) sourceIdMap[src.id] = matched.id
                } else {
                    val inserted = src.copy(
                        id = 0L,
                        username = if (importCredentials) incomingUser else null,
                        password = if (importCredentials) incomingPwd else null
                    )
                    val newId = store.insertCloudSource(inserted)
                    val persisted = inserted.copy(id = newId)
                    existingSources.add(persisted)
                    if (src.id > 0L) sourceIdMap[src.id] = newId
                }
            }
        }

        // 2. 目录与曲目非破坏性合入（命中本机直接复用自增 ID，绝不覆盖本机目录/曲目进度）
        val folderIdMap = mutableMapOf<Long, Long>()
        val trackIdMap = mutableMapOf<Long, Long>()
        val mergedTracksById = linkedMapOf<Long, TrackEntity>()
        val backupRelPathSources = mutableMapOf<String, MutableSet<String>>()

        if (importPlans || importSchedules || importPlayLogs) {
            val existingFolders = store.getAllFolders()
            val folderIdBySourceAndRel = mutableMapOf<Pair<String, String>, Long>()
            for (f in existingFolders) {
                folderIdBySourceAndRel[normalizedFolderSource(f) to normalizeRelPath(f.relativePath)] = f.id
            }

            // 拓扑排序：先父目录后子目录
            val backupFoldersById = backup.folders.associateBy { it.id }
            val orderedFolders = mutableListOf<FolderEntity>()
            val visited = mutableSetOf<Long>()
            fun visit(folder: FolderEntity) {
                if (!visited.add(folder.id)) return
                folder.parentId?.let { backupFoldersById[it] }?.let { visit(it) }
                orderedFolders.add(folder)
            }
            backup.folders.forEach { visit(it) }

            for (oldFolder in orderedFolders) {
                val normRel = normalizeRelPath(oldFolder.relativePath)
                val folderSource = normalizedFolderSource(oldFolder)
                backupRelPathSources.getOrPut(normRel) { mutableSetOf() }.add(folderSource)
                val existingId = folderIdBySourceAndRel[folderSource to normRel]
                if (existingId != null) {
                    folderIdMap[oldFolder.id] = existingId
                } else {
                    val mappedParentId = oldFolder.parentId?.let { folderIdMap[it] }
                    val mappedSourceId = oldFolder.sourceId?.let { sourceIdMap[it] }
                    val toInsert = oldFolder.copy(
                        id = 0L,
                        parentId = mappedParentId,
                        source = folderSource,
                        sourceId = mappedSourceId
                    )
                    val newId = store.insertFolder(toInsert)
                    folderIdBySourceAndRel[folderSource to normRel] = newId
                    folderIdMap[oldFolder.id] = newId
                }
            }

            val existingTracks = store.getAllTracks()
            val trackIdByFolderNameSource = mutableMapOf<Triple<Long, String, String>, Long>()
            val trackIdByRemote = mutableMapOf<String, Long>()
            for (t in existingTracks) {
                mergedTracksById[t.id] = t
                val src = normalizedTrackSource(t)
                trackIdByFolderNameSource[Triple(t.folderId, t.fileName, src)] = t.id
                normalizeRemotePath(t.remotePath)?.let { trackIdByRemote[it] = t.id }
            }

            for (oldTrack in backup.tracks) {
                val mappedFolderId = folderIdMap[oldTrack.folderId] ?: continue
                val trackSource = normalizedTrackSource(oldTrack)
                val normRemote = normalizeRemotePath(oldTrack.remotePath)
                val matchedId = trackIdByFolderNameSource[Triple(mappedFolderId, oldTrack.fileName, trackSource)]
                    ?: normRemote?.let { trackIdByRemote[it] }
                if (matchedId != null) {
                    trackIdMap[oldTrack.id] = matchedId
                } else {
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
                    val toInsert = oldTrack.copy(
                        id = 0L,
                        folderId = mappedFolderId,
                        source = trackSource,
                        localPath = resolvedLocal,
                        isCached = if (resolvedLocal != null) 1 else 0
                    )
                    val newId = store.insertTrack(toInsert)
                    val persisted = toInsert.copy(id = newId)
                    mergedTracksById[newId] = persisted
                    trackIdByFolderNameSource[Triple(mappedFolderId, persisted.fileName, trackSource)] = newId
                    normRemote?.let { trackIdByRemote[it] = newId }
                    trackIdMap[oldTrack.id] = newId
                }
            }
        }

        // 3. 计划库入库（重名加 `(导入)` 后缀，强制 id = 0 获取新自增 ID 并建立映射表）
        val planIdMap = mutableMapOf<Long, Long>()
        var renamedPlanCount = 0
        var insertedPlanCount = 0
        if (importPlans) {
            val usedPlanNames = store.getAllPlans().mapTo(mutableSetOf()) { it.name.trim() }
            for (oldPlan in backup.plans) {
                val (resolvedName, renamed) = resolveUniquePlanName(oldPlan.name, usedPlanNames)
                if (renamed) renamedPlanCount++
                val rel = normalizeRelPath(oldPlan.sourceUri)
                val explicitSource = oldPlan.source.trim().uppercase()
                val resolvedSource = when {
                    explicitSource == LibrarySource.NETDISK -> LibrarySource.NETDISK
                    backupRelPathSources[rel]?.let {
                        LibrarySource.NETDISK in it && LibrarySource.LOCAL !in it
                    } == true -> LibrarySource.NETDISK
                    else -> LibrarySource.LOCAL
                }
                val newPlanId = store.insertPlan(
                    oldPlan.copy(
                        id = 0L,
                        name = resolvedName,
                        source = resolvedSource,
                        trackIdsJson = BackupMergePlanner.remapTrackIdsJson(oldPlan.trackIdsJson, trackIdMap)
                    )
                )
                planIdMap[oldPlan.id] = newPlanId
                insertedPlanCount++
            }

            // 4. 策略状态紧随计划入库（主键替换为 newPlanId，重映射 ebbinghausHistoryJson 内的 trackId）
            for (oldState in backup.strategyStates) {
                val newPlanId = planIdMap[oldState.scheduleItemId] ?: continue
                store.upsertStrategyState(
                    oldState.copy(
                        scheduleItemId = newPlanId,
                        ebbinghausHistoryJson = BackupMergePlanner.remapEbbinghausHistoryJson(
                            oldState.ebbinghausHistoryJson,
                            trackIdMap
                        )
                    )
                )
            }
        }

        // 5. 排课日程入库（统一走唯一精准冲突与扣减内核 ScheduleMutationKernel，保护本机星期配置绑定）
        val slotIdMap = mutableMapOf<Long, Long>()
        val stepIdMap = mutableMapOf<Long, Long>()
        var insertedSlotCount = 0
        var insertedStepCount = 0
        var conflictedSlotCount = 0
        if (importSchedules) {
            // 非破坏性补齐缺失模式，绝不覆盖本机已有 mode_weekday_configs
            val normalizedDefaults = BackupMergePlanner.normalizeWeekdayConfigs(backupV2.weekdayConfigs)
            store.insertIgnoreWeekdayConfigs(normalizedDefaults)
            store.insertIgnoreWeekdayConfigs(ScheduleModeResolver.defaultConfigs())

            val mutationStore = object : com.xunting.domain.schedule.ScheduleMutationStore {
                override suspend fun getSlotsByMode(mode: ScheduleMode) =
                    store.getAllSlots().filter { it.mode == mode }
                override suspend fun getStepsBySlot(slotId: Long) = store.getStepsBySlot(slotId)
                override suspend fun insertSlot(slot: ScheduleSlotEntity) = store.insertSlot(slot)
                override suspend fun updateSlot(slot: ScheduleSlotEntity) = store.updateSlot(slot)
                override suspend fun deleteSlot(slotId: Long) = store.deleteSlot(slotId)
                override suspend fun insertSteps(steps: List<ScheduleStepEntity>): List<Long> =
                    steps.map { store.insertStep(it) }
                override suspend fun deleteStepsBySlot(slotId: Long) = store.deleteStepsBySlot(slotId)
            }

            // 步骤必须先映射为 newPlanId，严防孤儿或误挂本机老计划
            val stepsBySlotId = backupV2.steps
                .mapNotNull { step ->
                    val newPlanId = planIdMap[step.planId] ?: return@mapNotNull null
                    step.copy(
                        planId = newPlanId,
                        roleIdsJson = ChildRolePolicy.normalizeRoleIdsJson(step.roleIdsJson)
                    )
                }
                .groupBy { it.slotId }

            val migratedSlotToNewSlot = mutableMapOf<Long, Long>()
            val migratedStepToNewStep = mutableMapOf<Long, Long>()

            for (tableMode in ScheduleMode.DUAL_TABLES) {
                val bundles = backupV2.slots
                    .filter { it.mode == tableMode }
                    .map { slot ->
                        com.xunting.domain.schedule.IncomingSlotBundle(
                            slot = slot,
                            steps = stepsBySlotId[slot.id].orEmpty()
                        )
                    }
                if (bundles.isEmpty()) continue
                val writeRes = com.xunting.domain.schedule.ScheduleMutationKernel.writeSlots(
                    store = mutationStore,
                    targetMode = tableMode,
                    incomingBundles = bundles,
                    strategy = com.xunting.domain.schedule.ScheduleWriteStrategy.MERGE,
                    conflictPolicy = scheduleConflictPolicy
                )
                insertedSlotCount += writeRes.insertedSlots + writeRes.replacedSourceSlots
                insertedStepCount += writeRes.insertedSteps
                conflictedSlotCount += writeRes.conflicts.size
                migratedSlotToNewSlot.putAll(writeRes.slotIdMap)
                migratedStepToNewStep.putAll(writeRes.stepIdMap)
            }

            // 将迁移前旧 slotId/stepId 与最终写入的新 ID 串联映射，保障快照与账本外键闭环
            slotIdMap.putAll(migratedSlotToNewSlot)
            normalizedSchedule.slotIdMap.forEach { (oldId, migratedId) ->
                migratedSlotToNewSlot[migratedId]?.let { finalId -> slotIdMap[oldId] = finalId }
            }
            stepIdMap.putAll(migratedStepToNewStep)
            normalizedSchedule.stepIdMap.forEach { (oldId, migratedId) ->
                migratedStepToNewStep[migratedId]?.let { finalId -> stepIdMap[oldId] = finalId }
            }
        }

        // 6. 当日接力快照必须在步骤入库之后执行，确保 unitsJson 内的 sourceStepId 闭环重映射
        if (importPlans) {
            for (oldSnap in backup.continueDailySnapshots) {
                val newPlanId = planIdMap[oldSnap.planId] ?: continue
                store.upsertContinueSnapshot(
                    oldSnap.copy(
                        planId = newPlanId,
                        unitsJson = BackupMergePlanner.remapCompiledUnitsJson(
                            rawJson = oldSnap.unitsJson,
                            trackIdMap = trackIdMap,
                            folderIdMap = folderIdMap,
                            stepIdMap = stepIdMap,
                            mergedTracksById = mergedTracksById
                        )
                    )
                )
            }
        }

        // 7. 熏听账本追加（重映射 trackId / scheduleId、主键置 0 避让、严格幂等去重）
        var insertedLogCount = 0
        var skippedDuplicateLogCount = 0
        if (importPlayLogs) {
            val existingDedupKeys = store.getAllPlayLogs()
                .mapTo(mutableSetOf()) { log ->
                    playLogDedupKey(
                        trackId = log.trackId,
                        playedAt = log.playedAt,
                        effectiveDurationSec = log.effectiveDurationSec,
                        rootFolderName = log.rootFolderName
                    )
                }
            for (oldLog in backup.playLogs) {
                val mappedTrackId = trackIdMap[oldLog.trackId] ?: oldLog.trackId
                // 未导入/未映射的 slotId 置 null，绝不误挂本机旧时段
                val mappedScheduleId = oldLog.scheduleId?.let { slotIdMap[it] }
                val dedupKey = playLogDedupKey(
                    trackId = mappedTrackId,
                    playedAt = oldLog.playedAt,
                    effectiveDurationSec = oldLog.effectiveDurationSec,
                    rootFolderName = oldLog.rootFolderName
                )
                if (!existingDedupKeys.add(dedupKey)) {
                    skippedDuplicateLogCount++
                    continue
                }
                store.insertPlayLog(
                    oldLog.copy(
                        id = 0L,
                        trackId = mappedTrackId,
                        scheduleId = mappedScheduleId,
                        roleIdsJson = ChildRolePolicy.normalizeRoleIdsJson(oldLog.roleIdsJson)
                    )
                )
                insertedLogCount++
            }
        }

        return BackupAppendExecutionResult(
            planCount = insertedPlanCount,
            slotCount = insertedSlotCount,
            stepCount = insertedStepCount,
            playLogCount = insertedLogCount,
            renamedPlanCount = renamedPlanCount,
            conflictedSlotCount = conflictedSlotCount,
            skippedDuplicateLogCount = skippedDuplicateLogCount,
            folderIdMap = folderIdMap,
            trackIdMap = trackIdMap,
            planIdMap = planIdMap,
            slotIdMap = slotIdMap,
            stepIdMap = stepIdMap
        )
    }
}
