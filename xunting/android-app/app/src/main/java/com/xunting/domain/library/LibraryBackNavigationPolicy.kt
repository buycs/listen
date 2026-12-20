package com.xunting.domain.library

import com.xunting.data.model.LibrarySource

enum class LibraryBackAction {
    CLOSE_OVERLAY,
    NAVIGATE_LOCAL_UP,
    NAVIGATE_CLOUD_UP,
    ALLOW_SYSTEM
}

data class LibraryBackDecision(
    val action: LibraryBackAction,
    val targetLocalFolderId: Long? = null,
    val targetCloudPath: String? = null
)

/**
 * 资源库系统返回/侧滑手势优先级策略（纯 JVM，可单测）：
 * 1. 库内抽屉/弹窗打开时优先关闭浮层，不移动目录；
 * 2. 本地/网盘处于子目录时逐级返回上一级目录；
 * 3. 仅在当前模式根层级放行给系统/Activity 默认返回（回播控首页或退出）。
 */
object LibraryBackNavigationPolicy {

    fun resolve(
        overlayOpen: Boolean,
        source: String?,
        localFolderId: Long?,
        localParentId: Long?,
        cloudPath: String?
    ): LibraryBackDecision {
        if (overlayOpen) {
            return LibraryBackDecision(LibraryBackAction.CLOSE_OVERLAY)
        }
        return when (source?.trim()?.uppercase()) {
            LibrarySource.LOCAL -> {
                if (localFolderId != null) {
                    LibraryBackDecision(
                        action = LibraryBackAction.NAVIGATE_LOCAL_UP,
                        targetLocalFolderId = localParentId
                    )
                } else {
                    LibraryBackDecision(LibraryBackAction.ALLOW_SYSTEM)
                }
            }
            LibrarySource.NETDISK -> {
                if (cloudPathDepth(cloudPath) > 0) {
                    LibraryBackDecision(
                        action = LibraryBackAction.NAVIGATE_CLOUD_UP,
                        targetCloudPath = parentCloudPath(cloudPath)
                    )
                } else {
                    LibraryBackDecision(LibraryBackAction.ALLOW_SYSTEM)
                }
            }
            else -> LibraryBackDecision(LibraryBackAction.ALLOW_SYSTEM)
        }
    }

    fun normalizeCloudPath(path: String?): String {
        val segments = path.orEmpty().trim().trim('/').split('/').filter { it.isNotBlank() }
        return if (segments.isEmpty()) "/" else "/" + segments.joinToString("/")
    }

    fun cloudPathDepth(path: String?): Int {
        val normalized = normalizeCloudPath(path)
        if (normalized == "/") return 0
        return normalized.count { it == '/' }
    }

    fun parentCloudPath(path: String?): String {
        val normalized = normalizeCloudPath(path).trim('/')
        if (normalized.isEmpty()) return "/"
        val segments = normalized.split('/').filter { it.isNotBlank() }
        if (segments.size <= 1) return "/"
        return "/" + segments.dropLast(1).joinToString("/")
    }

    fun cloudParentLabel(path: String?): String {
        val parent = parentCloudPath(path)
        if (parent == "/") return "全部网盘"
        return parent.substringAfterLast('/').ifBlank { "全部网盘" }
    }
}
