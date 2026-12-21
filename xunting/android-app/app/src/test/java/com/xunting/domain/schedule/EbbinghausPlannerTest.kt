package com.xunting.domain.schedule

import com.xunting.data.db.TrackEntity
import com.xunting.domain.compiler.ModeParams
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class EbbinghausPlannerTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun track(id: Long) = TrackEntity(
        id = id,
        folderId = 1L,
        title = "曲目$id",
        fileName = "t$id.mp3",
        localPath = "/sdcard/Xunting/t$id.mp3",
        sortOrder = id.toInt(),
        durationMs = 60_000L
    )

    private val tracks = (0L until 8L).map { track(it) }
    private val params = ModeParams(
        dailyNew = 2,
        intervals = listOf(1, 2),
        reviewRepeat = 1,
        newRepeat = 1,
        advanceEveryNDays = 5 // 刻意设大于 1，验证彻底隔离滑窗残留参数
    )

    @Test
    fun `cross day returns due review plus new tracks and advances day index ignoring advanceEveryNDays`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"0"}""",
            cursorIndex = 1,
            lastAdvanceDate = "2026-12-12",
            params = params,
            todayIso = "2026-12-13",
            dayIndex = 0
        )!!
        assertEquals(listOf(0L, 1L, 2L), result.tracks.map { it.id })
        assertEquals(1, result.nextDayIndex)
        assertEquals("2026-12-13", result.lastAdvanceDate)
    }

    @Test
    fun `skipping five calendar days advances only one learning day and loses no review nodes`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"0","1":"0"}""",
            cursorIndex = 2,
            lastAdvanceDate = "2026-12-10",
            params = params,
            todayIso = "2026-12-15",
            dayIndex = 0
        )!!
        // 停听 5 天恢复仅推进到学习日 1（而非自然日差 5），interval=1 复习节点 0/1 全部保留
        assertEquals(1, result.nextDayIndex)
        assertEquals(listOf(0L, 1L, 2L, 3L), result.tracks.map { it.id })
    }

    @Test
    fun `resetting history changes the playlist immediately`() {
        val before = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"2"}""",
            cursorIndex = 1,
            lastAdvanceDate = "2026-12-12",
            params = params,
            todayIso = "2026-12-13",
            dayIndex = 2
        )!!
        val afterReset = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = null,
            cursorIndex = 0,
            lastAdvanceDate = null,
            params = params,
            todayIso = "2026-12-13",
            dayIndex = 0
        )!!
        assertNotEquals(before.tracks.map { it.id }, afterReset.tracks.map { it.id })
        assertEquals(listOf(0L, 1L), afterReset.tracks.map { it.id })
        assertEquals(0, afterReset.nextDayIndex)
    }

    @Test
    fun `same day session keeps the same day index and replays same batch without adding new tracks`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"0","1":"1","2":"3","3":"3"}""",
            cursorIndex = 4,
            lastAdvanceDate = "2026-12-13",
            params = params,
            todayIso = "2026-12-13",
            dayIndex = 3
        )!!
        // 学习日 3：diff=2 -> 曲目1到期复习；diff=0 -> 曲目2/3同日巩固；不抽新曲
        assertEquals(listOf(1L, 2L, 3L), result.tracks.map { it.id })
        assertEquals(3, result.nextDayIndex)
        assertEquals(4, result.nextCursorIndex)
    }

    @Test
    fun `legacy iso date history migrates seamlessly to day index format`() {
        val legacyJson = """{"0":"2026-12-10","1":"2026-12-11","2":"2026-12-12"}"""
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = legacyJson,
            cursorIndex = 3,
            lastAdvanceDate = "2026-12-12",
            params = params,
            todayIso = "2026-12-20", // 即使停听 8 天
            dayIndex = 2
        )!!
        // 折算：2026-12-10->0, 2026-12-11->1, 2026-12-12->2；恢复后学习日为 3
        // diff=2(曲目1), diff=1(曲目2) 到期复习 + 今日新学(曲目3,4)
        assertEquals(3, result.nextDayIndex)
        assertEquals(listOf(1L, 2L, 3L, 4L), result.tracks.map { it.id })
        val saved = json.decodeFromString<Map<String, String>>(result.historyJson)
        assertEquals("0", saved["0"])
        assertEquals("1", saved["1"])
        assertEquals("2", saved["2"])
        assertEquals("3", saved["3"])
        assertEquals("3", saved["4"])
    }

    @Test
    fun `clock rollback keeps review pool intact and does not rewind lastAdvanceDate`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"0","1":"1","2":"1"}""",
            cursorIndex = 3,
            lastAdvanceDate = "2026-12-20",
            params = params,
            todayIso = "2026-12-10", // 时钟回拨 10 天
            dayIndex = 1
        )!!
        assertEquals(1, result.nextDayIndex)
        assertEquals("2026-12-20", result.lastAdvanceDate)
        // 学习日 1 仍完整保留到期复习曲目 0 与当日曲目 1/2
        assertEquals(listOf(0L, 1L, 2L), result.tracks.map { it.id })
    }
}
