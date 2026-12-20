package com.xunting.ui

import com.xunting.sync.OpenListProcessManager
import java.net.URI

enum class OpenListAdminBackAction {
    WEBVIEW_GO_BACK,
    CLOSE_DIALOG
}

sealed interface OpenListAdminCopyPasswordResult {
    data class Copied(val password: String, val toast: String) : OpenListAdminCopyPasswordResult
    data class Unavailable(val toast: String) : OpenListAdminCopyPasswordResult
}

/**
 * 应用内 OpenList 管理页纯策略（JVM 可单测）：
 * - 管理页固定规范化为本机回环 http://127.0.0.1:5244/，绝不把外部 URL 当管理页加载；
 * - 返回手势优先回退 WebView 历史，首页再关闭弹窗；
 * - 复制密码复用当前托管管理员密码，并明确提示登录账号为 admin。
 */
object OpenListAdminPagePolicy {
    const val ADMIN_HOME_URL = "http://127.0.0.1:5244/"
    const val ADMIN_TITLE = "OpenList 管理页"
    const val ADMIN_USERNAME = "admin"
    const val PASSWORD_COPIED_TOAST = "已复制管理密码（账号 admin），可直接粘贴登录"
    const val PASSWORD_UNAVAILABLE_TOAST = "管理密码尚未初始化完成，请稍候重试"

    fun normalizeAdminUrl(raw: String? = OpenListProcessManager.ADMIN_URL): String {
        val clean = raw?.trim().orEmpty()
        if (clean.isEmpty()) return ADMIN_HOME_URL
        val withScheme = if (clean.startsWith("http://", ignoreCase = true) ||
            clean.startsWith("https://", ignoreCase = true)
        ) {
            clean
        } else {
            "http://$clean"
        }
        // 统一落到本机管理页根地址，避免把任意外部地址或 /dav、hash 路由当管理页加载
        return if (isLocalAdminUrl(withScheme)) ADMIN_HOME_URL else ADMIN_HOME_URL
    }

    fun isLocalAdminUrl(url: String?): Boolean {
        val clean = url?.trim().orEmpty()
        if (clean.isEmpty()) return false
        val uri = runCatching { URI(clean) }.getOrNull() ?: return false
        val scheme = uri.scheme?.lowercase()
        if (scheme != "http" && scheme != "https") return false
        val host = (uri.host ?: "").lowercase()
        val port = if (uri.port > 0) uri.port else if (scheme == "https") 443 else 80
        return (host == "127.0.0.1" || host == "localhost") &&
            port == OpenListProcessManager.DEFAULT_PORT
    }

    fun resolveBackAction(canWebViewGoBack: Boolean): OpenListAdminBackAction =
        if (canWebViewGoBack) OpenListAdminBackAction.WEBVIEW_GO_BACK else OpenListAdminBackAction.CLOSE_DIALOG

    fun resolveCopyPassword(
        managedPassword: String?,
        fallbackPassword: String? = null
    ): OpenListAdminCopyPasswordResult {
        val password = managedPassword?.trim().orEmpty().ifBlank { fallbackPassword?.trim().orEmpty() }
        return if (password.isBlank()) {
            OpenListAdminCopyPasswordResult.Unavailable(PASSWORD_UNAVAILABLE_TOAST)
        } else {
            OpenListAdminCopyPasswordResult.Copied(password, PASSWORD_COPIED_TOAST)
        }
    }
}
