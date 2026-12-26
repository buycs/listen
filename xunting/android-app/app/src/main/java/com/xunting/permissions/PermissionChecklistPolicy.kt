package com.xunting.permissions

/**
 * 权限与保活体检条目（纯 JVM，无 Android 依赖，便于单测覆盖分 API 策略）。
 */
enum class PermissionItemId {
    STORAGE,
    NOTIFICATIONS,
    BATTERY_OPTIMIZATION,
    EXACT_ALARM
}

/**
 * 权限体检输入快照：由 KeepAliveHelper 按当前系统版本与真实授权状态采集。
 */
data class PermissionSnapshot(
    val sdkInt: Int,
    val hasAllFilesAccess: Boolean,
    val hasReadMediaAudio: Boolean,
    val hasLegacyStoragePermission: Boolean,
    val notificationsEnabled: Boolean,
    val ignoringBatteryOptimizations: Boolean,
    val canScheduleExactAlarms: Boolean
)

/**
 * 体检清单行：状态点 + 简短文案 + 右侧操作按钮。
 */
data class PermissionChecklistItem(
    val id: PermissionItemId,
    val title: String,
    val desc: String,
    val actionLabel: String,
    val passed: Boolean,
    val requiredOnFirstRun: Boolean
)

/**
 * 可选保活引导项：因各 OEM 自启动开关无法可靠回读，不计入必查达标判定，也不阻塞向导完成。
 */
data class OptionalPermissionGuideItem(
    val title: String,
    val desc: String,
    val badgeLabel: String,
    val actionLabel: String,
    val blocksCompletion: Boolean = false
)

/**
 * 权限检测分 API 策略与摘要计算（纯 JVM）。
 *
 * 本地音频存储权限判定：
 * - Android 11+（API 30+）：必须授予所有文件访问权限（MANAGE_EXTERNAL_STORAGE，对应
 *   Environment.isExternalStorageManager()）；
 * - Android 10 及以下（API < 30）：按 READ_EXTERNAL_STORAGE 判断。
 *
 * 精确闹钟权限：Android 12+（API 31+）才需要检测，低版本视为已满足。
 * 通知权限：Android 13+ 需 POST_NOTIFICATIONS，低版本由系统通知开关决定（同样按 notificationsEnabled 判断）。
 */
object PermissionChecklistPolicy {
    const val API_ANDROID_11 = 30
    const val API_ANDROID_12 = 31
    const val API_ANDROID_13 = 33

    const val SUMMARY_READY = "已就绪"

    fun evaluate(snapshot: PermissionSnapshot): List<PermissionChecklistItem> {
        val sdk = snapshot.sdkInt
        val storagePassed = if (sdk >= API_ANDROID_11) {
            snapshot.hasAllFilesAccess
        } else {
            snapshot.hasLegacyStoragePermission
        }
        val storageDesc = if (sdk >= API_ANDROID_11) {
            "读取本地音频与自动备份：所有文件访问权限（MANAGE_EXTERNAL_STORAGE）"
        } else {
            "读取本地音频与自动备份：存储权限（READ_EXTERNAL_STORAGE）"
        }
        val notificationDesc = if (sdk >= API_ANDROID_13) {
            "Android 13+ 通知权限，前台播控常驻通知与提醒不被拦截"
        } else {
            "前台播控常驻通知与提醒不被拦截"
        }
        val exactAlarmPassed = if (sdk >= API_ANDROID_12) snapshot.canScheduleExactAlarms else true
        val exactAlarmDesc = if (sdk >= API_ANDROID_12) {
            "Android 12+ 熄屏准点唤醒定时计划"
        } else {
            "熄屏准点唤醒定时计划"
        }
        return listOf(
            PermissionChecklistItem(
                id = PermissionItemId.STORAGE,
                title = "本地音频存储权限",
                desc = storageDesc,
                actionLabel = "去授权",
                passed = storagePassed,
                requiredOnFirstRun = true
            ),
            PermissionChecklistItem(
                id = PermissionItemId.NOTIFICATIONS,
                title = "通知权限",
                desc = notificationDesc,
                actionLabel = "去开启",
                passed = snapshot.notificationsEnabled,
                requiredOnFirstRun = true
            ),
            PermissionChecklistItem(
                id = PermissionItemId.BATTERY_OPTIMIZATION,
                title = "电池优化白名单",
                desc = "防夜间休眠杀后台；不同品牌还需开启自启动 / 后台锁定",
                actionLabel = "去豁免",
                passed = snapshot.ignoringBatteryOptimizations,
                requiredOnFirstRun = true
            ),
            PermissionChecklistItem(
                id = PermissionItemId.EXACT_ALARM,
                title = "精确闹钟权限",
                desc = exactAlarmDesc,
                actionLabel = "去授权",
                passed = exactAlarmPassed,
                requiredOnFirstRun = true
            )
        )
    }

    fun missingItems(items: List<PermissionChecklistItem>): List<PermissionChecklistItem> =
        items.filter { !it.passed }

    /** 首次启动向导关注的关键项缺失数量 */
    fun missingRequiredCount(items: List<PermissionChecklistItem>): Int =
        items.count { it.requiredOnFirstRun && !it.passed }

    /** 设置入口右侧摘要：已就绪 / X 项待开启 */
    fun summaryText(items: List<PermissionChecklistItem>): String {
        val missing = missingRequiredCount(items)
        return if (missing == 0) SUMMARY_READY else "$missing 项待开启"
    }

    /** 首次安装向导附加的可选「自启动与后台」引导项（与设置页文案及跳转保持一致） */
    fun optionalAutoStartGuide(): OptionalPermissionGuideItem = OptionalPermissionGuideItem(
        title = "自启动与后台",
        desc = "开机自启并在多任务锁定应用",
        badgeLabel = "可选",
        actionLabel = "去设置",
        blocksCompletion = false
    )

    /** 向导是否达标：仅由 4 项必查项决定，严禁被可选保活项阻塞 */
    fun isWizardCompletionReady(
        items: List<PermissionChecklistItem>,
        optionalGuides: List<OptionalPermissionGuideItem> = listOf(optionalAutoStartGuide())
    ): Boolean = missingRequiredCount(items) == 0 && optionalGuides.none { it.blocksCompletion }
}
