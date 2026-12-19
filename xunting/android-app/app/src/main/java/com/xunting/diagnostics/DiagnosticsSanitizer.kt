package com.xunting.diagnostics

import java.security.MessageDigest
import java.security.SecureRandom

/**
 * 诊断日志与对外报告脱敏工具：
 * - 纯 Kotlin 实现，零 Android 依赖，便于纯 JVM 单元测试；
 * - 所有输出均不包含真实曲名/文件名、密码、PIN、密钥、Wi-Fi 名称、IP 与本地路径。
 */
object DiagnosticsSanitizer {
    private const val UNKNOWN_TRACK = "unknown"
    private const val MASK = "***"

    /** 字段边界：下一个 key=value 字段、竖线分隔符、换行或行尾 */
    private const val FIELD_BOUNDARY = """\s*(?:[A-Za-z_][A-Za-z0-9_]*=|[\r\n|]|\z)"""

    private val TRACK_VALUE_REGEX = Regex("""(?i)\btrack=([^\r\n|]*?)(?=$FIELD_BOUNDARY)""")
    private val SAFE_TRACK_ID_REGEX = Regex("""id:\d+""")
    private val SAFE_TRACK_HASH_REGEX = Regex("""#[0-9a-fA-F]{8}""")

    private val AUTHORIZATION_REGEX = Regex(
        """(?i)\b(authorization)(\s*[:=]\s*)(?:(Bearer|Basic)\s+)?(\S+)"""
    )

    private val BEARER_BASIC_REGEX = Regex(
        """(?i)\b(Bearer|Basic)\s+[A-Za-z0-9._~+/=-]+"""
    )

    /** SSID/BSSID 可能包含空格，单独按字段边界脱敏 */
    private val SSID_BSSID_REGEX = Regex(
        """(?i)\b(ssid|bssid)(\s*[=:]\s*)("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|[^\r\n|]*?)(?=$FIELD_BOUNDARY)"""
    )

    private val CREDENTIAL_PAIR_REGEX = Regex(
        """(?i)\b(password|passwd|pwd|pin|mqttpassword|mqtt_password|refresh_token|access_token|token|cookie|aeskey|aes_key|remoteaeskey|remote_aes_key|clientid|client_id|deviceid|device_id|__puus|__pus)\b(\s*[=:]\s*)("(?:[^"\\]|\\.)*"|'(?:[^'\\]|\\.)*'|[^\s,;&}\]]+)"""
    )

    private val XUNTING_TOPIC_REGEX = Regex("""(?i)\bxunting/[A-Za-z0-9._-]+""")
    private val XUNTING_CLIENT_ID_REGEX = Regex("""(?i)\bxunting-dev-[A-Za-z0-9._-]+""")

    private val IPV4_REGEX = Regex("""(?<![\d.])(\d{1,3})\.(\d{1,3})\.(\d{1,3})\.(\d{1,3})(?!\d)""")
    private val IPV4_FULL_REGEX = Regex("""\d{1,3}(?:\.\d{1,3}){3}""")

    private val UNIX_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9._-])(?:/sdcard|/storage|/mnt/sdcard|/data/data|/data/user/0)[^\r\n|]*?(?=$FIELD_BOUNDARY)"""
    )
    private val WINDOWS_PATH_REGEX = Regex(
        """(?<![A-Za-z0-9_])[A-Za-z]:[\\/][^\r\n|]*?(?=$FIELD_BOUNDARY)"""
    )

    /**
     * 将曲目标识匿名化：
     * - 有有效 trackId 时返回 `id:<trackId>`；
     * - 否则对曲名做 SHA-256 并取前 8 位小写十六进制返回 `#<hash8>`；
     * - 两者都没有时返回 `unknown`。
     */
    fun anonymizeTrackTitle(trackId: Long?, title: String?): String {
        if (trackId != null && trackId > 0L) return "id:$trackId"
        val trimmedTitle = title?.trim().orEmpty()
        if (trimmedTitle.isEmpty()) return UNKNOWN_TRACK
        return "#${sha256Hex8(trimmedTitle)}"
    }

    /** 将 IPv4 地址后两段替换为 `*.*`，保留 `127.0.0.1` 回环地址便于排障 */
    fun maskIpAddress(text: String): String {
        if (text.isEmpty()) return text
        return IPV4_REGEX.replace(text) { match ->
            val octets = (1..4).map { match.groupValues[it].toIntOrNull() ?: -1 }
            if (octets.any { it !in 0..255 }) {
                match.value
            } else if (match.value == "127.0.0.1") {
                match.value
            } else {
                "${octets[0]}.${octets[1]}.*.*"
            }
        }
    }

    /** 将常见敏感键值对、Authorization/Bearer/Basic 与设备 Topic/ClientId 的值替换为 `***` */
    fun maskCredentialPairs(text: String): String {
        if (text.isEmpty()) return text
        var result = AUTHORIZATION_REGEX.replace(text) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val scheme = match.groupValues[3]
            if (scheme.isNotEmpty()) "$key$sep$scheme $MASK" else "$key$sep$MASK"
        }
        result = BEARER_BASIC_REGEX.replace(result) { match ->
            "${match.groupValues[1]} $MASK"
        }
        result = SSID_BSSID_REGEX.replace(result) { match ->
            "${match.groupValues[1]}${match.groupValues[2]}$MASK"
        }
        result = CREDENTIAL_PAIR_REGEX.replace(result) { match ->
            val key = match.groupValues[1]
            val sep = match.groupValues[2]
            val rawValue = match.groupValues[3]
            val maskedValue = when {
                rawValue.length >= 2 && rawValue.startsWith("\"") && rawValue.endsWith("\"") -> "\"$MASK\""
                rawValue.length >= 2 && rawValue.startsWith("'") && rawValue.endsWith("'") -> "'$MASK'"
                else -> MASK
            }
            "$key$sep$maskedValue"
        }
        result = XUNTING_TOPIC_REGEX.replace(result, "xunting/$MASK")
        result = XUNTING_CLIENT_ID_REGEX.replace(result, "xunting-dev-$MASK")
        return result
    }

    /** 将本地文件路径整体替换为 `<local-path>`，绝不保留中文书名/文件名 */
    fun maskFilePaths(text: String): String {
        if (text.isEmpty()) return text
        var result = UNIX_PATH_REGEX.replace(text, "<local-path>")
        result = WINDOWS_PATH_REGEX.replace(result, "<local-path>")
        return result
    }

    /**
     * 对整行唤醒日志做统一脱敏：
     * - 保留时间戳、traceId、阶段名、target、driftMs、mode 与错误码；
     * - `track=` 非 `id:` / `#` 格式时自动转换为 `#<hash8>`；
     * - 依次执行凭据脱敏 → 路径脱敏 → IP 脱敏。
     */
    fun sanitizeLogLine(raw: String): String {
        if (raw.isEmpty()) return raw
        var result = TRACK_VALUE_REGEX.replace(raw) { match ->
            val value = match.groupValues[1].trim()
            when {
                SAFE_TRACK_ID_REGEX.matches(value) || SAFE_TRACK_HASH_REGEX.matches(value) -> match.value
                value.isEmpty() -> "track=$UNKNOWN_TRACK"
                else -> "track=${anonymizeTrackTitle(null, value)}"
            }
        }
        result = maskCredentialPairs(result)
        result = maskFilePaths(result)
        result = maskIpAddress(result)
        return result
    }

    /**
     * 将 Broker 地址脱敏为仅含协议与节点类型：
     * - 公共节点保留节点名，如 `ssl://broker.emqx.io:8883`；
     * - 私有地址/IP/本地主机替换为 `[private-host]`，如 `ssl://[private-host]:8883`；
     * - 绝不输出任何账密或用户信息。
     */
    fun sanitizeBrokerHost(rawUrl: String): String {
        val trimmed = rawUrl.trim()
        if (trimmed.isEmpty()) return ""
        val schemeIndex = trimmed.indexOf("://")
        val scheme = if (schemeIndex >= 0) trimmed.substring(0, schemeIndex) else ""
        val afterScheme = if (schemeIndex >= 0) trimmed.substring(schemeIndex + 3) else trimmed
        // 去掉 userinfo（user:pass@）以及可能的路径/查询串
        val authority = afterScheme.substringBefore('/').substringBefore('?').substringAfterLast('@')
        if (authority.isEmpty()) {
            return if (scheme.isNotEmpty()) "$scheme://[private-host]" else "[private-host]"
        }

        val host: String
        val port: String?
        if (authority.startsWith("[")) {
            val end = authority.indexOf(']')
            host = if (end > 0) authority.substring(1, end) else authority
            port = if (end > 0 && end + 1 < authority.length && authority[end + 1] == ':') {
                authority.substring(end + 2)
            } else {
                null
            }
        } else {
            val colon = authority.lastIndexOf(':')
            val hasSingleColon = colon > 0 && authority.indexOf(':') == colon
            host = if (hasSingleColon) authority.substring(0, colon) else authority
            port = if (hasSingleColon) authority.substring(colon + 1) else null
        }

        val safeHost = when {
            host.isEmpty() -> "[private-host]"
            host.equals("localhost", ignoreCase = true) -> "[private-host]"
            host.endsWith(".local", ignoreCase = true) -> "[private-host]"
            IPV4_FULL_REGEX.matches(host) -> "[private-host]"
            host.contains(':') -> "[private-host]"
            !host.contains('.') -> "[private-host]"
            else -> host.lowercase()
        }
        val hostWithPort = if (!port.isNullOrBlank()) "$safeHost:$port" else safeHost
        return if (scheme.isNotEmpty()) "$scheme://$hostWithPort" else hostWithPort
    }

    /** 随机生成 4 位数字安全 PIN（0000..9999），自动排除常见弱口令 */
    fun generateSafeRandomPin(random: SecureRandom = SecureRandom()): String {
        while (true) {
            val pin = random.nextInt(10_000).toString().padStart(4, '0')
            if (!isWeakPin(pin)) return pin
        }
    }

    /** 判断 4 位数字 PIN 是否属于常见弱口令（全同、连续、ABAB、AABB、年份等） */
    fun isWeakPin(pin: String): Boolean {
        if (pin.length != 4 || pin.any { !it.isDigit() }) return true
        val digits = pin.map { it - '0' }
        // 全同数字：0000 / 1111 / ... / 9999
        if (digits.all { it == digits[0] }) return true
        // 连续递增或递减（含 9→0 循环）：0123 / 1234 / 4321 / 6789 / 7890 等
        val ascending = (1..3).all { (digits[it] - digits[it - 1] + 10) % 10 == 1 }
        val descending = (1..3).all { (digits[it - 1] - digits[it] + 10) % 10 == 1 }
        if (ascending || descending) return true
        // 交替重复：1212 / 2121 等
        if (digits[0] == digits[2] && digits[1] == digits[3]) return true
        // 成对重复：1122 / 8899 等
        if (digits[0] == digits[1] && digits[2] == digits[3]) return true
        // 常见年份：19xx / 20xx（如 2024 / 2025 / 2026）
        if (pin.startsWith("19") || pin.startsWith("20")) return true
        return false
    }

    private fun sha256Hex8(text: String): String {
        val digest = MessageDigest.getInstance("SHA-256").digest(text.toByteArray(Charsets.UTF_8))
        val sb = StringBuilder(8)
        for (i in 0 until 4) {
            val b = digest[i].toInt() and 0xFF
            sb.append(HEX_DIGITS[b ushr 4])
            sb.append(HEX_DIGITS[b and 0x0F])
        }
        return sb.toString()
    }

    private const val HEX_DIGITS = "0123456789abcdef"
}
