package com.xunting.ui

/**
 * 设置页只读行弹窗编辑的纯 JVM 表单校验（无 Android 依赖，便于单测）。
 */
object SettingsFormValidators {
    fun validatePin(raw: String): String? {
        val clean = raw.trim()
        if (clean.length != 4 || !clean.all { it.isDigit() }) return "请输入 4 位数字 PIN"
        return null
    }

    /** 公网控制页地址：留空表示恢复内置默认地址；非空必须 http(s):// 开头 */
    fun validatePublicWebUrl(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "请输入 http:// 或 https:// 开头的网址"
        }
        return null
    }

    fun validateTlsUrl(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase()
        if (!lower.startsWith("ssl://") && !lower.startsWith("tcp://")) {
            return "请输入 ssl:// 开头的地址"
        }
        return null
    }

    fun validateWssUrl(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        if (!clean.lowercase().startsWith("wss://")) {
            return "请输入 wss:// 开头的地址"
        }
        return null
    }

    fun validateWebDavUrl(raw: String): String? {
        val clean = raw.trim()
        if (clean.isEmpty()) return null
        val lower = clean.lowercase()
        if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
            return "请输入 http:// 或 https:// 开头的地址"
        }
        return null
    }

    fun formatCacheLimit(limitMb: Int): String = if (limitMb <= 0) "不限" else "${limitMb / 1024} GB"

    fun maskSecret(raw: String): String = if (raw.isBlank()) "未设置" else "••••••"
}
