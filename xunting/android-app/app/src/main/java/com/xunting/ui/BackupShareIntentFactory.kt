package com.xunting.ui

import android.app.Activity
import android.content.ClipData
import android.content.ComponentName
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri

/** 严格解析当前前台 Activity，禁止把分享/文件选择 Intent 绑定到 applicationContext */
fun Context.findForegroundActivity(): Activity? {
    var current: Context? = this
    val visited = HashSet<Context>()
    while (current != null && visited.add(current)) {
        if (current is Activity) return current
        val wrapper = current as? ContextWrapper ?: return null
        current = wrapper.baseContext
    }
    return null
}

object BackupShareIntentFactory {
    fun isUsableForegroundActivity(activity: Activity?): Boolean =
        activity != null && !activity.isFinishing && !activity.isDestroyed

    /**
     * 构造备份文件分享 Chooser：
     * - 由前台 Activity 启动，绝不附加 FLAG_ACTIVITY_NEW_TASK；
     * - 明确 MIME application/json、ClipData 与 FLAG_GRANT_READ_URI_PERMISSION，保证接收应用可读取 FileProvider URI。
     */
    fun createChooser(activity: Activity, uri: Uri, fileName: String): Intent {
        val spec = BackupTransferPolicy.buildShareSpec(uri.toString(), fileName)
        val sendIntent = Intent(Intent.ACTION_SEND).apply {
            type = spec.mimeType
            putExtra(Intent.EXTRA_STREAM, uri)
            putExtra(Intent.EXTRA_SUBJECT, spec.subject)
            clipData = ClipData.newUri(activity.contentResolver, spec.clipLabel, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }
        val excludedFileManagers = resolveSystemFileManagerComponents(activity, spec.mimeType)
        return Intent.createChooser(sendIntent, spec.chooserTitle).apply {
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            if (excludedFileManagers.isNotEmpty()) {
                // EXTRA_EXCLUDE_COMPONENTS 必须挂在 chooser 外层 Intent 上，系统 ChooserActivity 才会过滤目标；
                // 仅剔除系统文件管理，微信/蓝牙/其他应用不受影响（本地保存统一走 SAF「另存到本地（推荐）」）。
                putExtra(Intent.EXTRA_EXCLUDE_COMPONENTS, excludedFileManagers.toTypedArray())
            }
        }
    }

    private fun resolveSystemFileManagerComponents(
        activity: Activity,
        mimeType: String
    ): List<ComponentName> {
        return runCatching {
            val probe = Intent(Intent.ACTION_SEND).apply { type = mimeType }
            activity.packageManager
                .queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
                .map { it.activityInfo }
                .filter { BackupTransferPolicy.isSystemFileManagerPackage(it.packageName) }
                .map { ComponentName(it.packageName, it.name) }
                .distinct()
        }.getOrDefault(emptyList())
    }
}
