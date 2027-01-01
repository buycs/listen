package com.xunting.ui

import com.xunting.data.db.FolderEntity
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 炉边 v3 统一「选择音频目录」弹层纯函数单元测试
 */
class ScheduleFolderPickerHelperTest {

    private fun folder(
        id: Long,
        parentId: Long? = null,
        name: String,
        isAlbum: Int = 0,
        path: String = name
    ) = FolderEntity(
        id = id,
        parentId = parentId,
        name = name,
        relativePath = path,
        isAlbum = isAlbum
    )

    @Test
    fun `标题与固定高度比例符合规范`() {
        assertEquals("选择音频目录", audioFolderPickerTitle(isChangingSource = false))
        assertEquals("更换计划目录", audioFolderPickerTitle(isChangingSource = true))
        assertEquals(0.78f, AUDIO_FOLDER_PICKER_HEIGHT_FRACTION, 0.0001f)
    }

    @Test
    fun `本地子目录筛选与自然排序正确`() {
        val folders = listOf(
            folder(1, null, "英语"),
            folder(2, null, "故事"),
            folder(10, 1, "L10"),
            folder(11, 1, "L2"),
            folder(12, 1, "L1")
        )
        assertEquals(listOf("L1", "L2", "L10"), localFolderChildren(folders, 1L).map { it.name })
        assertTrue(localFolderHasChildren(folders, 1L))
        assertFalse(localFolderHasChildren(folders, 2L))
        assertTrue(localFolderChildren(folders, 2L).isEmpty())
    }

    @Test
    fun `本地面包屑与返回上级支持多级并防止环路`() {
        val root = folder(1, null, "英语")
        val child = folder(2, 1, "英语启蒙")
        val grand = folder(3, 2, "三级")
        val byId = listOf(root, child, grand).associateBy { it.id }

        assertEquals("全部目录", localFolderBreadcrumb(byId, null))
        assertEquals("全部目录", localFolderBreadcrumb(byId, 999L))
        assertEquals("英语", localFolderBreadcrumb(byId, 1L))
        assertEquals("英语 / 英语启蒙 / 三级", localFolderBreadcrumb(byId, 3L))
        assertEquals(2L, localFolderParentId(byId, 3L))
        assertEquals(1L, localFolderParentId(byId, 2L))
        assertNull(localFolderParentId(byId, 1L))
        assertNull(localFolderParentId(byId, null))

        // 构造脏数据环路，确保不会死循环
        val cyclicA = folder(10, 11, "A")
        val cyclicB = folder(11, 10, "B")
        val cyclicMap = listOf(cyclicA, cyclicB).associateBy { it.id }
        assertEquals("B / A", localFolderBreadcrumb(cyclicMap, 10L))
    }

    @Test
    fun `本地目录选中资格与行点击动作覆盖四类组合`() {
        val container = folder(1, null, "容器目录", isAlbum = 0)
        val playableAlbum = folder(2, 1, "可播专辑", isAlbum = 1)
        val unplayableAlbum = folder(3, 1, "空专辑", isAlbum = 1)
        val playableIds = setOf(2L)

        assertFalse(isLocalFolderSelectable(container, playableIds))
        assertTrue(isLocalFolderSelectable(playableAlbum, playableIds))
        assertFalse(isLocalFolderSelectable(unplayableAlbum, playableIds))

        // 纯容器目录 -> 进入子目录
        assertEquals(
            LocalFolderRowTapAction.ENTER_DIRECTORY,
            resolveLocalFolderRowTap(hasChildren = true, isSelectable = false)
        )
        // 混合目录（有子目录且自身可播） -> 整行点击进入子目录，独立「选择」按钮可直接选中
        assertEquals(
            LocalFolderRowTapAction.ENTER_DIRECTORY,
            resolveLocalFolderRowTap(hasChildren = true, isSelectable = true)
        )
        // 叶子可播专辑 -> 整行点击直接选中
        assertEquals(
            LocalFolderRowTapAction.PICK_DIRECTORY,
            resolveLocalFolderRowTap(hasChildren = false, isSelectable = true)
        )
        // 叶子不可播目录 -> 无操作
        assertEquals(
            LocalFolderRowTapAction.NONE,
            resolveLocalFolderRowTap(hasChildren = false, isSelectable = false)
        )
    }

    @Test
    fun `网盘上级路径展示名与底部按钮可用性正确`() {
        assertEquals("/", cloudParentPath(""))
        assertEquals("/", cloudParentPath("/"))
        assertEquals("/", cloudParentPath("/英语"))
        assertEquals("/", cloudParentPath("/英语/"))
        assertEquals("/英语", cloudParentPath("/英语/英语启蒙"))
        assertEquals("/英语", cloudParentPath("/英语/英语启蒙/"))
        assertEquals("/英语/英语启蒙", cloudParentPath("/英语/英语启蒙/L1"))

        assertEquals("网盘目录", cloudDirDisplayName("/"))
        assertEquals("网盘目录", cloudDirDisplayName("   "))
        assertEquals("L1", cloudDirDisplayName("/英语/英语启蒙/L1/"))

        // 仅加载中或报错时禁用，空子目录允许直接选择
        assertFalse(isCloudPickEnabled(loading = true, error = null))
        assertFalse(isCloudPickEnabled(loading = false, error = "网盘连接失败"))
        assertTrue(isCloudPickEnabled(loading = false, error = null))
    }

    @Test
    fun `目录选择弹层来源标签统一为本地目录与网盘目录`() {
        assertEquals(listOf("本地目录", "网盘目录"), audioFolderSourceTabLabels())
    }
}
