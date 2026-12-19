package com.xunting.domain.schedule

import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.ModeParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Test

class EbbinghausPlannerTest {

    private fun track(id: Long) = TrackEntity(
        id = id,
        folderId = 1L,
        title = "曲目$id",
        fileName = "t$id.mp3",
        localPath = "/sdcard/Xunting/t$id.mp3",
        sortOrder = id.toInt(),
        durationMs = 60_000L
    )

    private val tracks = (0L until 5L).map { track(it) }
    private val params = ModeParams(
        dailyNew = 2,
        intervals = listOf(1),
        reviewRepeat = 1,
        newRepeat = 1,
        advanceEveryNDays = 1
    )

    @Test
    fun `cross day returns due review plus new tracks and advances day index`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"2026-12-12"}""",
            cursorIndex = 0,
            lastAdvanceDate = "2026-12-12",
            params = params,
            windowAdvance = WindowAdvance.DAILY,
            todayIso = "2026-12-13",
            dayIndex = 2
        )!!
        assertEquals(listOf(0L, 1L, 2L), result.tracks.map { it.id })
        assertEquals(3, result.nextDayIndex)
    }

    @Test
    fun `resetting history changes the playlist immediately`() {
        val before = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"2026-12-12"}""",
            cursorIndex = 0,
            lastAdvanceDate = "2026-12-12",
            params = params,
            windowAdvance = WindowAdvance.DAILY,
            todayIso = "2026-12-13",
            dayIndex = 2
        )!!
        val afterReset = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = null,
            cursorIndex = 0,
            lastAdvanceDate = null,
            params = params,
            windowAdvance = WindowAdvance.DAILY,
            todayIso = "2026-12-13",
            dayIndex = 0
        )!!
        assertNotEquals(before.tracks.map { it.id }, afterReset.tracks.map { it.id })
        assertEquals(listOf(0L, 1L), afterReset.tracks.map { it.id })
        assertEquals(0, afterReset.nextDayIndex)
    }

    @Test
    fun `same day session keeps the same day index and does not add a second new batch`() {
        val result = EbbinghausPlanner.plan(
            tracks = tracks,
            historyJson = """{"0":"2026-12-13"}""",
            cursorIndex = 2,
            lastAdvanceDate = "2026-12-13",
            params = params,
            windowAdvance = WindowAdvance.DAILY,
            todayIso = "2026-12-13",
            dayIndex = 3
        )!!
        assertEquals(listOf(0L), result.tracks.map { it.id })
        assertEquals(3, result.nextDayIndex)
    }
}
