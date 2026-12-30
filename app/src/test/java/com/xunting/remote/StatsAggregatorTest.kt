package com.xunting.remote

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.PlayLogEntity
import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.ChildRole
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

class StatsAggregatorTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.of(2026, 12, 13, 12, 0)

    private fun epoch(month: Int, day: Int, hour: Int, minute: Int = 0): Long =
        LocalDateTime.of(2026, month, day, hour, minute)
            .atZone(zone)
            .toInstant()
            .toEpochMilli()

    private fun log(
        trackId: Long,
        rootFolderName: String,
        month: Int,
        day: Int,
        hour: Int,
        seconds: Int
    ) = PlayLogEntity(
        trackId = trackId,
        rootFolderName = rootFolderName,
        playedAt = epoch(month, day, hour),
        effectiveDurationSec = seconds
    )

    private fun sample() = Triple(
        listOf(
            log(1, "baidu", 12, 13, 8, 600),
            log(2, "baidu", 12, 13, 12, 300),
            log(1, "baidu", 12, 5, 23, 1200),
            log(3, "quark", 11, 3, 23, 600),
            log(999, "旧目录", 12, 13, 7, 300)
        ),
        listOf(
            TrackEntity(id = 1, folderId = 10, title = "A1", fileName = "a1.mp3", playCount = 12),
            TrackEntity(id = 2, folderId = 10, title = "A2", fileName = "a2.mp3", playCount = 8),
            TrackEntity(id = 3, folderId = 20, title = "B1", fileName = "b1.mp3", playCount = 0)
        ),
        listOf(
            FolderEntity(id = 10, name = "专辑A", relativePath = "baidu/英语/专辑A"),
            FolderEntity(id = 20, name = "语文", relativePath = "quark/语文")
        )
    )

    @Test
    fun `computes daily week month all and legacy stats`() {
        val (logs, tracks, folders) = sample()
        val stats = StatsAggregator.compute(logs, tracks, folders, now, zone)

        assertEquals(20, stats.todayMinutes)
        assertEquals(20, stats.weekMinutes)
        assertEquals(50, stats.totalMinutes)
        assertEquals(90, stats.daily.size)
        assertEquals("2026-12-13", stats.daily.last().date)
        assertEquals(20, stats.daily.last().minutes)
        assertEquals("英语", stats.daily.last().bySubject.first().subject)
        assertEquals(15, stats.daily.last().bySubject.first().minutes)

        assertEquals(20, stats.weekStats?.minutes)
        assertEquals(listOf("英语", "旧目录"), stats.weekStats?.bySubject?.map { it.subject })
        assertEquals(15, stats.weekStats?.bySubject?.first()?.minutes)
        assertEquals(5, stats.weekStats?.bySubject?.last()?.minutes)

        val timeOfDay = stats.weekStats?.timeOfDay.orEmpty().associate { it.bucket to it.minutes }
        assertEquals(15, timeOfDay["morning"])
        assertEquals(5, timeOfDay["noon"])
        assertEquals(0, timeOfDay["evening"])
        assertEquals(0, timeOfDay["bedtime"])

        assertEquals(listOf("2026-11", "2026-12"), stats.monthly.map { it.month })
        assertEquals(10, stats.monthly.first().minutes)
        assertEquals(40, stats.monthly.last().minutes)

        assertEquals(35, stats.allStats?.bySubject?.first { it.subject == "英语" }?.minutes)
        assertEquals(10, stats.allStats?.bySubject?.first { it.subject == "语文" }?.minutes)

        // 旧字段继续按 rootFolderName 聚合，保持老 Web 兼容
        assertEquals("baidu", stats.weekBySubject.first().subject)
        assertEquals(15, stats.weekBySubject.first().minutes)
    }

    @Test
    fun `aggregates albums from current tracks and folders`() {
        val (logs, tracks, folders) = sample()
        val stats = StatsAggregator.compute(logs, tracks, folders, now, zone)

        assertEquals(1, stats.albums.size)
        val album = stats.albums.first()
        assertEquals(10L, album.folderId)
        assertEquals("专辑A", album.name)
        assertEquals(2, album.trackCount)
        assertEquals(2, album.listenedCount)
        assertEquals(20, album.totalPlays)
        assertEquals(10.0f, album.avgPlays, 0.001f)
        assertEquals(listOf(12, 8), stats.topTracks.map { it.playCount })
    }

    @Test
    fun `skips cloud provider first segment for category name`() {
        assertEquals("英语", StatsAggregator.categoryFromPath("baidu/英语/专辑A"))
        assertEquals("语文", StatsAggregator.categoryFromPath("QUARK/语文"))
        assertEquals("数学", StatsAggregator.categoryFromPath("115/数学"))
        assertEquals("网盘", StatsAggregator.categoryFromPath("网盘"))
        assertEquals("本地", StatsAggregator.categoryFromPath("本地/数学"))
        assertNull(StatsAggregator.categoryFromPath(null))
    }

    @Test
    fun `buckets every hour into four continuous periods`() {
        listOf(5, 6, 9).forEach { assertEquals("morning", StatsAggregator.timeBucketOfHour(it)) }
        listOf(10, 12, 14).forEach { assertEquals("noon", StatsAggregator.timeBucketOfHour(it)) }
        listOf(15, 18, 19).forEach { assertEquals("evening", StatsAggregator.timeBucketOfHour(it)) }
        listOf(20, 23, 0, 4).forEach { assertEquals("bedtime", StatsAggregator.timeBucketOfHour(it)) }
    }

    @Test
    fun `deleted track falls back to log root folder`() {
        val (logs, tracks, folders) = sample()
        val stats = StatsAggregator.compute(logs, tracks, folders, now, zone)
        assertTrue(stats.weekStats?.bySubject.orEmpty().any { it.subject == "旧目录" })
    }

    @Test
    fun `missing folder path falls back per log instead of caching first root`() {
        val logs = listOf(
            log(4, "根目录A", 12, 13, 8, 120),
            log(4, "根目录B", 12, 13, 9, 60)
        )
        val tracks = listOf(TrackEntity(id = 4, folderId = 99, title = "C1", fileName = "c1.mp3", playCount = 2))
        val stats = StatsAggregator.compute(logs, tracks, emptyList(), now, zone)
        val subjects = stats.weekStats?.bySubject.orEmpty().associate { it.subject to it.minutes }
        assertEquals(2, subjects["根目录A"])
        assertEquals(1, subjects["根目录B"])
    }

    @Test
    fun `todayRecords sorts descending isolates midnight boundary and falls back on deleted tracks`() {
        val slots = listOf(
            ScheduleSlotEntity(id = 100L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:30", label = "早读", enabled = true)
        )
        val tracks = listOf(
            TrackEntity(id = 1, folderId = 10, title = "ForestStory 01", fileName = "foreststory01.mp3", playCount = 5),
            TrackEntity(id = 2, folderId = 10, title = "ForestStory 02", fileName = "foreststory02.mp3", playCount = 3)
        )
        val folders = listOf(
            FolderEntity(id = 10, name = "森林故事", relativePath = "baidu/英语/森林故事")
        )
        val logs = listOf(
            // 昨日 23:59（跨零点隔离，不应出现在今日明细）
            PlayLogEntity(id = 1, trackId = 1, rootFolderName = "baidu", scheduleId = null, playedAt = epoch(12, 12, 23, 59), effectiveDurationSec = 300),
            // 今日 07:35 课表早读
            PlayLogEntity(id = 2, trackId = 1, rootFolderName = "baidu", scheduleId = 100L, playedAt = epoch(12, 13, 7, 35), effectiveDurationSec = 600, speedUsed = 1.25f),
            // 今日 09:10 已删曲目但有目录名
            PlayLogEntity(id = 3, trackId = 888, rootFolderName = "旧故事", scheduleId = null, playedAt = epoch(12, 13, 9, 10), effectiveDurationSec = 180),
            // 今日 11:20 已删曲目且无有效目录名 -> 回退「已删除音频」
            PlayLogEntity(id = 4, trackId = 999, rootFolderName = "", scheduleId = null, playedAt = epoch(12, 13, 11, 20), effectiveDurationSec = 120),
            // 明日 00:00（跨零点隔离）
            PlayLogEntity(id = 5, trackId = 2, rootFolderName = "baidu", scheduleId = null, playedAt = epoch(12, 14, 0, 0), effectiveDurationSec = 240)
        )

        val stats = StatsAggregator.compute(logs, tracks, folders, now, zone, slots)
        assertEquals(listOf(4L, 3L, 2L), stats.todayRecords.map { it.logId })
        assertEquals("已删除音频", stats.todayRecords[0].title)
        assertEquals("旧故事", stats.todayRecords[1].title)
        assertEquals("ForestStory 01", stats.todayRecords[2].title)
        assertEquals("早读", stats.todayRecords[2].slotName)
        assertEquals(1.25f, stats.todayRecords[2].speed, 0.001f)
        assertEquals(15, stats.todayStats?.minutes)
        assertEquals("森林故事", stats.todayAlbums.first().name)
        assertEquals(10, stats.todayAlbums.first().minutes)
        assertEquals(1, stats.todayAlbums.first().playCount)
        // AlbumStatDto.lastPlayedAt 反映最新一次有效播放时间（包含明日记录时应取最大时间戳）
        assertEquals(epoch(12, 14, 0, 0), stats.albums.first().lastPlayedAt)
    }

    @Test
    fun `buildDayRecords filters exact local date for GET_DAY_LOGS`() {
        val tracks = listOf(
            TrackEntity(id = 1, folderId = 10, title = "Day12-A", fileName = "a.mp3", playCount = 1),
            TrackEntity(id = 2, folderId = 10, title = "Day12-B", fileName = "b.mp3", playCount = 1)
        )
        val folders = listOf(FolderEntity(id = 10, name = "专辑A", relativePath = "baidu/英语/专辑A"))
        val logs = listOf(
            PlayLogEntity(id = 10, trackId = 1, rootFolderName = "baidu", playedAt = epoch(12, 11, 23, 59), effectiveDurationSec = 120),
            PlayLogEntity(id = 11, trackId = 1, rootFolderName = "baidu", playedAt = epoch(12, 12, 8, 0), effectiveDurationSec = 180),
            PlayLogEntity(id = 12, trackId = 2, rootFolderName = "baidu", playedAt = epoch(12, 12, 20, 30), effectiveDurationSec = 240),
            PlayLogEntity(id = 13, trackId = 2, rootFolderName = "baidu", playedAt = epoch(12, 13, 0, 0), effectiveDurationSec = 300)
        )

        val records = StatsAggregator.buildDayRecords(
            logs = logs,
            tracks = tracks,
            folders = folders,
            date = LocalDate.of(2026, 12, 12),
            zone = zone
        )
        assertEquals(listOf(12L, 11L), records.map { it.logId })
        assertEquals(listOf("Day12-B", "Day12-A"), records.map { it.title })
    }

    @Test
    fun `deleting a play log recalculates stats and clamps playCount at zero`() {
        val tracksBefore = listOf(
            TrackEntity(id = 1, folderId = 10, title = "A1", fileName = "a1.mp3", playCount = 1),
            TrackEntity(id = 2, folderId = 10, title = "A2", fileName = "a2.mp3", playCount = 0)
        )
        val folders = listOf(FolderEntity(id = 10, name = "专辑A", relativePath = "baidu/英语/专辑A"))
        val logsBefore = listOf(
            PlayLogEntity(id = 101, trackId = 1, rootFolderName = "baidu", playedAt = epoch(12, 13, 8, 0), effectiveDurationSec = 600),
            PlayLogEntity(id = 102, trackId = 2, rootFolderName = "baidu", playedAt = epoch(12, 13, 9, 0), effectiveDurationSec = 300)
        )

        val before = StatsAggregator.compute(logsBefore, tracksBefore, folders, now, zone)
        assertEquals(15, before.todayMinutes)
        assertEquals(2, before.todayRecords.size)

        // 模拟 DELETE_PLAY_LOG 删除 logId=101，并安全扣减 playCount
        val logsAfter = logsBefore.filterNot { it.id == 101L }
        val tracksAfter = tracksBefore.map {
            if (it.id == 1L) it.copy(playCount = StatsAggregator.safeDecrementedPlayCount(it.playCount)) else it
        }
        val after = StatsAggregator.compute(logsAfter, tracksAfter, folders, now, zone)
        assertEquals(5, after.todayMinutes)
        assertEquals(listOf(102L), after.todayRecords.map { it.logId })
        assertEquals(0, tracksAfter.first { it.id == 1L }.playCount)
        // 已为 0 时再扣减绝不为负
        assertEquals(0, StatsAggregator.safeDecrementedPlayCount(0))
        assertEquals(0, StatsAggregator.safeDecrementedPlayCount(-3))
    }

    @Test
    fun `computes scheduleHealth auto vs manual minutes and slot hit days in last 7 days`() {
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:30", label = "早读", enabled = true),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.SCHOOL_DAY, startTime = "20:00", label = "睡前", enabled = true),
            ScheduleSlotEntity(id = 3L, mode = ScheduleMode.REST_DAY, startTime = "14:00", label = "停用时段", enabled = false)
        )
        val logs = listOf(
            // 8 天前（超出近 7 天窗口，不计入）
            PlayLogEntity(id = 1, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 5, 7, 35), effectiveDurationSec = 600),
            // 近 7 天内：早读命中 2 天（12/12 命中两次仍只计 1 天，12/13 命中 1 天）
            PlayLogEntity(id = 2, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 12, 7, 35), effectiveDurationSec = 600),
            PlayLogEntity(id = 3, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 12, 7, 50), effectiveDurationSec = 300),
            PlayLogEntity(id = 4, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 13, 7, 35), effectiveDurationSec = 600),
            // 近 7 天内：手动点播 10 分钟
            PlayLogEntity(id = 5, trackId = 1, rootFolderName = "baidu", scheduleId = null, playedAt = epoch(12, 13, 10, 0), effectiveDurationSec = 600)
        )

        val stats = StatsAggregator.compute(logs, emptyList(), emptyList(), now, zone, slots)
        val health = stats.scheduleHealth!!
        assertEquals(25, health.autoMinutes)
        assertEquals(10, health.manualMinutes)
        assertEquals(2, health.slotHits.size)
        assertEquals("早读", health.slotHits[0].slotName)
        assertEquals(2, health.slotHits[0].hitDays)
        assertEquals("睡前", health.slotHits[1].slotName)
        assertEquals(0, health.slotHits[1].hitDays)
    }

    @Test
    fun `daily target minutes validation bounds and stats response propagation`() {
        // 合法边界 5..600 全部通过
        assertEquals(5, com.xunting.data.prefs.XuntingPreferences.requireValidDailyTargetMinutes(5))
        assertEquals(60, com.xunting.data.prefs.XuntingPreferences.requireValidDailyTargetMinutes(60))
        assertEquals(600, com.xunting.data.prefs.XuntingPreferences.requireValidDailyTargetMinutes(600))

        // 超出边界抛出 IllegalArgumentException
        for (bad in listOf(0, -10, 4, 601, 9999)) {
            var threw = false
            try {
                com.xunting.data.prefs.XuntingPreferences.requireValidDailyTargetMinutes(bad)
            } catch (_: IllegalArgumentException) {
                threw = true
            }
            assertTrue("期望非法值 $bad 抛出异常", threw)
        }

        // 读取兜底自动夹紧
        assertEquals(5, com.xunting.data.prefs.XuntingPreferences.sanitizeDailyTargetMinutes(1))
        assertEquals(600, com.xunting.data.prefs.XuntingPreferences.sanitizeDailyTargetMinutes(1000))

        // StatsAggregator 返回 App 持久化目标值，并经由 JSON 完整透传
        val (logs, tracks, folders) = sample()
        val stats = StatsAggregator.compute(logs, tracks, folders, now, zone, emptyList(), dailyTargetMinutes = 90)
        assertEquals(90, stats.dailyTargetMinutes)
        val encoded = kotlinx.serialization.json.Json { encodeDefaults = true }.encodeToString(StatsResponseDto.serializer(), stats)
        assertTrue(encoded.contains("\"dailyTargetMinutes\":90"))
        val decoded = kotlinx.serialization.json.Json { ignoreUnknownKeys = true }.decodeFromString(StatsResponseDto.serializer(), encoded)
        assertEquals(90, decoded.dailyTargetMinutes)
    }

    // ==================== 今日总计 / 未分配秒数（多孩首页「今日总计」行） ====================

    private val summaryRoles = listOf(
        ChildRole(id = "r_1", name = "角色甲", colorHex = "#4E8A6E", dailyTargetMinutes = 120),
        ChildRole(id = "r_2", name = "角色乙", colorHex = "#5B7FA6", dailyTargetMinutes = 90)
    )

    private fun roleLog(
        id: Long,
        day: Int,
        hour: Int,
        seconds: Int,
        roleIdsJson: String = "[]"
    ) = PlayLogEntity(
        id = id,
        trackId = 1,
        rootFolderName = "baidu",
        playedAt = epoch(12, day, hour),
        effectiveDurationSec = seconds,
        roleIdsJson = roleIdsJson
    )

    @Test
    fun `today summary counts shared multi-role record once in total while each role keeps full minutes`() {
        val logs = listOf(
            // 今日 15 分钟一起听（同时绑定两个角色）
            roleLog(1, 13, 8, 900, """["r_1","r_2"]"""),
            // 今日 5 分钟仅绑定角色甲
            roleLog(2, 13, 9, 300, """["r_1"]"""),
            // 昨日 40 分钟一起听（不属于今日）
            roleLog(3, 12, 20, 2400, """["r_1","r_2"]""")
        )

        val summary = StatsAggregator.computeTodayListeningSummary(logs, summaryRoles, now, zone)
        // 总计按设备实际播放每条只计一次：15 + 5 = 20 分钟，严禁随角色数翻倍（不是 15×2 + 5）
        assertEquals(1200, summary.totalSeconds)
        assertEquals(0, summary.unassignedSeconds)

        // 各角色仍各自完整计入共享时长（归属规则不变）
        val roleMinutes = StatsAggregator.computeTodayRoleMinutes(logs, summaryRoles, now, zone)
        assertEquals(20, roleMinutes["r_1"])
        assertEquals(15, roleMinutes["r_2"])

        // 经统计接口透出，且与 todayRoleMinutes 一样基于今日全量账本，不随角色筛选变化
        val statsAll = StatsAggregator.compute(logs, emptyList(), emptyList(), now, zone, roles = summaryRoles)
        val statsRole2 = StatsAggregator.compute(
            logs, emptyList(), emptyList(), now, zone, roles = summaryRoles, roleFilter = "r_2"
        )
        assertEquals(1200, statsAll.todayTotalSeconds)
        assertEquals(0, statsAll.todayUnassignedSeconds)
        assertEquals(1200, statsRole2.todayTotalSeconds)
        assertEquals(0, statsRole2.todayUnassignedSeconds)
    }

    @Test
    fun `today summary attributes unbound and stale role records to unassigned only`() {
        val logs = listOf(
            // 未绑定角色的步骤产生的记录（空标签）
            roleLog(1, 13, 8, 600, "[]"),
            // 标签只指向已删除的角色
            roleLog(2, 13, 9, 300, """["r_deleted"]"""),
            // 多选里含一个已删除角色 + 一个有效角色：仍归属有效角色，不算未分配
            roleLog(3, 13, 10, 120, """["r_deleted","r_1"]"""),
            // 正常绑定角色乙
            roleLog(4, 13, 11, 180, """["r_2"]"""),
            // 非法标签 JSON 按无标签处理
            roleLog(5, 13, 12, 60, "not-json")
        )

        val summary = StatsAggregator.computeTodayListeningSummary(logs, summaryRoles, now, zone)
        assertEquals(1260, summary.totalSeconds)
        // 10 + 5 + 1 分钟未分配；未分配时长不计入任何具体角色
        assertEquals(960, summary.unassignedSeconds)
        val roleMinutes = StatsAggregator.computeTodayRoleMinutes(logs, summaryRoles, now, zone)
        assertEquals(2, roleMinutes["r_1"])
        assertEquals(3, roleMinutes["r_2"])
    }

    @Test
    fun `today summary isolates midnight boundary clamps negative duration and matches pre-filtered overload`() {
        val logs = listOf(
            // 昨日 23:00 的 10 分钟未分配播放：不计入今日
            roleLog(1, 12, 23, 600),
            // 今日 00:00 的 1 分钟未分配播放
            roleLog(2, 13, 0, 60),
            // 今日 23:00 的 5 分钟一起听（仍在今日窗口内）
            roleLog(3, 13, 23, 300, """["r_1","r_2"]"""),
            // 异常负时长按 0 处理，不得拉低总计
            roleLog(4, 13, 10, -30, """["r_1"]""")
        )

        val summary = StatsAggregator.computeTodayListeningSummary(logs, summaryRoles, now, zone)
        assertEquals(TodayListeningSummary(totalSeconds = 360, unassignedSeconds = 60), summary)

        // 首页实际使用的重载：数据库查询本身已限定今日（observeSince 今日零点），
        // 因此对"仅含今日记录"的列表直接按 [0, +∞) 聚合，结果与按日期窗口聚合完全一致
        val todayOnlyLogs = logs.drop(1)
        assertEquals(
            summary,
            StatsAggregator.computeTodayListeningSummary(todayOnlyLogs, summaryRoles, 0L, Long.MAX_VALUE)
        )
        // 该重载不做时间过滤：混入昨日记录时会被计入，所以调用方必须先按今日取数
        assertEquals(
            TodayListeningSummary(totalSeconds = 960, unassignedSeconds = 660),
            StatsAggregator.computeTodayListeningSummary(logs, summaryRoles, 0L, Long.MAX_VALUE)
        )
        // 指定时间窗只聚合窗口内记录：[今日 08:00, 明日 00:00)
        val todayStart = LocalDate.of(2026, 12, 13).atStartOfDay(zone).toInstant().toEpochMilli()
        val hourMs = 3_600_000L
        assertEquals(
            TodayListeningSummary(totalSeconds = 300, unassignedSeconds = 0),
            StatsAggregator.computeTodayListeningSummary(
                logs, summaryRoles, todayStart + hourMs * 8, todayStart + hourMs * 24
            )
        )
        // 左闭右开：窗口起点处的记录计入，终点处的不计入
        assertEquals(
            TodayListeningSummary(totalSeconds = 60, unassignedSeconds = 60),
            StatsAggregator.computeTodayListeningSummary(
                logs, summaryRoles, todayStart, todayStart + hourMs * 8
            )
        )
    }

    @Test
    fun `scheduleHealth filters inactive modes disabled slots empty slots and computes exact expectedDays`() {
        val slots = listOf(
            ScheduleSlotEntity(id = 1L, mode = ScheduleMode.SCHOOL_DAY, startTime = "07:10", label = "早起", enabled = true),
            ScheduleSlotEntity(id = 2L, mode = ScheduleMode.REST_DAY, startTime = "08:30", label = "早起", enabled = true),
            ScheduleSlotEntity(id = 3L, mode = ScheduleMode.LONG_HOLIDAY, startTime = "08:00", label = "早起", enabled = true),
            ScheduleSlotEntity(id = 4L, mode = ScheduleMode.CUSTOM, startTime = "07:30", label = "早起", enabled = true),
            ScheduleSlotEntity(id = 5L, mode = ScheduleMode.SCHOOL_DAY, startTime = "17:00", label = "停用槽", enabled = false),
            ScheduleSlotEntity(id = 6L, mode = ScheduleMode.SCHOOL_DAY, startTime = "18:00", label = "空步骤槽", enabled = true)
        )
        val activeStepSlotIds = setOf(1L, 2L, 3L, 4L, 5L)
        val configs = mapOf(
            ScheduleMode.SCHOOL_DAY to 0b0011111, // 周一~五
            ScheduleMode.REST_DAY to 0b1100000,   // 周六~日
            ScheduleMode.CUSTOM to 0,             // 未勾选
            ScheduleMode.LONG_HOLIDAY to 0b1111111
        )
        val logs = listOf(
            // 近 7 天内上学日命中 2 天
            PlayLogEntity(id = 1, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 10, 7, 15), effectiveDurationSec = 600),
            PlayLogEntity(id = 2, trackId = 1, rootFolderName = "baidu", scheduleId = 1L, playedAt = epoch(12, 11, 7, 15), effectiveDurationSec = 600),
            // 休息日命中 1 天
            PlayLogEntity(id = 3, trackId = 1, rootFolderName = "baidu", scheduleId = 2L, playedAt = epoch(12, 12, 8, 35), effectiveDurationSec = 600)
        )

        // 普通周（长假期关闭）：仅返回上学日(5天)与休息日(2天)两个活跃且有启用步骤的槽位
        val normalStats = StatsAggregator.compute(
            logs = logs,
            tracks = emptyList(),
            folders = emptyList(),
            now = now,
            zone = zone,
            slots = slots,
            scheduleControl = com.xunting.domain.schedule.ScheduleControlState(isLongHoliday = false),
            modeWeekdayConfigs = configs,
            activeStepSlotIds = activeStepSlotIds
        )
        val normalHits = normalStats.scheduleHealth!!.slotHits
        assertEquals(2, normalHits.size)
        assertEquals(1L, normalHits[0].slotId)
        assertEquals("07:10", normalHits[0].startTime)
        assertEquals(2, normalHits[0].hitDays)
        assertEquals(5, normalHits[0].expectedDays)
        assertEquals("SCHOOL_DAY", normalHits[0].mode)
        assertEquals(2L, normalHits[1].slotId)
        assertEquals("08:30", normalHits[1].startTime)
        assertEquals(1, normalHits[1].hitDays)
        assertEquals(2, normalHits[1].expectedDays)
        assertEquals("REST_DAY", normalHits[1].mode)

        // 开启长假期接管：仅返回长假期槽位，分母为 7
        val holidayStats = StatsAggregator.compute(
            logs = logs,
            tracks = emptyList(),
            folders = emptyList(),
            now = now,
            zone = zone,
            slots = slots,
            scheduleControl = com.xunting.domain.schedule.ScheduleControlState(isLongHoliday = true),
            modeWeekdayConfigs = configs,
            activeStepSlotIds = activeStepSlotIds
        )
        val holidayHits = holidayStats.scheduleHealth!!.slotHits
        assertEquals(1, holidayHits.size)
        assertEquals(3L, holidayHits[0].slotId)
        assertEquals("08:00", holidayHits[0].startTime)
        assertEquals(7, holidayHits[0].expectedDays)
        assertEquals("LONG_HOLIDAY", holidayHits[0].mode)
    }
}
