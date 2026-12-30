package com.xunting.data.db

import com.xunting.diagnostics.DiagnosticsSanitizer
import kotlinx.coroutines.CancellationException
import java.io.File

/**
 * 自动备份落盘所用的文件操作抽象：默认实现 [Real] 直接调用 java.io.File；
 * 单测可注入故障实现，验证外置存储 EPERM 等异常时的优雅降级。
 */
interface BackupFileOps {
    fun exists(file: File): Boolean
    fun isFile(file: File): Boolean
    fun length(file: File): Long
    fun mkdirs(dir: File): Boolean
    fun writeText(file: File, text: String)
    fun copy(source: File, target: File, overwrite: Boolean): Long
    fun rename(from: File, to: File): Boolean
    fun delete(file: File): Boolean

    object Real : BackupFileOps {
        override fun exists(file: File) = file.exists()
        override fun isFile(file: File) = file.isFile
        override fun length(file: File) = file.length()
        override fun mkdirs(dir: File) = dir.mkdirs()
        override fun writeText(file: File, text: String) {
            file.writeText(text, Charsets.UTF_8)
        }

        override fun copy(source: File, target: File, overwrite: Boolean): Long {
            // 不直接调用 File.copyTo：类路径上有第三方同名扩展会把返回类型解析成 File，这里显式按字节拷贝，语义确定
            require(overwrite || !target.exists()) { "target already exists" }
            return source.inputStream().use { input ->
                target.outputStream().use { output -> input.copyTo(output) }
            }
        }

        override fun rename(from: File, to: File) = from.renameTo(to)
        override fun delete(file: File) = file.delete()
    }
}

/** 外置备份文件落盘结果：IO / 安全异常一律收敛为「跳过本次备份」，绝不向外抛出 */
sealed class BackupWriteResult {
    /** 写入成功；[usedCopyFallback] 表示文件系统不支持覆盖重命名，已退化为「先拷后删」 */
    data class Written(val file: File, val bytes: Long, val usedCopyFallback: Boolean = false) : BackupWriteResult()

    /** 无法创建外置备份目录（多见于尚未授予存储权限或存储未挂载） */
    data class DirectoryUnavailable(val dir: File, val diagnostic: String) : BackupWriteResult()

    /**
     * 写入 / 发布失败，已安全跳过本次备份：原备份文件保持不变。
     * [tmpLeftover] 为 true 表示临时文件未能清理，留待下次写入前重试清理。
     */
    data class Skipped(
        val stage: Stage,
        val diagnostic: String,
        val tmpLeftover: Boolean = false
    ) : BackupWriteResult() {
        enum class Stage { WRITE_TMP, PUBLISH }
    }
}

/**
 * 外置备份文件原子落盘（纯 JVM，无 Android 依赖，便于单测覆盖异常分支）：
 * 清理残留临时文件 → 写 .tmp → 保留上一版 → 发布为正式文件（优先原子重命名，失败时退化为先拷后删）。
 *
 * 目录创建、写入、拷贝、重命名、删除任一环节抛出的 IOException / SecurityException 等异常一律就地捕获并返回
 * [BackupWriteResult.Skipped]，保证原备份文件不被破坏、调用方零异常；仅协程取消继续向上传播。
 */
object AtomicBackupFileWriter {
    const val TMP_SUFFIX = ".tmp"

    /** 上一版备份至少要有这么多字节才值得保留为 prev（过滤空文件 / 残缺文件） */
    const val MIN_PREVIOUS_BYTES = 32L

    fun write(
        dir: File,
        fileName: String,
        content: String,
        prevFileName: String? = null,
        minPreviousBytes: Long = MIN_PREVIOUS_BYTES,
        ops: BackupFileOps = BackupFileOps.Real,
        log: (message: String) -> Unit = {}
    ): BackupWriteResult {
        val target = File(dir, fileName)
        val tmp = File(dir, fileName + TMP_SUFFIX)

        // 1. 备份目录：创建失败或被安全策略拒绝都视为外置存储不可用，直接跳过
        try {
            if (!ops.exists(dir) && !ops.mkdirs(dir)) {
                return BackupWriteResult.DirectoryUnavailable(dir, "mkdirs=false")
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupWriteResult.DirectoryUnavailable(dir, AutoBackupSentry.describe(t))
        }

        // 2. 清理上次失败残留的临时文件：只尽力而为，清不掉也继续尝试写入，真正写不进去会在下一步被安全跳过
        runCatchingFileOp(log) {
            if (ops.exists(tmp) && !ops.delete(tmp)) {
                log("残留临时文件暂时无法清理，继续尝试覆盖写入")
            }
        }

        // 3. 写入临时文件：EPERM / 被占用等异常都在这里收敛，正式备份文件尚未被触碰
        try {
            ops.writeText(tmp, content)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupWriteResult.Skipped(
                stage = BackupWriteResult.Skipped.Stage.WRITE_TMP,
                diagnostic = AutoBackupSentry.describe(t),
                tmpLeftover = discardTmp(ops, log, tmp)
            )
        }

        // 4. 保留上一版有效备份作双保险：失败不影响本次发布
        runCatchingFileOp(log) {
            if (prevFileName != null &&
                ops.exists(target) && ops.isFile(target) && ops.length(target) > minPreviousBytes
            ) {
                ops.copy(target, File(dir, prevFileName), overwrite = true)
            }
        }

        // 5. 发布：优先原子重命名；部分外置存储不支持覆盖 renameTo，退化为先拷后删
        try {
            if (ops.rename(tmp, target)) {
                return BackupWriteResult.Written(file = target, bytes = safeLength(ops, target))
            }
            ops.copy(tmp, target, overwrite = true)
            ops.delete(tmp)
            return BackupWriteResult.Written(file = target, bytes = safeLength(ops, target), usedCopyFallback = true)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            return BackupWriteResult.Skipped(
                stage = BackupWriteResult.Skipped.Stage.PUBLISH,
                diagnostic = AutoBackupSentry.describe(t),
                tmpLeftover = discardTmp(ops, log, tmp)
            )
        }
    }

    /** 非关键步骤（清理残留、保留上一版）失败只记录，不改变主流程 */
    private inline fun runCatchingFileOp(log: (String) -> Unit, block: () -> Unit) {
        try {
            block()
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log("附带步骤失败已忽略: ${AutoBackupSentry.describe(t)}")
        }
    }

    /** 写入失败后删除半成品临时文件；返回临时文件是否仍然残留 */
    private fun discardTmp(ops: BackupFileOps, log: (String) -> Unit, tmp: File): Boolean {
        return try {
            if (ops.exists(tmp) && !ops.delete(tmp)) {
                log("半成品临时文件暂时无法清理，留待下次备份前重试")
                true
            } else {
                false
            }
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            log("半成品临时文件清理异常已忽略: ${AutoBackupSentry.describe(t)}")
            true
        }
    }

    private fun safeLength(ops: BackupFileOps, file: File): Long {
        return try {
            ops.length(file)
        } catch (ce: CancellationException) {
            throw ce
        } catch (t: Throwable) {
            -1L
        }
    }
}

/**
 * 自动备份执行保护罩（纯 JVM）：外置存储读写、目录创建、原子重命名、数据库导出等任一环节抛出的异常
 * 都只记录脱敏诊断并返回失败，仅协程取消继续传播，
 * 保证外层调度协程 / 定时任务不会被未捕获异常打崩进程（不影响主播放服务与闹钟调度）。
 */
object AutoBackupSentry {
    sealed class Outcome<out T> {
        data class Done<T>(val value: T) : Outcome<T>()
        data class Failed(val diagnostic: String) : Outcome<Nothing>()
    }

    suspend fun <T> guard(block: suspend () -> T): Outcome<T> = try {
        Outcome.Done(block())
    } catch (ce: CancellationException) {
        throw ce
    } catch (t: Throwable) {
        Outcome.Failed(describe(t))
    }

    /**
     * 生成脱敏的失败摘要：仅保留异常名与原因（如 `FileNotFoundException: open failed: EPERM (Operation not permitted)`），
     * 文件系统异常消息里的本地路径一律丢弃或替换为 `<local-path>`。
     */
    fun describe(t: Throwable): String {
        val firstLine = (t.message ?: "").lines().firstOrNull().orEmpty().trim()
        // android 的文件系统异常形如「<路径>: open failed: EPERM (...)」：只取最后一个冒号后的原因
        val reason = firstLine.substringAfterLast(": ").ifBlank { firstLine }
        val safeReason = DiagnosticsSanitizer.maskFilePaths(reason).take(MAX_REASON_LENGTH)
        return if (safeReason.isEmpty()) t.javaClass.simpleName else "${t.javaClass.simpleName}: $safeReason"
    }

    private const val MAX_REASON_LENGTH = 120
}
