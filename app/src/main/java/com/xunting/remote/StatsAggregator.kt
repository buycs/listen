package com.xunting.remote

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.PlayLogEntity
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.ChildRole
import com.xunting.data.model.ChildRolePolicy
import java.time.Instant
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.YearMonth
import java.time.ZoneId

/**
 * 今日时长汇总（按设备实际播放计一次）：
 * - totalSeconds：今日全部有效播放秒数，一条绑定多个角色的记录只计 1 次，绝不翻倍；
 * - unassignedSeconds：其中没有任何有效角色标签的秒数（未绑定角色的步骤产生，或标签只指向已删除角色）。
 * 归属规则不变：未绑定角色的记录继续保持无标签，不强行计入任何具体角色。
 */
data class TodayListeningSummary(
    val totalSeconds: Int = 0,
    val unassignedSeconds: Int = 0
)

/**
 * 账本统计纯聚合器：全部从现有 play_logs / tracks / folders 现算，
 * 不新增数据库字段，不改变备份结构。
 */
object StatsAggregator {

    private val PROVIDER_PREFIXES = setOf(
        "baidu", "quark", "aliyun", "115", "webdav", "cloud", "网盘"
    )
    private const val DAILY_WINDOW_DAYS = 90L
    private const val MONTHLY_WINDOW_MONTHS = 5L
    private const val ALBUM_LIMIT = 15
    private const val TOP_TRACK_LIMIT = 15

    private val TIME_BUCKETS = listOf("morning", "noon", "evening", "bedtime")

    fun compute(
        logs: List<PlayLogEntity>,
        tracks: List<TrackEntity>,
        folders: List<FolderEntity>,
        now: LocalDateTime = LocalDateTime.now(),
        zone: ZoneId = ZoneId.systemDefault(),
        slots: List<ScheduleSlotEntity> = emptyList(),
        dailyTargetMinutes: Int = com.xunting.data.prefs.XuntingPreferences.DEFAULT_DAILY_TARGET_MINUTES,
        roleFilter: String? = null,
        roles: List<ChildRole> = emptyList(),
        scheduleControl: com.xunting.domain.schedule.ScheduleControlState? = null,
        modeWeekdayConfigs: Map<com.xunting.data.db.ScheduleMode, Int>? = null,
        activeStepSlotIds: Set<Long>? = null
    ): StatsResponseDto {
        val today = now.toLocalDate()
        val todayStart = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val tomorrowStart = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val weekStart = today.minusDays(6).atStartOfDay(zone).toInstant().toEpochMilli()
        val monthStart = today.withDayOfMonth(1).atStartOfDay(zone).toInstant().toEpochMilli()

        // 今日各角色独立分钟数永远基于今日全量有效账本（不随当前筛选变化）
        val todayRoleMinutes = computeTodayRoleMinutes(logs, roles, todayStart, tomorrowStart)
        // 今日总计与未分配秒数同样基于今日全量账本，不随角色筛选变化
        val todaySummary = computeTodayListeningSummary(logs, roles, todayStart, tomorrowStart)
        val normalizedFilter = normalizeRoleFilter(roleFilter)
        // 筛选「全部」按设备实际播放时长计一次（一条多角色记录绝不翻倍）；具体角色/未指定按标签匹配
        val filteredLogs = filterLogsByRole(logs, roleFilter, roles)
        val globalDailyTargetMinutes = com.xunting.data.prefs.XuntingPreferences
            .sanitizeDailyTargetMinutes(dailyTargetMinutes)
        val resolvedDailyTargetMinutes = resolveDailyTargetMinutes(
            roleFilter = normalizedFilter,
            roles = roles,
            globalTargetMinutes = globalDailyTargetMinutes
        )

        val trackById = tracks.associateBy { it.id }
        val folderById = folders.associateBy { it.id }
        val slotById = slots.associateBy { it.id }
        val categoryCache = HashMap<Long, String>()

        fun categoryOf(log: PlayLogEntity): String {
            val track = trackById[log.trackId]
                ?: return log.rootFolderName.ifBlank { "未分类" }
            val cached = categoryCache[track.id]
            if (cached != null) return cached
            val fromFolder = categoryFromPath(folderById[track.folderId]?.relativePath)
            if (fromFolder != null) {
                categoryCache[track.id] = fromFolder
                return fromFolder
            }
            // 目录路径缺失时按每条日志自己的根目录兜底，不能把首条日志的兜底值缓存给同曲目其他日志
            return log.rootFolderName.ifBlank { "未分类" }
        }

        val primaryBundle = computeFilteredBundle(
            filteredLogs = filteredLogs,
            tracks = tracks,
            slots = slots,
            today = today,
            zone = zone,
            todayStart = todayStart,
            tomorrowStart = tomorrowStart,
            weekStart = weekStart,
            monthStart = monthStart,
            dailyTargetMinutes = resolvedDailyTargetMinutes,
            trackById = trackById,
            folderById = folderById,
            slotById = slotById,
            categoryOf = ::categoryOf,
            useLogPlayCounts = normalizedFilter != null,
            scheduleControl = scheduleControl,
            modeWeekdayConfigs = modeWeekdayConfigs,
            activeStepSlotIds = activeStepSlotIds
        )

        // 多孩查询全部(ALL)时，单次遍历 logs 在内存按角色分桶，保证首次切孩子也能 0ms 秒切
        val byRole: Map<String, RoleStatsBundleDto>? = if (normalizedFilter == null && roles.size >= 2) {
            val logsByRole = LinkedHashMap<String, MutableList<PlayLogEntity>>(roles.size)
            roles.forEach { role -> logsByRole[role.id] = ArrayList() }
            for (log in logs) {
                val ids = ChildRolePolicy.parseRoleIds(log.roleIdsJson)
                if (ids.isEmpty()) continue
                var visitedSingle: String? = null
                var visitedSet: HashSet<String>? = null
                for (id in ids) {
                    val bucket = logsByRole[id] ?: continue
                    if (visitedSingle == null) {
                        visitedSingle = id
                        bucket.add(log)
                    } else if (visitedSingle != id) {
                        if (visitedSet == null) {
                            visitedSet = HashSet(4)
                            visitedSet.add(visitedSingle)
                        }
                        if (visitedSet.add(id)) {
                            bucket.add(log)
                        }
                    }
                }
            }
            val map = LinkedHashMap<String, RoleStatsBundleDto>(roles.size)
            for (role in roles) {
                map[role.id] = computeFilteredBundle(
                    filteredLogs = logsByRole[role.id].orEmpty(),
                    tracks = tracks,
                    slots = slots,
                    today = today,
                    zone = zone,
                    todayStart = todayStart,
                    tomorrowStart = tomorrowStart,
                    weekStart = weekStart,
                    monthStart = monthStart,
                    dailyTargetMinutes = ChildRolePolicy.sanitizeDailyTargetMinutes(role.dailyTargetMinutes),
                    trackById = trackById,
                    folderById = folderById,
                    slotById = slotById,
                    categoryOf = ::categoryOf,
                    useLogPlayCounts = true,
                    scheduleControl = scheduleControl,
                    modeWeekdayConfigs = modeWeekdayConfigs,
                    activeStepSlotIds = activeStepSlotIds
                )
            }
            map
        } else {
            null
        }

        return StatsResponseDto(
            todayMinutes = primaryBundle.todayMinutes,
            weekMinutes = primaryBundle.weekMinutes,
            totalMinutes = primaryBundle.totalMinutes,
            todayBySubject = primaryBundle.todayBySubject,
            weekBySubject = primaryBundle.weekBySubject,
            topTracks = primaryBundle.topTracks,
            daily = primaryBundle.daily,
            monthly = primaryBundle.monthly,
            todayStats = primaryBundle.todayStats,
            todayAlbums = primaryBundle.todayAlbums,
            todayRecords = primaryBundle.todayRecords,
            scheduleHealth = primaryBundle.scheduleHealth,
            weekStats = primaryBundle.weekStats,
            monthStats = primaryBundle.monthStats,
            allStats = primaryBundle.allStats,
            albums = primaryBundle.albums,
            dailyTargetMinutes = primaryBundle.dailyTargetMinutes,
            /** 始终返回 App 本地全局每日目标，前端在任意角色筛选态都能同时拿到全局目标与当前筛选目标 */
            globalDailyTargetMinutes = globalDailyTargetMinutes,
            roles = roles,
            todayRoleMinutes = todayRoleMinutes,
            todayTotalSeconds = todaySummary.totalSeconds,
            todayUnassignedSeconds = todaySummary.unassignedSeconds,
            byRole = byRole
        )
    }

    private fun computeFilteredBundle(
        filteredLogs: List<PlayLogEntity>,
        tracks: List<TrackEntity>,
        slots: List<ScheduleSlotEntity>,
        today: LocalDate,
        zone: ZoneId,
        todayStart: Long,
        tomorrowStart: Long,
        weekStart: Long,
        monthStart: Long,
        dailyTargetMinutes: Int,
        trackById: Map<Long, TrackEntity>,
        folderById: Map<Long, FolderEntity>,
        slotById: Map<Long, ScheduleSlotEntity>,
        categoryOf: (PlayLogEntity) -> String,
        useLogPlayCounts: Boolean = false,
        scheduleControl: com.xunting.domain.schedule.ScheduleControlState? = null,
        modeWeekdayConfigs: Map<com.xunting.data.db.ScheduleMode, Int>? = null,
        activeStepSlotIds: Set<Long>? = null
    ): RoleStatsBundleDto {
        fun legacySubjects(sinceMs: Long): List<SubjectStatDto> {
            val grouped = filteredLogs.asSequence()
                .filter { it.playedAt >= sinceMs }
                .groupBy { it.rootFolderName.ifBlank { "未分类" } }
                .mapValues { (_, rows) -> rows.sumOf { it.effectiveDurationSec } }
            return grouped.entries
                .sortedByDescending { it.value }
                .map { SubjectStatDto(it.key, it.value / 60) }
        }

        fun periodStats(sinceMs: Long, untilMs: Long? = null): PeriodStatsDto {
            val periodLogs = filteredLogs.filter {
                it.playedAt >= sinceMs && (untilMs == null || it.playedAt < untilMs)
            }
            return PeriodStatsDto(
                minutes = periodLogs.sumOf { it.effectiveDurationSec } / 60,
                bySubject = subjectMinutes(periodLogs, categoryOf),
                timeOfDay = timeOfDayMinutes(periodLogs, zone)
            )
        }

        val completedCountByTrackId = HashMap<Long, Int>()
        val lastPlayedByTrackId = HashMap<Long, Long>()
        for (log in filteredLogs) {
            val prev = lastPlayedByTrackId[log.trackId]
            if (prev == null || log.playedAt > prev) {
                lastPlayedByTrackId[log.trackId] = log.playedAt
            }
            if (useLogPlayCounts && log.completed == 1) {
                completedCountByTrackId[log.trackId] = (completedCountByTrackId[log.trackId] ?: 0) + 1
            }
        }

        val daily = buildDaily(filteredLogs, today, zone, DAILY_WINDOW_DAYS, categoryOf)
        val monthly = buildMonthly(filteredLogs, today, zone, MONTHLY_WINDOW_MONTHS)
        val albums = buildAlbums(
            logs = filteredLogs,
            tracks = tracks,
            trackById = trackById,
            folderById = folderById,
            useLogPlayCounts = useLogPlayCounts,
            completedCountByTrackId = completedCountByTrackId
        )
        val topTracks = buildTopTracks(
            tracks = tracks,
            useLogPlayCounts = useLogPlayCounts,
            completedCountByTrackId = completedCountByTrackId,
            lastPlayedByTrackId = lastPlayedByTrackId
        )
        val todayLogs = filteredLogs.filter { it.playedAt in todayStart until tomorrowStart }
        val todayRecords = buildRecordsForLogs(todayLogs, trackById, folderById, slotById, categoryOf)
        val todayAlbums = buildTodayAlbums(todayLogs, trackById, folderById, categoryOf)
        val weekLogs = filteredLogs.filter { it.playedAt in weekStart until tomorrowStart }
        val scheduleHealth = buildScheduleHealth(
            logs = weekLogs,
            slots = slots,
            today = today,
            zone = zone,
            scheduleControl = scheduleControl,
            modeWeekdayConfigs = modeWeekdayConfigs,
            activeStepSlotIds = activeStepSlotIds
        )

        return RoleStatsBundleDto(
            todayMinutes = todayLogs.sumOf { it.effectiveDurationSec } / 60,
            weekMinutes = weekLogs.sumOf { it.effectiveDurationSec } / 60,
            totalMinutes = filteredLogs.sumOf { it.effectiveDurationSec } / 60,
            todayBySubject = legacySubjects(todayStart),
            weekBySubject = legacySubjects(weekStart),
            daily = daily,
            monthly = monthly,
            todayStats = periodStats(todayStart, tomorrowStart),
            todayAlbums = todayAlbums,
            todayRecords = todayRecords,
            scheduleHealth = scheduleHealth,
            weekStats = periodStats(weekStart, tomorrowStart),
            monthStats = periodStats(monthStart, tomorrowStart),
            allStats = periodStats(Long.MIN_VALUE),
            albums = albums,
            topTracks = topTracks,
            dailyTargetMinutes = dailyTargetMinutes
        )
    }

    fun computeTodayListeningSummary(
        logs: List<PlayLogEntity>,
        roles: List<ChildRole>,
        now: LocalDateTime = LocalDateTime.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): TodayListeningSummary {
        val today = now.toLocalDate()
        val startMs = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return computeTodayListeningSummary(logs, roles, startMs, endMs)
    }

    /** 每条记录只累加 1 次总计；无任何有效角色标签的记录另行累加为未分配 */
    fun computeTodayListeningSummary(
        logs: List<PlayLogEntity>,
        roles: List<ChildRole>,
        startMs: Long,
        endMs: Long
    ): TodayListeningSummary {
        val activeIds = roles.map { it.id }.toSet()
        var totalSeconds = 0
        var unassignedSeconds = 0
        for (log in logs) {
            if (log.playedAt !in startMs until endMs) continue
            val seconds = log.effectiveDurationSec.coerceAtLeast(0)
            totalSeconds += seconds
            val roleIds = ChildRolePolicy.parseRoleIds(log.roleIdsJson)
            if (roleIds.isEmpty() || roleIds.none { it in activeIds }) {
                unassignedSeconds += seconds
            }
        }
        return TodayListeningSummary(totalSeconds = totalSeconds, unassignedSeconds = unassignedSeconds)
    }

    /** 归一化角色筛选参数：空白/ALL -> null（全部）；UNASSIGNED -> 未指定；其余视为角色 ID */
    internal fun normalizeRoleFilter(roleFilter: String?): String? {
        val clean = roleFilter?.trim().orEmpty()
        if (clean.isEmpty() || clean.equals(ChildRolePolicy.ALL_FILTER, ignoreCase = true)) return null
        if (clean.equals(ChildRolePolicy.UNASSIGNED_FILTER, ignoreCase = true)) {
            return ChildRolePolicy.UNASSIGNED_FILTER
        }
        return clean
    }

    /**
     * 分角色筛选账本：
     * - 全部（null/""/"ALL"）：返回原始记录（设备实际时长每行只计一次）；
     * - 具体角色 ID：记录的 roleIds 包含该 ID 均计入（一起听时每个角色各自完整计入）；
     * - UNASSIGNED：roleIds 为空，或其中所有 ID 均不在当前有效角色集合中（仅含已删除/失效角色 ID）。
     */
    fun filterLogsByRole(
        logs: List<PlayLogEntity>,
        roleFilter: String?,
        roles: List<ChildRole>
    ): List<PlayLogEntity> {
        val normalized = normalizeRoleFilter(roleFilter) ?: return logs
        if (normalized == ChildRolePolicy.UNASSIGNED_FILTER) {
            val activeIds = roles.map { it.id }.toSet()
            return logs.filter { log ->
                val ids = ChildRolePolicy.parseRoleIds(log.roleIdsJson)
                ids.isEmpty() || ids.none { it in activeIds }
            }
        }
        return logs.filter { log ->
            normalized in ChildRolePolicy.parseRoleIds(log.roleIdsJson)
        }
    }

    private fun resolveDailyTargetMinutes(
        roleFilter: String?,
        roles: List<ChildRole>,
        globalTargetMinutes: Int
    ): Int {
        val selectedRole = roleFilter
            ?.takeIf { it != ChildRolePolicy.UNASSIGNED_FILTER }
            ?.let { id -> roles.firstOrNull { it.id == id } }
        return if (selectedRole != null) {
            // 具体角色：严格使用该角色配置的独立每日目标（<=0 时由角色策略兜底为 60，避免异常值）
            ChildRolePolicy.sanitizeDailyTargetMinutes(selectedRole.dailyTargetMinutes)
        } else {
            // 全部 / 未指定 / 未匹配到角色：使用 App 本地全局每日目标
            com.xunting.data.prefs.XuntingPreferences.sanitizeDailyTargetMinutes(globalTargetMinutes)
        }
    }

    /**
     * 今日各角色已听分钟数（按今日所有有效 play_logs 对每个角色独立累加包含该角色 ID 的秒数后转分钟）。
     * 例：一条 15 分钟记录绑定 ["r_1","r_2"] -> r_1 计 15 分钟、r_2 计 15 分钟。
     */
    fun computeTodayRoleMinutes(
        logs: List<PlayLogEntity>,
        roles: List<ChildRole>,
        now: LocalDateTime = LocalDateTime.now(),
        zone: ZoneId = ZoneId.systemDefault()
    ): Map<String, Int> {
        val today = now.toLocalDate()
        val startMs = today.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = today.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        return computeTodayRoleMinutes(logs, roles, startMs, endMs)
    }

    fun computeTodayRoleMinutes(
        logs: List<PlayLogEntity>,
        roles: List<ChildRole>,
        startMs: Long,
        endMs: Long
    ): Map<String, Int> {
        if (roles.isEmpty()) return emptyMap()
        val totals = LinkedHashMap<String, Int>()
        roles.forEach { totals[it.id] = 0 }
        for (log in logs) {
            if (log.playedAt !in startMs until endMs) continue
            val ids = ChildRolePolicy.parseRoleIds(log.roleIdsJson)
                .filter { it in totals }
                .distinct()
            for (id in ids) {
                totals[id] = (totals[id] ?: 0) + log.effectiveDurationSec.coerceAtLeast(0)
            }
        }
        return totals.mapValues { (_, sec) -> sec / 60 }
    }

    /**
     * 按本地日期精确过滤并构建音频收听流水（跨零点严格隔离，按 playedAt 倒序）。
     * 供 GET_DAY_LOGS 与单元测试复用。
     */
    fun buildDayRecords(
        logs: List<PlayLogEntity>,
        tracks: List<TrackEntity>,
        folders: List<FolderEntity>,
        slots: List<ScheduleSlotEntity> = emptyList(),
        date: LocalDate,
        zone: ZoneId = ZoneId.systemDefault(),
        roleFilter: String? = null,
        roles: List<ChildRole> = emptyList()
    ): List<PlayRecordDto> {
        val startMs = date.atStartOfDay(zone).toInstant().toEpochMilli()
        val endMs = date.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val dayLogs = filterLogsByRole(logs, roleFilter, roles)
            .filter { it.playedAt in startMs until endMs }
        val trackById = tracks.associateBy { it.id }
        val folderById = folders.associateBy { it.id }
        val slotById = slots.associateBy { it.id }
        val categoryCache = HashMap<Long, String>()
        fun categoryOf(log: PlayLogEntity): String {
            val track = trackById[log.trackId] ?: return log.rootFolderName.ifBlank { "未分类" }
            categoryCache[track.id]?.let { return it }
            val fromFolder = categoryFromPath(folderById[track.folderId]?.relativePath)
            if (fromFolder != null) {
                categoryCache[track.id] = fromFolder
                return fromFolder
            }
            return log.rootFolderName.ifBlank { "未分类" }
        }
        return buildRecordsForLogs(dayLogs, trackById, folderById, slotById, ::categoryOf)
    }

    /** 安全减 1 纯函数（确保删除误播日志后 playCount 不低于 0） */
    fun safeDecrementedPlayCount(currentCount: Int): Int = (currentCount - 1).coerceAtLeast(0)

    private fun buildRecordsForLogs(
        logs: List<PlayLogEntity>,
        trackById: Map<Long, TrackEntity>,
        folderById: Map<Long, FolderEntity>,
        slotById: Map<Long, ScheduleSlotEntity>,
        categoryOf: (PlayLogEntity) -> String
    ): List<PlayRecordDto> {
        return logs
            .sortedWith(compareByDescending<PlayLogEntity> { it.playedAt }.thenByDescending { it.id })
            .map { log ->
                val track = trackById[log.trackId]
                val folder = track?.let { folderById[it.folderId] }
                val folderName = resolveFolderDisplayName(folder, log, categoryOf)
                // 优先显示音频文件名/标题；若曲目已删则回退显示目录名或「已删除音频」
                val title = when {
                    track != null && track.title.isNotBlank() -> track.title
                    track != null && track.fileName.isNotBlank() -> track.fileName
                    folderName.isNotBlank() && folderName != "未分类" -> folderName
                    else -> "已删除音频"
                }
                val slotName = log.scheduleId?.let { sid ->
                    val slot = slotById[sid]
                    slot?.label?.ifBlank { slot.startTime } ?: "课表"
                }
                PlayRecordDto(
                    logId = log.id,
                    playedAt = log.playedAt,
                    trackId = log.trackId,
                    title = title,
                    folderName = folderName,
                    durationSec = log.effectiveDurationSec,
                    speed = log.speedUsed,
                    scheduleId = log.scheduleId,
                    slotName = slotName,
                    roleIds = ChildRolePolicy.parseRoleIds(log.roleIdsJson)
                )
            }
    }

    private fun buildTodayAlbums(
        todayLogs: List<PlayLogEntity>,
        trackById: Map<Long, TrackEntity>,
        folderById: Map<Long, FolderEntity>,
        categoryOf: (PlayLogEntity) -> String
    ): List<TodayAlbumDto> {
        if (todayLogs.isEmpty()) return emptyList()
        data class Acc(var totalSec: Int = 0, var count: Int = 0)
        val grouped = LinkedHashMap<String, Acc>()
        for (log in todayLogs) {
            val folder = trackById[log.trackId]?.let { folderById[it.folderId] }
            val name = resolveFolderDisplayName(folder, log, categoryOf)
            val acc = grouped.getOrPut(name) { Acc() }
            acc.totalSec += log.effectiveDurationSec
            acc.count++
        }
        return grouped.entries
            .sortedWith(compareByDescending<Map.Entry<String, Acc>> { it.value.totalSec }.thenByDescending { it.value.count })
            .map { (name, acc) ->
                TodayAlbumDto(
                    name = name,
                    minutes = acc.totalSec / 60,
                    playCount = acc.count
                )
            }
    }

    private fun buildScheduleHealth(
        logs: List<PlayLogEntity>,
        slots: List<ScheduleSlotEntity>,
        today: LocalDate,
        zone: ZoneId,
        scheduleControl: com.xunting.domain.schedule.ScheduleControlState? = null,
        modeWeekdayConfigs: Map<com.xunting.data.db.ScheduleMode, Int>? = null,
        activeStepSlotIds: Set<Long>? = null
    ): ScheduleHealthDto {
        var autoSec = 0
        var manualSec = 0
        val daysBySlotId = HashMap<Long, MutableSet<LocalDate>>()

        for (log in logs) {
            val sid = log.scheduleId
            if (sid != null) {
                autoSec += log.effectiveDurationSec
                val date = Instant.ofEpochMilli(log.playedAt).atZone(zone).toLocalDate()
                daysBySlotId.getOrPut(sid) { HashSet() }.add(date)
            } else {
                manualSec += log.effectiveDurationSec
            }
        }

        val hasDualTableSlots = slots.any { !it.mode.isLegacyMode() }
        val slotHits = if (hasDualTableSlots) {
            val effectiveControl = (scheduleControl ?: com.xunting.domain.schedule.ScheduleControlState())
                .copy(isPaused = false, pausedUntilEpochSec = null)
            val activeMode = effectiveControl.activeScheduleTable.toScheduleMode()
            val recentDates = (0..6).map { offset -> today.minusDays(offset.toLong()) }
            val candidates = slots.filter { slot ->
                slot.mode == activeMode &&
                    slot.enabled &&
                    (activeStepSlotIds == null || slot.id in activeStepSlotIds)
            }
            com.xunting.domain.schedule.ScheduleDaysOfWeek.sortSlots(candidates)
                .mapNotNull { slot ->
                    val normDays = com.xunting.domain.schedule.ScheduleDaysOfWeek.normalizeWithFallback(slot.daysOfWeek)
                    val expected = recentDates.count { it.dayOfWeek.value in normDays }
                    if (expected <= 0) {
                        null
                    } else {
                        val label = slot.label.ifBlank { slot.startTime }
                        SlotHitDto(
                            slotId = slot.id,
                            slotName = label,
                            hitDays = (daysBySlotId[slot.id]?.size ?: 0).coerceIn(0, expected),
                            startTime = slot.startTime,
                            expectedDays = expected,
                            mode = slot.mode.name
                        )
                    }
                }
        } else if (modeWeekdayConfigs != null) {
            val effectiveControl = (scheduleControl ?: com.xunting.domain.schedule.ScheduleControlState())
                .copy(isPaused = false, pausedUntilEpochSec = null)
            val expectedDaysByMode = HashMap<com.xunting.data.db.ScheduleMode, Int>()
            for (offset in 0..6) {
                val date = today.minusDays(offset.toLong())
                val mode = com.xunting.domain.schedule.ScheduleModeResolver.resolveModeForDay(
                    control = effectiveControl,
                    configs = modeWeekdayConfigs,
                    dayOfWeekBit = com.xunting.domain.schedule.ScheduleModeResolver.dayOfWeekBit(date)
                )
                if (mode != null) {
                    expectedDaysByMode[mode] = (expectedDaysByMode[mode] ?: 0) + 1
                }
            }
            slots.asSequence()
                .filter { slot ->
                    slot.enabled &&
                        (activeStepSlotIds == null || slot.id in activeStepSlotIds) &&
                        (expectedDaysByMode[slot.mode] ?: 0) > 0
                }
                .sortedWith(compareBy<ScheduleSlotEntity> { it.startTime }.thenBy { it.mode.ordinal }.thenBy { it.id })
                .map { slot ->
                    val label = slot.label.ifBlank { slot.startTime }
                    val expected = (expectedDaysByMode[slot.mode] ?: 7).coerceIn(1, 7)
                    SlotHitDto(
                        slotId = slot.id,
                        slotName = label,
                        hitDays = (daysBySlotId[slot.id]?.size ?: 0).coerceIn(0, expected),
                        startTime = slot.startTime,
                        expectedDays = expected,
                        mode = slot.mode.name
                    )
                }
                .toList()
        } else {
            val targetSlots = slots.filter { it.enabled }.ifEmpty { slots }
                .sortedWith(compareBy<ScheduleSlotEntity> { it.startTime }.thenBy { it.id })
            targetSlots.map { slot ->
                val label = slot.label.ifBlank { slot.startTime }
                SlotHitDto(
                    slotId = slot.id,
                    slotName = label,
                    hitDays = (daysBySlotId[slot.id]?.size ?: 0).coerceIn(0, 7),
                    startTime = slot.startTime,
                    expectedDays = 7,
                    mode = slot.mode.name
                )
            }
        }
        return ScheduleHealthDto(
            autoMinutes = autoSec / 60,
            manualMinutes = manualSec / 60,
            slotHits = slotHits
        )
    }

    private fun resolveFolderDisplayName(
        folder: FolderEntity?,
        log: PlayLogEntity,
        categoryOf: (PlayLogEntity) -> String
    ): String {
        if (folder != null) {
            val cleanName = folder.name.trim()
            if (cleanName.isNotBlank()) return cleanName
            val fromPath = categoryFromPath(folder.relativePath)
            if (!fromPath.isNullOrBlank()) return fromPath
        }
        val cat = categoryOf(log).trim()
        if (cat.isNotBlank()) return cat
        return log.rootFolderName.ifBlank { "未分类" }
    }

    /** 一级目录 → 分类；常见网盘挂载前缀跳过一层，取第二级目录。 */
    internal fun categoryFromPath(path: String?): String? {
        val segments = path
            ?.split('/', '\\')
            ?.map { it.trim() }
            ?.filter { it.isNotEmpty() }
            ?: return null
        if (segments.isEmpty()) return null
        val first = segments.first()
        return if (first.lowercase() in PROVIDER_PREFIXES && segments.size >= 2) {
            segments[1]
        } else {
            first
        }
    }

    /** 按曲目开始时间归桶：05–09 清晨，10–14 午间，15–19 晚间，其余睡前。 */
    internal fun timeBucketOfHour(hour: Int): String = when (hour) {
        in 5..9 -> "morning"
        in 10..14 -> "noon"
        in 15..19 -> "evening"
        else -> "bedtime"
    }

    private fun subjectMinutes(
        logs: List<PlayLogEntity>,
        categoryOf: (PlayLogEntity) -> String
    ): List<SubjectStatDto> {
        val grouped = logs.groupBy(categoryOf)
            .mapValues { (_, rows) -> rows.sumOf { it.effectiveDurationSec } }
        return grouped.entries
            .sortedByDescending { it.value }
            .map { SubjectStatDto(it.key, it.value / 60) }
    }

    private fun timeOfDayMinutes(
        logs: List<PlayLogEntity>,
        zone: ZoneId
    ): List<TimeOfDayStatDto> {
        val grouped = HashMap<String, Int>()
        logs.forEach { log ->
            val hour = Instant.ofEpochMilli(log.playedAt).atZone(zone).hour
            val bucket = timeBucketOfHour(hour)
            grouped[bucket] = (grouped[bucket] ?: 0) + log.effectiveDurationSec
        }
        return TIME_BUCKETS.map { bucket ->
            TimeOfDayStatDto(bucket = bucket, minutes = (grouped[bucket] ?: 0) / 60)
        }
    }

    private fun buildDaily(
        logs: List<PlayLogEntity>,
        today: LocalDate,
        zone: ZoneId,
        windowDays: Long,
        categoryOf: (PlayLogEntity) -> String
    ): List<DailyStatDto> {
        val byDate = logs.groupBy {
            Instant.ofEpochMilli(it.playedAt).atZone(zone).toLocalDate()
        }
        val start = today.minusDays(windowDays - 1)
        return generateSequence(start) { it.plusDays(1) }
            .takeWhile { it <= today }
            .map { date ->
                val rows = byDate[date].orEmpty()
                DailyStatDto(
                    date = date.toString(),
                    minutes = rows.sumOf { it.effectiveDurationSec } / 60,
                    bySubject = subjectMinutes(rows, categoryOf)
                )
            }
            .toList()
    }

    private fun buildMonthly(
        logs: List<PlayLogEntity>,
        today: LocalDate,
        zone: ZoneId,
        windowMonths: Long
    ): List<MonthlyStatDto> {
        if (logs.isEmpty()) return emptyList()
        val byMonth = logs.groupBy {
            YearMonth.from(Instant.ofEpochMilli(it.playedAt).atZone(zone).toLocalDate())
        }
        val current = YearMonth.from(today)
        val earliest = byMonth.keys.minOrNull() ?: return emptyList()
        var start = current.minusMonths(windowMonths)
        if (earliest > start) start = earliest
        val result = mutableListOf<MonthlyStatDto>()
        var cursor = start
        while (cursor <= current) {
            val minutes = byMonth[cursor].orEmpty().sumOf { it.effectiveDurationSec } / 60
            result += MonthlyStatDto(month = cursor.toString(), minutes = minutes)
            cursor = cursor.plusMonths(1)
        }
        return result
    }

    private fun buildAlbums(
        logs: List<PlayLogEntity>,
        tracks: List<TrackEntity>,
        trackById: Map<Long, TrackEntity>,
        folderById: Map<Long, FolderEntity>,
        useLogPlayCounts: Boolean = false,
        completedCountByTrackId: Map<Long, Int> = emptyMap()
    ): List<AlbumStatDto> {
        val lastPlayedByFolder = HashMap<Long, Long>()
        for (log in logs) {
            val folderId = trackById[log.trackId]?.folderId ?: continue
            val prev = lastPlayedByFolder[folderId]
            if (prev == null || log.playedAt > prev) {
                lastPlayedByFolder[folderId] = log.playedAt
            }
        }
        fun playCountOf(track: TrackEntity): Int =
            if (useLogPlayCounts) (completedCountByTrackId[track.id] ?: 0) else track.playCount

        return tracks.groupBy { it.folderId }
            .mapNotNull { (folderId, folderTracks) ->
                val folder = folderById[folderId] ?: return@mapNotNull null
                val trackCount = folderTracks.size
                val totalPlays = folderTracks.sumOf { playCountOf(it) }
                if (trackCount <= 0 || totalPlays <= 0) return@mapNotNull null
                val listenedCount = folderTracks.count { playCountOf(it) > 0 }
                AlbumStatDto(
                    folderId = folder.id,
                    name = folder.name.ifBlank { folder.relativePath.substringAfterLast('/') },
                    path = folder.relativePath,
                    trackCount = trackCount,
                    listenedCount = listenedCount,
                    totalPlays = totalPlays,
                    avgPlays = totalPlays.toFloat() / trackCount,
                    lastPlayedAt = lastPlayedByFolder[folderId]
                )
            }
            .sortedWith(
                compareByDescending<AlbumStatDto> { it.avgPlays }
                    .thenByDescending { it.totalPlays }
                    .thenByDescending { it.lastPlayedAt ?: 0L }
                    .thenBy { it.folderId }
            )
            .take(ALBUM_LIMIT)
    }

    private fun buildTopTracks(
        tracks: List<TrackEntity>,
        useLogPlayCounts: Boolean,
        completedCountByTrackId: Map<Long, Int>,
        lastPlayedByTrackId: Map<Long, Long>
    ): List<TopTrackDto> {
        return tracks.asSequence()
            .map { track ->
                val count = if (useLogPlayCounts) (completedCountByTrackId[track.id] ?: 0) else track.playCount
                track to count
            }
            .filter { it.second > 0 }
            .sortedWith(
                compareByDescending<Pair<TrackEntity, Int>> { it.second }
                    .thenByDescending { lastPlayedByTrackId[it.first.id] ?: 0L }
                    .thenBy { it.first.id }
            )
            .take(TOP_TRACK_LIMIT)
            .map { (track, count) -> TopTrackDto(track.id, track.title, count) }
            .toList()
    }
}
