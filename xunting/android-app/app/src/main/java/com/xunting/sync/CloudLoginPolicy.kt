package com.xunting.sync

import java.net.URI

/**
 * 内置网盘登录 WebView 的统一策略（纯 JVM 可单测）：
 * - 固定标准桌面 Chrome UA，避免 pan.quark.cn 将移动 UA/Android WebView 302 到下载推广页；
 * - 拦截客户端自定义 scheme 与诱导下载 App/APK 的落地页；
 * - 只允许 HTTP/HTTPS 主流程继续在 WebView 内加载。
 */
object CloudLoginUrlPolicy {
    const val DESKTOP_CHROME_UA =
        "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"

    const val QUARK_HOME_URL = "https://pan.quark.cn/"

    private val BLOCKED_SCHEMES = setOf(
        "quark",
        "ucbrowser",
        "market",
        "intent",
        "baidunetdisk",
        "bdnetdisk",
        "baiduboxapp",
        "baiduyun",
        "javascript",
        "file",
        "content"
    )

    fun isHttpOrHttps(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        return runCatching {
            val scheme = URI(url.trim()).scheme?.lowercase()
            scheme == "http" || scheme == "https"
        }.getOrDefault(false)
    }

    /** 拦截非 HTTP/HTTPS 协议（含夸克/UC/百度客户端 scheme、应用市场与 intent://） */
    fun isBlockedScheme(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        val scheme = runCatching { URI(url.trim()).scheme?.lowercase() }.getOrNull()
        if (scheme.isNullOrBlank()) return true
        if (scheme in BLOCKED_SCHEMES) return true
        return scheme != "http" && scheme != "https"
    }

    /**
     * 拦截常见“打开/下载客户端”落地页，避免登录页被替换为 APK 下载推广页。
     * 不拦截正常登录/OAuth 授权路径（openapi.baidu.com/oauth/2.0/authorize 等）。
     */
    fun isDownloadLandingPage(url: String?): Boolean {
        if (url.isNullOrBlank()) return false
        val uri = runCatching { URI(url.trim()) }.getOrNull() ?: return false
        val host = (uri.host ?: "").lowercase()
        val path = (uri.path ?: "").lowercase().replace(Regex("/+"), "/")
        val query = (uri.query ?: "").lowercase()
        if (host == "sm.cn" || host.endsWith(".sm.cn")) return true
        if (path.endsWith(".apk") || query.contains(".apk")) return true
        if (path.contains("downloadapp") || path.contains("appdownload") || path.contains("download_app")) {
            return true
        }
        val isCloudLoginHost = host == "pan.quark.cn" || host.endsWith(".quark.cn") ||
            host == "pan.baidu.com" || host.endsWith(".baidu.com")
        if (isCloudLoginHost) {
            if (path == "/download" || path.startsWith("/download/")) return true
            if (path.contains("/app/download") || path.contains("/download/app")) return true
        }
        return false
    }

    /** WebView shouldOverrideUrlLoading 的统一判定：true 表示拦截且不加载 */
    fun shouldBlockNavigation(url: String?): Boolean {
        if (url.isNullOrBlank()) return true
        if (isBlockedScheme(url)) return true
        if (!isHttpOrHttps(url)) return true
        return isDownloadLandingPage(url)
    }
}
