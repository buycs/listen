package com.xunting.remote

import com.xunting.data.scanner.MediaFilter
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InputStream
import java.nio.file.Files

class LocalLanFileTransferTest {

    private val tempDirs = mutableListOf<File>()

    private fun newRoot(): File =
        Files.createTempDirectory("xunting-lan-transfer-").toFile().also { tempDirs += it }

    @After
    fun tearDown() {
        tempDirs.forEach { runCatching { it.deleteRecursively() } }
        tempDirs.clear()
    }

    private fun store(
        root: File,
        granted: Boolean = true,
        availableBytes: Long = Long.MAX_VALUE / 4,
        createdDirs: MutableList<String> = mutableListOf(),
        indexedFiles: MutableList<File> = mutableListOf()
    ) = LocalLanFileStore(
        rootDirProvider = { root },
        storageAccessProvider = { granted },
        availableBytesProvider = { availableBytes },
        onDirectoryCreated = { _, relative -> createdDirs += relative },
        onFileIndexed = { _, file -> indexedFiles += file }
    )

    private fun noPartFiles(root: File): Boolean =
        root.walkTopDown().none { it.isFile && it.name.endsWith(".part") }

    @Test
    fun `pin auth follows existing local pin policy`() {
        assertTrue(LocalLanFilePolicy.isPinAuthorized("", ""))
        assertTrue(LocalLanFilePolicy.isPinAuthorized("  ", "anything"))
        assertTrue(LocalLanFilePolicy.isPinAuthorized("1234", " 1234 "))
        assertFalse(LocalLanFilePolicy.isPinAuthorized("1234", "0000"))
        assertFalse(LocalLanFilePolicy.isPinAuthorized("1234", null))
    }

    @Test
    fun `path traversal absolute paths and illegal file names are rejected`() {
        val root = newRoot()
        val traversalCases = listOf(
            { LocalLanFilePolicy.resolveUploadTarget(root, "..", null, "a.mp3") },
            { LocalLanFilePolicy.resolveUploadTarget(root, "a/../../b", null, "a.mp3") },
            { LocalLanFilePolicy.resolveUploadTarget(root, "/sdcard/Xunting", null, "a.mp3") },
            { LocalLanFilePolicy.resolveUploadTarget(root, null, "../evil.mp3", null) },
            { LocalLanFilePolicy.resolveUploadTarget(root, null, "/abs/evil.mp3", null) },
            { LocalLanFilePolicy.resolveUploadTarget(root, null, "a\\b.mp3", null) },
            { LocalLanFilePolicy.resolveUploadTarget(root, null, null, "../evil.mp3") },
            { LocalLanFilePolicy.resolveUploadTarget(root, null, null, "a:b.mp3") },
            { LocalLanFilePolicy.resolveMkdirTarget(root, "..", "child") },
            { LocalLanFilePolicy.resolveMkdirTarget(root, "", "bad/name") },
            { LocalLanFilePolicy.resolveMkdirTarget(root, "", "..") },
            { LocalLanFilePolicy.resolveMkdirTarget(root, "", ".hidden") }
        )
        traversalCases.forEachIndexed { index, block ->
            val err = assertThrows("case $index", LocalLanApiException::class.java) { block() }
            assertEquals("case $index http", 400, err.httpStatus)
        }
    }

    @Test
    fun `audio extension whitelist reuses media filter and rejects non audio`() {
        listOf("a.mp3", "B.FLAC", "c.m4a", "d.wav", "e.ogg", "f.opus", "g.aac", "h.wma", "i.ape", "j.alac", "k.mp4")
            .forEach { assertTrue(it, LocalLanFilePolicy.isAllowedAudioFileName(it)) }
        listOf(".DS_Store", "Thumbs.db", "readme.txt", "cover.jpg", "song.mp3.part", "", ".hidden.mp3")
            .forEach { assertFalse(it, LocalLanFilePolicy.isAllowedAudioFileName(it)) }

        val tempName = LocalLanFilePolicy.buildTempFileName("lesson.mp3")
        assertTrue(tempName.startsWith("lesson.mp3.") && tempName.endsWith(".xunting_upload.part"))
        assertTrue(MediaFilter.isTemporaryFile(tempName))

        val root = newRoot()
        val err = assertThrows(LocalLanApiException::class.java) {
            LocalLanFilePolicy.resolveUploadTarget(root, "", null, "notes.txt")
        }
        assertEquals(400, err.httpStatus)
        assertTrue(err.message.orEmpty().contains("不支持的文件类型"))
    }

    @Test
    fun `remaining space precheck reuses reserved threshold and returns 507`() {
        val fileSize = 100L * 1024 * 1024
        val err = assertThrows(LocalLanApiException::class.java) {
            LocalLanFilePolicy.checkFreeSpace(
                availableBytes = fileSize + 100L * 1024 * 1024,
                declaredFileSize = fileSize
            )
        }
        assertEquals(507, err.httpStatus)
        assertTrue(err.message.orEmpty().contains("空间不足"))

        LocalLanFilePolicy.checkFreeSpace(
            availableBytes = fileSize + LocalLanFilePolicy.RESERVED_FREE_BYTES + 1,
            declaredFileSize = fileSize
        )
        assertThrows(LocalLanApiException::class.java) {
            LocalLanFilePolicy.checkFreeSpace(1024L, -1L)
        }
    }

    @Test
    fun `mkdir creates nested directory idempotently and records index callback`() {
        val root = newRoot()
        val created = mutableListOf<String>()
        val s = store(root, createdDirs = created)
        val first = runBlocking { s.createDirectory("", "英语启蒙") }
        assertEquals("英语启蒙", first.relativePath)
        assertFalse(first.alreadyExists)
        assertTrue(File(root, "英语启蒙").isDirectory)

        val second = runBlocking { s.createDirectory("", "英语启蒙") }
        assertTrue(second.alreadyExists)
        assertEquals(listOf("英语启蒙"), created)

        val nested = runBlocking { s.createDirectory("英语启蒙", "Unit1") }
        assertEquals("英语启蒙/Unit1", nested.relativePath)
        assertTrue(File(root, "英语启蒙/Unit1").isDirectory)
        assertEquals(listOf("英语启蒙", "英语启蒙/Unit1"), created)

        val missingParent = assertThrows(LocalLanApiException::class.java) {
            runBlocking { s.createDirectory("missing", "child") }
        }
        assertEquals(400, missingParent.httpStatus)

        File(root, "blocked").writeText("x")
        val fileConflict = assertThrows(LocalLanApiException::class.java) {
            runBlocking { s.createDirectory("", "blocked") }
        }
        assertEquals(409, fileConflict.httpStatus)
    }

    @Test
    fun `streaming upload writes atomically indexes file and supports skip and overwrite`() {
        val root = newRoot()
        val indexed = mutableListOf<File>()
        val s = store(root, indexedFiles = indexed)
        val firstBytes = ByteArray(12 * 1024) { 1 }
        val secondBytes = ByteArray(12 * 1024) { 2 }

        val uploaded = runBlocking {
            s.saveUpload(null, null, "song.mp3", "skip", firstBytes.size.toLong(), ByteArrayInputStream(firstBytes))
        }
        assertEquals("uploaded", uploaded.status)
        assertEquals("手动推送/song.mp3", uploaded.relativePath)
        assertEquals(firstBytes.size.toLong(), uploaded.size)
        assertArrayEquals(firstBytes, File(root, "手动推送/song.mp3").readBytes())
        assertTrue(File(root, "手动推送").isDirectory)
        assertEquals(1, indexed.size)
        assertTrue(noPartFiles(root))

        val skipped = runBlocking {
            s.saveUpload("", null, "song.mp3", "skip", secondBytes.size.toLong(), ByteArrayInputStream(secondBytes))
        }
        assertEquals("skipped", skipped.status)
        assertArrayEquals(firstBytes, File(root, "手动推送/song.mp3").readBytes())
        assertEquals(1, indexed.size)

        val overwritten = runBlocking {
            s.saveUpload(null, null, "song.mp3", "overwrite", secondBytes.size.toLong(), ByteArrayInputStream(secondBytes))
        }
        assertEquals("overwritten", overwritten.status)
        assertArrayEquals(secondBytes, File(root, "手动推送/song.mp3").readBytes())
        assertEquals(2, indexed.size)
        assertTrue(noPartFiles(root))
    }

    @Test
    fun `folder upload preserves nested relative directories and auto creates them`() {
        val root = newRoot()
        val indexed = mutableListOf<File>()
        val s = store(root, indexedFiles = indexed)
        val bytes = ByteArray(12 * 1024) { 3 }
        val result = runBlocking {
            s.saveUpload(
                dirRaw = "英语启蒙",
                relativePathRaw = "Book1/Unit2/lesson.flac",
                filenameRaw = null,
                conflictPolicyRaw = "skip",
                declaredFileSize = bytes.size.toLong(),
                input = ByteArrayInputStream(bytes)
            )
        }
        assertEquals("uploaded", result.status)
        assertEquals("英语启蒙/Book1/Unit2/lesson.flac", result.relativePath)
        val target = File(root, "英语启蒙/Book1/Unit2/lesson.flac")
        assertTrue(target.isFile)
        assertArrayEquals(bytes, target.readBytes())
        assertEquals(1, indexed.size)
        assertEquals(target.canonicalFile, indexed.single().canonicalFile)
        assertTrue(noPartFiles(root))
    }

    @Test
    fun `declared size mismatch and interrupted stream clean part temp files`() {
        val root = newRoot()
        val s = store(root)
        val bytes = ByteArray(1024) { 5 }

        val mismatch = assertThrows(LocalLanApiException::class.java) {
            runBlocking {
                s.saveUpload(null, null, "mismatch.mp3", "skip", 100L, ByteArrayInputStream(bytes))
            }
        }
        assertEquals(400, mismatch.httpStatus)
        assertFalse(File(root, "手动推送/mismatch.mp3").exists())
        assertTrue(noPartFiles(root))

        val interrupted = object : InputStream() {
            private var sent = false
            override fun read(): Int = throw IOException("disconnect")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (!sent) {
                    sent = true
                    b[off] = 7
                    return 1
                }
                throw IOException("client disconnected")
            }
        }
        assertThrows(LocalLanApiException::class.java) {
            runBlocking {
                s.saveUpload(null, null, "interrupted.mp3", "overwrite", 10_000L, interrupted)
            }
        }
        assertFalse(File(root, "手动推送/interrupted.mp3").exists())
        assertTrue(noPartFiles(root))
    }

    @Test
    fun `storage permission denial and insufficient space reject before writing`() {
        val root = newRoot()
        val denied = store(root, granted = false)
        val permissionErr = assertThrows(LocalLanApiException::class.java) {
            runBlocking { denied.createDirectory("", "dir") }
        }
        assertEquals(403, permissionErr.httpStatus)
        assertTrue(permissionErr.message.orEmpty().contains("未授予本地文件访问权限"))

        val lowSpace = store(root, availableBytes = 1024L)
        val bytes = ByteArray(12 * 1024)
        val spaceErr = assertThrows(LocalLanApiException::class.java) {
            runBlocking {
                lowSpace.saveUpload(null, null, "song.mp3", "skip", bytes.size.toLong(), ByteArrayInputStream(bytes))
            }
        }
        assertEquals(507, spaceErr.httpStatus)
        assertTrue(spaceErr.message.orEmpty().contains("空间不足"))
        assertFalse(File(root, "手动推送/song.mp3").exists())
        assertTrue(noPartFiles(root))
    }

    @Test
    fun `resolved upload target canonical path stays strictly inside root`() {
        val root = newRoot()
        val target = LocalLanFilePolicy.resolveUploadTarget(root, "", null, "ok.mp3")
        val rootPrefix = root.canonicalPath.trimEnd(File.separatorChar) + File.separator
        assertTrue(target.file.canonicalPath.startsWith(rootPrefix))
        assertNotNull(target.relativeFilePath)
        assertEquals("手动推送/ok.mp3", target.relativeFilePath)
    }

    @Test
    fun `root uploads default to manual push folder for single file and folder`() {
        val root = newRoot()
        val s = store(root)
        val bytes = ByteArray(12 * 1024) { 9 }

        val single = runBlocking {
            s.saveUpload("", null, "single.mp3", "skip", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        assertEquals("uploaded", single.status)
        assertEquals("手动推送/single.mp3", single.relativePath)
        assertTrue(File(root, "手动推送/single.mp3").isFile)

        val folder = runBlocking {
            s.saveUpload(
                dirRaw = "",
                relativePathRaw = "MyFolder/Sub/song.flac",
                filenameRaw = null,
                conflictPolicyRaw = "skip",
                declaredFileSize = bytes.size.toLong(),
                input = ByteArrayInputStream(bytes)
            )
        }
        assertEquals("uploaded", folder.status)
        assertEquals("手动推送/MyFolder/Sub/song.flac", folder.relativePath)
        assertTrue(File(root, "手动推送/MyFolder/Sub/song.flac").isFile)
        assertTrue(noPartFiles(root))
    }

    @Test
    fun `subdirectory uploads keep current directory and never double nest manual push`() {
        val root = newRoot()
        val s = store(root)
        val bytes = ByteArray(12 * 1024) { 4 }

        val sub = runBlocking {
            s.saveUpload("英语启蒙/分级阅读A", null, "lesson.mp3", "skip", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        assertEquals("英语启蒙/分级阅读A/lesson.mp3", sub.relativePath)
        assertTrue(File(root, "英语启蒙/分级阅读A/lesson.mp3").isFile)

        val insideDefault = runBlocking {
            s.saveUpload("手动推送", null, "inner.mp3", "skip", bytes.size.toLong(), ByteArrayInputStream(bytes))
        }
        assertEquals("手动推送/inner.mp3", insideDefault.relativePath)
        assertTrue(File(root, "手动推送/inner.mp3").isFile)
        assertFalse(File(root, "手动推送/手动推送").exists())
    }

    @Test
    fun `mkdir at root stays in root and does not get manual push default`() {
        val root = newRoot()
        val created = mutableListOf<String>()
        val s = store(root, createdDirs = created)
        val result = runBlocking { s.createDirectory("", "根目录新分类") }
        assertEquals("根目录新分类", result.relativePath)
        assertTrue(File(root, "根目录新分类").isDirectory)
        assertFalse(File(root, "手动推送").exists())
        assertEquals(listOf("根目录新分类"), created)
    }
}
