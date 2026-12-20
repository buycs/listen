package com.xunting.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import java.net.URI
import java.net.URLEncoder
import kotlin.math.max
import kotlin.math.round

/**
 * 夸克/百度登录页无损视口定位与遮罩策略（纯 JVM 可单测）：
 * - 不注入 CSS、不设置 style/class、不隐藏任何 DOM；
 * - 仅按二维码/登录框真实节点（宽高 >= 80px）的 getBoundingClientRect 计算 scrollTo 目标；
 * - 使用 behavior:'instant' 无动画瞬间居中；原生遮罩在定位成功 / 加载失败 / 4 秒硬超时后立即撤除。
 */
object CloudLoginViewportPolicy {
    const val MIN_QR_RENDER_SIZE = 80.0
    const val OVERLAY_TIMEOUT_MS = 4_000L

    data class CenterScrollTarget(val x: Int, val y: Int)

    fun isRenderableQrSize(width: Double, height: Double): Boolean =
        width >= MIN_QR_RENDER_SIZE && height >= MIN_QR_RENDER_SIZE

    /** 计算把目标节点中心移动到 WebView 视口中心所需的 scrollTo 坐标（文档坐标） */
    fun computeCenterScrollTarget(
        rectLeft: Double,
        rectTop: Double,
        rectWidth: Double,
        rectHeight: Double,
        currentScrollX: Double,
        currentScrollY: Double,
        viewportWidth: Double,
        viewportHeight: Double
    ): CenterScrollTarget? {
        if (!isRenderableQrSize(rectWidth, rectHeight)) return null
        if (viewportWidth <= 0.0 || viewportHeight <= 0.0) return null
        val absoluteCenterX = rectLeft + currentScrollX + rectWidth / 2.0
        val absoluteCenterY = rectTop + currentScrollY + rectHeight / 2.0
        return CenterScrollTarget(
            x = max(0, round(absoluteCenterX - viewportWidth / 2.0).toInt()),
            y = max(0, round(absoluteCenterY - viewportHeight / 2.0).toInt())
        )
    }

    /** 遮罩撤除条件：定位成功、加载失败或达到 4 秒硬超时，任一满足即撤除 */
    fun shouldDismissOverlay(elapsedMs: Long, positioned: Boolean, loadFailed: Boolean): Boolean =
        positioned || loadFailed || elapsedMs >= OVERLAY_TIMEOUT_MS

    /**
     * 生成一次性精准居中脚本：
     * - 读取页面已有二维码/登录框节点尺寸（>=80px）与坐标；
     * - 计算水平+垂直居中的 scrollTo 坐标并 instant 瞬间滚动；
     * - 返回 CENTERED 表示定位完成，MISS 表示当前尚无有效目标（由原生层下一轮再试）。
     */
    fun buildCenterScript(providerKey: String): String {
        val key = if (providerKey.equals("baidu", ignoreCase = true)) "baidu" else "quark"
        return """
(function(){
  try {
    var provider = '$key';
    var vw = (window.visualViewport && window.visualViewport.width) || window.innerWidth || (document.documentElement && document.documentElement.clientWidth) || 360;
    var vh = (window.visualViewport && window.visualViewport.height) || window.innerHeight || (document.documentElement && document.documentElement.clientHeight) || 600;
    function rectOf(el) {
      if (!el || el === document.body || el === document.documentElement || !el.getBoundingClientRect) return null;
      var r = el.getBoundingClientRect();
      if (r.width < 80 || r.height < 80) return null;
      if (r.width > vw * 1.2 && r.height > vh * 1.2) return null;
      return r;
    }
    function ancestorMeta(el) {
      var meta = '';
      var cur = el;
      for (var depth = 0; cur && cur !== document.body && depth < 9; depth++, cur = cur.parentElement) {
        meta += ' ' + (((cur.className && cur.className.toString()) || '') + ' ' + (cur.id || ''));
      }
      return meta.toLowerCase();
    }
    function score(el, r) {
      var tag = (el.tagName || '').toLowerCase();
      var own = (((el.className && el.className.toString()) || '') + ' ' + (el.id || '') + ' ' + (el.getAttribute('src') || '') + ' ' + (el.getAttribute('alt') || '')).toLowerCase();
      var ctx = ancestorMeta(el);
      if (/download|feature|footer|banner|guide/.test(ctx)) return -1;
      var s = 0;
      if (/login|passport|qrcode|qr-code|qr_code|scan-area|scan-login|qrlogin/.test(ctx)) s += 500;
      if (tag === 'canvas') s += 300;
      if (tag === 'img') s += /qr|code|scan/.test(own) ? 280 : 20;
      if (/qrcode|qr-code|qr_code|qr-login|qrlogin|scan-login|scanlogin/.test(own)) s += 240;
      if (tag === 'iframe') s += /login|passport|cas|qrcode|uop/.test(own) ? 200 : 40;
      if (/login|passport/.test(own)) s += 80;
      var ratio = Math.min(r.width, r.height) / Math.max(r.width, r.height);
      if (ratio > 0.6) s += 50;
      return s;
    }
    var selectors = [
      'canvas',
      'img[src*="qr" i]', 'img[src*="code" i]', 'img[alt*="qr" i]', 'img[alt*="code" i]',
      '[class*="qrcode" i]', '[class*="qr-code" i]', '[class*="qr_code" i]', '[class*="qr-login" i]', '[class*="scan-login" i]',
      '[id*="qrcode" i]', '[id*="qr-login" i]', '[id*="qrLogin" i]', '[class*="qrLogin" i]', '[class*="scanLogin" i]',
      'iframe[src*="login" i]', 'iframe[src*="passport" i]', 'iframe[src*="cas" i]', 'iframe[src*="uop" i]',
      '[class*="login-card" i]', '[class*="loginCard" i]', '[class*="login-container" i]', '[class*="loginContainer" i]',
      '[class*="login-modal" i]', '[class*="loginModal" i]', '[class*="login-dialog" i]', '[class*="loginDialog" i]',
      '[class*="login-box" i]', '[class*="login-wrap" i]', '[class*="loginWrap" i]', '[class*="passport-login" i]',
      '#psLogin', '[id*="login" i]', '[class*="login" i]'
    ];
    var seen = [];
    var best = null;
    var bestScore = -1;
    var bestArea = 1e12;
    for (var si = 0; si < selectors.length; si++) {
      var list;
      try { list = document.querySelectorAll(selectors[si]); } catch (e) { continue; }
      for (var i = 0; i < list.length; i++) {
        var el = list[i];
        if (seen.indexOf(el) >= 0) continue;
        seen.push(el);
        var r = rectOf(el);
        if (!r) continue;
        var s = score(el, r);
        if (s < 0) continue;
        var area = r.width * r.height;
        if (s > bestScore || (s === bestScore && area < bestArea)) {
          best = el;
          bestScore = s;
          bestArea = area;
        }
      }
    }
    if (!best) return 'MISS';
    var rr = best.getBoundingClientRect();
    var sx = window.pageXOffset || (document.documentElement && document.documentElement.scrollLeft) || 0;
    var sy = window.pageYOffset || (document.documentElement && document.documentElement.scrollTop) || 0;
    var x = Math.max(0, Math.round(rr.left + sx + rr.width / 2 - vw / 2));
    var y = Math.max(0, Math.round(rr.top + sy + rr.height / 2 - vh / 2));
    try {
      window.scrollTo({ left: x, top: y, behavior: 'instant' });
    } catch (e) {
      window.scrollTo(x, y);
    }
    // 本机 WebView 桌面缩放模式可能通过 visualViewport 平移；若坐标未居中则用 instant scrollIntoView 精准补齐
    var centered = true;
    try {
      var vv = window.visualViewport;
      var after = best.getBoundingClientRect();
      var cx = after.left + after.width / 2;
      var cy = after.top + after.height / 2;
      var targetCx = (vv ? vv.offsetLeft : 0) + vw / 2;
      var targetCy = (vv ? vv.offsetTop : 0) + vh / 2;
      if (Math.abs(cx - targetCx) > 6 || Math.abs(cy - targetCy) > 6) centered = false;
    } catch (e) {
      centered = false;
    }
    if (!centered) {
      try {
        best.scrollIntoView({ behavior: 'instant', block: 'center', inline: 'center' });
      } catch (e) {
        try { best.scrollIntoView(); } catch (e2) {}
      }
    }
    return 'CENTERED';
  } catch (e) {
    return 'MISS';
  }
})();
        """.trimIndent()
    }
}

/**
 * 百度两段式登录接力策略（纯 JVM 可单测）：
 * 1. 清理 baidu.com / passport.baidu.com / openapi.baidu.com / pan.baidu.com 旧 Cookie；
 * 2. 先在 passport.baidu.com 官方桌面扫码页扫码拿到新的 BDUSS；
 * 3. 确认新的非空 BDUSS 且已离开 passport 登录页后，用 WebView 同会话直接加载
 *    api.oplist.org/baiduyun/requests（同会话保留 Set-Cookie driver_txt / server_use），
 *    读取其返回的官方 OAuth 授权地址原样放行，避免外部 HTTP 客户端丢弃 Cookie 导致回调验签失败。
 */
object BaiduLoginRelayPolicy {
    // 实测 desktop Chrome UA 下 passport 登录页直接展示「扫码登录」二维码与说明（无 meta viewport，桌面 980 布局）
    const val SCAN_LOGIN_URL = "https://passport.baidu.com/v2/?login"
    const val REQUESTS_URL_BASE = "https://api.oplist.org/baiduyun/requests"
    const val DEFAULT_DRIVER_TXT = "baiduyun_go"

    val CLEAR_COOKIE_URLS = listOf(
        "https://baidu.com",
        "https://passport.baidu.com",
        "https://openapi.baidu.com",
        "https://pan.baidu.com"
    )

    val KNOWN_AUTH_COOKIE_NAMES = listOf(
        "BDUSS",
        "BDUSS_BFESS",
        "STOKEN",
        "PTOKEN",
        "UBI",
        "BAIDUID",
        "BAIDUID_BFESS",
        "PANPSC"
    )

    private val COOKIE_NAME_REGEX = Regex("^[A-Za-z0-9_\\-]+$")

    /** 与 OpenList Token 官网一致的请求参数构造（baiduyun_go + server_use=true，空客户端凭证） */
    fun buildRequestsUrl(
        clientUid: String = "",
        clientKey: String = "",
        driverTxt: String = DEFAULT_DRIVER_TXT,
        serverUse: Boolean = true,
        secretKey: String = ""
    ): String {
        val query = listOf(
            "client_uid" to clientUid,
            "client_key" to clientKey,
            "driver_txt" to driverTxt,
            "server_use" to serverUse.toString(),
            "secret_key" to secretKey
        ).joinToString("&") { (name, value) -> "$name=${encodeQueryComponent(value)}" }
        return "$REQUESTS_URL_BASE?$query"
    }

    private fun encodeQueryComponent(value: String): String =
        URLEncoder.encode(value, "UTF-8").replace("+", "%20")

    /**
     * 解析 `/baiduyun/requests` 返回的 JSON：原样放行官方 OAuth 授权 URL，
     * 不追加/改写 display 等参数，确保与 OpenList 官方工具和回调验签完全一致。
     */
    fun parseRequestsRedirectUrl(rawJsonBody: String?): String? {
        if (rawJsonBody.isNullOrBlank()) return null
        val text = runCatching {
            val obj = Json.parseToJsonElement(rawJsonBody.trim()) as? JsonObject ?: return@runCatching null
            (obj["text"] as? JsonPrimitive)?.content
        }.getOrNull()?.trim()
        if (text.isNullOrBlank() || !text.startsWith("https://")) return null
        val uri = runCatching { URI(text) }.getOrNull() ?: return null
        val scheme = uri.scheme?.lowercase()
        val host = uri.host?.lowercase()
        val path = uri.path.orEmpty().lowercase()
        if (scheme != "https" || host != "openapi.baidu.com" || path != "/oauth/2.0/authorize") return null
        return text
    }

    fun isRequestsUrl(url: String?): Boolean {
        val uri = runCatching { URI(url?.trim().orEmpty()) }.getOrNull() ?: return false
        return (uri.host ?: "").lowercase() == "api.oplist.org" &&
            (uri.path ?: "").lowercase() == "/baiduyun/requests"
    }

    fun isOplistCallbackEndpoint(url: String?): Boolean {
        val uri = runCatching { URI(url?.trim().orEmpty()) }.getOrNull() ?: return false
        return (uri.host ?: "").lowercase() == "api.oplist.org" &&
            (uri.path ?: "").lowercase() == "/baiduyun/callback"
    }

    fun isOplistPageUrl(url: String?): Boolean {
        val uri = runCatching { URI(url?.trim().orEmpty()) }.getOrNull() ?: return false
        return (uri.host ?: "").lowercase() == "api.oplist.org"
    }

    data class BaiduCallbackResult(
        val refreshToken: String? = null,
        val errorMessage: String? = null
    ) {
        val isTerminal: Boolean
            get() = !refreshToken.isNullOrBlank() || !errorMessage.isNullOrBlank()
    }

    /** 统一解析 OAuth 回调 URL、#base64 JSON 与回调页文本，命中 refresh_token/message_err 即返回终态 */
    fun parseCallbackResult(rawUrl: String? = null, pageText: String? = null): BaiduCallbackResult {
        val url = rawUrl?.trim().orEmpty()
        if (url.isNotBlank()) {
            OpenListLocalApiClient.extractBaiduRefreshTokenFromUrl(url)?.let {
                return BaiduCallbackResult(refreshToken = it)
            }
            OpenListLocalApiClient.extractBaiduCallbackError(url)?.let {
                return BaiduCallbackResult(errorMessage = it)
            }
        }
        val text = pageText?.trim().orEmpty()
        if (text.isNotBlank()) {
            OpenListLocalApiClient.extractBaiduRefreshToken(text)?.let {
                return BaiduCallbackResult(refreshToken = it)
            }
            OpenListLocalApiClient.extractBaiduCallbackError(text)?.let {
                return BaiduCallbackResult(errorMessage = it)
            }
        }
        return BaiduCallbackResult()
    }

    /** 回调防重入：同一 /baiduyun/callback 只允许导航一次，处理中或已消费后直接拦截 */
    fun shouldBlockBaiduCallbackNavigation(url: String?, started: Boolean, consumed: Boolean): Boolean =
        isOplistCallbackEndpoint(url) && (started || consumed)

    fun extractCookieValue(cookieHeader: String?, name: String): String? {
        if (cookieHeader.isNullOrBlank() || name.isBlank()) return null
        val target = name.trim()
        cookieHeader.split(';').forEach { rawPart ->
            val part = rawPart.trim().removePrefix("Cookie:").trim()
            val eq = part.indexOf('=')
            if (eq <= 0) return@forEach
            val cookieName = part.substring(0, eq).trim()
            if (cookieName == target) {
                val value = part.substring(eq + 1).trim().trim('"')
                if (value.isNotBlank()) return value
            }
        }
        return null
    }

    fun cookieNames(cookieHeader: String?): List<String> {
        if (cookieHeader.isNullOrBlank()) return emptyList()
        val names = LinkedHashSet<String>()
        cookieHeader.split(';').forEach { rawPart ->
            val part = rawPart.trim().removePrefix("Cookie:").trim()
            val eq = part.indexOf('=')
            if (eq <= 0) return@forEach
            val cookieName = part.substring(0, eq).trim()
            if (COOKIE_NAME_REGEX.matches(cookieName)) names.add(cookieName)
        }
        return names.toList()
    }

    fun expiryCookieHeaders(cookieHeader: String?): List<String> {
        val names = LinkedHashSet<String>().apply {
            addAll(KNOWN_AUTH_COOKIE_NAMES)
            addAll(cookieNames(cookieHeader))
        }
        return names.flatMap { name ->
            listOf(
                "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
                "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=.baidu.com"
            )
        }
    }

    fun extractBduss(cookieHeader: String?): String? =
        extractCookieValue(cookieHeader, "BDUSS")?.takeIf { it.isNotBlank() }

    /**
     * 是否满足「扫码成功且已进入已登录态，可以自动接力请求官方授权链接」：
     * - 一次性锁：alreadyAdvanced 为 true 时永不再跳；
     * - 必须检测到非空且不同于清理前基线的新 BDUSS；
     * - 仍停留在 passport /v2 登录页或已经在 openapi 授权页时不跳转。
     */
    fun shouldAdvanceToOAuth(
        currentUrl: String?,
        cookieHeader: String?,
        baselineBduss: String?,
        alreadyAdvanced: Boolean
    ): Boolean {
        if (alreadyAdvanced) return false
        val bduss = extractBduss(cookieHeader) ?: return false
        if (bduss == baselineBduss) return false
        val url = currentUrl?.trim().orEmpty()
        if (url.isBlank()) return false
        val uri = runCatching { URI(url) }.getOrNull() ?: return false
        val host = (uri.host ?: "").lowercase()
        val path = (uri.path ?: "").lowercase()
        if (host == "openapi.baidu.com") return false
        if (host == "passport.baidu.com" && (path.startsWith("/v2") || path.contains("login"))) return false
        return host == "baidu.com" || host.endsWith(".baidu.com")
    }
}

/**
 * 夸克登录自动挂载策略（纯 JVM 可单测）：
 * - 仅当原生 CookieManager 合并后的 Cookie 同时包含非空 __pus / __puus，
 *   且不同于进入登录前记录的基线时触发一次自动挂载；
 * - 触发后立即加一次性锁；失败后保留当前完整 Cookie 允许手动「重试挂载」。
 */
object QuarkLoginAutoMountPolicy {
    const val POST_LOGIN_SETTLE_DELAY_MS = 600L

    enum class ButtonState {
        WAITING,
        MOUNTING,
        RETRY
    }

    fun isCompleteCookie(mergedCookie: String?): Boolean =
        OpenListLocalApiClient.isValidQuarkCookie(mergedCookie)

    fun shouldTriggerAutoMount(
        mergedCookie: String?,
        baselineCookie: String?,
        alreadyTriggered: Boolean
    ): Boolean {
        if (alreadyTriggered) return false
        if (!isCompleteCookie(mergedCookie)) return false
        val current = mergedCookie?.trim().orEmpty()
        val baseline = baselineCookie?.trim().orEmpty()
        if (baseline.isNotEmpty() && current == baseline) return false
        return true
    }

    fun buttonState(
        mounting: Boolean,
        failed: Boolean,
        hasCompleteCookie: Boolean
    ): ButtonState = when {
        mounting -> ButtonState.MOUNTING
        failed && hasCompleteCookie -> ButtonState.RETRY
        else -> ButtonState.WAITING
    }
}

/**
 * 夸克登录前清理旧 Cookie（纯 JVM 可单测）：
 * 打开「登录/更新夸克登录」时先清掉 pan.quark.cn / drive-pc.quark.cn / .quark.cn 旧登录态，
 * 保证原版桌面首页稳定展示扫码登录框，而不是旧账号已登录文件列表。
 */
object QuarkLoginCookiePolicy {
    val CLEAR_COOKIE_URLS = listOf(
        "https://pan.quark.cn",
        "https://drive-pc.quark.cn",
        "https://quark.cn"
    )

    val KNOWN_AUTH_COOKIE_NAMES = listOf(
        "__pus",
        "__puus",
        "__kps",
        "__ktd",
        "__uid",
        "ctoken",
        "isQuark"
    )

    private val COOKIE_NAME_REGEX = Regex("^[A-Za-z0-9_\\-]+$")

    fun cookieNames(cookieHeader: String?): List<String> {
        if (cookieHeader.isNullOrBlank()) return emptyList()
        val names = LinkedHashSet<String>()
        cookieHeader.split(';').forEach { rawPart ->
            val part = rawPart.trim().removePrefix("Cookie:").trim()
            val eq = part.indexOf('=')
            if (eq <= 0) return@forEach
            val name = part.substring(0, eq).trim()
            if (COOKIE_NAME_REGEX.matches(name)) names.add(name)
        }
        return names.toList()
    }

    fun expiryHeaders(names: Collection<String>, rootDomain: String = "quark.cn"): List<String> {
        return names
            .filter { COOKIE_NAME_REGEX.matches(it) }
            .flatMap { name ->
                listOf(
                    "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/",
                    "$name=; Max-Age=0; Expires=Thu, 01 Jan 1970 00:00:00 GMT; Path=/; Domain=.$rootDomain"
                )
            }
    }
}
