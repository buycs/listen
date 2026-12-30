package com.xunting.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * 受控递归目录缓存预检单测：
 * 深度/文件数硬上限、已缓存与队列去重、四类确认条件（子目录/30 首/300MB/空间不足）、扫描取消。
 */
class CloudCachePlannerTest {

    private fun dir(remotePath: String) = WebDavEntry(
        name = remotePath.substringAfterLast('/'),
        remotePath = remotePath,
        isDirectory = true
    )

    private fun file(remotePath: String, size: Long = 1024L) = WebDavEntry(
        name = remotePath.substringAfterLast('/'),
        remotePath = remotePath,
        isDirectory = false,
        fileSize = size,
        format = remotePath.substringAfterLast('.', "").lowercase()
    )

    private fun planner(
        tree: Map<String, List<WebDavEntry>>,
        rootDir: File = Files.createTempDirectory("xunting-cloud-scan").toFile(),
        activePaths: Set<String> = emptySet(),
        freeBytes: Long = 10L * 1024L * 1024L * 1024L,
        throttleMs: Long = 0L,
        requestedPaths: MutableList<String>? = null
    ): CloudCachePlanner = CloudCachePlanner(
        listDirectory = { path ->
            requestedPaths?.add(path)
            tree[path].orEmpty()
        },
        rootDir = rootDir,
        activeQueuePaths = { activePaths },
        freeSpaceBytesProvider = { freeBytes },
        throttleMs = throttleMs
    )

    @Test
    fun `depth hard cap scans root plus 2 child layers and flags deeper dirs truncated`() = runBlocking {
        val tree = mapOf(
            "/cloud" to listOf(dir("/cloud/L1"), file("/cloud/root.mp3")),
            "/cloud/L1" to listOf(dir("/cloud/L1/L2"), file("/cloud/L1/l1.mp3")),
            "/cloud/L1/L2" to listOf(dir("/cloud/L1/L2/L3"), file("/cloud/L1/L2/l2.mp3")),
            "/cloud/L1/L2/L3" to listOf(file("/cloud/L1/L2/L3/l3-should-not-scan.mp3"))
        )
        val requested = mutableListOf<String>()
        val result = planner(tree, requestedPaths = requested).scan("/cloud")

        assertEquals(listOf("/cloud", "/cloud/L1", "/cloud/L1/L2"), requested)
        assertTrue(result.preview.truncatedByLimit)
        assertEquals("max_depth", result.preview.limitReason)
        assertTrue(result.preview.hasSubdirectories)
        assertEquals(3, result.preview.totalDirs)
        assertEquals(3, result.preview.scannedMediaFiles)
        assertEquals(3, result.preview.pendingCount)
        assertTrue(result.preview.needsConfirm)
        assertFalse(result.preview.insufficientSpace)
        assertEquals(
            setOf("/cloud/root.mp3", "/cloud/L1/l1.mp3", "/cloud/L1/L2/l2.mp3"),
            result.pendingEntries.map { it.remotePath }.toSet()
        )
    }

    @Test
    fun `maxFiles hard cap keeps first 200 files and marks truncated`() = runBlocking {
        val files = (1..205).map { idx ->
            file("/big/%03d.mp3".format(idx), size = 1024L)
        }
        val tree = mapOf("/big" to files)
        val result = planner(tree).scan("/big")

        assertEquals(200, result.preview.scannedMediaFiles)
        assertEquals(200, result.preview.pendingCount)
        assertTrue(result.preview.truncatedByLimit)
        assertEquals("max_files", result.preview.limitReason)
        assertEquals(200, result.pendingEntries.size)
        assertTrue(result.preview.needsConfirm)
        assertEquals("/big/001.mp3", result.pendingEntries.first().remotePath)
        assertFalse(result.pendingEntries.any { it.remotePath == "/big/201.mp3" })
    }

    @Test
    fun `already cached physical files and active queue files are skipped`() = runBlocking {
        val root = Files.createTempDirectory("xunting-cloud-skip").toFile()
        try {
            val cachedFile = File(root, "cloud/A/cached.mp3")
            cachedFile.parentFile?.mkdirs()
            cachedFile.writeBytes(ByteArray(2048) { 1 })
            val tree = mapOf(
                "/cloud/A" to listOf(
                    file("/cloud/A/cached.mp3", 2048L),
                    file("/cloud/A/queued.mp3", 3072L),
                    file("/cloud/A/new.mp3", 4096L)
                )
            )
            val result = planner(
                tree = tree,
                rootDir = root,
                activePaths = setOf("/cloud/A/queued.mp3")
            ).scan("/cloud/A")

            assertEquals(3, result.preview.scannedMediaFiles)
            assertEquals(2, result.preview.alreadyCachedCount)
            assertEquals(1, result.preview.pendingCount)
            assertEquals(4096L, result.preview.pendingBytes)
            assertEquals(listOf("/cloud/A/new.mp3"), result.pendingEntries.map { it.remotePath })
            assertFalse(result.preview.truncatedByLimit)
            assertFalse(result.preview.hasSubdirectories)
            // 单层小目录且空间充足 → 无需二次确认
            assertFalse(result.preview.needsConfirm)
        } finally {
            root.deleteRecursively()
        }
    }

    @Test
    fun `needsConfirm triggers for subdirectories and over 30 pending files`() = runBlocking {
        val oneSubDir = mapOf(
            "/parent" to listOf(dir("/parent/child"), file("/parent/a.mp3")),
            "/parent/child" to listOf(file("/parent/child/b.mp3"))
        )
        val withSub = planner(oneSubDir).scan("/parent")
        assertTrue(withSub.preview.hasSubdirectories)
        assertFalse(withSub.preview.truncatedByLimit)
        assertTrue(withSub.preview.needsConfirm)

        val thirtyOne = mapOf(
            "/many" to (1..31).map { file("/many/%02d.mp3".format(it)) }
        )
        val manyResult = planner(thirtyOne).scan("/many")
        assertEquals(31, manyResult.preview.pendingCount)
        assertTrue(manyResult.preview.needsConfirm)

        val thirty = mapOf(
            "/exact30" to (1..30).map { file("/exact30/%02d.mp3".format(it)) }
        )
        val exactResult = planner(thirty).scan("/exact30")
        assertEquals(30, exactResult.preview.pendingCount)
        assertFalse(exactResult.preview.needsConfirm)
    }

    @Test
    fun `needsConfirm and insufficientSpace use 300MB and 500MB thresholds`() = runBlocking {
        val bigFile = 301L * 1024L * 1024L
        val tree = mapOf("/bigfile" to listOf(file("/bigfile/huge.mp3", bigFile)))
        val bigResult = planner(tree, freeBytes = 10L * 1024L * 1024L * 1024L).scan("/bigfile")
        assertTrue(bigResult.preview.needsConfirm)
        assertFalse(bigResult.preview.insufficientSpace)

        val pending = 10L * 1024L * 1024L
        val reserve = 500L * 1024L * 1024L
        val smallTree = mapOf("/space" to listOf(file("/space/a.mp3", pending)))
        val insufficient = planner(smallTree, freeBytes = pending + reserve - 1L).scan("/space")
        assertTrue(insufficient.preview.insufficientSpace)
        assertTrue(insufficient.preview.needsConfirm)

        val exactlyEnough = planner(smallTree, freeBytes = pending + reserve).scan("/space")
        assertFalse(exactlyEnough.preview.insufficientSpace)
        assertFalse(exactlyEnough.preview.needsConfirm)
    }

    @Test
    fun `scan supports cancellation during throttled traversal`() = runBlocking {
        val started = CompletableDeferred<Unit>()
        val planner = CloudCachePlanner(
            listDirectory = { path ->
                if (path == "/cancel") {
                    listOf(dir("/cancel/L1"))
                } else {
                    started.complete(Unit)
                    awaitCancellation()
                }
            },
            rootDir = Files.createTempDirectory("xunting-cloud-cancel").toFile(),
            freeSpaceBytesProvider = { 10L * 1024L * 1024L * 1024L },
            throttleMs = 0L
        )
        val deferred = async(Dispatchers.Default) { planner.scan("/cancel") }
        started.await()
        deferred.cancel()
        try {
            deferred.await()
            fail("扫描协程应可被中途取消")
        } catch (_: CancellationException) {
            assertTrue(deferred.isCancelled)
        }
    }
}
