package com.xunting.domain.deletion

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.TrackEntity
import com.xunting.domain.compiler.PlanTrackSelection
import java.io.File

/**
 * 本地安全删除纯逻辑策略（无 Room/Android 依赖，便于 JVM 单测）：
 * - 严格路径解析与穿越拦截；
 * - 物理树统计与递归删除；
 * - 排课引用影响（步骤数量 + 可读名称）计算。
 */
object LocalDeletionPolicy {
    data class TreeStats(
        val fileCount: Int,
        val folderCount: Int,
        val totalBytes: Long
    )

    data class TreeDeleteResult(
        val deletedFiles: Int,
        val freedBytes: Long,
        val errors: List<String>
    )

    /** 严格解析路径：拒绝空白、`..` 路径穿越、根目录本身及根目录外部路径 */
    fun resolveSafeTarget(rawPath: String, root: File): File? {
        val raw = rawPath.trim()
        if (raw.isEmpty()) return null
        val normalized = raw.replace('\\', '/')
        val segments = normalized.split('/').filter { it.isNotEmpty() }
        if (segments.any { it == ".." }) return null
        val direct = File(normalized)
        val candidate = if (direct.isAbsolute) direct else File(root, normalized)
        val rootCanon = runCatching { root.canonicalFile }.getOrElse { root.absoluteFile }
        val targetCanon = runCatching { candidate.canonicalFile }.getOrNull() ?: return null
        val rootPath = rootCanon.path.trimEnd(File.separatorChar)
        if (targetCanon.path == rootPath) return null
        if (!targetCanon.path.startsWith(rootPath + File.separator)) return null
        return targetCanon
    }

    fun collectTreeStats(target: File): TreeStats {
        if (!target.exists()) return TreeStats(0, 0, 0L)
        var files = 0
        var bytes = 0L
        var folders = 0
        if (target.isDirectory) {
            folders = 1
            target.walkTopDown().forEach { f ->
                if (f != target && f.isDirectory) folders++
                if (f.isFile) {
                    files++
                    bytes += f.length()
                }
            }
        } else if (target.isFile) {
            files = 1
            bytes = target.length()
        }
        return TreeStats(fileCount = files, folderCount = folders, totalBytes = bytes)
    }

    fun deleteTree(target: File): TreeDeleteResult {
        val errors = mutableListOf<String>()
        var deletedFiles = 0
        var freedBytes = 0L
        fun deleteRecursive(node: File) {
            if (!node.exists()) return
            if (node.isDirectory) {
                node.listFiles()?.forEach { child -> deleteRecursive(child) }
                if (!node.delete()) errors += "无法删除目录：${node.absolutePath}"
            } else {
                val size = node.length()
                if (node.delete()) {
                    deletedFiles++
                    freedBytes += size
                } else {
                    errors += "无法删除文件：${node.absolutePath}"
                }
            }
        }
        deleteRecursive(target)
        return TreeDeleteResult(deletedFiles, freedBytes, errors)
    }

    fun isSameOrUnder(candidate: File, target: File, targetIsDir: Boolean): Boolean {
        val cand = runCatching { candidate.canonicalPath }.getOrElse { candidate.absolutePath }
        val tgt = runCatching { target.canonicalPath }.getOrElse { target.absolutePath }
        if (cand == tgt) return true
        return targetIsDir && cand.startsWith(tgt + File.separator)
    }

    /**
     * @param targetPaths 目标相对路径集合（目录删除为目录路径；文件删除为文件路径；兼容无物理目录时的历史目录路径）
     * @param targetFileParentPath 文件删除时其父目录相对路径（计划引用该目录即受影响）
     */
    fun computeScheduleImpact(
        plans: List<ListeningPlanEntity>,
        steps: List<ScheduleStepEntity>,
        slots: List<ScheduleSlotEntity>,
        affectedTrackIds: Set<Long>,
        targetPaths: Set<String>,
        targetFileParentPath: String? = null
    ): Pair<Int, List<String>> {
        val cleanTargets = targetPaths.map { it.trim('/') }.filter { it.isNotEmpty() }.toSet()
        val parent = targetFileParentPath?.trim('/')?.takeIf { it.isNotEmpty() }
        val affectedPlanIds = plans.filter { plan ->
            val src = plan.sourceUri.trim('/')
            val pathMatch = cleanTargets.any { target -> src == target || src.startsWith("$target/") }
            val parentMatch = parent != null && src == parent
            val selectedIds = PlanTrackSelection.parseIds(plan.trackIdsJson)
            val trackMatch = affectedTrackIds.isNotEmpty() && selectedIds.any { it in affectedTrackIds }
            pathMatch || parentMatch || trackMatch
        }.map { it.id }.toSet()
        if (affectedPlanIds.isEmpty()) return 0 to emptyList()

        val slotsById = slots.associateBy { it.id }
        val enabledSteps = steps.filter { step ->
            step.planId in affectedPlanIds &&
                step.enabled &&
                slotsById[step.slotId]?.enabled == true
        }
        val names = enabledSteps.mapNotNull { step ->
            slotsById[step.slotId]?.let { slot ->
                "${slot.startTime} ${slot.label.ifBlank { "串播" }}".trim()
            }
        }.distinct().sorted()
        return enabledSteps.size to names
    }
}
