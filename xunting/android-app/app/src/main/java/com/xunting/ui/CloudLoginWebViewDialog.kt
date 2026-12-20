package com.xunting.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.os.SystemClock
import android.view.MotionEvent
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xunting.sync.BaiduLoginRelayPolicy
import com.xunting.sync.CloudLoginUrlPolicy
import com.xunting.sync.CloudLoginViewportPolicy
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.QuarkLoginAutoMountPolicy
import com.xunting.sync.QuarkLoginCookiePolicy
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull
import java.net.URLDecoder
import kotlin.coroutines.resume

enum class CloudLoginProvider(val title: String, val startUrl: String) {
    QUARK(
        title = "登录夸克网盘",
        startUrl = CloudLoginUrlPolicy.QUARK_HOME_URL
    ),
    BAIDU(
        title = "登录百度网盘",
        // 百度采用「passport 扫码拿新 BDUSS → WebView 同会话 requests → 原样跳 OAuth 授权」接力
        startUrl = BaiduLoginRelayPolicy.SCAN_LOGIN_URL
    )
}

/**
 * 内置 WebView 网盘登录组件：
 * - 固定桌面 Chrome UA，启用 JS、DOM Storage、宽视口、缩放与第三方 Cookie，并拦截客户端 scheme / 下载落地页；
 * - 夸克：完整渲染桌面官网，仅通过非破坏性 instant 滚动精准居中登录/二维码区域，合并双域原生 Cookie 抓取 __pus/__puus；
 * - 百度：清理旧 Cookie 后加载 passport 官方扫码页，拿到新 BDUSS 后由 WebView 同会话直接加载
 *   api.oplist.org/baiduyun/requests（保留 Set-Cookie 会话），再原样放行官方 OAuth 授权地址并提取 refresh_token；
 *   顶栏保留「账密授权 / 刷新页面 / 粘贴Token」兜底。
 * - 页面加载期间显示原生加载遮罩（4 秒硬超时 / 加载失败立即撤除），二维码居中后首帧直接呈现，避免横向跳动。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CloudLoginWebViewDialog(
    provider: CloudLoginProvider,
    onDismiss: () -> Unit,
    onCredentialCaptured: (credential: String) -> Unit,
    onQuarkMountRequested: (cookie: String, onResult: (Result<Int>) -> Unit) -> Unit
) {
    val scope = rememberCoroutineScope()
    var loadProgress by remember { mutableIntStateOf(0) }
    var capturedCredential by remember { mutableStateOf<String?>(null) }
    var statusTip by remember {
        mutableStateOf(
            if (provider == CloudLoginProvider.QUARK) {
                "请直接扫码或登录夸克网盘，检测到完整登录后将自动挂载"
            } else {
                "正在准备百度扫码登录页…"
            }
        )
    }
    var showManualInput by remember { mutableStateOf(false) }
    var manualCredentialDraft by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var credentialSubmitted by remember(provider) { mutableStateOf(false) }
    var baiduRelayAdvanced by remember(provider) { mutableStateOf(false) }
    var baiduRequestsConsumed by remember(provider) { mutableStateOf(false) }
    var baiduCallbackStarted by remember(provider) { mutableStateOf(false) }
    var baiduCallbackConsumed by remember(provider) { mutableStateOf(false) }
    var baiduBaselineBduss by remember(provider) { mutableStateOf<String?>(null) }
    var quarkBaselineCookie by remember(provider) { mutableStateOf<String?>(null) }
    var quarkAutoMountTriggered by remember(provider) { mutableStateOf(false) }
    var quarkMounting by remember(provider) { mutableStateOf(false) }
    var quarkMountFailed by remember(provider) { mutableStateOf(false) }
    var quarkMountRequestSerial by remember(provider) { mutableIntStateOf(0) }

    var overlayVisible by remember { mutableStateOf(true) }
    var overlayMessage by remember { mutableStateOf("正在准备扫码二维码…") }
    var overlayGeneration by remember { mutableIntStateOf(0) }
    var autoCenterActive by remember { mutableStateOf(true) }
    var pageLoaded by remember { mutableStateOf(false) }
    var pageLoadFailed by remember { mutableStateOf(false) }
    var allowAutoCenterOnNextInitialLoad by remember { mutableStateOf(true) }

    val providerKey = if (provider == CloudLoginProvider.BAIDU) "baidu" else "quark"

    fun submitCredential(credential: String, tip: String) {
        if (credentialSubmitted) return
        credentialSubmitted = true
        capturedCredential = credential
        overlayVisible = false
        statusTip = tip
        onCredentialCaptured(credential)
    }

    fun beginOverlay(message: String, allowAutoCenter: Boolean) {
        overlayMessage = message
        overlayVisible = true
        overlayGeneration += 1
        autoCenterActive = allowAutoCenter
        pageLoaded = false
        pageLoadFailed = false
    }

    fun readBaiduCookieHeader(): String {
        val cm = CookieManager.getInstance()
        return BaiduLoginRelayPolicy.CLEAR_COOKIE_URLS
            .map { url -> runCatching { cm.getCookie(url).orEmpty() }.getOrDefault("") }
            .filter { it.isNotBlank() }
            .joinToString("; ")
    }

    fun clearBaiduCookies() {
        val cm = CookieManager.getInstance()
        BaiduLoginRelayPolicy.CLEAR_COOKIE_URLS.forEach { baseUrl ->
            val header = runCatching { cm.getCookie(baseUrl).orEmpty() }.getOrDefault("")
            BaiduLoginRelayPolicy.expiryCookieHeaders(header).forEach { expired ->
                runCatching { cm.setCookie(baseUrl, expired) }
            }
        }
        runCatching { cm.flush() }
    }

    /** 打开夸克登录时清掉旧登录 Cookie，确保直接展示原版桌面扫码登录框 */
    fun clearQuarkCookies() {
        val cm = CookieManager.getInstance()
        val names = LinkedHashSet<String>()
        QuarkLoginCookiePolicy.CLEAR_COOKIE_URLS.forEach { url ->
            val header = runCatching { cm.getCookie(url).orEmpty() }.getOrDefault("")
            names.addAll(QuarkLoginCookiePolicy.cookieNames(header))
        }
        names.addAll(QuarkLoginCookiePolicy.KNOWN_AUTH_COOKIE_NAMES)
        val expiredHeaders = QuarkLoginCookiePolicy.expiryHeaders(names)
        QuarkLoginCookiePolicy.CLEAR_COOKIE_URLS.forEach { url ->
            expiredHeaders.forEach { expired ->
                runCatching { cm.setCookie(url, expired) }
            }
        }
        runCatching { cm.flush() }
    }

    fun readMergedQuarkCookie(): String {
        val cm = CookieManager.getInstance()
        val panCookie = runCatching { cm.getCookie("https://pan.quark.cn").orEmpty() }.getOrDefault("")
        val driveCookie = runCatching { cm.getCookie("https://drive-pc.quark.cn").orEmpty() }.getOrDefault("")
        return OpenListLocalApiClient.mergeCookieHeaders(panCookie, driveCookie)
    }

    fun startQuarkMount(seedCookie: String, tip: String, settleFirst: Boolean) {
        if (quarkMounting || credentialSubmitted) return
        val requestId = ++quarkMountRequestSerial
        quarkMounting = true
        quarkMountFailed = false
        statusTip = tip
        scope.launch {
            if (settleFirst) {
                runCatching { CookieManager.getInstance().flush() }
                delay(QuarkLoginAutoMountPolicy.POST_LOGIN_SETTLE_DELAY_MS)
                val latest = readMergedQuarkCookie()
                if (requestId == quarkMountRequestSerial &&
                    QuarkLoginAutoMountPolicy.isCompleteCookie(latest)
                ) {
                    capturedCredential = latest
                }
            }
            if (requestId != quarkMountRequestSerial) return@launch
            val cookieToMount = readMergedQuarkCookie()
                .takeIf { QuarkLoginAutoMountPolicy.isCompleteCookie(it) }
                ?: seedCookie.takeIf { QuarkLoginAutoMountPolicy.isCompleteCookie(it) }
                ?: capturedCredential?.takeIf { QuarkLoginAutoMountPolicy.isCompleteCookie(it) }
            if (cookieToMount == null) {
                quarkMounting = false
                quarkMountFailed = true
                statusTip = "夸克 Cookie 不完整：需同时包含 __pus 与 __puus，请重新登录或手动粘贴完整 Cookie"
                return@launch
            }
            capturedCredential = cookieToMount
            onQuarkMountRequested(cookieToMount) { result ->
                if (requestId != quarkMountRequestSerial) return@onQuarkMountRequested
                quarkMounting = false
                result.fold(
                    onSuccess = { entryCount ->
                        credentialSubmitted = true
                        overlayVisible = false
                        quarkMountFailed = false
                        statusTip = "挂载成功，目录读取正常（${entryCount} 项）"
                        onDismiss()
                    },
                    onFailure = { err ->
                        quarkMountFailed = true
                        statusTip = err.message?.takeIf { it.isNotBlank() }
                            ?: "夸克网盘自动挂载失败，请点击「重试挂载」"
                    }
                )
            }
        }
    }

    fun captureBaiduToken(token: String) {
        submitCredential(token, "已自动获取百度网盘 refresh_token，正在静默挂载本地 OpenList 并校验 WebDAV 目录…")
    }

    /** 回调解析到 refresh_token / message_err 立即置终态并阻止同一 code 重复加载 */
    fun consumeBaiduCallback(rawUrl: String?, pageText: String? = null): Boolean {
        if (provider != CloudLoginProvider.BAIDU || baiduCallbackConsumed) return false
        val result = BaiduLoginRelayPolicy.parseCallbackResult(rawUrl, pageText)
        if (!result.isTerminal) return false
        baiduCallbackStarted = true
        baiduCallbackConsumed = true
        overlayVisible = false
        webViewRef?.stopLoading()
        if (!result.refreshToken.isNullOrBlank()) {
            captureBaiduToken(result.refreshToken)
        } else {
            statusTip = "百度授权未完成：${result.errorMessage}。请点击顶部「刷新页面」重试，或使用「粘贴Token」手动完成"
            showManualInput = true
        }
        return true
    }

    fun inspectBaiduPage(wv: WebView?, url: String?) {
        if (provider != CloudLoginProvider.BAIDU || credentialSubmitted || baiduCallbackConsumed) return
        if (consumeBaiduCallback(url)) return
        if (!BaiduLoginRelayPolicy.isOplistPageUrl(url) && !baiduCallbackStarted) return
        wv?.evaluateJavascript(
            "(function(){try{return encodeURIComponent((location.href||'')+'\\n'+((document.body&&document.body.innerText)||''));}catch(e){return '';}})()"
        ) { raw ->
            if (credentialSubmitted || baiduCallbackConsumed) return@evaluateJavascript
            val text = decodePercentEncodedJsString(raw)
            if (text.isBlank()) return@evaluateJavascript
            val href = text.substringBefore('\n')
            val body = text.substringAfter('\n', "")
            consumeBaiduCallback(
                rawUrl = href.takeIf { it.startsWith("http") } ?: url,
                pageText = body
            )
        }
    }

    /** 扫码拿到新 BDUSS 后，用 WebView 同会话直接加载 /baiduyun/requests（保存 Set-Cookie 会话） */
    fun inspectBaiduRelay() {
        if (provider != CloudLoginProvider.BAIDU || credentialSubmitted || baiduRelayAdvanced) return
        val wv = webViewRef ?: return
        val cookieHeader = readBaiduCookieHeader()
        if (BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = wv.url,
                cookieHeader = cookieHeader,
                baselineBduss = baiduBaselineBduss,
                alreadyAdvanced = baiduRelayAdvanced
            )
        ) {
            baiduRelayAdvanced = true
            baiduRequestsConsumed = false
            baiduCallbackStarted = false
            baiduCallbackConsumed = false
            statusTip = "已检测到百度扫码登录成功（BDUSS），正在同会话获取百度官方授权链接…"
            beginOverlay("正在获取百度授权链接…", false)
            wv.loadUrl(BaiduLoginRelayPolicy.buildRequestsUrl())
        }
    }

    /** 读取 /baiduyun/requests 在 WebView 内返回的 JSON，原样放行其中官方 OAuth 授权地址 */
    fun inspectBaiduRequestsPage() {
        if (provider != CloudLoginProvider.BAIDU || credentialSubmitted || baiduRequestsConsumed) return
        val wv = webViewRef ?: return
        if (!BaiduLoginRelayPolicy.isRequestsUrl(wv.url)) return
        wv.evaluateJavascript(
            "(function(){try{return encodeURIComponent((document.body&&document.body.innerText)||'');}catch(e){return '';}})()"
        ) { raw ->
            if (baiduRequestsConsumed || credentialSubmitted) return@evaluateJavascript
            val body = decodePercentEncodedJsString(raw)
            val authUrl = BaiduLoginRelayPolicy.parseRequestsRedirectUrl(body) ?: return@evaluateJavascript
            baiduRequestsConsumed = true
            baiduRelayAdvanced = true
            statusTip = "已获取百度官方授权地址，正在打开授权页…"
            beginOverlay("正在打开百度授权页…", false)
            webViewRef?.loadUrl(authUrl)
        }
    }

    fun handleLoginNavigation(rawUrl: String?): Boolean {
        if (provider == CloudLoginProvider.BAIDU) {
            if (BaiduLoginRelayPolicy.isOplistCallbackEndpoint(rawUrl)) {
                if (BaiduLoginRelayPolicy.shouldBlockBaiduCallbackNavigation(
                        rawUrl,
                        started = baiduCallbackStarted,
                        consumed = baiduCallbackConsumed
                    )
                ) {
                    return true
                }
                if (consumeBaiduCallback(rawUrl)) return true
                // 首次进入 /baiduyun/callback 允许加载一次以完成 code 换取 token
                baiduCallbackStarted = true
                return false
            }
            if (consumeBaiduCallback(rawUrl)) return true
        }
        if (CloudLoginUrlPolicy.shouldBlockNavigation(rawUrl)) {
            statusTip = if (provider == CloudLoginProvider.QUARK) {
                "已拦截客户端下载或外部 App 跳转，请继续在当前页面登录"
            } else {
                "已拦截外部 App 跳转，请继续在当前页面完成登录"
            }
            return true
        }
        return false
    }

    /** 顶部「定位登录区」手动一键居中（不改变页面 DOM；手动操作后不再自动拉回） */
    fun locateLoginArea(showTip: Boolean = false) {
        val wv = webViewRef ?: return
        autoCenterActive = false
        wv.evaluateJavascript(CloudLoginViewportPolicy.buildCenterScript(providerKey)) { raw ->
            if (showTip) {
                statusTip = if (raw?.contains("CENTERED") == true) {
                    "已将登录/二维码区域定位到屏幕中央"
                } else {
                    "当前页面暂未找到可定位的二维码/登录区域"
                }
            }
        }
    }

    suspend fun awaitWebViewReady(): WebView {
        while (true) {
            val wv = webViewRef
            if (wv != null && wv.width > 0 && wv.height > 0) return wv
            delay(50L)
        }
    }

    // 等待 AndroidView 构建后加载：
    // - 夸克：清理旧登录 Cookie 后加载原版桌面 https://pan.quark.cn/ 完整页面；
    // - 百度：清理旧百度 Cookie，加载 passport 官方扫码页（后续同会话走 requests → OAuth）。
    LaunchedEffect(provider, reloadNonce) {
        if (provider == CloudLoginProvider.BAIDU) {
            clearBaiduCookies()
            baiduBaselineBduss = BaiduLoginRelayPolicy.extractBduss(readBaiduCookieHeader())
            baiduRelayAdvanced = false
            baiduRequestsConsumed = false
            baiduCallbackStarted = false
            baiduCallbackConsumed = false
            val allowCenter = allowAutoCenterOnNextInitialLoad
            allowAutoCenterOnNextInitialLoad = true
            statusTip = "正在准备百度扫码登录页…"
            beginOverlay("正在准备扫码二维码…", allowCenter)
            val wv = awaitWebViewReady()
            statusTip = "请使用百度 App 扫码登录；登录成功后将自动通过官方授权页完成绑定"
            wv.loadUrl(BaiduLoginRelayPolicy.SCAN_LOGIN_URL)
        } else {
            capturedCredential = null
            quarkBaselineCookie = readMergedQuarkCookie()
            quarkAutoMountTriggered = false
            quarkMounting = false
            quarkMountFailed = false
            quarkMountRequestSerial += 1
            clearQuarkCookies()
            val allowCenter = allowAutoCenterOnNextInitialLoad
            allowAutoCenterOnNextInitialLoad = true
            beginOverlay("正在准备扫码二维码…", allowCenter)
            val wv = awaitWebViewReady()
            wv.loadUrl(provider.startUrl)
        }
    }

    // 轻量轮询：夸克检测新的完整 Cookie 后一次性自动挂载；百度检查回调终态、扫码接力与同会话 requests JSON
    LaunchedEffect(provider) {
        while (!credentialSubmitted) {
            delay(1_000L)
            if (provider == CloudLoginProvider.QUARK) {
                if (!quarkAutoMountTriggered && !quarkMounting) {
                    val merged = readMergedQuarkCookie()
                    if (QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                            mergedCookie = merged,
                            baselineCookie = quarkBaselineCookie,
                            alreadyTriggered = quarkAutoMountTriggered
                        )
                    ) {
                        capturedCredential = merged
                        quarkAutoMountTriggered = true
                        quarkMountFailed = false
                        startQuarkMount(
                            seedCookie = merged,
                            tip = "已检测到夸克登录，正在自动挂载…",
                            settleFirst = true
                        )
                    }
                }
            } else {
                inspectBaiduPage(webViewRef, webViewRef?.url)
                if (!credentialSubmitted) {
                    if (baiduRelayAdvanced) {
                        inspectBaiduRequestsPage()
                    } else {
                        inspectBaiduRelay()
                    }
                }
            }
        }
    }

    // 遮罩与二维码居中：页加载完成后轮询检查二维码/登录框（>=80px），instant 居中成功即撤遮罩；
    // 加载失败或 4 秒硬超时立即撤除遮罩，绝不卡死。
    LaunchedEffect(overlayGeneration) {
        val startedAt = SystemClock.elapsedRealtime()
        while (overlayVisible) {
            val elapsedMs = SystemClock.elapsedRealtime() - startedAt
            if (CloudLoginViewportPolicy.shouldDismissOverlay(
                    elapsedMs = elapsedMs,
                    positioned = false,
                    loadFailed = pageLoadFailed
                )
            ) {
                overlayVisible = false
                autoCenterActive = false
                break
            }
            if (pageLoaded) {
                if (autoCenterActive) {
                    val wv = webViewRef
                    if (wv != null) {
                        val result = wv.evaluateJavascriptAwait(
                            CloudLoginViewportPolicy.buildCenterScript(providerKey)
                        )
                        if (result?.contains("CENTERED") == true) {
                            overlayVisible = false
                            autoCenterActive = false
                            break
                        }
                    }
                } else {
                    overlayVisible = false
                    break
                }
            }
            delay(180L)
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching {
                webViewRef?.stopLoading()
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }

    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                // 顶部栏：关闭 + 标题 + 无损定位/账密授权 + 刷新页面 + 粘贴兜底
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 6.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                    Text(
                        text = provider.title,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 2.dp)
                    )
                    TextButton(
                        onClick = {
                            if (provider == CloudLoginProvider.QUARK) {
                                locateLoginArea(showTip = true)
                            } else {
                                val wv = webViewRef
                                if (wv == null) {
                                    allowAutoCenterOnNextInitialLoad = false
                                    reloadNonce += 1
                                    statusTip = "正在重新准备百度登录页…"
                                } else {
                                    baiduRelayAdvanced = true
                                    baiduRequestsConsumed = false
                                    baiduCallbackStarted = false
                                    baiduCallbackConsumed = false
                                    autoCenterActive = false
                                    statusTip = "正在通过百度官方授权页登录（账密授权）…"
                                    beginOverlay("正在打开百度官方授权页…", false)
                                    wv.loadUrl(BaiduLoginRelayPolicy.buildRequestsUrl())
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 3.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            if (provider == CloudLoginProvider.QUARK) "定位登录区" else "账密授权",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    TextButton(
                        onClick = {
                            val wv = webViewRef
                            val current = wv?.url.orEmpty()
                            when {
                                provider == CloudLoginProvider.BAIDU &&
                                    BaiduLoginRelayPolicy.isOplistCallbackEndpoint(current) -> {
                                    statusTip = "正在处理百度授权回调，请稍候…"
                                }
                                provider == CloudLoginProvider.BAIDU &&
                                    (current.isBlank() || current.startsWith("about:") || current.startsWith("data:")) -> {
                                    allowAutoCenterOnNextInitialLoad = false
                                    reloadNonce += 1
                                    statusTip = "正在重新准备百度扫码登录页…"
                                }
                                else -> {
                                    autoCenterActive = false
                                    if (provider == CloudLoginProvider.QUARK) {
                                        // 手动刷新页面/重新登录：重置一次性自动挂载锁，允许重新检测新 Cookie
                                        quarkAutoMountTriggered = false
                                        quarkMountFailed = false
                                        quarkMounting = false
                                        quarkMountRequestSerial += 1
                                        capturedCredential = null
                                    }
                                    beginOverlay("正在刷新页面…", false)
                                    wv?.reload()
                                    statusTip = if (provider == CloudLoginProvider.QUARK) {
                                        "正在刷新夸克登录页，请稍候…"
                                    } else {
                                        "正在刷新当前登录页，请稍候…"
                                    }
                                }
                            }
                        },
                        contentPadding = PaddingValues(horizontal = 3.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Icon(
                            Icons.Default.Refresh,
                            contentDescription = null,
                            modifier = Modifier.size(14.dp)
                        )
                        Spacer(Modifier.width(2.dp))
                        Text("刷新页面", style = MaterialTheme.typography.labelSmall)
                    }
                    TextButton(
                        onClick = { showManualInput = !showManualInput },
                        contentPadding = PaddingValues(horizontal = 3.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            if (provider == CloudLoginProvider.QUARK) "粘贴Cookie" else "粘贴Token",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // 中间内置 WebView：完整渲染第三方页面，不注入任何隐藏或裁剪 DOM 的样式
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                // Compose AndroidView 默认给子 View 设 WRAP_CONTENT；本机 WebView 97 在 WRAP_CONTENT 下
                                // CSS vh/视口高度会退化为 0（夸克等 100vh 根容器整页空白），必须显式 MATCH_PARENT。
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                webViewRef = this
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.useWideViewPort = false
                                settings.loadWithOverviewMode = false
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false
                                // 固定标准桌面 Chrome UA（不含 Mobile/Android/wv），避免夸克跳转客户端下载页
                                settings.userAgentString = CloudLoginUrlPolicy.DESKTOP_CHROME_UA

                                // 用户手动触摸滑动后不再强行回拉滚动位置
                                setOnTouchListener { _, event ->
                                    if (event.actionMasked == MotionEvent.ACTION_DOWN) {
                                        autoCenterActive = false
                                    }
                                    false
                                }

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean = handleLoginNavigation(request?.url?.toString())

                                    @Deprecated("Deprecated in Java")
                                    override fun shouldOverrideUrlLoading(view: WebView?, url: String?): Boolean =
                                        handleLoginNavigation(url)

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        pageLoaded = false
                                        if (provider == CloudLoginProvider.BAIDU) {
                                            if (consumeBaiduCallback(url)) view?.stopLoading()
                                        }
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        CookieManager.getInstance().flush()
                                        if (provider == CloudLoginProvider.QUARK) {
                                            pageLoaded = true
                                            if (!autoCenterActive && overlayVisible) overlayVisible = false
                                        } else {
                                            val finishedUrl = url ?: view?.url
                                            if (BaiduLoginRelayPolicy.isRequestsUrl(finishedUrl)) {
                                                // 保持遮罩等待 requests JSON 解析完成后直接切换 OAuth 页
                                                inspectBaiduRequestsPage()
                                                return
                                            }
                                            inspectBaiduPage(view, finishedUrl)
                                            if (credentialSubmitted || baiduCallbackConsumed) {
                                                overlayVisible = false
                                                return
                                            }
                                            val advancedBefore = baiduRelayAdvanced
                                            inspectBaiduRelay()
                                            if (baiduRelayAdvanced == advancedBefore) {
                                                pageLoaded = true
                                                if (!autoCenterActive && overlayVisible) overlayVisible = false
                                            }
                                        }
                                    }

                                    override fun onScaleChanged(view: WebView?, oldScale: Float, newScale: Float) {
                                        // 用户手动双指缩放后停止自动居中
                                        autoCenterActive = false
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            pageLoadFailed = true
                                            overlayVisible = false
                                            autoCenterActive = false
                                            val desc = error?.description?.toString().orEmpty().take(60)
                                            statusTip = "页面加载失败${if (desc.isBlank()) "" else "：$desc"}，请点击顶部「刷新页面」或手动粘贴凭证"
                                        }
                                    }

                                    override fun onReceivedHttpError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        errorResponse: WebResourceResponse?
                                    ) {
                                        if (request?.isForMainFrame == true) {
                                            val failedUrl = request.url?.toString()
                                            if (provider == CloudLoginProvider.BAIDU &&
                                                BaiduLoginRelayPolicy.isRequestsUrl(failedUrl)
                                            ) {
                                                pageLoadFailed = true
                                                overlayVisible = false
                                                autoCenterActive = false
                                                val code = errorResponse?.statusCode
                                                statusTip = "获取百度授权链接失败（HTTP ${code ?: "?"}），请点击「刷新页面」或「账密授权」重试"
                                            }
                                        }
                                    }
                                }
                                alpha = if (overlayVisible) 0f else 1f
                                // 页面由 LaunchedEffect 在 WebView 就绪后加载
                            }
                        },
                        update = { wv ->
                            wv.alpha = if (overlayVisible) 0f else 1f
                        }
                    )

                    // 原生加载遮罩：定位完成 / 加载失败 / 4 秒硬超时立即撤除
                    if (overlayVisible) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(30.dp), strokeWidth = 2.5.dp)
                                Text(
                                    text = overlayMessage,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                }

                HorizontalDivider()

                // 底部状态与手动粘贴兜底
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 10.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = statusTip,
                        style = MaterialTheme.typography.bodySmall,
                        color = if (capturedCredential != null) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.onSurfaceVariant
                        },
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )

                    if (showManualInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = manualCredentialDraft,
                                onValueChange = { manualCredentialDraft = it },
                                label = {
                                    Text(
                                        if (provider == CloudLoginProvider.QUARK) {
                                            "粘贴夸克 Cookie（需含 __pus 与 __puus）"
                                        } else {
                                            "粘贴 refresh_token"
                                        }
                                    )
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    if (provider == CloudLoginProvider.QUARK) {
                                        val merged = OpenListLocalApiClient.mergeCookieHeaders(manualCredentialDraft)
                                        if (OpenListLocalApiClient.isValidQuarkCookie(merged)) {
                                            capturedCredential = merged
                                            quarkAutoMountTriggered = true
                                            quarkMountFailed = false
                                            startQuarkMount(
                                                seedCookie = merged,
                                                tip = "已识别夸克 Cookie，正在自动挂载本地 OpenList…",
                                                settleFirst = false
                                            )
                                        } else {
                                            statusTip = "未识别到完整夸克 Cookie：需同时包含 __pus 与 __puus，请确认已完整复制"
                                        }
                                    } else {
                                        val tok = OpenListLocalApiClient.extractBaiduRefreshToken(manualCredentialDraft)
                                        if (tok != null) {
                                            submitCredential(tok, "已识别百度 refresh_token，正在静默挂载本地 OpenList…")
                                        } else {
                                            statusTip = "未识别到有效的 refresh_token，请确认已完整复制"
                                        }
                                    }
                                },
                                modifier = Modifier.heightIn(min = 40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    "挂载",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        }
                    }

                    val quarkButtonState = if (provider == CloudLoginProvider.QUARK) {
                        QuarkLoginAutoMountPolicy.buttonState(
                            mounting = quarkMounting,
                            failed = quarkMountFailed,
                            hasCompleteCookie = QuarkLoginAutoMountPolicy.isCompleteCookie(capturedCredential)
                        )
                    } else {
                        null
                    }
                    Button(
                        onClick = {
                            if (provider == CloudLoginProvider.QUARK) {
                                if (quarkButtonState == QuarkLoginAutoMountPolicy.ButtonState.RETRY) {
                                    startQuarkMount(
                                        seedCookie = capturedCredential.orEmpty(),
                                        tip = "正在重新挂载夸克网盘…",
                                        settleFirst = false
                                    )
                                }
                            } else {
                                capturedCredential?.let { credential ->
                                    submitCredential(credential, "正在静默挂载本地 OpenList…")
                                }
                            }
                        },
                        enabled = if (provider == CloudLoginProvider.QUARK) {
                            quarkButtonState == QuarkLoginAutoMountPolicy.ButtonState.RETRY &&
                                !credentialSubmitted && !quarkMounting
                        } else {
                            capturedCredential != null && !credentialSubmitted
                        },
                        modifier = Modifier.fillMaxWidth().heightIn(min = 40.dp),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                    ) {
                        if (provider == CloudLoginProvider.QUARK) {
                            when (quarkButtonState) {
                                QuarkLoginAutoMountPolicy.ButtonState.MOUNTING -> {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                                    ) {
                                        CircularProgressIndicator(
                                            modifier = Modifier.size(16.dp),
                                            strokeWidth = 2.dp,
                                            color = MaterialTheme.colorScheme.primary
                                        )
                                        Text(
                                            "正在自动挂载…",
                                            maxLines = 1,
                                            softWrap = false,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                                QuarkLoginAutoMountPolicy.ButtonState.RETRY -> Text(
                                    "重试挂载",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                                else -> Text(
                                    "等待登录完成…",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            Text(
                                text = when {
                                    credentialSubmitted -> "正在挂载…"
                                    capturedCredential != null -> "检测到已登录，点击完成挂载"
                                    else -> "等待登录完成…"
                                },
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }
            }
        }
    }
}

private fun decodePercentEncodedJsString(raw: String?): String {
    val text = raw?.trim().orEmpty()
    if (text.isEmpty() || text == "null") return ""
    val unquoted = if (text.length >= 2 && text.startsWith("\"") && text.endsWith("\"")) {
        text.substring(1, text.length - 1)
    } else {
        text
    }
    return runCatching { URLDecoder.decode(unquoted, "UTF-8") }.getOrDefault("")
}

private suspend fun WebView.evaluateJavascriptAwait(script: String): String? =
    withTimeoutOrNull(900L) {
        suspendCancellableCoroutine { continuation ->
            evaluateJavascript(script) { value ->
                if (continuation.isActive) continuation.resume(value)
            }
        }
    }
