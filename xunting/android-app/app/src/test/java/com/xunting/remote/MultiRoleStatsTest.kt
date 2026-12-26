package com.xunting.remote

import com.xunting.data.db.FolderEntity
import com.xunting.data.db.PlayLogEntity
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.ChildRole
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate
import java.time.LocalDateTime
import java.time.ZoneId

/**
 * 多孩分角色统计口径测试：
 * - 一起听（一条记录多选角色）筛选全部时按设备实际时长只计一次，严禁翻倍；
 * - 具体角色各自完整计入；
 * - 未指定 = roleIds 为空 或 仅含已失效/被删角色 ID；
 * - todayRoleMinutes 按今日全量有效账本对每个角色独立累加；
 * - 各周期/趋势/目录/明细/角色独立目标均按筛选后记录重算。
 */
class MultiRoleStatsTest {

    private val zone = ZoneId.of("Asia/Shanghai")
    private val now = LocalDateTime.of(2026, 12, 17, 12, 0)
    private val today = LocalDate.of(2026, 12, 17)

    private val roles = listOf(
        ChildRole(id = "r_1", name = "大宝", colorHex = "#4E8A6E", dailyTargetMinutes = 120),
        ChildRole(id = "r_2", name = "二宝", colorHex = "#5B7FA6", dailyTargetMinutes = 90)
    )

    private fun epoch(date: LocalDate, hour: Int, minute: Int = 0): Long =
        date.atTime(hour, minute).atZone(zone).toInstant().toEpochMilli()

    private fun log(
        id: Long,
        trackId: Long,
        rootFolderName: String,
        date: LocalDate,
        hour: Int,
        seconds: Int,
        roleIdsJson: String
    ) = PlayLogEntity(
        id = id,
        trackId = trackId,
        rootFolderName = rootFolderName,
        playedAt = epoch(date, hour),
        effectiveDurationSec = seconds,
        roleIdsJson = roleIdsJson
    )

    private val tracks = listOf(
        TrackEntity(id = 1, folderId = 10, title = "英语第一课", fileName = "01.mp3", playCount = 3),
        TrackEntity(id = 2, folderId = 10, title = "英语第二课", fileName = "02.mp3", playCount = 1),
        TrackEntity(id = 3, folderId = 20, title = "语文古诗", fileName = "03.mp3", playCount = 1)
    )

    private val folders = listOf(
        FolderEntity(id = 10, name = "英语", relativePath = "baidu/英语"),
        FolderEntity(id = 20, name = "语文", relativePath = "baidu/语文")
    )

    private fun sampleLogs(): List<PlayLogEntity> = listOf(
        // 今日：15 分钟一起听（大宝+二宝）
        log(1, 1, "baidu", today, 8, 900, """["r_1","r_2"]"""),
        // 今日：10 分钟未指定
        log(2, 2, "baidu", today, 9, 600, "[]"),
        // 今日：5 分钟仅绑定已删除角色 ID
        log(3, 3, "baidu", today, 10, 300, """["r_deleted"]"""),
        // 昨天：5 分钟大宝（用于周期/趋势/全部统计）
        log(4, 1, "baidu", today.minusDays(1), 8, 300, """["r_1"]""")
    )

    @Test
    fun `all filter counts device duration once without doubling shared record`() {
        val statsNull = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = null,
            roles = roles
        )
        val statsAll = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "ALL",
            roles = roles
        )
        val statsBlank = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "",
            roles = roles
        )

        // 今日 15 + 10 + 5 = 30（绝不是 15+15+10+5=45），近7天 = 30+5 = 35，全部 = 35
        for (stats in listOf(statsNull, statsAll, statsBlank)) {
            assertEquals(30, stats.todayMinutes)
            assertEquals(35, stats.weekMinutes)
            assertEquals(35, stats.totalMinutes)
            assertEquals(30, stats.todayStats?.minutes)
            assertEquals(35, stats.weekStats?.minutes)
            assertEquals(35, stats.allStats?.minutes)
            assertEquals(30, stats.daily.last().minutes)
            assertEquals(30, stats.todayAlbums.sumOf { it.minutes })
            assertEquals(3, stats.todayRecords.size)
            assertEquals(30, stats.todayRecords.sumOf { it.durationSec } / 60)
            // 选全部返回全局目标 60
            assertEquals(60, stats.dailyTargetMinutes)
            // roles 与 todayRoleMinutes 随响应返回
            assertEquals(roles, stats.roles)
            assertEquals(mapOf("r_1" to 15, "r_2" to 15), stats.todayRoleMinutes)
        }
    }

    @Test
    fun `specific role filter counts every matching record and uses role own target`() {
        val r1 = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "r_1",
            roles = roles
        )
        assertEquals(15, r1.todayMinutes)
        assertEquals(20, r1.weekMinutes) // 今日 15 + 昨天 5
        assertEquals(20, r1.totalMinutes)
        assertEquals(15, r1.todayStats?.minutes)
        assertEquals(20, r1.weekStats?.minutes)
        assertEquals(20, r1.allStats?.minutes)
        assertEquals(15, r1.daily.last().minutes)
        assertEquals(5, r1.daily[r1.daily.size - 2].minutes)
        assertEquals(15, r1.todayAlbums.sumOf { it.minutes })
        assertEquals(1, r1.todayRecords.size)
        assertEquals(listOf("r_1", "r_2"), r1.todayRecords.single().roleIds)
        assertEquals(120, r1.dailyTargetMinutes) // 大宝自己的目标
        assertEquals(mapOf("r_1" to 15, "r_2" to 15), r1.todayRoleMinutes)

        val r2 = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "r_2",
            roles = roles
        )
        assertEquals(15, r2.todayMinutes)
        assertEquals(15, r2.weekMinutes)
        assertEquals(1, r2.todayRecords.size)
        assertEquals(90, r2.dailyTargetMinutes) // 二宝自己的目标

        // 一起听的同一条 15 分钟：大宝 15、二宝 15（各角色完整计入）
        assertEquals(r1.todayMinutes, r2.todayMinutes)
        // 但全部筛选仍为 30，不因多选翻倍
        val all = StatsAggregator.compute(sampleLogs(), tracks, folders, now, zone, roles = roles)
        assertEquals(30, all.todayMinutes)
    }

    @Test
    fun `unassigned filter matches empty role ids and stale deleted role ids`() {
        val unassigned = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "UNASSIGNED",
            roles = roles
        )
        // 未指定 = 10 分钟空 + 5 分钟已删角色 = 15 分钟
        assertEquals(15, unassigned.todayMinutes)
        assertEquals(15, unassigned.weekMinutes)
        assertEquals(15, unassigned.totalMinutes)
        assertEquals(15, unassigned.todayStats?.minutes)
        assertEquals(15, unassigned.allStats?.minutes)
        assertEquals(2, unassigned.todayRecords.size)
        val roleIdsList = unassigned.todayRecords.map { it.roleIds }
        assertTrue(roleIdsList.any { it.isEmpty() })
        assertTrue(roleIdsList.any { it == listOf("r_deleted") })
        // 未指定返回全局目标
        assertEquals(60, unassigned.dailyTargetMinutes)
    }

    @Test
    fun `today role minutes independently accumulates each role and ignores yesterday`() {
        val map = StatsAggregator.computeTodayRoleMinutes(sampleLogs(), roles, now, zone)
        assertEquals(15, map["r_1"])
        assertEquals(15, map["r_2"])
        assertFalse(map.containsKey("r_deleted"))

        // 无角色配置时返回空 map
        assertEquals(emptyMap<String, Int>(), StatsAggregator.computeTodayRoleMinutes(sampleLogs(), emptyList(), now, zone))

        // 一条 30 分钟双角色记录：两角色各自 +30
        val shared = listOf(
            log(1, 1, "baidu", today, 8, 1800, """["r_1","r_2"]"""),
            log(2, 1, "baidu", today, 9, 600, """["r_1"]""")
        )
        val map2 = StatsAggregator.computeTodayRoleMinutes(shared, roles, now, zone)
        assertEquals(40, map2["r_1"])
        assertEquals(30, map2["r_2"])

        // 统计接口内 todayRoleMinutes 同样独立累加（即使筛选 r_1）
        val r1 = StatsAggregator.compute(shared, tracks, folders, now, zone, roleFilter = "r_1", roles = roles)
        assertEquals(40, r1.todayMinutes)
        assertEquals(mapOf("r_1" to 40, "r_2" to 30), r1.todayRoleMinutes)
    }

    @Test
    fun `day records support role filter and expose roleIds for ledger retagging`() {
        val allRecords = StatsAggregator.buildDayRecords(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            date = today,
            zone = zone
        )
        assertEquals(3, allRecords.size)
        assertEquals(listOf("r_1", "r_2"), allRecords.first { it.logId == 1L }.roleIds)
        assertEquals(emptyList<String>(), allRecords.first { it.logId == 2L }.roleIds)

        val r1Records = StatsAggregator.buildDayRecords(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            date = today,
            zone = zone,
            roleFilter = "r_1",
            roles = roles
        )
        assertEquals(1, r1Records.size)
        assertEquals(1L, r1Records.single().logId)

        val unassignedRecords = StatsAggregator.buildDayRecords(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            date = today,
            zone = zone,
            roleFilter = "UNASSIGNED",
            roles = roles
        )
        assertEquals(setOf(2L, 3L), unassignedRecords.map { it.logId }.toSet())
    }

    @Test
    fun `role filter target linkage uses global vs role target and reflects updates`() {
        val globalTarget = 240
        val roleA = ChildRole(id = "r_1", name = "大宝", colorHex = "#4E8A6E", dailyTargetMinutes = 120)
        val roleB = ChildRole(id = "r_2", name = "二宝", colorHex = "#5B7FA6", dailyTargetMinutes = 60)
        val testRoles = listOf(roleA, roleB)
        // 今日：共听（A+B）30 分钟 + A 独听 15 分钟 + 未归类 10 分钟
        val logs = listOf(
            log(1, 1, "baidu", today, 8, 1800, """["r_1","r_2"]"""),
            log(2, 1, "baidu", today, 9, 900, """["r_1"]"""),
            log(3, 1, "baidu", today, 10, 600, "[]")
        )

        val all = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = globalTarget,
            roleFilter = "ALL",
            roles = testRoles
        )
        // 全部：共听去重不翻倍，55 分钟，目标为全局 240，globalDailyTargetMinutes 同步为 240
        assertEquals(55, all.todayMinutes)
        assertEquals(55, all.todayStats?.minutes)
        assertEquals(240, all.dailyTargetMinutes)
        assertEquals(240, all.globalDailyTargetMinutes)
        // 55 / 240 = 22.9%：四舍五入 23%，向下取整 22%
        assertEquals(23, kotlin.math.round(55.0 * 100.0 / all.dailyTargetMinutes).toInt())
        assertEquals(22, 55 * 100 / all.dailyTargetMinutes)
        assertEquals(mapOf("r_1" to 45, "r_2" to 30), all.todayRoleMinutes)

        val roleAFilter = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = globalTarget,
            roleFilter = "r_1",
            roles = testRoles
        )
        assertEquals(45, roleAFilter.todayMinutes)
        assertEquals(45, roleAFilter.todayStats?.minutes)
        assertEquals(120, roleAFilter.dailyTargetMinutes)
        assertEquals(240, roleAFilter.globalDailyTargetMinutes)

        val roleBFilter = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = globalTarget,
            roleFilter = "r_2",
            roles = testRoles
        )
        assertEquals(30, roleBFilter.todayMinutes)
        assertEquals(30, roleBFilter.todayStats?.minutes)
        assertEquals(60, roleBFilter.dailyTargetMinutes)
        assertEquals(240, roleBFilter.globalDailyTargetMinutes)

        // 修改全局目标后重新聚合：全部立即用新全局目标；具体角色仍用各自目标，global 同步新值
        val allAfterGlobalChange = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 300,
            roleFilter = "ALL",
            roles = testRoles
        )
        assertEquals(300, allAfterGlobalChange.dailyTargetMinutes)
        assertEquals(300, allAfterGlobalChange.globalDailyTargetMinutes)

        val roleAAfterGlobalChange = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 300,
            roleFilter = "r_1",
            roles = testRoles
        )
        assertEquals(120, roleAAfterGlobalChange.dailyTargetMinutes)
        assertEquals(300, roleAAfterGlobalChange.globalDailyTargetMinutes)

        // 修改角色目标后重新聚合：角色目标立即生效，全局目标保持不变
        val updatedRoles = listOf(roleA.copy(dailyTargetMinutes = 150), roleB)
        val roleAAfterRoleChange = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = globalTarget,
            roleFilter = "r_1",
            roles = updatedRoles
        )
        assertEquals(150, roleAAfterRoleChange.dailyTargetMinutes)
        assertEquals(240, roleAAfterRoleChange.globalDailyTargetMinutes)

        // dailyTargetMinutes <= 0 除零保护：不崩溃且回退为合法正数目标
        val zeroGlobal = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 0,
            roleFilter = "ALL",
            roles = testRoles
        )
        assertTrue(zeroGlobal.dailyTargetMinutes in 5..600)
        assertTrue(zeroGlobal.globalDailyTargetMinutes in 5..600)

        val zeroRole = StatsAggregator.compute(
            logs = logs,
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = globalTarget,
            roleFilter = "r_1",
            roles = listOf(roleA.copy(dailyTargetMinutes = 0))
        )
        assertTrue(zeroRole.dailyTargetMinutes in 5..600)
        assertEquals(240, zeroRole.globalDailyTargetMinutes)
    }

    @Test
    fun `protocol json contracts expose roles, todayRoleMinutes, roleIds and role command responses`() {
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val stats = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            roleFilter = "r_1",
            roles = roles
        )
        val statsObj = json.parseToJsonElement(json.encodeToString(stats)).jsonObject
        assertEquals(120, statsObj["dailyTargetMinutes"]?.jsonPrimitive?.content?.toInt())
        assertEquals(60, statsObj["globalDailyTargetMinutes"]?.jsonPrimitive?.content?.toInt())
        assertEquals(2, statsObj["roles"]!!.jsonArray.size)
        val todayRoleMinutes = statsObj["todayRoleMinutes"]!!.jsonObject
        assertEquals("15", todayRoleMinutes["r_1"]!!.jsonPrimitive.content)
        assertEquals("15", todayRoleMinutes["r_2"]!!.jsonPrimitive.content)
        val recordObj = statsObj["todayRecords"]!!.jsonArray.single().jsonObject
        assertEquals(listOf("r_1", "r_2"), recordObj["roleIds"]!!.jsonArray.map { it.jsonPrimitive.content })

        val upsertResp = json.parseToJsonElement(
            json.encodeToString(RoleUpsertResponseDto(role = roles[0], roles = roles))
        ).jsonObject
        assertEquals("r_1", upsertResp["role"]!!.jsonObject["id"]!!.jsonPrimitive.content)
        assertEquals(2, upsertResp["roles"]!!.jsonArray.size)

        val deleteResp = json.parseToJsonElement(json.encodeToString(RolesResponseDto(roles = roles.take(1)))).jsonObject
        assertEquals(1, deleteResp["roles"]!!.jsonArray.size)

        val updateResp = json.parseToJsonElement(
            json.encodeToString(UpdatePlayLogRolesResponseDto(logId = 9L, roleIds = listOf("r_2")))
        ).jsonObject
        assertEquals(9L, updateResp["logId"]!!.jsonPrimitive.content.toLong())
        assertEquals("r_2", updateResp["roleIds"]!!.jsonArray.single().jsonPrimitive.content)

        val stepDto = ScheduleStepDto(id = 1, planId = 2, roleIds = listOf("r_1", "r_2"))
        val stepObj = json.parseToJsonElement(json.encodeToString(stepDto)).jsonObject
        assertEquals(listOf("r_1", "r_2"), stepObj["roleIds"]!!.jsonArray.map { it.jsonPrimitive.content })

        // StatusSnapshot 序列化包含 roles / todayRoleMinutes
        val status = StatusSnapshot(
            ts = 1L,
            playing = false,
            volume = VolumeDto(current = 50, outputType = "SPEAKER", deviceName = "", loudnessNorm = true),
            health = HealthTelemetryDto(
                batteryPct = 80,
                charging = false,
                batteryTempC = 30.0,
                freeStorageGb = 10.0,
                openListAlive = true,
                localWebEnabled = false
            ),
            settings = SettingsSummaryDto(
                headsetMaxVol = 45,
                softStopMaxOvertimeMin = 10,
                loudnessNorm = true,
                btSpeakerKeepAlive = false,
                rootDirPath = "/sdcard/Xunting"
            ),
            roles = roles,
            todayRoleMinutes = mapOf("r_1" to 15, "r_2" to 15)
        )
        val statusObj = json.parseToJsonElement(json.encodeToString(status)).jsonObject
        assertEquals(2, statusObj["roles"]!!.jsonArray.size)
        assertEquals(
            "15",
            statusObj["todayRoleMinutes"]!!.jsonObject["r_1"]!!.jsonPrimitive.content
        )
        val settingsObj = statusObj["settings"]!!.jsonObject
        assertEquals("60", settingsObj["dailyTargetMinutes"]!!.jsonPrimitive.content)
        assertEquals("60", settingsObj["globalDailyTargetMinutes"]!!.jsonPrimitive.content)
        assertEquals(emptyList<JsonElement>().size, json.parseToJsonElement("[]").jsonArray.size)
    }

    @Test
    fun `byRole bundle matches per-role compute for multi-role ALL query and is null otherwise`() {
        val all = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "ALL",
            roles = roles
        )
        val byRole = all.byRole
        assertTrue("多孩查 ALL 时应附带 byRole", byRole != null && byRole.size == 2)

        for (role in roles) {
            val single = StatsAggregator.compute(
                logs = sampleLogs(),
                tracks = tracks,
                folders = folders,
                now = now,
                zone = zone,
                dailyTargetMinutes = 60,
                roleFilter = role.id,
                roles = roles
            )
            assertEquals("指定单个角色时不附带 byRole", null, single.byRole)
            val bundle = byRole!![role.id]!!
            assertEquals(single.todayMinutes, bundle.todayMinutes)
            assertEquals(single.weekMinutes, bundle.weekMinutes)
            assertEquals(single.totalMinutes, bundle.totalMinutes)
            assertEquals(single.dailyTargetMinutes, bundle.dailyTargetMinutes)
            assertEquals(single.todayRecords, bundle.todayRecords)
            assertEquals(single.todayAlbums, bundle.todayAlbums)
            assertEquals(single.daily, bundle.daily)
            assertEquals(single.monthly, bundle.monthly)
        }

        val singleChild = StatsAggregator.compute(
            logs = sampleLogs(),
            tracks = tracks,
            folders = folders,
            now = now,
            zone = zone,
            dailyTargetMinutes = 60,
            roleFilter = "ALL",
            roles = roles.take(1)
        )
        assertEquals("单孩场景不附带 byRole", null, singleChild.byRole)
    }

    @Test
    fun `mastery ranking follows role filter with shared listening and completed counts`() {
        val threeRoles = listOf(
            ChildRole(id = "r_1", name = "大宝", colorHex = "#4E8A6E", dailyTargetMinutes = 120),
            ChildRole(id = "r_2", name = "二宝", colorHex = "#5B7FA6", dailyTargetMinutes = 90),
            ChildRole(id = "r_3", name = "三宝", colorHex = "#C2845A", dailyTargetMinutes = 60)
        )
        val masteryTracks = listOf(
            TrackEntity(id = 1, folderId = 10, title = "英语第一课", fileName = "01.mp3", playCount = 3),
            TrackEntity(id = 2, folderId = 10, title = "英语第二课", fileName = "02.mp3", playCount = 2),
            TrackEntity(id = 3, folderId = 20, title = "语文古诗", fileName = "03.mp3", playCount = 1),
            TrackEntity(id = 4, folderId = 30, title = "科学百科", fileName = "04.mp3", playCount = 1)
        )
        val masteryFolders = listOf(
            FolderEntity(id = 10, name = "英语", relativePath = "baidu/英语"),
            FolderEntity(id = 20, name = "语文", relativePath = "baidu/语文"),
            FolderEntity(id = 30, name = "科学", relativePath = "baidu/科学")
        )
        val masteryLogs = listOf(
            // 一起听（r_1 + r_2）已完播：双方各计 1 遍
            PlayLogEntity(
                id = 1, trackId = 1, rootFolderName = "baidu",
                playedAt = epoch(today, 8), effectiveDurationSec = 600, completed = 1,
                roleIdsJson = """["r_1","r_2"]"""
            ),
            // r_1 独听已完播：仅计入 r_1
            PlayLogEntity(
                id = 2, trackId = 1, rootFolderName = "baidu",
                playedAt = epoch(today, 9), effectiveDurationSec = 600, completed = 1,
                roleIdsJson = """["r_1"]"""
            ),
            // r_2 独听未完播（completed=0）：不计听熟遍数，仅更新 lastPlayedAt
            PlayLogEntity(
                id = 3, trackId = 2, rootFolderName = "baidu",
                playedAt = epoch(today, 10), effectiveDurationSec = 300, completed = 0,
                roleIdsJson = """["r_2"]"""
            ),
            // r_2 独听已完播：仅计入 r_2
            PlayLogEntity(
                id = 4, trackId = 3, rootFolderName = "baidu",
                playedAt = epoch(today, 11), effectiveDurationSec = 420, completed = 1,
                roleIdsJson = """["r_2"]"""
            ),
            // 未分配角色已完播：仅计入 UNASSIGNED
            PlayLogEntity(
                id = 5, trackId = 4, rootFolderName = "baidu",
                playedAt = epoch(today, 12), effectiveDurationSec = 300, completed = 1,
                roleIdsJson = "[]"
            ),
            // 已删除角色 ID 已完播：计入 UNASSIGNED
            PlayLogEntity(
                id = 6, trackId = 2, rootFolderName = "baidu",
                playedAt = epoch(today, 13), effectiveDurationSec = 300, completed = 1,
                roleIdsJson = """["r_deleted"]"""
            )
        )

        // ALL 维持按全局 tracks.playCount 聚合，多角色共听不翻倍
        val all = StatsAggregator.compute(
            logs = masteryLogs, tracks = masteryTracks, folders = masteryFolders,
            now = now, zone = zone, roleFilter = "ALL", roles = threeRoles
        )
        assertEquals(listOf(3, 2, 1, 1), all.topTracks.map { it.playCount })
        assertEquals(5, all.albums.first { it.folderId == 10L }.totalPlays)

        // 大宝 r_1：仅英语第一课 2 遍（一起听 1 + 独听 1）
        val r1 = StatsAggregator.compute(
            logs = masteryLogs, tracks = masteryTracks, folders = masteryFolders,
            now = now, zone = zone, roleFilter = "r_1", roles = threeRoles
        )
        assertEquals(listOf(TopTrackDto(1L, "英语第一课", 2)), r1.topTracks)
        assertEquals(1, r1.albums.size)
        val r1English = r1.albums.single()
        assertEquals(10L, r1English.folderId)
        assertEquals(2, r1English.totalPlays)
        assertEquals(1, r1English.listenedCount)
        assertEquals(1.0f, r1English.avgPlays, 0.001f)
        assertEquals(epoch(today, 9), r1English.lastPlayedAt)

        // 二宝 r_2：英语第一课 1 遍（一起听）+ 语文古诗 1 遍（独听）；英语第二课 completed=0 不计入
        val r2 = StatsAggregator.compute(
            logs = masteryLogs, tracks = masteryTracks, folders = masteryFolders,
            now = now, zone = zone, roleFilter = "r_2", roles = threeRoles
        )
        assertEquals(
            listOf(
                TopTrackDto(3L, "语文古诗", 1),
                TopTrackDto(1L, "英语第一课", 1)
            ),
            r2.topTracks
        )
        assertEquals(listOf(20L, 10L), r2.albums.map { it.folderId })
        val r2English = r2.albums.first { it.folderId == 10L }
        assertEquals(1, r2English.totalPlays)
        assertEquals(1, r2English.listenedCount)
        assertEquals(0.5f, r2English.avgPlays, 0.001f)
        assertEquals(epoch(today, 10), r2English.lastPlayedAt)

        // 三宝 r_3：无任何记录，必须返回空列表
        val r3 = StatsAggregator.compute(
            logs = masteryLogs, tracks = masteryTracks, folders = masteryFolders,
            now = now, zone = zone, roleFilter = "r_3", roles = threeRoles
        )
        assertTrue(r3.albums.isEmpty())
        assertTrue(r3.topTracks.isEmpty())

        // UNASSIGNED：科学百科 1 遍 + 英语第二课 1 遍
        val unassigned = StatsAggregator.compute(
            logs = masteryLogs, tracks = masteryTracks, folders = masteryFolders,
            now = now, zone = zone, roleFilter = "UNASSIGNED", roles = threeRoles
        )
        assertEquals(
            listOf(
                TopTrackDto(2L, "英语第二课", 1),
                TopTrackDto(4L, "科学百科", 1)
            ),
            unassigned.topTracks
        )
        assertEquals(setOf(30L, 10L), unassigned.albums.map { it.folderId }.toSet())

        // byRole 中的 albums / topTracks 与单独查角色 100% 一致
        val byRole = all.byRole!!
        assertEquals(3, byRole.size)
        for ((role, expected) in listOf(threeRoles[0] to r1, threeRoles[1] to r2, threeRoles[2] to r3)) {
            assertEquals(expected.albums, byRole[role.id]!!.albums)
            assertEquals(expected.topTracks, byRole[role.id]!!.topTracks)
        }

        // JSON 兼容：RoleStatsBundleDto 序列化含 topTracks，旧 JSON 缺省 topTracks 可反序列化为空列表
        val json = Json { encodeDefaults = true; ignoreUnknownKeys = true }
        val encodedBundle = json.encodeToString(byRole["r_1"]!!)
        assertTrue(encodedBundle.contains("\"topTracks\""))
        val legacyBundleJson = """{"todayMinutes":5,"weekMinutes":5,"totalMinutes":5,"todayBySubject":[],"weekBySubject":[]}"""
        val decodedLegacy = json.decodeFromString(RoleStatsBundleDto.serializer(), legacyBundleJson)
        assertTrue(decodedLegacy.topTracks.isEmpty())
    }
}
