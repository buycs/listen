package com.xunting.data.scanner

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class NaturalOrderAndFilterTest {

    @Test
    fun `natural sort orders numbers by numeric value`() {
        val input = listOf(
            "Lesson 10.mp3",
            "Lesson 2.mp3",
            "Lesson 1.mp3",
            "Lesson 20.mp3",
            "Lesson 3.mp3"
        )
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(
            listOf("Lesson 1.mp3", "Lesson 2.mp3", "Lesson 3.mp3", "Lesson 10.mp3", "Lesson 20.mp3"),
            sorted
        )
    }

    @Test
    fun `natural sort handles chinese prefix and zero padding`() {
        val input = listOf("第12集.m4a", "第2集.m4a", "第100集.m4a", "第1集.m4a")
        val sorted = input.sortedWith(NaturalOrderComparator)
        assertEquals(listOf("第1集.m4a", "第2集.m4a", "第12集.m4a", "第100集.m4a"), sorted)
    }

    @Test
    fun `media filter rejects macOS junk, small files, and non-audio extensions`() {
        assertTrue(MediaFilter.isIgnoredDirectory("__MACOSX"))
        assertTrue(MediaFilter.isIgnoredDirectory(".thumbnails"))
        assertTrue(MediaFilter.isIgnoredDirectory(".hidden"))
        assertFalse(MediaFilter.isIgnoredDirectory("StoryLevel_C"))

        assertFalse(MediaFilter.isValidAudioFile("._01.mp3", 50_000L))
        assertFalse(MediaFilter.isValidAudioFile("01.mp3", 5_000L)) // < 10KB
        assertFalse(MediaFilter.isValidAudioFile("cover.jpg", 200_000L))
        assertFalse(MediaFilter.isValidAudioFile("01.lrc", 20_000L))

        assertTrue(MediaFilter.isValidAudioFile("01.mp3", 10_240L))
        assertTrue(MediaFilter.isValidAudioFile("02.WMA", 50_000L))
        assertTrue(MediaFilter.isValidAudioFile("03.ape", 1_000_000L))
        assertTrue(MediaFilter.isValidAudioFile("04.alac", 1_000_000L))
        assertTrue(MediaFilter.isValidAudioFile("05.flac", 1_000_000L))
    }
}
