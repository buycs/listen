package com.xunting.domain.library

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class LocalLibraryEmptyStatePolicyTest {

    @Test
    fun `no permission always shows permission state when list is empty`() {
        assertEquals(
            LocalLibraryEmptyState.NO_PERMISSION,
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = false,
                currentFolderId = null,
                childFolderCount = 0,
                trackCount = 0
            )
        )
        assertEquals(
            LocalLibraryEmptyState.NO_PERMISSION,
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = false,
                currentFolderId = 8L,
                childFolderCount = 0,
                trackCount = 0
            )
        )
    }

    @Test
    fun `authorized empty root shows no audio root state instead of permission warning`() {
        assertEquals(
            LocalLibraryEmptyState.NO_AUDIO_ROOT,
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = true,
                currentFolderId = null,
                childFolderCount = 0,
                trackCount = 0
            )
        )
        assertEquals(
            LocalLibraryEmptyState.EMPTY_DIRECTORY,
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = true,
                currentFolderId = 5L,
                childFolderCount = 0,
                trackCount = 0
            )
        )
    }

    @Test
    fun `non-empty library never shows empty state`() {
        assertNull(
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = false,
                currentFolderId = null,
                childFolderCount = 1,
                trackCount = 0
            )
        )
        assertNull(
            LocalLibraryEmptyStatePolicy.resolve(
                hasLocalFileAccess = true,
                currentFolderId = 3L,
                childFolderCount = 0,
                trackCount = 2
            )
        )
    }
}
