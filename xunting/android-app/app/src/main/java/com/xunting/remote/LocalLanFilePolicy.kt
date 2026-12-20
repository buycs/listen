package com.xunting.remote

import com.xunting.data.scanner.MediaFilter
import com.xunting.sync.CloudCachePlanner
import java.io.File
import java.util.UUID

/** 局域网本地写入接口的业务错误（携带 HTTP 状态码，路由层统一转 JSON 响应） */
class LocalLanApiException(
    val httpStatus: Int,
    message: String
) : Exception(message)

enum class LocalLanConflictPolicy {
    SKIP,
    OVERWRITE
}

data class LocalMkdirTarget(
    val parentDir: File,
    val targetDir: File,
    val relativePath: String
)

data class LocalUploadTarget(
    val directory: File,
    val file: File,
    val relativeDirPath: String,
    val relativeFilePath: String,
    val fileName: String
)

data class LocalMkdirResult(
    val relativePath: String,
    val alreadyExists: Boolean
)

data class LocalUploadResult(
    val status: String,
    val relativePath: String,
    val fileName: String,
    val size: Long,
    val message: String = ""
)

/**
 * 局域网新建目录 / 流式上传的纯策略（无 Android 依赖，JVM 可单测）：
 * - 复用局域网 PIN 认证口径；
 * - 严格拦截 `..`、绝对路径、盘符、反斜杠、非法文件名字符，并用 canonicalPath 锁定根目录；
 * - 上传目标为空（根目录）时默认归档到 `手动推送`，子目录上传保持当前子目录不重复嵌套；
 * - 复用 MediaFilter 音频后缀白名单与 CloudCachePlanner 500MB 剩余空间安全阈值；
 * - 同名策略默认 skip，可选 overwrite。
 */
object LocalLanFilePolicy {
    const val MAX_SEGMENT_LENGTH = 120
    const val MAX_RELATIVE_PATH_LENGTH = 512
    const val DEFAULT_UPLOAD_DIR = "手动推送"
    val RESERVED_FREE_BYTES: Long = CloudCachePlanner.RESERVED_FREE_BYTES

    private val ILLEGAL_NAME_CHARS = Regex("[\\\\/:*?\"<>|\\u0000-\\u001F]")
    private val DRIVE_PREFIX = Regex("^[A-Za-z]:")

    fun isPinAuthorized(settingsPin: String?, providedPin: String?): Boolean {
        val expected = settingsPin?.trim().orEmpty()
        if (expected.isEmpty()) return true
        return providedPin?.trim().orEmpty() == expected
    }

    fun parseConflictPolicy(raw: String?): LocalLanConflictPolicy {
        return when (raw?.trim()?.lowercase().orEmpty()) {
            "", "skip" -> LocalLanConflictPolicy.SKIP
            "overwrite" -> LocalLanConflictPolicy.OVERWRITE
            else -> throw LocalLanApiException(400, "conflictPolicy 仅支持 skip 或 overwrite")
        }
    }

    /** 复用本地音频扫描器同一套后缀白名单（mp3/m4a/aac/flac/wav/ogg/opus/wma/ape/alac 及常见容器） */
    fun isAllowedAudioFileName(fileName: String?): Boolean {
        val clean = fileName?.trim().orEmpty()
        if (clean.isEmpty()) return false
        return MediaFilter.isValidAudioFile(clean, Long.MAX_VALUE)
    }

    fun validateSegment(raw: String?, label: String): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) throw LocalLanApiException(400, "${label}不能为空")
        if (trimmed.length > MAX_SEGMENT_LENGTH) {
            throw LocalLanApiException(400, "${label}过长（最多 $MAX_SEGMENT_LENGTH 个字符）")
        }
        if (trimmed == "." || trimmed == "..") {
            throw LocalLanApiException(400, "${label}不能为 . 或 ..")
        }
        if (trimmed.startsWith(".")) {
            throw LocalLanApiException(400, "${label}不能以 . 开头")
        }
        if (ILLEGAL_NAME_CHARS.containsMatchIn(trimmed)) {
            throw LocalLanApiException(400, "${label}包含非法字符（不能包含 \\ / : * ? \" < > | 或控制字符）")
        }
        return trimmed
    }

    fun validateRelativeDirectory(raw: String?): List<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return emptyList()
        if (text.length > MAX_RELATIVE_PATH_LENGTH) {
            throw LocalLanApiException(400, "目录路径过长（最多 $MAX_RELATIVE_PATH_LENGTH 个字符）")
        }
        rejectAbsoluteOrBackslash(text, "目录路径")
        val parts = text.split('/')
        if (parts.any { it.isEmpty() }) {
            throw LocalLanApiException(400, "目录路径包含空目录名")
        }
        return parts.map { validateSegment(it, "目录名") }
    }

    fun validateRelativeFilePath(raw: String?): List<String> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) throw LocalLanApiException(400, "relativePath 不能为空")
        if (text.length > MAX_RELATIVE_PATH_LENGTH) {
            throw LocalLanApiException(400, "文件相对路径过长（最多 $MAX_RELATIVE_PATH_LENGTH 个字符）")
        }
        rejectAbsoluteOrBackslash(text, "文件相对路径")
        val parts = text.split('/')
        if (parts.any { it.isEmpty() }) {
            throw LocalLanApiException(400, "文件相对路径包含空目录名")
        }
        return parts.map { validateSegment(it, "路径片段") }
    }

    private fun rejectAbsoluteOrBackslash(text: String, label: String) {
        if (text.startsWith("/") || text.startsWith("\\") || DRIVE_PREFIX.containsMatchIn(text)) {
            throw LocalLanApiException(400, "${label}不能是绝对路径")
        }
        if (text.contains('\\')) {
            throw LocalLanApiException(400, "${label}不能包含反斜杠")
        }
    }

    fun resolveSafe(root: File, segments: List<String>, allowRoot: Boolean): File {
        val rootCanon = runCatching { root.canonicalFile }
            .getOrElse { throw LocalLanApiException(500, "无法访问本地曲库根目录") }
        if (segments.isEmpty()) {
            if (!allowRoot) throw LocalLanApiException(400, "目标路径不能为空")
            return rootCanon
        }
        val candidate = File(rootCanon, segments.joinToString(File.separator))
        val canon = runCatching { candidate.canonicalFile }
            .getOrElse { throw LocalLanApiException(400, "目标路径非法") }
        val rootPath = rootCanon.path.trimEnd(File.separatorChar)
        if (canon.path == rootPath) {
            if (allowRoot) return canon
            throw LocalLanApiException(400, "路径越界：目标必须严格位于本地曲库根目录内")
        }
        if (!canon.path.startsWith(rootPath + File.separator)) {
            throw LocalLanApiException(400, "路径越界：目标必须严格位于本地曲库根目录内")
        }
        return canon
    }

    fun resolveMkdirTarget(root: File, parentDirRaw: String?, nameRaw: String?): LocalMkdirTarget {
        val parentSegments = validateRelativeDirectory(parentDirRaw)
        val name = validateSegment(nameRaw, "目录名称")
        val parent = resolveSafe(root, parentSegments, allowRoot = true)
        if (!parent.exists() || !parent.isDirectory) {
            throw LocalLanApiException(400, "上级目录不存在")
        }
        val allSegments = parentSegments + name
        val target = resolveSafe(root, allSegments, allowRoot = false)
        return LocalMkdirTarget(
            parentDir = parent,
            targetDir = target,
            relativePath = allSegments.joinToString("/")
        )
    }

    fun resolveUploadTarget(
        root: File,
        dirRaw: String?,
        relativePathRaw: String?,
        filenameRaw: String?
    ): LocalUploadTarget {
        val requestedBaseSegments = validateRelativeDirectory(dirRaw)
        // 上传兜底：根目录直接上传（未显式指定 dir 或 dir 为空）统一归档到「手动推送」，
        // 避免散文件直接落入 /sdcard/Xunting 根目录；新建目录（resolveMkdirTarget）不受此规则影响。
        val baseSegments = requestedBaseSegments.ifEmpty { listOf(DEFAULT_UPLOAD_DIR) }
        val relRaw = relativePathRaw?.trim().orEmpty()
        val combinedSegments: List<String>
        if (relRaw.isNotEmpty()) {
            val relSegments = validateRelativeFilePath(relRaw)
            val derivedName = relSegments.last()
            val explicitName = filenameRaw?.trim().orEmpty()
            if (explicitName.isNotEmpty() && explicitName != derivedName) {
                throw LocalLanApiException(400, "relativePath 与 filename 不一致")
            }
            combinedSegments = baseSegments + relSegments
        } else {
            val name = validateSegment(filenameRaw, "文件名")
            combinedSegments = baseSegments + name
        }
        val fileName = combinedSegments.last()
        if (!isAllowedAudioFileName(fileName)) {
            val allowed = MediaFilter.SUPPORTED_EXTENSIONS.sorted().joinToString("/")
            throw LocalLanApiException(400, "不支持的文件类型：仅允许上传音频文件（$allowed）")
        }
        val dirSegments = combinedSegments.dropLast(1)
        val directory = resolveSafe(root, dirSegments, allowRoot = true)
        val relativeDirPath = dirSegments.joinToString("/")
        val relativeFilePath = combinedSegments.joinToString("/")
        val file = resolveSafe(root, combinedSegments, allowRoot = false)
        return LocalUploadTarget(
            directory = directory,
            file = file,
            relativeDirPath = relativeDirPath,
            relativeFilePath = relativeFilePath,
            fileName = fileName
        )
    }

    fun checkFreeSpace(
        availableBytes: Long,
        declaredFileSize: Long?,
        reservedBytes: Long = RESERVED_FREE_BYTES
    ) {
        if (declaredFileSize != null && declaredFileSize < 0L) {
            throw LocalLanApiException(400, "文件大小参数非法")
        }
        val need = (declaredFileSize ?: 0L) + reservedBytes.coerceAtLeast(0L)
        val available = availableBytes.coerceAtLeast(0L)
        if (available < need) {
            val fileMb = ((declaredFileSize ?: 0L) + 1024L * 1024L - 1L) / (1024L * 1024L)
            val freeMb = available / (1024L * 1024L)
            val reserveMb = reservedBytes / (1024L * 1024L)
            throw LocalLanApiException(
                507,
                "存储空间不足：上传文件约 ${fileMb}MB，本机可用 ${freeMb}MB，需预留 ${reserveMb}MB 安全空间"
            )
        }
    }

    fun buildTempFileName(
        targetName: String,
        uuid: String = UUID.randomUUID().toString().replace("-", "")
    ): String = "$targetName.$uuid.xunting_upload.part"
}
