package com.xunting.domain.library

import com.xunting.data.db.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class LocalLibraryVisibilityTest {

    private fun cloudFolder(id: Long, parentId: Long?, path: String) = FolderEntity(
        id = id,
        parentId = parentId,
        name = path.substringAfterLast('/'),
        relativePath = path,
        sourceId = 1L,
        remotePath = "/$path"
    )

    private fun localFolder(id: Long, parentId: Long?, path: String) = FolderEntity(
        id = id,
        parentId = parentId,
        name = path.substringAfterLast('/'),
        relativePath = path,
        sourceId = null,
        remotePath = null
    )

    @Test
    fun `cloud mirror folders without local files stay hidden`() {
        val folders = listOf(
            cloudFolder(1, null, "baidu"),
            cloudFolder(2, 1, "baidu/cloudOnly"),
            cloudFolder(3, 2, "baidu/cloudOnly/week6"),
            cloudFolder(4, 1, "baidu/downloaded")
        )
        // 只有 baidu/downloaded 目录下有已下载的曲目
        val visible = visibleLocalFolderIds(folders, setOf(4L))
        assertEquals(setOf(1L, 4L), visible)
    }

    @Test
    fun `ancestors stay visible so the tree can be walked`() {
        val folders = listOf(
            cloudFolder(1, null, "baidu"),
            cloudFolder(2, 1, "baidu/week"),
            cloudFolder(3, 2, "baidu/week/day1")
        )
        val visible = visibleLocalFolderIds(folders, setOf(3L))
        assertEquals(setOf(1L, 2L, 3L), visible)
    }

    @Test
    fun `pure local folders are visible even when empty`() {
        val folders = listOf(
            localFolder(1, null, "local"),
            cloudFolder(2, null, "baidu")
        )
        val visible = visibleLocalFolderIds(folders, emptySet())
        assertEquals(setOf(1L), visible)
    }

    @Test
    fun `nothing visible when there are no local files and no pure local folders`() {
        val folders = listOf(
            cloudFolder(1, null, "baidu"),
            cloudFolder(2, 1, "baidu/other")
        )
        assertEquals(emptySet<Long>(), visibleLocalFolderIds(folders, emptySet()))
    }

    @Test
    fun `folder is visible when one of several children has local files`() {
        val folders = listOf(
            cloudFolder(1, null, "baidu"),
            cloudFolder(2, 1, "baidu/a"),
            cloudFolder(3, 1, "baidu/b")
        )
        val visible = visibleLocalFolderIds(folders, setOf(3L))
        assertEquals(setOf(1L, 3L), visible)
    }
}
