package com.xunting.domain.compiler

import com.xunting.data.db.TrackEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class PlanTrackSelectionTest {

    private fun track(id: Long, title: String, sortOrder: Int = id.toInt()) = TrackEntity(
        id = id,
        folderId = 1,
        title = title,
        fileName = "$title.mp3",
        localPath = "/sdcard/$title.mp3",
        sortOrder = sortOrder,
        durationMs = 60_000L
    )

    @Test
    fun `numbered titles sort by leading number`() {
        val tracks = listOf(track(1, "10.Ten"), track(2, "2.Two"), track(3, "1 .One"))
        assertEquals(
            listOf("1 .One", "2.Two", "10.Ten"),
            PlanTrackSelection.playable(tracks).map { it.title }
        )
    }

    @Test
    fun `unnumbered titles keep default order after numbered ones`() {
        val tracks = listOf(track(1, "Intro"), track(2, "2.Second"), track(3, "Outro"))
        assertEquals(
            listOf("2.Second", "Intro", "Outro"),
            PlanTrackSelection.playable(tracks).map { it.title }
        )
    }

    @Test
    fun `no numbered titles keeps original order`() {
        val tracks = listOf(track(1, "B"), track(2, "A"))
        assertEquals(
            listOf("B", "A"),
            PlanTrackSelection.playable(tracks).map { it.title }
        )
    }
}
