package com.xunting.domain.library

/**
 * 本地资源页空态判定（纯 JVM，可单测）：
 * - 已授权且有内容：返回 null（正常展示列表）；
 * - 未授权：优先展示未授权空态与「立即前往授权」按钮；
 * - 已授权根目录为空：提示「暂无本地音频」并给出目录/网盘资源引导；
 * - 已授权子目录为空：提示当前目录暂无本地音频。
 */
enum class LocalLibraryEmptyState {
    NO_PERMISSION,
    NO_AUDIO_ROOT,
    EMPTY_DIRECTORY
}

object LocalLibraryEmptyStatePolicy {
    fun resolve(
        hasLocalFileAccess: Boolean,
        currentFolderId: Long?,
        childFolderCount: Int,
        trackCount: Int
    ): LocalLibraryEmptyState? {
        if (childFolderCount > 0 || trackCount > 0) return null
        return when {
            !hasLocalFileAccess -> LocalLibraryEmptyState.NO_PERMISSION
            currentFolderId != null -> LocalLibraryEmptyState.EMPTY_DIRECTORY
            else -> LocalLibraryEmptyState.NO_AUDIO_ROOT
        }
    }
}
