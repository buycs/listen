package com.xunting.data.db

import com.xunting.data.model.ChildRolePolicy
import kotlinx.serialization.Serializable

/**
 * 备份与恢复的数据模块枚举（导出端与恢复端统一共用）。
 */
enum class BackupModule(
    val wireName: String,
    val label: String,
    val isSensitive: Boolean = false
) {
    PLANS("PLANS", "计划库与进度", isSensitive = false),
    SCHEDULES("SCHEDULES", "排课日程", isSensitive = false),
    PLAY_LOGS("PLAY_LOGS", "熏听账本", isSensitive = false),
    PREFERENCES("PREFERENCES", "播控与角色偏好", isSensitive = false),
    CREDENTIALS("CREDENTIALS", "网盘与远控密码", isSensitive = true);

    companion object {
        val NON_SENSITIVE_MODULES: List<BackupModule> = listOf(
            PLANS,
            SCHEDULES,
            PLAY_LOGS,
            PREFERENCES
        )

        val DEFAULT_LOCAL_MODULES: Set<BackupModule> = setOf(
            PLANS,
            SCHEDULES,
            PLAY_LOGS,
            PREFERENCES
        )

        val DEFAULT_SHARE_MODULES: Set<BackupModule> = setOf(
            PLANS,
            SCHEDULES
        )

        fun fromWireName(raw: String?): BackupModule? {
            val normalized = raw?.trim()?.uppercase().orEmpty()
            return entries.firstOrNull { it.wireName == normalized }
        }
    }
}

/** 恢复模式：追加合并（非破坏性 ID 重映射） / 全量覆盖（所选模块清空重建） */
enum class BackupRestoreMode {
    APPEND_MERGE,
    OVERWRITE
}

/** 恢复包来源通道 */
enum class BackupSourceType {
    LOCAL_FILE,
    REMOTE_URL
}

/**
 * 敏感凭据与居家网络快照（v4 新增）：
 * - 仅在「本地备份」且用户显式开启「包含敏感凭据」开关并二次确认后写入；
 * - 「分享配置」与「自动备份（LOCAL_AUTO）」严禁写入此对象；
 * - 结构上绝不包含本机唯一 `deviceId`。
 */
@Serializable
data class BackupCredentialsSnapshot(
    val cloudSourceCredentials: List<CloudSourceEntity> = emptyList(),
    val openListAdminPassword: String = "",
    val remoteEnabled: Boolean? = null,
    val mqttMode: String = "",
    val mqttTlsUrl: String = "",
    val mqttWssUrl: String = "",
    val mqttUsername: String = "",
    val mqttPassword: String = "",
    val remoteAesKey: String = "",
    val pin: String = "",
    val publicWebBaseUrl: String = "",
    val localWebEnabled: Boolean? = null,
    val homeWifiSsid: String = "",
    val homeWifiBssid: String = "",
    val homeGatewayIp: String = "",
    val homeSubnetPrefix: String = ""
) {
    /** 判断快照中是否包含任意有效敏感凭据或居家网络指纹 */
    fun hasAnyCredential(): Boolean {
        if (cloudSourceCredentials.any {
                !it.username.isNullOrBlank() || !it.password.isNullOrBlank()
            }
        ) return true
        if (openListAdminPassword.isNotBlank()) return true
        if (mqttTlsUrl.isNotBlank() || mqttWssUrl.isNotBlank()) return true
        if (mqttUsername.isNotBlank() || mqttPassword.isNotBlank()) return true
        if (remoteAesKey.isNotBlank()) return true
        if (pin.isNotBlank()) return true
        if (publicWebBaseUrl.isNotBlank()) return true
        if (homeWifiSsid.isNotBlank() ||
            homeWifiBssid.isNotBlank() ||
            homeGatewayIp.isNotBlank() ||
            homeSubnetPrefix.isNotBlank()
        ) return true
        return false
    }
}

/**
 * 模块化导出选项：
 * - 通过工厂方法强制约束 Profile 与敏感模块的一致性，防止调用方误组合。
 */
data class BackupExportOptions(
    val profile: BackupExportProfile,
    val modules: Set<BackupModule>
) {
    companion object {
        /** 本地备份：默认关闭敏感凭据；开启后才附带 CREDENTIALS */
        fun forLocal(
            modules: Set<BackupModule>,
            includeCredentials: Boolean = false
        ): BackupExportOptions {
            val cleaned = modules.filterNot { it.isSensitive }.toMutableSet()
            return if (includeCredentials) {
                cleaned.add(BackupModule.CREDENTIALS)
                BackupExportOptions(
                    profile = BackupExportProfile.LOCAL_WITH_CREDENTIALS,
                    modules = cleaned
                )
            } else {
                BackupExportOptions(
                    profile = BackupExportProfile.LOCAL_SANITIZED,
                    modules = cleaned
                )
            }
        }

        /** 分享配置：强制脱敏，任何情况下都剥离敏感凭据模块 */
        fun forShare(modules: Set<BackupModule>): BackupExportOptions {
            val cleaned = modules.filterNot { it.isSensitive }.toSet()
            return BackupExportOptions(
                profile = BackupExportProfile.SHARE,
                modules = cleaned
            )
        }
    }
}

/** 本机当前各模块数据计数（用于本地备份/分享弹层实时展示） */
data class LocalBackupModuleCounts(
    val planCount: Int,
    val slotCount: Int,
    val stepCount: Int,
    val playLogCount: Int,
    val roleCount: Int,
    val hasCredentials: Boolean
)

/**
 * 模块化恢复预览摘要（本地恢复与网络恢复完全共用）。
 */
data class ModularBackupPreview(
    val schemaVersion: Int,
    val exportedAtMs: Long,
    val sourceType: BackupSourceType,
    val sourceLabel: String,
    val availableModules: Set<BackupModule>,
    val planCount: Int,
    val slotCount: Int,
    val stepCount: Int,
    val folderCount: Int,
    val trackCount: Int,
    val playLogCount: Int,
    val roleCount: Int,
    val hasCredentials: Boolean,
    val canAppendSchedules: Boolean
) {
    companion object {
        fun from(
            payload: XuntingBackupPayload,
            sourceType: BackupSourceType,
            sourceLabel: String
        ): ModularBackupPreview {
            val available = BackupModuleDetector.detectAvailableModules(payload)
            val hasCreds = BackupModule.CREDENTIALS in available
            val canAppendSchedules = BackupModule.PLANS in available && payload.plans.isNotEmpty()
            return ModularBackupPreview(
                schemaVersion = payload.schemaVersion,
                exportedAtMs = payload.exportedAt,
                sourceType = sourceType,
                sourceLabel = sourceLabel,
                availableModules = available,
                planCount = payload.plans.size,
                slotCount = payload.slots.size,
                stepCount = payload.steps.size,
                folderCount = payload.folders.size,
                trackCount = payload.tracks.size,
                playLogCount = payload.playLogs.size,
                roleCount = ChildRolePolicy.parseRolesJson(payload.preferences?.childRolesJson).size,
                hasCredentials = hasCreds,
                canAppendSchedules = canAppendSchedules
            )
        }
    }
}

/** 恢复执行选项 */
data class BackupRestoreOptions(
    val mode: BackupRestoreMode,
    val selectedModules: Set<BackupModule>,
    val sourceType: BackupSourceType = BackupSourceType.LOCAL_FILE
)

/** 恢复执行结果摘要（供 Toast 与单测验收） */
data class BackupRestoreResult(
    val mode: BackupRestoreMode,
    val restoredModules: Set<BackupModule>,
    val planCount: Int,
    val slotCount: Int,
    val stepCount: Int,
    val playLogCount: Int,
    val renamedPlanCount: Int = 0,
    val conflictedSlotCount: Int = 0,
    val skippedDuplicateLogCount: Int = 0
)

/**
 * 模块可用性探测器：兼容 v4 显式 modules 声明与历史 v2/v3 隐式结构自动推导。
 */
object BackupModuleDetector {
    /**
     * 提取备份载荷中的敏感凭据快照：
     * - v4：优先读取 payload.credentials；
     * - v2/v3 旧未脱敏包：兼容提取 cloudSources 账密与 preferences 中的 4 个居家网络字段。
     */
    fun extractCredentials(payload: XuntingBackupPayload): BackupCredentialsSnapshot? {
        val explicit = payload.credentials
        if (explicit != null) {
            return explicit.takeIf { it.hasAnyCredential() }
        }
        val legacyCloudCreds = payload.cloudSources.filter {
            !it.username.isNullOrBlank() || !it.password.isNullOrBlank()
        }
        val prefs = payload.preferences
        val legacyHasHome = prefs != null && (
            prefs.homeWifiSsid.isNotBlank() ||
                prefs.homeWifiBssid.isNotBlank() ||
                prefs.homeGatewayIp.isNotBlank() ||
                prefs.homeSubnetPrefix.isNotBlank()
            )
        if (legacyCloudCreds.isEmpty() && !legacyHasHome) return null
        return BackupCredentialsSnapshot(
            cloudSourceCredentials = legacyCloudCreds,
            homeWifiSsid = prefs?.homeWifiSsid.orEmpty(),
            homeWifiBssid = prefs?.homeWifiBssid.orEmpty(),
            homeGatewayIp = prefs?.homeGatewayIp.orEmpty(),
            homeSubnetPrefix = prefs?.homeSubnetPrefix.orEmpty()
        ).takeIf { it.hasAnyCredential() }
    }

    /** 检查载荷是否实际包含对应模块的数据 */
    private fun hasActualData(payload: XuntingBackupPayload, module: BackupModule): Boolean = when (module) {
        BackupModule.PLANS ->
            payload.plans.isNotEmpty() ||
                payload.strategyStates.isNotEmpty() ||
                payload.continueDailySnapshots.isNotEmpty() ||
                payload.folders.any {
                    it.lastTrackIndex > 0 || it.lastPositionMs > 0L || it.defaultSpeed != null || it.totalPlayCount > 0
                } ||
                payload.tracks.any { it.playCount > 0 }
        BackupModule.SCHEDULES ->
            payload.slots.isNotEmpty() || payload.steps.isNotEmpty()
        BackupModule.PLAY_LOGS ->
            payload.playLogs.isNotEmpty()
        BackupModule.PREFERENCES ->
            payload.preferences != null
        BackupModule.CREDENTIALS ->
            extractCredentials(payload)?.hasAnyCredential() == true
    }

    fun detectAvailableModules(payload: XuntingBackupPayload): Set<BackupModule> {
        val result = linkedSetOf<BackupModule>()
        val declaredRaw = payload.modules
        if (declaredRaw != null) {
            val declared = declaredRaw.mapNotNull { BackupModule.fromWireName(it) }.toSet()
            declared.forEach { module ->
                if (hasActualData(payload, module)) {
                    result.add(module)
                }
            }
            // 兜底：若实际带有凭据但声明缺失，仍纳入可识别范围（避免误判）
            if (extractCredentials(payload)?.hasAnyCredential() == true) {
                result.add(BackupModule.CREDENTIALS)
            }
            return result
        }
        // v2/v3 历史备份（无 modules 字段）：按实际非空内容自动推导
        BackupModule.entries.forEach { module ->
            if (hasActualData(payload, module)) {
                result.add(module)
            }
        }
        return result
    }
}

/**
 * 恢复模块选择与防孤儿排课联动规则（UI 与导入执行层完全共用）。
 */
object BackupSelectionPolicy {
    /** 根据备份包内容与恢复模式计算默认勾选模块 */
    fun defaultSelection(
        preview: ModularBackupPreview,
        mode: BackupRestoreMode
    ): Set<BackupModule> = when (mode) {
        BackupRestoreMode.APPEND_MERGE -> buildSet {
            // 追加合并默认勾选包内存在的 PLANS、SCHEDULES、PLAY_LOGS；默认不勾 PREFERENCES 与 CREDENTIALS
            if (BackupModule.PLANS in preview.availableModules) add(BackupModule.PLANS)
            if (BackupModule.SCHEDULES in preview.availableModules && preview.canAppendSchedules) {
                add(BackupModule.SCHEDULES)
            }
            if (BackupModule.PLAY_LOGS in preview.availableModules) add(BackupModule.PLAY_LOGS)
        }
        BackupRestoreMode.OVERWRITE -> buildSet {
            // 全量覆盖默认勾选所有非敏感可用模块；凭据模块默认不勾以保护本机凭据
            BackupModule.NON_SENSITIVE_MODULES.forEach { module ->
                if (module in preview.availableModules) add(module)
            }
        }
    }

    /** 处理用户在预览弹层中切换单个模块的勾选状态（含防孤儿排课双向联动） */
    fun toggleModule(
        current: Set<BackupModule>,
        target: BackupModule,
        checked: Boolean,
        preview: ModularBackupPreview,
        mode: BackupRestoreMode
    ): Set<BackupModule> {
        if (target !in preview.availableModules) return current
        val next = current.toMutableSet()
        if (mode == BackupRestoreMode.APPEND_MERGE) {
            if (target == BackupModule.SCHEDULES && checked) {
                if (!preview.canAppendSchedules) return current
                next.add(BackupModule.SCHEDULES)
                next.add(BackupModule.PLANS)
                return next
            }
            if (target == BackupModule.PLANS && !checked) {
                next.remove(BackupModule.PLANS)
                next.remove(BackupModule.SCHEDULES)
                return next
            }
        }
        if (checked) next.add(target) else next.remove(target)
        return next
    }

    /** 底层执行前硬性校验，杜绝任何绕过 UI 的孤儿排课追加 */
    fun validateRestoreSelection(
        preview: ModularBackupPreview,
        mode: BackupRestoreMode,
        selected: Set<BackupModule>
    ) {
        if (selected.isEmpty()) {
            throw IllegalArgumentException("请至少选择一项要恢复的内容")
        }
        val unavailable = selected.filterNot { it in preview.availableModules }
        if (unavailable.isNotEmpty()) {
            throw IllegalArgumentException(
                "备份中不包含所选内容：${unavailable.joinToString("、") { it.label }}"
            )
        }
        if (mode == BackupRestoreMode.APPEND_MERGE && BackupModule.SCHEDULES in selected) {
            if (!preview.canAppendSchedules || BackupModule.PLANS !in selected) {
                throw IllegalArgumentException("追加排课需要同时包含并勾选计划库")
            }
        }
    }
}
