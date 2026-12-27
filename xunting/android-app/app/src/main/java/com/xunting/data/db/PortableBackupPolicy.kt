package com.xunting.data.db

import com.xunting.data.model.ChildRolePolicy
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive

/**
 * 备份导出配置：
 * - [PORTABLE]：手动另存 / 分享导出；
 * - [LOCAL_AUTO]：本机外置共享目录 `/sdcard/Xunting/_backup/auto_backup_latest.json` 自动备份。
 * 两者保持单一口径：均清空网盘源账密与居家网络指纹，确保外置共享目录零隐私、零明文凭据。
 */
enum class BackupExportProfile {
    PORTABLE,
    LOCAL_AUTO
}

/**
 * 备份导出脱敏策略：载荷结构与旧导入逻辑完全一致（v2/v3 零改动兼容），仅剔除凭据与本机网络标识。
 * - 网盘源只保留 id / type / name / baseUrl / enabled，用户名与密码一律置空；
 * - 居家网络指纹（Wi-Fi 名、BSSID、网关 IP、子网前缀）一律清空，恢复时保留本机现值；
 * - PIN、MQTT 账密、OpenList 管理员口令、AES 密钥、设备 ID 从不进入备份载荷，结构上即不存在。
 */
object PortableBackupSanitizer {
    /** 过短的值不参与文本兜底自检：4 位 PIN、短用户名等极易与数字类字段撞车造成误报 */
    private const val MIN_CHECKED_LENGTH = 8

    fun sanitize(
        payload: XuntingBackupPayload,
        profile: BackupExportProfile = BackupExportProfile.PORTABLE
    ): XuntingBackupPayload = when (profile) {
        BackupExportProfile.PORTABLE,
        BackupExportProfile.LOCAL_AUTO -> payload.copy(
            cloudSources = payload.cloudSources.map { it.copy(username = null, password = null) },
            preferences = payload.preferences?.copy(
                homeWifiSsid = "",
                homeWifiBssid = "",
                homeGatewayIp = "",
                homeSubnetPrefix = ""
            )
        )
    }

    /** 导出文本的兜底自检：返回仍出现在文本中的敏感值名称（空列表表示未发现泄露）。 */
    fun findCredentialLeaks(jsonText: String, sensitiveValues: Map<String, String>): List<String> {
        return sensitiveValues
            .mapValues { (_, value) -> value.trim() }
            .filter { (_, value) -> value.length >= MIN_CHECKED_LENGTH }
            .filter { (_, value) -> jsonText.contains(value) || jsonText.contains(jsonEscaped(value)) }
            .keys
            .sorted()
    }

    /** 与 kotlinx 序列化一致的转义形态（引号、反斜杠、控制字符），避免特殊字符口令漏检 */
    private fun jsonEscaped(value: String): String {
        val quoted = JsonPrimitive(value).toString()
        return if (quoted.length >= 2) quoted.substring(1, quoted.length - 1) else quoted
    }
}

/** 导入恢复确认弹窗使用的备份摘要（纯展示） */
data class BackupRestorePreview(
    val exportedAtMs: Long,
    val planCount: Int,
    val slotCount: Int,
    val stepCount: Int,
    val folderCount: Int,
    val trackCount: Int,
    val playLogCount: Int,
    val roleCount: Int
) {
    companion object {
        fun from(payload: XuntingBackupPayload): BackupRestorePreview = BackupRestorePreview(
            exportedAtMs = payload.exportedAt,
            planCount = payload.plans.size,
            slotCount = payload.slots.size,
            stepCount = payload.steps.size,
            folderCount = payload.folders.size,
            trackCount = payload.tracks.size,
            playLogCount = payload.playLogs.size,
            roleCount = ChildRolePolicy.parseRolesJson(payload.preferences?.childRolesJson).size
        )
    }
}

/**
 * 手动导入恢复的前置校验：任何一项不通过都必须在触碰数据库之前终止。
 * 自动备份走原有的宽松解析；这里只对「用户手选的文件」追加更严格的本应用签名与空备份拦截。
 */
internal object BackupRestoreValidator {
    /** 本应用导出的备份（含旧 v2 / v3）必然带有的排课核心分区 */
    private val REQUIRED_SECTIONS = listOf("weekdayConfigs", "slots", "plans")

    fun validate(payload: XuntingBackupPayload, root: JsonObject) {
        val missing = REQUIRED_SECTIONS.filter { root[it] !is JsonArray }
        if (missing.isNotEmpty()) {
            throw IllegalArgumentException("不是本应用的备份文件（缺少 ${missing.joinToString("、")} 数据）")
        }
        // 空备份恢复等于白白清空当前数据，直接拦截
        if (!AutoBackupGuard.hasMeaningfulUserData(payload)) {
            throw IllegalArgumentException("备份中没有可恢复的课表、进度或账本，已中止恢复")
        }
    }
}

/**
 * 手动导入恢复编排：校验 → 事务覆盖 → 成功后才触发重编译与广播。
 * 校验失败或覆盖失败时不会触发任何后续动作。
 */
class ManualBackupRestore(
    private val validate: (String) -> XuntingBackupPayload,
    private val apply: suspend (XuntingBackupPayload) -> Unit,
    private val onRestored: suspend () -> Unit
) {
    /** 仅校验并生成确认摘要，不触碰数据库 */
    fun preview(rawJson: String): BackupRestorePreview = BackupRestorePreview.from(validate(rawJson))

    /** 用户确认后调用：对同一段文本重新校验，再执行覆盖与后续同步 */
    suspend fun restore(rawJson: String): BackupRestorePreview {
        val payload = validate(rawJson)
        apply(payload)
        onRestored()
        return BackupRestorePreview.from(payload)
    }
}
