package com.xunting.domain.deletion

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TargetType
import com.xunting.data.db.TrackEntity
import com.xunting.data.model.LibrarySource
import com.xunting.domain.library.NetdiskCachePolicy
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 本地安全删除策略 + 网盘缓存状态即时失效回归测试。
 */
class LocalDeletionPolicyTest {

    @Test
    fun `path resolution rejects traversal and root itself_accepts files empty and nested dirs`() {
        val root = Files.createTempDirectory("xunting-delete-safe").toFile()
        try {
            val nested = File(root, "baidu/A").apply { mkdirs() }
            val file = File(nested, "01.mp3").apply { writeBytes(ByteArray(1024) { 1 }) }
            val emptyDir = File(root, "empty/child").apply { mkdirs() }
            val sibling = Files.createTempDirectory("xunting-delete-outside").toFile()

            assertEquals(file.canonicalFile, LocalDeletionPolicy.resolveSafeTarget("baidu/A/01.mp3", root))
            assertEquals(file.canonicalFile, LocalDeletionPolicy.resolveSafeTarget(file.absolutePath, root))
            assertEquals(nested.canonicalFile, LocalDeletionPolicy.resolveSafeTarget("baidu/A", root))
            assertEquals(emptyDir.canonicalFile, LocalDeletionPolicy.resolveSafeTarget("empty/child", root))

            assertNull(LocalDeletionPolicy.resolveSafeTarget("", root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget(".", root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget(root.absolutePath, root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget("../outside.mp3", root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget("baidu/../A/01.mp3", root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget("baidu/../../outside.mp3", root))
            assertNull(LocalDeletionPolicy.resolveSafeTarget(File(sibling, "x.mp3").absolutePath, root))
            sibling.deleteRecursively()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `recursive delete removes single files non-empty dirs and empty dirs`() {
        val root = Files.createTempDirectory("xunting-delete-tree").toFile()
        try {
            val dir = File(root, "baidu/A/B").apply { mkdirs() }
            val f1 = File(root, "single.mp3").apply { writeBytes(ByteArray(100) { 1 }) }
            val f2 = File(dir, "01.mp3").apply { writeBytes(ByteArray(200) { 2 }) }
            val f3 = File(dir, "02.mp3.xunting_part").apply { writeBytes(ByteArray(300) { 3 }) }
            val emptyDir = File(root, "empty").apply { mkdirs() }

            assertEquals(1, LocalDeletionPolicy.collectTreeStats(f1).fileCount)
            assertEquals(100L, LocalDeletionPolicy.collectTreeStats(f1).totalBytes)
            assertTrue(LocalDeletionPolicy.deleteTree(f1).deletedFiles == 1)
            assertFalse(f1.exists())

            val treeStats = LocalDeletionPolicy.collectTreeStats(File(root, "baidu"))
            assertEquals(2, treeStats.fileCount)
            assertEquals(500L, treeStats.totalBytes)
            assertTrue(treeStats.folderCount >= 3)

            val treeDelete = LocalDeletionPolicy.deleteTree(File(root, "baidu"))
            assertEquals(2, treeDelete.deletedFiles)
            assertEquals(500L, treeDelete.freedBytes)
            assertTrue(treeDelete.errors.isEmpty())
            assertFalse(File(root, "baidu").exists())

            val emptyDelete = LocalDeletionPolicy.deleteTree(emptyDir)
            assertEquals(0, emptyDelete.deletedFiles)
            assertFalse(emptyDir.exists())
            assertTrue(root.exists())
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `schedule impact counts enabled referencing steps and names accurately`() {
        val slotEnabled = ScheduleSlotEntity(id = 1, mode = com.xunting.data.db.ScheduleMode.SCHOOL_DAY, startTime = "16:25", label = "放学串播", enabled = true)
        val slotDisabled = ScheduleSlotEntity(id = 2, mode = com.xunting.data.db.ScheduleMode.SCHOOL_DAY, startTime = "20:00", label = "睡前", enabled = false)
        val plans = listOf(
            ListeningPlanEntity(id = 1, name = "A计划", sourceUri = "baidu/A", source = LibrarySource.LOCAL, playMode = PlaybackMode.ALL),
            ListeningPlanEntity(id = 2, name = "子目录计划", sourceUri = "baidu/A/sub", source = LibrarySource.LOCAL, playMode = PlaybackMode.ALL),
            ListeningPlanEntity(id = 3, name = "B计划", sourceUri = "baidu/B", source = LibrarySource.LOCAL, playMode = PlaybackMode.ALL),
            ListeningPlanEntity(id = 4, name = "指定曲目", sourceUri = "other", source = LibrarySource.LOCAL, targetType = TargetType.SPECIFIC_TRACKS, trackIdsJson = "[55]")
        )
        val steps = listOf(
            ScheduleStepEntity(id = 11, slotId = 1, orderIndex = 0, planId = 1),
            ScheduleStepEntity(id = 12, slotId = 1, orderIndex = 1, planId = 2),
            ScheduleStepEntity(id = 13, slotId = 2, orderIndex = 0, planId = 1),
            ScheduleStepEntity(id = 14, slotId = 1, orderIndex = 2, planId = 3),
            ScheduleStepEntity(id = 15, slotId = 1, orderIndex = 3, planId = 4, enabled = true),
            ScheduleStepEntity(id = 16, slotId = 1, orderIndex = 4, planId = 1, enabled = false)
        )
        val impactDir = LocalDeletionPolicy.computeScheduleImpact(
            plans = plans,
            steps = steps,
            slots = listOf(slotEnabled, slotDisabled),
            affectedTrackIds = emptySet(),
            targetPaths = setOf("baidu/A"),
            targetFileParentPath = null
        )
        // 仅启用步骤 11/12 命中（13 槽禁用、15 不相关路径、16 步骤禁用）
        assertEquals(2, impactDir.first)
        assertEquals(listOf("16:25 放学串播"), impactDir.second)

        val impactFile = LocalDeletionPolicy.computeScheduleImpact(
            plans = plans,
            steps = steps,
            slots = listOf(slotEnabled, slotDisabled),
            affectedTrackIds = emptySet(),
            targetPaths = setOf("baidu/A/01.mp3"),
            targetFileParentPath = "baidu/A"
        )
        // 删除 baidu/A/01.mp3 仅影响引用父目录 baidu/A 的计划（不误伤子目录计划 baidu/A/sub）
        assertEquals(1, impactFile.first)
        assertEquals(listOf("16:25 放学串播"), impactFile.second)

        val impactTrackRef = LocalDeletionPolicy.computeScheduleImpact(
            plans = plans,
            steps = steps,
            slots = listOf(slotEnabled, slotDisabled),
            affectedTrackIds = setOf(55L),
            targetPaths = setOf("whatever"),
            targetFileParentPath = null
        )
        assertEquals(1, impactTrackRef.first)
        assertEquals(listOf("16:25 放学串播"), impactTrackRef.second)
    }

    @Test
    fun `netdisk cache flag immediately turns false after local file removed`() {
        val root = Files.createTempDirectory("xunting-cache-state").toFile()
        try {
            val file = File(root, "baidu/A/01.mp3").apply {
                parentFile.mkdirs()
                writeBytes(ByteArray(4096) { 6 })
            }
            val remotePath = "/baidu/A/01.mp3"
            val cachedTrack = TrackEntity(
                id = 1,
                folderId = 10,
                title = "01",
                fileName = "01.mp3",
                source = LibrarySource.NETDISK,
                localPath = file.absolutePath,
                remotePath = remotePath,
                isCached = 1,
                fileSize = file.length()
            )
            assertTrue(NetdiskCachePolicy.isLocallyCached(root, remotePath, cachedTrack))
            // 删除物理缓存后，即使传入旧 DB 快照也必须立刻判定未缓存
            assertTrue(LocalDeletionPolicy.deleteTree(file).deletedFiles == 1)
            assertFalse(NetdiskCachePolicy.isLocallyCached(root, remotePath, cachedTrack))
            assertNull(NetdiskCachePolicy.resolveLocalTarget(root, "/../outside.mp3"))

            // 临时文件永远不算有效缓存
            val temp = File(root, "baidu/A/02.mp3.xunting_part").apply { writeBytes(ByteArray(4096) { 7 }) }
            assertFalse(NetdiskCachePolicy.isLocallyCached(root, "/baidu/A/02.mp3"))
            temp.delete()
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `residual temp files are never valid local cache or local audio`() {
        assertFalse(NetdiskCachePolicy.isLocallyCached(File("/nonexistent"), "/x.mp3"))
        val tempName = "01.mp3.xunting_part"
        assertTrue(com.xunting.data.scanner.MediaFilter.isTemporaryFile(tempName))
        assertTrue(com.xunting.data.scanner.MediaFilter.isTemporaryFile("01.mp3.tmp"))
        assertTrue(com.xunting.data.scanner.MediaFilter.isTemporaryFile("01.mp3.part"))
        assertFalse(com.xunting.data.scanner.MediaFilter.isValidAudioFile(tempName, 100_000L))
    }
}
