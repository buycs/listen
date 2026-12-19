package com.xunting.ui

import android.Manifest
import android.app.AlarmManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.PowerManager
import android.provider.Settings
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import com.xunting.permissions.PermissionSnapshot

data class KeepAliveStatus(
    val hasAllFilesAccess: Boolean,
    val canScheduleExactAlarms: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val notificationsEnabled: Boolean,
    val hasReadMediaAudio: Boolean = false,
    val hasLegacyStoragePermission: Boolean = false,
    val sdkInt: Int = Build.VERSION.SDK_INT
)

/** 转为纯 JVM 权限体检快照，供 PermissionChecklistPolicy 按 API 分策略计算 */
fun KeepAliveStatus.toPermissionSnapshot(): PermissionSnapshot = PermissionSnapshot(
    sdkInt = sdkInt,
    hasAllFilesAccess = hasAllFilesAccess,
    hasReadMediaAudio = hasReadMediaAudio,
    hasLegacyStoragePermission = hasLegacyStoragePermission,
    notificationsEnabled = notificationsEnabled,
    ignoringBatteryOptimizations = ignoringBatteryOptimizations,
    canScheduleExactAlarms = canScheduleExactAlarms
)

/**
 * 后台运行自检与一键跳转工具（权限引导里保留 Realme UI / ColorOS 的具体路径）
 */
object KeepAliveHelper {

    fun hasAllFilesAccess(@Suppress("UNUSED_PARAMETER") context: Context): Boolean {
        return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            Environment.isExternalStorageManager()
        } else {
            true
        }
    }

    /** Android 13+ 媒体音频读取权限（READ_MEDIA_AUDIO） */
    fun hasReadMediaAudioPermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return false
        return ContextCompat.checkSelfPermission(context, Manifest.permission.READ_MEDIA_AUDIO) ==
            PackageManager.PERMISSION_GRANTED
    }

    /** Android 12 及以下的传统存储权限（READ_EXTERNAL_STORAGE，Android 10 及以下还需 WRITE） */
    fun hasLegacyStoragePermission(context: Context): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) return false
        val readGranted = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_EXTERNAL_STORAGE) ==
            PackageManager.PERMISSION_GRANTED
        if (!readGranted) return false
        if (Build.VERSION.SDK_INT <= Build.VERSION_CODES.Q) {
            return ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_EXTERNAL_STORAGE) ==
                PackageManager.PERMISSION_GRANTED
        }
        return true
    }

    fun inspectStatus(context: Context): KeepAliveStatus {
        val hasStorage = hasAllFilesAccess(context)
        val alarmManager = context.getSystemService(Context.ALARM_SERVICE) as AlarmManager
        val canExact = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            alarmManager.canScheduleExactAlarms()
        } else {
            true
        }
        val pm = context.getSystemService(Context.POWER_SERVICE) as PowerManager
        val ignoringBattery = pm.isIgnoringBatteryOptimizations(context.packageName)
        val notificationsOn = NotificationManagerCompat.from(context).areNotificationsEnabled()

        return KeepAliveStatus(
            hasAllFilesAccess = hasStorage,
            canScheduleExactAlarms = canExact,
            ignoringBatteryOptimizations = ignoringBattery,
            notificationsEnabled = notificationsOn,
            hasReadMediaAudio = hasReadMediaAudioPermission(context),
            hasLegacyStoragePermission = hasLegacyStoragePermission(context),
            sdkInt = Build.VERSION.SDK_INT
        )
    }

    fun openNotificationSettings(context: Context) {
        val intent = Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).apply {
            putExtra(Settings.EXTRA_APP_PACKAGE, context.packageName)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!tryStartActivity(context, intent)) {
            openAppDetails(context)
        }
    }

    fun openAllFilesPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            val intent = Intent(Settings.ACTION_MANAGE_APP_ALL_FILES_ACCESS_PERMISSION).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!tryStartActivity(context, intent)) {
                tryStartActivity(
                    context,
                    Intent(Settings.ACTION_MANAGE_ALL_FILES_ACCESS_PERMISSION).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                )
            }
        } else {
            openAppDetails(context)
        }
    }

    fun openExactAlarmPermission(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            val intent = Intent(Settings.ACTION_REQUEST_SCHEDULE_EXACT_ALARM).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (!tryStartActivity(context, intent)) {
                openAppDetails(context)
            }
        } else {
            openAppDetails(context)
        }
    }

    fun requestIgnoreBatteryOptimizations(context: Context) {
        val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        if (!tryStartActivity(context, intent)) {
            tryStartActivity(
                context,
                Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            )
        }
    }

    /**
     * 尝试直达 Realme UI / ColorOS 电池完全后台行为与自启动页面，失败则平滑回落到应用详情页
     */
    fun openRealmeAutoStartAndBattery(context: Context) {
        val candidates = listOf(
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.startup.StartupAppListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.startupapp.StartupAppListActivity"),
            ComponentName("com.coloros.oppoguardelf", "com.coloros.powermanager.fuelgaue.PowerUsageModelActivity")
        )
        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, intent)) return
        }
        openAppDetails(context)
    }

    /**
     * 检查是否已授予「显示在其他应用上层 / 悬浮窗」权限（Android 10+ 豁免后台拉起锁屏播控页的关键权限）。
     */
    fun canDrawOverlays(context: Context): Boolean = Settings.canDrawOverlays(context)

    /**
     * 优先直达本应用的系统「显示在其他应用上层」开关页（一步到位豁免后台弹出限制），
     * 若未生效再按序探测 ColorOS / Realme UI（Oplus）后台弹窗与权限页，最后回落应用详情页。
     */
    fun openLockScreenAndBackgroundPopupPermissions(context: Context): Boolean {
        val pkg = context.packageName
        if (!Settings.canDrawOverlays(context)) {
            val overlayIntent = Intent(
                Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                Uri.parse("package:$pkg")
            ).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            if (tryStartActivity(context, overlayIntent)) return true
        }
        return openColorOsLockScreenAndPopupSettings(context)
    }

    /**
     * 尝试直达 ColorOS / Realme UI（Oplus）「后台弹出界面 / 锁屏显示 / 悬浮窗」权限页，
     * 匹配失败时平滑回落到系统应用详情页（ACTION_APPLICATION_DETAILS_SETTINGS）。
     */
    fun openColorOsLockScreenAndPopupSettings(context: Context): Boolean {
        val pkg = context.packageName
        val candidates = listOf(
            // ColorOS / Realme UI（Android 11+ Oplus 与旧版 ColorOS）悬浮窗 / 后台弹出权限列表
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.floatwindow.FloatWindowListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.floatwindow.FloatWindowListActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.sysfloatwindow.FloatWindowListActivity"),
            // 应用权限总入口（含锁屏显示与后台弹窗开关）
            ComponentName("com.oplus.safecenter", "com.oplus.safecenter.permission.PermissionTopActivity"),
            ComponentName("com.coloros.safecenter", "com.coloros.safecenter.permission.PermissionTopActivity"),
            ComponentName("com.oplus.securitypermission", "com.oplus.securitypermission.permission.PermissionGroupsActivity"),
            ComponentName("com.coloros.securitypermission", "com.coloros.securitypermission.permission.PermissionGroupsActivity")
        )
        for (cn in candidates) {
            val intent = Intent().apply {
                component = cn
                putExtra("packageName", pkg)
                putExtra("pkg_name", pkg)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            if (tryStartActivity(context, intent)) return true
        }
        return tryStartActivity(
            context,
            Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
                data = Uri.fromParts("package", pkg, null)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
        )
    }

    fun openDoNotDisturbSettings(context: Context) {
        val intent = Intent("android.settings.ZEN_MODE_SETTINGS").addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (!tryStartActivity(context, intent)) {
            tryStartActivity(context, Intent(Settings.ACTION_SOUND_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }

    fun openAppDetails(context: Context) {
        val intent = Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS).apply {
            data = Uri.parse("package:${context.packageName}")
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        tryStartActivity(context, intent)
    }

    private fun tryStartActivity(context: Context, intent: Intent): Boolean {
        return runCatching {
            context.startActivity(intent)
            true
        }.getOrDefault(false)
    }
}
