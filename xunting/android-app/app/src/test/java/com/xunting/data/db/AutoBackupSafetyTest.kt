package com.xunting.data.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineExceptionHandler
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.FileNotFoundException
import java.io.IOException

/**
 * 自动备份异常保护测试（纯 JVM）：
 * - 写 .tmp、目录创建、原子重命名、先拷后删兜底任一环节抛 IOException / SecurityException 时，
 *   写入器优雅降级为「跳过本次备份」，原备份文件完好，不向外抛出异常；
 * - 调度协程内的自动备份失败不会以未捕获异常结束协程（即 12-16 01:00 EPERM 崩溃的回归用例）。
 */
class AutoBackupSafetyTest {

    @get:Rule
    val tmp = TemporaryFolder()

    private val latest = AutoBackupManager.LATEST_FILE_NAME
    private val prev = AutoBackupManager.PREV_FILE_NAME
    private val latestTmp = "$latest${AtomicBackupFileWriter.TMP_SUFFIX}"

    /** 长度超过「上一版最小字节数」的旧备份，值得保留为 prev */
    private val oldBackup = """{"exportedAt":1,"note":"old-but-valid-backup-content-0123456789"}"""
    private val newBackup = """{"exportedAt":2,"note":"brand-new-backup-content-abcdefghij"}"""

    /** 默认全部委托真实文件系统，仅替换被注入故障的操作 */
    private class GlitchOps(
        private val failWrite: ((File) -> Throwable)? = null,
        private val failMkdirs: (() -> Throwable)? = null,
        private val renameResult: ((File, File) -> Boolean?)? = null,
        private val failCopy: ((File, File) -> Throwable)? = null
    ) : BackupFileOps by BackupFileOps.Real {
        override fun mkdirs(dir: File): Boolean {
            failMkdirs?.let { throw it() }
            return BackupFileOps.Real.mkdirs(dir)
        }

        override fun writeText(file: File, text: String) {
            failWrite?.let { throw it(file) }
            BackupFileOps.Real.writeText(file, text)
        }

        override fun rename(from: File, to: File): Boolean =
            renameResult?.invoke(from, to) ?: BackupFileOps.Real.rename(from, to)

        override fun copy(source: File, target: File, overwrite: Boolean): Long {
            failCopy?.let { throw it(source, target) }
            return BackupFileOps.Real.copy(source, target, overwrite)
        }
    }

    /**
     * 模拟支持覆盖的原子重命名（Linux / Android 的 rename 语义）。
     * Windows 上 java.io.File.renameTo 不能替换已存在的目标文件，单测主机无法自然覆盖这条分支，故显式模拟。
     */
    private fun replacingRename(from: File, to: File): Boolean {
        BackupFileOps.Real.copy(from, to, overwrite = true)
        return BackupFileOps.Real.delete(from)
    }

    private fun existingBackupDir(tag: String = "backup"): File =
        tmp.newFolder(tag).also { File(it, latest).writeText(oldBackup) }

    // ==================== 正常落盘 ====================

    @Test
    fun `write publishes new backup atomically and keeps previous version`() {
        val dir = existingBackupDir()
        val result = AtomicBackupFileWriter.write(
            dir, latest, newBackup, prevFileName = prev, ops = GlitchOps(renameResult = ::replacingRename)
        )

        val written = result as BackupWriteResult.Written
        assertFalse(written.usedCopyFallback)
        assertEquals(newBackup, File(dir, latest).readText())
        assertEquals(oldBackup, File(dir, prev).readText())
        assertFalse(File(dir, latestTmp).exists())
    }

    @Test
    fun `write falls back to copy and delete when rename is unsupported`() {
        val dir = existingBackupDir()
        val result = AtomicBackupFileWriter.write(
            dir, latest, newBackup, prevFileName = prev, ops = GlitchOps(renameResult = { _, _ -> false })
        )

        assertTrue((result as BackupWriteResult.Written).usedCopyFallback)
        assertEquals(newBackup, File(dir, latest).readText())
        assertEquals(oldBackup, File(dir, prev).readText())
        assertFalse(File(dir, latestTmp).exists())
    }

    @Test
    fun `leftover tmp file from a failed run is cleaned before writing`() {
        val dir = existingBackupDir()
        File(dir, latestTmp).writeText("garbage-left-by-previous-crash")

        val result = AtomicBackupFileWriter.write(dir, latest, newBackup, prevFileName = prev)

        assertTrue(result is BackupWriteResult.Written)
        assertEquals(newBackup, File(dir, latest).readText())
        assertFalse(File(dir, latestTmp).exists())
    }

    @Test
    fun `previous version is kept only when existing backup is large enough and its failure never blocks publishing`() {
        // 既有备份过小（残缺 / 空文件）：不值得保留为 prev
        val smallDir = tmp.newFolder("small").also { File(it, latest).writeText("{}") }
        assertTrue(AtomicBackupFileWriter.write(smallDir, latest, newBackup, prevFileName = prev) is BackupWriteResult.Written)
        assertFalse(File(smallDir, prev).exists())
        assertEquals(newBackup, File(smallDir, latest).readText())

        // 保留上一版失败只是附带步骤：新备份照常发布（发布走模拟的可覆盖重命名，不经 copy）
        val dir = existingBackupDir()
        val logged = mutableListOf<String>()
        val result = AtomicBackupFileWriter.write(
            dir, latest, newBackup, prevFileName = prev,
            ops = GlitchOps(
                renameResult = ::replacingRename,
                failCopy = { _, _ -> IOException("copy prev failed: EACCES") }
            ),
            log = { logged += it }
        )
        assertTrue(result is BackupWriteResult.Written)
        assertEquals(newBackup, File(dir, latest).readText())
        // 保留上一版失败不会留下半成品 prev 文件
        assertFalse(File(dir, prev).exists())
        assertEquals(1, logged.size)
        assertTrue(logged[0].contains("EACCES"))
    }

    // ==================== 异常优雅降级 ====================

    @Test
    fun `IO exception with EPERM while writing tmp skips backup and keeps existing backup intact`() {
        val dir = existingBackupDir()
        val ops = GlitchOps(failWrite = { f -> IOException("$f: open failed: EPERM (Operation not permitted)") })

        val result = AtomicBackupFileWriter.write(dir, latest, newBackup, prevFileName = prev, ops = ops)

        val skipped = result as BackupWriteResult.Skipped
        assertEquals(BackupWriteResult.Skipped.Stage.WRITE_TMP, skipped.stage)
        assertFalse(skipped.tmpLeftover)
        // 脱敏诊断：保留异常名与原因，绝不带出本地路径
        assertTrue(skipped.diagnostic.contains("EPERM"))
        assertTrue(skipped.diagnostic.contains("IOException"))
        assertFalse(skipped.diagnostic.contains(dir.absolutePath))
        // 原备份文件完好无损，半成品临时文件已清理
        assertEquals(oldBackup, File(dir, latest).readText())
        assertFalse(File(dir, latestTmp).exists())
    }

    @Test
    fun `security exception while writing tmp skips backup without throwing`() {
        val dir = existingBackupDir()
        val ops = GlitchOps(failWrite = { SecurityException("write denied") })

        val result = AtomicBackupFileWriter.write(dir, latest, newBackup, prevFileName = prev, ops = ops)

        val skipped = result as BackupWriteResult.Skipped
        assertEquals(BackupWriteResult.Skipped.Stage.WRITE_TMP, skipped.stage)
        assertTrue(skipped.diagnostic.contains("SecurityException"))
        assertEquals(oldBackup, File(dir, latest).readText())
        assertFalse(File(dir, latestTmp).exists())
    }

    @Test
    fun `security exception while creating backup directory reports unavailable without throwing`() {
        val dir = File(tmp.root, "cannot-create")

        val result = AtomicBackupFileWriter.write(
            dir, latest, newBackup, prevFileName = prev, ops = GlitchOps(failMkdirs = { SecurityException("mkdir denied") })
        )

        val unavailable = result as BackupWriteResult.DirectoryUnavailable
        assertTrue(unavailable.diagnostic.contains("SecurityException"))
        assertFalse(dir.exists())
    }

    @Test
    fun `rename or fallback copy failure at publish stage keeps old backup and cleans tmp`() {
        // 原子重命名被安全策略拒绝
        val renameDir = existingBackupDir("rename-denied")
        val renameOps = GlitchOps(renameResult = { _, _ -> throw SecurityException("rename denied") })
        val renameSkipped = AtomicBackupFileWriter.write(
            renameDir, latest, newBackup, prevFileName = prev, ops = renameOps
        ) as BackupWriteResult.Skipped
        assertEquals(BackupWriteResult.Skipped.Stage.PUBLISH, renameSkipped.stage)
        assertTrue(renameSkipped.diagnostic.contains("SecurityException"))
        assertEquals(oldBackup, File(renameDir, latest).readText())
        assertFalse(File(renameDir, latestTmp).exists())

        // 重命名不被支持且先拷后删兜底也失败
        val copyDir = existingBackupDir("copy-fallback")
        val copyOps = GlitchOps(renameResult = { _, _ -> false }, failCopy = { _, _ -> IOException("copy failed: EPERM") })
        val copySkipped = AtomicBackupFileWriter.write(
            copyDir, latest, newBackup, prevFileName = prev, ops = copyOps
        ) as BackupWriteResult.Skipped
        assertEquals(BackupWriteResult.Skipped.Stage.PUBLISH, copySkipped.stage)
        assertTrue(copySkipped.diagnostic.contains("EPERM"))
        assertEquals(oldBackup, File(copyDir, latest).readText())
        assertFalse(File(copyDir, latestTmp).exists())
    }

    // ==================== 调度协程保护 ====================

    @Test
    fun `guard converts storage exceptions to sanitized failure and rethrows cancellation`() = runBlocking {
        val done = AutoBackupSentry.guard { 42 }
        assertEquals(42, (done as AutoBackupSentry.Outcome.Done).value)

        val ioFailed = AutoBackupSentry.guard<Any?> {
            throw FileNotFoundException("/sdcard/Xunting/_backup/auto_backup_latest.json.tmp: open failed: EPERM (Operation not permitted)")
        } as AutoBackupSentry.Outcome.Failed
        assertTrue(ioFailed.diagnostic.contains("FileNotFoundException"))
        assertTrue(ioFailed.diagnostic.contains("EPERM"))
        assertFalse(ioFailed.diagnostic.contains("/sdcard"))
        assertFalse(ioFailed.diagnostic.contains("auto_backup"))

        val secFailed = AutoBackupSentry.guard<Any?> { throw SecurityException("Permission denied") }
        assertTrue((secFailed as AutoBackupSentry.Outcome.Failed).diagnostic.contains("SecurityException"))

        // 协程取消必须照常传播，保证防抖任务被新请求取消时能及时退出
        var rethrown = false
        try {
            AutoBackupSentry.guard<Any?> { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue(rethrown)
    }

    @Test
    fun `scheduled backup coroutine survives storage failure without uncaught exception`() = runBlocking {
        val uncaught = mutableListOf<Throwable>()
        val scope = CoroutineScope(
            SupervisorJob() + Dispatchers.Unconfined + CoroutineExceptionHandler { _, t -> uncaught += t }
        )

        // 与 requestAutoBackup 相同的结构：调度协程内执行受保护的自动备份
        val guarded = scope.launch {
            val outcome = AutoBackupSentry.guard<Any?> {
                throw FileNotFoundException("/sdcard/Xunting/_backup/auto_backup_latest.json.tmp: open failed: EPERM (Operation not permitted)")
            }
            assertTrue(outcome is AutoBackupSentry.Outcome.Failed)
        }
        guarded.join()
        assertTrue(guarded.isCompleted)
        assertTrue("受保护时不应有未捕获异常到达协程异常处理器", uncaught.isEmpty())

        // 对照：不加保护时同样的异常会以未捕获异常形式结束协程（即旧版 EPERM 打崩进程的形态）
        val raw = scope.launch { throw FileNotFoundException("open failed: EPERM (Operation not permitted)") }
        raw.join()
        assertEquals(1, uncaught.size)
    }

    @Test
    fun `describe strips local paths and keeps only exception name and reason`() {
        val described = AutoBackupSentry.describe(
            IOException("/storage/emulated/0/Xunting/_backup/auto_backup_latest.json.tmp: open failed: EACCES (Permission denied)")
        )
        assertEquals("IOException: EACCES (Permission denied)", described)
        assertEquals("IllegalStateException", AutoBackupSentry.describe(IllegalStateException()))
        val pathOnly = AutoBackupSentry.describe(IOException("failed on /sdcard/Xunting/private-folder before anything else"))
        assertFalse(pathOnly.contains("private-folder"))
        assertFalse(pathOnly.contains("/sdcard"))
    }
}
