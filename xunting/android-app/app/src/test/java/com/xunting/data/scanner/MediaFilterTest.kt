package com.xunting.data.scanner

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MediaFilterTest {

    @Test
    fun allowsAudioAndVideoAudioExtensionsCaseInsensitive() {
        val allowed = listOf(
            "Lesson 1.mp3", "story.m4a", "track.FLAC", "clip.wav",
            "foreststory.mp4", "demo_clip.MKV", "cartoon.mov", "podcast.webm",
            "episode.m4v", "movie.AVI", "stream.ts", "old.flv"
        )
        for (name in allowed) {
            assertTrue("应放行合法媒体文件: $name", MediaFilter.isValidAudioFile(name, 200_000L))
        }
    }

    @Test
    fun rejectsJunkHiddenAndTinyFiles() {
        val rejected = listOf(
            "readme.txt", "cover.jpg", "poster.nfo", "lyric.lrc",
            "._Lesson 1.mp3", ".hidden.mp4", "noext"
        )
        for (name in rejected) {
            assertFalse("应过滤杂项文件: $name", MediaFilter.isValidAudioFile(name, 200_000L))
        }
        // 小于 10KB 的无效碎片文件应被过滤
        assertFalse(MediaFilter.isValidAudioFile("tiny.mp4", 4_096L))
        // 垃圾目录拦截
        assertTrue(MediaFilter.isIgnoredDirectory("__MACOSX"))
        assertTrue(MediaFilter.isIgnoredDirectory(".thumbnails"))
        assertTrue(MediaFilter.isIgnoredDirectory(".hidden"))
        assertFalse(MediaFilter.isIgnoredDirectory("英语分级"))
    }
}
