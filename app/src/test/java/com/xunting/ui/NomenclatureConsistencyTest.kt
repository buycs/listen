package com.xunting.ui

import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 双端名词一致性与去音乐化防漂移单元测试：
 * 扫描 Android UI / 面向用户文案与 Web 远控前端，确保已下线的禁用词零回归。
 */
class NomenclatureConsistencyTest {

    private val forbiddenTerms = listOf(
        "切歌",
        "单曲",
        "曲目",
        "曲名",
        "本地曲库",
        "旧曲",
        "新曲",
        "音量自动平衡",
        "实时响度均衡",
        "时间槽",
        "播完这首停",
        "凭证失效",
        "离线下载队列",
        "新建书目",
        "多孩与排课",
        "清空当前模式",
        "MANAGE_EXTERNAL_STORAGE"
    )

    private fun resolveRepoRoot(): File {
        val start = File(System.getProperty("user.dir") ?: ".").canonicalFile
        var dir: File? = start
        while (dir != null) {
            if (File(dir, "app/src/main/assets/web/index.html").isFile &&
                File(dir, "app/src/main/java/com/xunting/MainActivity.kt").isFile
            ) {
                return dir
            }
            dir = dir.parentFile
        }
        error("无法定位仓库根目录（起始目录：$start）")
    }

    private fun collectTargetFiles(root: File): List<File> {
        val targets = mutableListOf<File>()
        val uiDir = File(root, "app/src/main/java/com/xunting/ui")
        if (uiDir.isDirectory) {
            targets += uiDir.walkTopDown().filter { it.isFile && it.extension == "kt" }.toList()
        }
        val fixedRelativePaths = listOf(
            "app/src/main/java/com/xunting/MainActivity.kt",
            "app/src/main/java/com/xunting/permissions/PermissionChecklistPolicy.kt",
            "app/src/main/java/com/xunting/domain/onboarding/HomeOnboardingGuidePolicy.kt",
            "app/src/main/java/com/xunting/domain/compiler/StepPreview.kt",
            "app/src/main/java/com/xunting/domain/schedule/ListeningPlanRepository.kt",
            "app/src/main/java/com/xunting/domain/schedule/ScheduleBulkService.kt",
            "app/src/main/java/com/xunting/domain/deletion/LocalMediaDeletionRepository.kt",
            "app/src/main/java/com/xunting/sync/OpenListBootstrapPolicy.kt",
            "app/src/main/java/com/xunting/sync/OpenListBootstrapManager.kt",
            "app/src/main/java/com/xunting/sync/OpenListLocalApiClient.kt",
            "app/src/main/java/com/xunting/sync/OpenListProcessManager.kt",
            "app/src/main/java/com/xunting/sync/DownloadTaskEngine.kt",
            "app/src/main/java/com/xunting/diagnostics/DiagnosticsReportBuilder.kt",
            "app/src/main/java/com/xunting/remote/LocalLanFilePolicy.kt",
            "app/src/main/java/com/xunting/remote/LocalLanFileStore.kt",
            "app/src/main/java/com/xunting/remote/RemoteCommandRouter.kt",
            "app/src/main/java/com/xunting/media/XuntingPlaybackService.kt",
            "app/src/main/res/values/strings.xml",
            "app/src/main/res/layout/widget_playback.xml",
            "app/src/main/assets/web/index.html",
            "app/src/main/assets/web/js/app.js",
            "app/src/main/assets/web/js/transport.js"
        )
        fixedRelativePaths.forEach { rel ->
            val file = File(root, rel)
            if (file.isFile) targets += file
        }
        return targets.distinctBy { it.canonicalPath }
    }

    /** 剔除块注释、行注释（含行尾注释）与 HTML/XML 注释，保留行号对齐 */
    private fun stripCommentsPreservingLines(content: String, extension: String): List<String> {
        var cleaned = content
        if (extension == "html" || extension == "xml") {
            cleaned = Regex("<!--[\\s\\S]*?-->").replace(cleaned) { match ->
                "\n".repeat(match.value.count { it == '\n' })
            }
        } else {
            cleaned = Regex("/\\*[\\s\\S]*?\\*/").replace(cleaned) { match ->
                "\n".repeat(match.value.count { it == '\n' })
            }
        }
        return cleaned.lines().map { line ->
            if (extension == "html" || extension == "xml") {
                line
            } else {
                stripTrailingLineComment(line)
            }
        }
    }

    /** 仅剥离字符串字面量之外的 `//` 行注释，避免误切 `https://` 等协议文本 */
    private fun stripTrailingLineComment(line: String): String {
        var inSingle = false
        var inDouble = false
        var escaped = false
        var i = 0
        while (i < line.length) {
            val ch = line[i]
            if (escaped) {
                escaped = false
                i++
                continue
            }
            if (ch == '\\' && (inSingle || inDouble)) {
                escaped = true
                i++
                continue
            }
            if (!inDouble && ch == '\'') {
                inSingle = !inSingle
            } else if (!inSingle && ch == '"') {
                inDouble = !inDouble
            } else if (!inSingle && !inDouble && ch == '/' && i + 1 < line.length && line[i + 1] == '/') {
                return line.substring(0, i)
            }
            i++
        }
        return line
    }

    private fun isLogLine(trimmed: String): Boolean =
        Regex("""^(android\.util\.)?Log\.[diwev]\(""").containsMatchIn(trimmed) ||
            trimmed.startsWith("console.")

    @Test
    fun `双端用户可见文案不得回归任何禁用旧词或音乐化词`() {
        val root = resolveRepoRoot()
        val files = collectTargetFiles(root)
        assertTrue("待扫描目标文件为空", files.size >= 20)

        val violations = mutableListOf<String>()
        for (file in files) {
            val rel = file.relativeTo(root).path.replace('\\', '/')
            val lines = stripCommentsPreservingLines(file.readText(Charsets.UTF_8), file.extension.lowercase())
            lines.forEachIndexed { idx, line ->
                val trimmed = line.trim()
                if (trimmed.isEmpty() || isLogLine(trimmed)) return@forEachIndexed
                for (term in forbiddenTerms) {
                    if (line.contains(term)) {
                        violations += "$rel:${idx + 1}: 命中禁用词「$term」 -> ${trimmed.take(120)}"
                    }
                }
            }
        }

        assertTrue(
            "发现 ${violations.size} 处禁用文案回归：\n" + violations.joinToString("\n"),
            violations.isEmpty()
        )
    }
}
