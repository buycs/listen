package com.xunting.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CacheLruEvictorTest {

    private fun entry(id: Long, sizeMb: Long, accessedAt: Long) = CachedTrackEntry(
        trackId = id,
        localPath = "/sdcard/Xunting/cloud/track_$id.mp3",
        sizeBytes = sizeMb * 1024L * 1024L,
        lastAccessedAtMs = accessedAt
    )

    @Test
    fun evictsOldestNonActiveFirstAndProtectsPlayingAndDownloading() {
        // 总计 500MB，上限 250MB -> 需至少释放 250MB
        val entries = listOf(
            entry(1L, 100L, 1000L), // 最旧，但正在播放（绝对保护）
            entry(2L, 100L, 2000L), // 很旧，但在活跃计划滑窗内（延后淘汰）
            entry(3L, 100L, 3000L), // 非活跃，最旧候选 -> 应第 1 个淘汰
            entry(4L, 100L, 4000L), // 正在下载（绝对保护）
            entry(5L, 100L, 5000L)  // 非活跃，次旧候选 -> 应第 2 个淘汰
        )
        val evicted = CacheLruEvictor.planEviction(
            entries = entries,
            limitBytes = 250L * 1024L * 1024L,
            protectedTrackIds = setOf(1L, 4L),
            activeWindowTrackIds = setOf(2L)
        )
        // 需释放 250MB：先清 3(100MB) + 5(100MB) = 200MB，仍缺 50MB 再清活跃滑窗 2(100MB) = 300MB
        assertEquals(listOf(3L, 5L, 2L), evicted.map { it.trackId })
        assertFalse(evicted.any { it.trackId == 1L || it.trackId == 4L })
    }

    @Test
    fun preservesActiveWindowWhenNonActiveSufficient() {
        // 总计 400MB，上限 250MB -> 需释放 150MB
        val entries = listOf(
            entry(10L, 100L, 1000L), // 活跃计划滑窗内（虽最旧但应保留）
            entry(11L, 100L, 2000L), // 非活跃
            entry(12L, 100L, 3000L), // 非活跃
            entry(13L, 100L, 4000L)  // 非活跃
        )
        val evicted = CacheLruEvictor.planEviction(
            entries = entries,
            limitBytes = 250L * 1024L * 1024L,
            activeWindowTrackIds = setOf(10L)
        )
        // 只淘汰非活跃的 11 和 12（共 200MB >= 150MB），活跃计划曲目 10 完整保留
        assertEquals(listOf(11L, 12L), evicted.map { it.trackId })
    }

    @Test
    fun supportsEmergencyFreeSpaceEvenWhenLimitUnlimited() {
        val entries = listOf(
            entry(1L, 80L, 1000L),
            entry(2L, 80L, 2000L),
            entry(3L, 80L, 3000L)
        )
        val evicted = CacheLruEvictor.planEviction(
            entries = entries,
            limitBytes = 0L, // 不限缓存上限，但机身剩余空间触发紧急腾空间 100MB
            minBytesToFree = 100L * 1024L * 1024L
        )
        assertEquals(listOf(1L, 2L), evicted.map { it.trackId })
        assertTrue(evicted.sumOf { it.sizeBytes } >= 100L * 1024L * 1024L)
    }
}
