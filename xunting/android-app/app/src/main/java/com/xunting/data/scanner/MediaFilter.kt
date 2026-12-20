package com.xunting.data.scanner

/**
 * 规格书 5.1 垃圾文件硬过滤规则（供本地扫描与 M3 WebDAV 扫描共同复用）
 */
object MediaFilter {

    const val MIN_AUDIO_SIZE_BYTES = 10L * 1024L // 10KB

    val IGNORED_DIRS = setOf(
        "__MACOSX",
        ".thumbnails",
        ".trash",
        ".Trash-1000",
        "_backup"
    )

    val AUDIO_EXTENSIONS = setOf(
        "mp3", "m4a", "aac", "flac", "wav",
        "ogg", "opus", "wma", "ape", "alac"
    )

    /** 常见视频容器（ExoPlayer 仅播音轨能力保护，避免被扫描过滤器误杀） */
    val VIDEO_AUDIO_EXTENSIONS = setOf(
        "mp4", "mkv", "mov", "webm", "m4v", "avi", "ts", "flv"
    )

    val SUPPORTED_EXTENSIONS = AUDIO_EXTENSIONS + VIDEO_AUDIO_EXTENSIONS

    val TEMP_FILE_SUFFIXES = listOf(".xunting_part", ".tmp", ".part")

    fun isTemporaryFile(fileName: String): Boolean {
        val lower = fileName.trim().lowercase()
        if (lower.isEmpty()) return true
        return TEMP_FILE_SUFFIXES.any { lower.endsWith(it) }
    }

    fun isIgnoredDirectory(dirName: String): Boolean {
        if (dirName.isBlank()) return true
        if (dirName.startsWith(".")) return true
        return IGNORED_DIRS.any { it.equals(dirName, ignoreCase = true) }
    }

    fun extractExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        if (dot <= 0 || dot == fileName.length - 1) return ""
        return fileName.substring(dot + 1).lowercase()
    }

    fun isValidAudioFile(fileName: String, fileSizeBytes: Long): Boolean {
        if (fileName.isBlank() || fileName.startsWith(".")) return false
        if (isTemporaryFile(fileName)) return false
        if (fileSizeBytes in 0 until MIN_AUDIO_SIZE_BYTES) return false
        val ext = extractExtension(fileName)
        return ext in SUPPORTED_EXTENSIONS
    }

    fun titleWithoutExtension(fileName: String): String {
        val dot = fileName.lastIndexOf('.')
        return if (dot > 0) fileName.substring(0, dot) else fileName
    }
}
