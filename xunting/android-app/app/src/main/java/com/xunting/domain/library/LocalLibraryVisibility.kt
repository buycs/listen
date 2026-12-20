package com.xunting.domain.library

import com.xunting.data.db.FolderEntity

/**
 * 「本地目录」的可见性规则：只显示真正有本地内容的目录。
 *
 * - 子树里至少有一首带本地文件（local_path 非空）的曲目 → 显示；
 * - 纯本地目录（无网盘来源）本身保留，即使暂时为空，方便用户看到自己建的空文件夹；
 * - 纯网盘镜像目录（有 remotePath / sourceId 且没有任何本地文件）不显示，避免删除后仍留在本地目录里。
 *
 * 曲目记录本身不删，播放遍数、课表引用与网盘浏览都保持原样；网盘内容在「资源库 → 网盘浏览」里照常可见。
 */
internal fun visibleLocalFolderIds(
    folders: List<FolderEntity>,
    folderIdsWithLocalTracks: Set<Long>
): Set<Long> {
    val childrenByParent = folders.groupBy { it.parentId }
    val byId = folders.associateBy { it.id }
    val memo = HashMap<Long, Boolean>()

    fun hasLocalContent(folderId: Long): Boolean {
        memo[folderId]?.let { return it }
        // 先占位，防止异常数据里的父子环导致无限递归
        memo[folderId] = false
        val folder = byId[folderId]
        val isLocalSource = folder != null &&
            com.xunting.data.model.LibrarySource.normalize(folder.source) ==
            com.xunting.data.model.LibrarySource.LOCAL
        val isPureLocalFolder = isLocalSource && folder!!.remotePath == null && folder.sourceId == null
        val result = (isLocalSource && folderId in folderIdsWithLocalTracks) ||
            isPureLocalFolder ||
            (isLocalSource && childrenByParent[folderId].orEmpty().any { hasLocalContent(it.id) })
        memo[folderId] = result
        return result
    }

    return folders.filter { hasLocalContent(it.id) }.map { it.id }.toSet()
}
