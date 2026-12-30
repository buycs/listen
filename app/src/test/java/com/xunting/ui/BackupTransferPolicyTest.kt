package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.Instant
import java.util.TimeZone

class BackupTransferPolicyTest {

    @Test
    fun safeLocalSaveUsesJsonMimeAndTimestampedDefaultFileName() {
        assertEquals("application/json", BackupTransferPolicy.CREATE_DOCUMENT_MIME_TYPE)
        val fixedMs = Instant.parse("2026-12-20T09:15:30Z").toEpochMilli()
        val name = BackupTransferPolicy.defaultBackupFileName(
            nowMs = fixedMs,
            timeZone = TimeZone.getTimeZone("UTC")
        )
        assertEquals("xunting-backup-20261220-091530.json", name)
        assertTrue(name.endsWith(".json"))
    }

    @Test
    fun shareSpecUsesJsonClipDataReadGrantAndNeverAddsNewTask() {
        val uri = "content://com.xunting.fileprovider/backups/xunting-backup-20261220-091530.json"
        val spec = BackupTransferPolicy.buildShareSpec(uri, "xunting-backup-20261220-091530.json")
        assertEquals("android.intent.action.SEND", spec.action)
        assertEquals("application/json", spec.mimeType)
        assertEquals("application/json", spec.clipMimeType)
        assertEquals(uri, spec.streamUri)
        assertEquals("xunting-backup-20261220-091530.json", spec.clipLabel)
        assertTrue(spec.grantsReadUriPermission)
        assertFalse(spec.addsNewTaskFlag)
        assertEquals("另存到本地（推荐）", BackupTransferPolicy.SAVE_LOCAL_LABEL)
        assertEquals("分享给微信/其他应用", BackupTransferPolicy.SHARE_LABEL)
    }

    @Test
    fun excludesOnlySystemFileManagersFromShareChooser() {
        assertTrue(BackupTransferPolicy.isSystemFileManagerPackage("com.coloros.filemanager"))
        assertTrue(BackupTransferPolicy.isSystemFileManagerPackage("com.android.documentsui"))
        assertTrue(BackupTransferPolicy.isSystemFileManagerPackage("com.oplus.filemanager"))
        assertFalse("不得误伤微信", BackupTransferPolicy.isSystemFileManagerPackage("com.tencent.mm"))
        assertFalse("不得误伤蓝牙分享", BackupTransferPolicy.isSystemFileManagerPackage("com.android.bluetooth"))
        assertFalse(BackupTransferPolicy.isSystemFileManagerPackage("com.android.nearby"))
        assertFalse(BackupTransferPolicy.isSystemFileManagerPackage("com.tencent.mobileqq"))
    }
}
