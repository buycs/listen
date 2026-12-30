package com.xunting.remote

import com.xunting.AppBrandConfig
import com.xunting.sync.CloudCachePlanner
import java.io.File
import java.io.FileOutputStream
import java.io.InputStream
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/**
 * 局域网新建目录 / 流式上传落盘器（仅使用 java.io/File，纯 JVM 可测）：
 * - 所有入口先校验本机存储访问权限；
 * - 上传流按 64KB 分块写入同目录 `<filename>.<uuid>.xunting_upload.part`，绝不整包读入内存；
 * - 完整接收并校验声明字节数后再原子重命名，异常/中断/取消时 finally 删除临时文件；
 * - 单文件落盘成功后立即回调本机增量入库，避免批量上传触发全量扫描。
 */
class LocalLanFileStore(
    private val rootDirProvider: suspend () -> File,
    private val storageAccessProvider: () -> Boolean,
    private val availableBytesProvider: (File) -> Long = { root ->
        CloudCachePlanner.resolveFreeStorageBytes(root)
    },
    private val reservedBytes: Long = LocalLanFilePolicy.RESERVED_FREE_BYTES,
    private val onDirectoryCreated: suspend (rootDir: File, relativeDirPath: String) -> Unit = { _, _ -> },
    private val onFileIndexed: suspend (rootDir: File, file: File) -> Unit = { _, _ -> }
) {
    companion object {
        const val STREAM_BUFFER_BYTES = 64 * 1024
        private const val PERMISSION_ERROR = "未授予本地文件访问权限，请先在${AppBrandConfig.APP_DISPLAY_NAME} App 开启「所有文件访问权限」"
    }

    private suspend fun resolveRoot(): File {
        if (!storageAccessProvider()) {
            throw LocalLanApiException(403, PERMISSION_ERROR)
        }
        val root = rootDirProvider()
        if (!root.exists()) {
            val created = runCatching { root.mkdirs() }.getOrDefault(false)
            if (!created && !root.exists()) {
                throw LocalLanApiException(500, "无法访问本地曲库根目录")
            }
        }
        val canon = runCatching { root.canonicalFile }
            .getOrElse { throw LocalLanApiException(500, "无法访问本地曲库根目录") }
        if (!canon.exists() || !canon.isDirectory) {
            throw LocalLanApiException(500, "本地曲库根目录不可用")
        }
        return canon
    }

    private fun rootPrefix(root: File): String = root.path.trimEnd(File.separatorChar) + File.separator

    private fun ensureInsideRoot(root: File, target: File, label: String, allowRoot: Boolean = false): File {
        val canon = runCatching { target.canonicalFile }
            .getOrElse { throw LocalLanApiException(400, "${label}非法") }
        val rootPath = root.path.trimEnd(File.separatorChar)
        if (canon.path == rootPath) {
            if (allowRoot) return canon
            throw LocalLanApiException(400, "路径越界：${label}必须严格位于本地曲库根目录内")
        }
        if (!canon.path.startsWith(rootPrefix(root))) {
            throw LocalLanApiException(400, "路径越界：${label}必须严格位于本地曲库根目录内")
        }
        return canon
    }

    suspend fun createDirectory(parentDirRaw: String?, nameRaw: String?): LocalMkdirResult {
        val root = resolveRoot()
        val target = LocalLanFilePolicy.resolveMkdirTarget(root, parentDirRaw, nameRaw)
        val verifiedTarget = ensureInsideRoot(root, target.targetDir, "目录")
        if (verifiedTarget.exists()) {
            if (verifiedTarget.isDirectory) {
                return LocalMkdirResult(relativePath = target.relativePath, alreadyExists = true)
            }
            throw LocalLanApiException(409, "同名文件已存在，无法创建目录")
        }
        val created = runCatching { verifiedTarget.mkdirs() }.getOrDefault(false)
        if (!created && !verifiedTarget.isDirectory) {
            throw LocalLanApiException(500, "创建目录失败")
        }
        val afterCreate = ensureInsideRoot(root, verifiedTarget, "目录")
        if (!afterCreate.isDirectory) {
            throw LocalLanApiException(500, "创建目录失败")
        }
        runCatching { onDirectoryCreated(root, target.relativePath) }
        return LocalMkdirResult(relativePath = target.relativePath, alreadyExists = false)
    }

    suspend fun saveUpload(
        dirRaw: String?,
        relativePathRaw: String?,
        filenameRaw: String?,
        conflictPolicyRaw: String?,
        declaredFileSize: Long?,
        input: InputStream
    ): LocalUploadResult = saveUpload(
        dirRaw = dirRaw,
        relativePathRaw = relativePathRaw,
        filenameRaw = filenameRaw,
        conflictPolicyRaw = conflictPolicyRaw,
        declaredFileSize = declaredFileSize,
        readChunk = { buffer -> input.read(buffer) }
    )

    suspend fun saveUpload(
        dirRaw: String?,
        relativePathRaw: String?,
        filenameRaw: String?,
        conflictPolicyRaw: String?,
        declaredFileSize: Long?,
        readChunk: suspend (ByteArray) -> Int
    ): LocalUploadResult {
        val root = resolveRoot()
        val target = LocalLanFilePolicy.resolveUploadTarget(
            root = root,
            dirRaw = dirRaw,
            relativePathRaw = relativePathRaw,
            filenameRaw = filenameRaw
        )
        val targetDir = ensureInsideRoot(root, target.directory, "目标目录", allowRoot = true)
        if (targetDir.exists() && !targetDir.isDirectory) {
            throw LocalLanApiException(409, "目标路径不是目录")
        }
        val finalFile = ensureInsideRoot(root, File(targetDir, target.fileName), "目标文件")
        if (finalFile.exists() && !finalFile.isFile) {
            throw LocalLanApiException(409, "目标位置存在同名目录，无法上传")
        }

        val policy = LocalLanFilePolicy.parseConflictPolicy(conflictPolicyRaw)
        LocalLanFilePolicy.checkFreeSpace(
            availableBytes = availableBytesProvider(root),
            declaredFileSize = declaredFileSize,
            reservedBytes = reservedBytes
        )

        if (finalFile.exists() && policy == LocalLanConflictPolicy.SKIP) {
            return LocalUploadResult(
                status = "skipped",
                relativePath = target.relativeFilePath,
                fileName = target.fileName,
                size = finalFile.length(),
                message = "同名文件已存在，已跳过"
            )
        }

        if (!targetDir.exists()) {
            val created = runCatching { targetDir.mkdirs() }.getOrDefault(false)
            if (!created && !targetDir.isDirectory) {
                throw LocalLanApiException(500, "无法创建目标目录")
            }
        }

        val tempFile = File(targetDir, LocalLanFilePolicy.buildTempFileName(target.fileName))
        val buffer = ByteArray(STREAM_BUFFER_BYTES)
        var written = 0L
        var moved = false
        try {
            FileOutputStream(tempFile).use { output ->
                while (true) {
                    val read = readChunk(buffer)
                    if (read < 0) break
                    if (read == 0) continue
                    if (read > buffer.size) {
                        throw LocalLanApiException(500, "上传读取缓冲区异常")
                    }
                    if (declaredFileSize != null && written + read > declaredFileSize) {
                        throw LocalLanApiException(400, "上传数据超出声明大小")
                    }
                    output.write(buffer, 0, read)
                    written += read
                }
                output.flush()
                runCatching { output.fd.sync() }
            }
            if (declaredFileSize != null && written != declaredFileSize) {
                throw LocalLanApiException(
                    400,
                    "上传不完整：已接收 ${written} 字节，声明 ${declaredFileSize} 字节"
                )
            }
            val tempCanon = ensureInsideRoot(root, tempFile, "临时文件")
            val overwritten = finalFile.exists()
            try {
                Files.move(
                    tempCanon.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING,
                    StandardCopyOption.ATOMIC_MOVE
                )
            } catch (_: Exception) {
                Files.move(
                    tempCanon.toPath(),
                    finalFile.toPath(),
                    StandardCopyOption.REPLACE_EXISTING
                )
            }
            moved = true
            val afterMove = ensureInsideRoot(root, finalFile, "目标文件")
            runCatching { onFileIndexed(root, afterMove) }
            return LocalUploadResult(
                status = if (overwritten) "overwritten" else "uploaded",
                relativePath = target.relativeFilePath,
                fileName = target.fileName,
                size = written,
                message = if (overwritten) "已覆盖同名文件" else "上传成功"
            )
        } catch (e: LocalLanApiException) {
            throw e
        } catch (t: Throwable) {
            throw LocalLanApiException(500, "上传写入失败：${t.message ?: "未知错误"}")
        } finally {
            if (!moved) {
                runCatching { if (tempFile.exists()) tempFile.delete() }
            }
        }
    }
}
