package com.xunting.diagnostics

import com.xunting.AppBrandConfig

/**
 * 诊断报告构建输入（纯数据，便于单元测试与 ViewModel 组装）。
 * 所有自由文本字段在构建时都会再次经过脱敏处理。
 */
data class DiagnosticsReportInput(
    val appVersionName: String = "",
    val appVersionCode: Int = 0,
    val deviceManufacturer: String = "",
    val deviceModel: String = "",
    val androidRelease: String = "",
    val androidSdkInt: Int = 0,
    val hasAllFilesAccess: Boolean = false,
    val canScheduleExactAlarms: Boolean = false,
    val ignoringBatteryOptimizations: Boolean = false,
    val notificationsEnabled: Boolean = false,
    val canDrawOverlays: Boolean = false,
    /** 如 在家 / 外出 / 离线，绝不含 SSID/BSSID/IP */
    val deviceEnvLabel: String = "",
    /** pool / private */
    val mqttMode: String = "",
    val mqttPhase: String = "",
    val mqttNodeLabel: String = "",
    val mqttLastError: String = "",
    val localWebRunning: Boolean = false,
    val localWebPort: Int = 0,
    val openListAlive: Boolean = false,
    val expiredCloudProviders: List<String> = emptyList(),
    val recentWakeupLines: List<String> = emptyList(),
    val generatedAtText: String = ""
)

/**
 * 纯文本脱敏诊断报告构建器：
 * - 汇总版本、权限保活、远控通道、网盘服务与最近唤醒日志；
 * - 默认仅截取最近 80 行唤醒日志，且每行再次经 [DiagnosticsSanitizer.sanitizeLogLine] 脱敏。
 */
object DiagnosticsReportBuilder {
    private const val DEFAULT_MAX_LOG_LINES = 80
    const val SANITIZE_NOTICE = "已自动脱敏：不含密码、PIN、密钥、Wi-Fi 名称、IP 与真实音频名"

    fun build(input: DiagnosticsReportInput, maxLogLines: Int = DEFAULT_MAX_LOG_LINES): String {
        val limit = maxLogLines.coerceAtLeast(0)
        val safeEnvLabel = sanitizeText(input.deviceEnvLabel)
        val safeNodeLabel = sanitizeNodeLabel(input.mqttNodeLabel)
        val safeMqttError = sanitizeText(input.mqttLastError)
        val providers = input.expiredCloudProviders
            .map { sanitizeText(it) }
            .filter { it.isNotBlank() }
        val wakeupLines = if (limit == 0) {
            emptyList()
        } else {
            input.recentWakeupLines
                .takeLast(limit)
                .map { DiagnosticsSanitizer.sanitizeLogLine(it) }
        }

        return buildString {
            appendLine("===== ${AppBrandConfig.APP_DISPLAY_NAME}诊断报告 =====")
            appendLine("生成时间：${sanitizeText(input.generatedAtText).ifBlank { "未知" }}")
            appendLine("脱敏声明：$SANITIZE_NOTICE")
            appendLine()
            appendLine("【设备与 App 版本】")
            appendLine("App 版本：${sanitizeText(input.appVersionName).ifBlank { "未知" }} (${input.appVersionCode})")
            appendLine("设备型号：${sanitizeText(input.deviceManufacturer)} ${sanitizeText(input.deviceModel)}".trim())
            appendLine("系统版本：Android ${sanitizeText(input.androidRelease)} (SDK ${input.androidSdkInt})")
            appendLine()
            appendLine("【保活与权限状态】")
            appendLine("- 所有文件访问权限：${statusMark(input.hasAllFilesAccess)}")
            appendLine("- 精确闹钟权限：${statusMark(input.canScheduleExactAlarms)}")
            appendLine("- 忽略电池优化：${statusMark(input.ignoringBatteryOptimizations)}")
            appendLine("- 通知权限：${statusMark(input.notificationsEnabled)}")
            appendLine("- 悬浮窗权限：${statusMark(input.canDrawOverlays)}")
            appendLine()
            appendLine("【网络与远控通道】")
            appendLine("- 设备环境：${safeEnvLabel.ifBlank { "未知" }}")
            appendLine("- MQTT 模式：${sanitizeText(input.mqttMode).ifBlank { "未知" }}")
            appendLine("- MQTT 阶段：${sanitizeText(input.mqttPhase).ifBlank { "未知" }}")
            appendLine("- MQTT 节点：${safeNodeLabel.ifBlank { "未配置" }}")
            appendLine("- 最近错误：${safeMqttError.ifBlank { "无" }}")
            appendLine()
            appendLine("【网盘与本地服务】")
            appendLine("- OpenList 服务：${if (input.openListAlive) "运行中" else "未运行"}")
            appendLine("- 本地控制页：${if (input.localWebRunning) "运行中 (端口 ${input.localWebPort})" else "未运行"}")
            appendLine("- 云盘授权过期：${if (providers.isEmpty()) "无" else providers.joinToString("、")}")
            appendLine()
            appendLine("【最近唤醒日志（最多 $limit 行）】")
            if (wakeupLines.isEmpty()) {
                appendLine("暂无唤醒记录")
            } else {
                wakeupLines.forEach { appendLine(it) }
            }
        }
    }

    private fun statusMark(enabled: Boolean): String = if (enabled) "✅ 已开启" else "❌ 未开启"

    private fun sanitizeText(raw: String): String =
        DiagnosticsSanitizer.sanitizeLogLine(raw).trim()

    private fun sanitizeNodeLabel(raw: String): String {
        val trimmed = raw.trim()
        if (trimmed.isEmpty()) return ""
        return if (trimmed.contains("://")) {
            DiagnosticsSanitizer.sanitizeBrokerHost(trimmed)
        } else {
            DiagnosticsSanitizer.maskIpAddress(
                DiagnosticsSanitizer.maskCredentialPairs(trimmed)
            )
        }
    }
}
