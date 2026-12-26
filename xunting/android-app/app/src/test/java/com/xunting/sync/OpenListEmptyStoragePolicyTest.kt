package com.xunting.sync

import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * OpenList WebDAV 根目录未挂载空态判定纯单测（JVM）。
 */
class OpenListEmptyStoragePolicyTest {

    @Test
    fun `root 500 with empty storage body signature is treated as normal empty state`() {
        assertTrue(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "/",
                responseBody = "failed get storage: Storage not found",
                confirmedMountCount = null
            )
        )
        assertTrue(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "",
                responseBody = "Please add a storage first",
                confirmedMountCount = null
            )
        )
        assertTrue(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "   ",
                responseBody = "STORAGE NOT FOUND",
                confirmedMountCount = null
            )
        )
    }

    @Test
    fun `root 500 uses confirmed mount count authoritatively when available`() {
        assertTrue(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "/",
                responseBody = "internal server error",
                confirmedMountCount = 0
            )
        )
        assertFalse(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "/",
                responseBody = "storage not found",
                confirmedMountCount = 1
            )
        )
    }

    @Test
    fun `non-root 500 and auth or gateway errors must stay real errors`() {
        assertFalse(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "/baidu/english",
                responseBody = "storage not found",
                confirmedMountCount = 0
            )
        )
        listOf(401, 403, 404, 429, 502, 503).forEach { code ->
            assertFalse(
                "HTTP $code 不得吞为正常空态",
                OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                    httpCode = code,
                    remotePath = "/",
                    responseBody = "storage not found",
                    confirmedMountCount = 0
                )
            )
        }
        assertFalse(
            OpenListEmptyStoragePolicy.isUnmountedRootEmpty(
                httpCode = 500,
                remotePath = "/",
                responseBody = "connection reset by peer",
                confirmedMountCount = null
            )
        )
    }
}
