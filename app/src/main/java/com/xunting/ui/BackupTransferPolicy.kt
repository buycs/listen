package com.xunting.ui

import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

/**
 * 备份导出/分享的纯逻辑策略（JVM 单测覆盖）：
 * - SAF 另存固定 application/json；
 * - 外部分享固定 ACTION_SEND + application/json + ClipData + 只读授权，不附加 NEW_TASK。
 */
data class BackupShareSpec(
    val action: String,
    val mimeType: String,
    val subject: String,
    val streamUri: String,
    val clipLabel: String,
    val clipMimeType: String,
    val chooserTitle: String,
    val flags: Int
) {
    val grantsReadUriPermission: Boolean
        get() = (flags and BackupTransferPolicy.FLAG_GRANT_READ_URI_PERMISSION) != 0
    val addsNewTaskFlag: Boolean
        get() = (flags and BackupTransferPolicy.FLAG_ACTIVITY_NEW_TASK) != 0
}

object BackupTransferPolicy {
    const val MIME_JSON = "application/json"
    const val CREATE_DOCUMENT_MIME_TYPE = MIME_JSON
    const val ACTION_SEND = "android.intent.action.SEND"
    const val FLAG_GRANT_READ_URI_PERMISSION = 0x00000001
    const val FLAG_ACTIVITY_NEW_TASK = 0x10000000
    const val CHOOSER_TITLE = "分享备份文件"
    const val FALLBACK_FILE_NAME = "xunting-backup.json"
    const val SAVE_LOCAL_LABEL = "另存到本地（推荐）"
    const val SHARE_LABEL = "分享给微信/其他应用"
    const val SHARE_DESC = "发送到微信、传输助手等；保存到本机请使用「另存到本地（推荐）」"

    private val SYSTEM_FILE_MANAGER_PACKAGES = setOf(
        "com.android.documentsui",
        "com.google.android.documentsui",
        "com.android.filemanager",
        "com.android.fileexplorer",
        "com.coloros.filemanager",
        "com.oplus.filemanager",
        "com.oppo.filemanager",
        "com.oneplus.filemanager",
        "com.realme.filemanager",
        "com.miui.filemanager",
        "com.mi.android.globalfileexplorer",
        "com.sec.android.app.myfiles",
        "com.huawei.filemanager",
        "com.hihonor.filemanager",
        "com.lenovo.filemanager"
    )

    /**
     * 仅排除系统“文件管理”类 ACTION_SEND 接收器（其保存窗在部分 ROM 上会沉底），
     * 微信、QQ、蓝牙、传输助手等正常分享目标不受影响。
     */
    fun isSystemFileManagerPackage(packageName: String?): Boolean {
        val pkg = packageName.orEmpty().trim().lowercase()
        if (pkg.isEmpty()) return false
        if (pkg == "com.tencent.mm" || pkg.contains("bluetooth") || pkg.contains("nearby")) return false
        if (pkg in SYSTEM_FILE_MANAGER_PACKAGES) return true
        return pkg.endsWith(".filemanager") || pkg.endsWith(".fileexplorer") || pkg.endsWith(".documentsui")
    }

    fun defaultBackupFileName(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
            this.timeZone = timeZone
        }
        return "xunting-backup-${formatter.format(Date(nowMs))}.json"
    }

    fun defaultShareFileName(
        nowMs: Long = System.currentTimeMillis(),
        timeZone: TimeZone = TimeZone.getDefault()
    ): String {
        val formatter = SimpleDateFormat("yyyyMMdd-HHmmss", Locale.US).apply {
            this.timeZone = timeZone
        }
        return "xunting-share-${formatter.format(Date(nowMs))}.json"
    }

    fun buildShareSpec(uriString: String, fileName: String): BackupShareSpec {
        val cleanName = fileName.trim().ifBlank { FALLBACK_FILE_NAME }
        return BackupShareSpec(
            action = ACTION_SEND,
            mimeType = MIME_JSON,
            subject = cleanName,
            streamUri = uriString.trim(),
            clipLabel = cleanName,
            clipMimeType = MIME_JSON,
            chooserTitle = CHOOSER_TITLE,
            flags = FLAG_GRANT_READ_URI_PERMISSION
        )
    }
}
