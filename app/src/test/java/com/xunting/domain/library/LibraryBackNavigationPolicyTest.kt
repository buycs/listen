package com.xunting.domain.library

import com.xunting.data.model.LibrarySource
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LibraryBackNavigationPolicyTest {

    @Test
    fun `open overlay always closes first regardless of directory or source`() {
        assertEquals(
            LibraryBackAction.CLOSE_OVERLAY,
            LibraryBackNavigationPolicy.resolve(
                overlayOpen = true,
                source = LibrarySource.LOCAL,
                localFolderId = 9L,
                localParentId = 4L,
                cloudPath = "/quark/music"
            ).action
        )
        assertEquals(
            LibraryBackAction.CLOSE_OVERLAY,
            LibraryBackNavigationPolicy.resolve(
                overlayOpen = true,
                source = LibrarySource.NETDISK,
                localFolderId = null,
                localParentId = null,
                cloudPath = "/"
            ).action
        )
    }

    @Test
    fun `local subdirectory returns to parent and nested root child returns to root`() {
        val nested = LibraryBackNavigationPolicy.resolve(
            overlayOpen = false,
            source = LibrarySource.LOCAL,
            localFolderId = 12L,
            localParentId = 7L,
            cloudPath = "/"
        )
        assertEquals(LibraryBackAction.NAVIGATE_LOCAL_UP, nested.action)
        assertEquals(7L, nested.targetLocalFolderId)
        assertNull(nested.targetCloudPath)

        val firstLevel = LibraryBackNavigationPolicy.resolve(
            overlayOpen = false,
            source = LibrarySource.LOCAL,
            localFolderId = 3L,
            localParentId = null,
            cloudPath = "/"
        )
        assertEquals(LibraryBackAction.NAVIGATE_LOCAL_UP, firstLevel.action)
        assertNull("一级子目录返回根层级", firstLevel.targetLocalFolderId)
    }

    @Test
    fun `netdisk subdirectory returns to parent path and first level returns to root`() {
        val nested = LibraryBackNavigationPolicy.resolve(
            overlayOpen = false,
            source = LibrarySource.NETDISK,
            localFolderId = null,
            localParentId = null,
            cloudPath = "/quark/music/2024/"
        )
        assertEquals(LibraryBackAction.NAVIGATE_CLOUD_UP, nested.action)
        assertEquals("/quark/music", nested.targetCloudPath)

        val firstLevel = LibraryBackNavigationPolicy.resolve(
            overlayOpen = false,
            source = LibrarySource.NETDISK,
            localFolderId = null,
            localParentId = null,
            cloudPath = "/baidu"
        )
        assertEquals(LibraryBackAction.NAVIGATE_CLOUD_UP, firstLevel.action)
        assertEquals("/", firstLevel.targetCloudPath)
    }

    @Test
    fun `root levels allow system back so activity can return home or exit`() {
        assertEquals(
            LibraryBackAction.ALLOW_SYSTEM,
            LibraryBackNavigationPolicy.resolve(
                overlayOpen = false,
                source = LibrarySource.LOCAL,
                localFolderId = null,
                localParentId = null,
                cloudPath = "/quark/music"
            ).action
        )
        listOf("/", "", null).forEach { path ->
            assertEquals(
                "网盘根路径 $path 应放行系统返回",
                LibraryBackAction.ALLOW_SYSTEM,
                LibraryBackNavigationPolicy.resolve(
                    overlayOpen = false,
                    source = LibrarySource.NETDISK,
                    localFolderId = 4L,
                    localParentId = 2L,
                    cloudPath = path
                ).action
            )
        }
        assertEquals(
            LibraryBackAction.ALLOW_SYSTEM,
            LibraryBackNavigationPolicy.resolve(
                overlayOpen = false,
                source = "UNKNOWN",
                localFolderId = 4L,
                localParentId = 2L,
                cloudPath = "/quark"
            ).action
        )
    }

    @Test
    fun `cloud path helpers normalize slashes for labels and parent traversal`() {
        assertEquals("/", LibraryBackNavigationPolicy.normalizeCloudPath("///"))
        assertEquals("/quark/music", LibraryBackNavigationPolicy.normalizeCloudPath("/quark//music/"))
        assertEquals(0, LibraryBackNavigationPolicy.cloudPathDepth("/"))
        assertEquals(2, LibraryBackNavigationPolicy.cloudPathDepth("/quark/music/"))
        assertEquals("/quark", LibraryBackNavigationPolicy.parentCloudPath("/quark/music"))
        assertEquals("/", LibraryBackNavigationPolicy.parentCloudPath("/quark"))
        assertEquals("全部网盘", LibraryBackNavigationPolicy.cloudParentLabel("/quark"))
        assertEquals("music", LibraryBackNavigationPolicy.cloudParentLabel("/quark/music/2024"))
    }
}
