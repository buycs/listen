package com.xunting.ui

import android.annotation.SuppressLint
import android.graphics.Bitmap
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xunting.sync.OpenListLocalApiClient
import kotlinx.coroutines.delay

enum class CloudLoginProvider(val title: String, val startUrl: String) {
    QUARK(
        title = "登录夸克网盘",
        startUrl = "https://pan.quark.cn/"
    ),
    BAIDU(
        title = "登录百度网盘",
        // OpenList 官方百度网盘授权页，登录授权后直接展示 refresh_token 供 WebView 自动提取
        startUrl = "https://api.oplist.org/baiduyun/login"
    )
}

/**
 * 内置 WebView 网盘傻瓜登录组件：
 * - 启用 JS、DOM Storage 与第三方 Cookie，并清洗 UA 去除 `; wv` 避免风控拦截；
 * - 夸克：自动监听 `https://pan.quark.cn` Cookie 中的 `__pus`/`__puus` 字段，检测到后底部高亮确认按钮；
 * - 百度：自动扫描授权结果页 DOM 文本 / URL 中的 `refresh_token`，并提供手动粘贴兜底入口。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun CloudLoginWebViewDialog(
    provider: CloudLoginProvider,
    onDismiss: () -> Unit,
    onCredentialCaptured: (credential: String) -> Unit
) {
    var loadProgress by remember { mutableIntStateOf(0) }
    var capturedCredential by remember { mutableStateOf<String?>(null) }
    var statusTip by remember {
        mutableStateOf(
            if (provider == CloudLoginProvider.QUARK) {
                "请在页面中扫码或账号登录夸克网盘，登录成功后下方将自动识别"
            } else {
                "请在页面中完成百度网盘授权登录，授权后下方将自动提取 refresh_token"
            }
        )
    }
    var showManualTokenInput by remember { mutableStateOf(false) }
    var manualTokenDraft by remember { mutableStateOf("") }
    var webViewRef by remember { mutableStateOf<WebView?>(null) }

    fun inspectQuarkCookies() {
        val cm = CookieManager.getInstance()
        val c1 = cm.getCookie("https://pan.quark.cn").orEmpty()
        val c2 = cm.getCookie("https://drive-pc.quark.cn").orEmpty()
        val best = when {
            OpenListLocalApiClient.isValidQuarkCookie(c1) -> c1
            OpenListLocalApiClient.isValidQuarkCookie(c2) -> c2
            else -> null
        }
        if (best != null) {
            capturedCredential = best
            statusTip = "已检测到夸克登录状态，请点击下方「确认挂载」"
        }
    }

    fun inspectBaiduPage(wv: WebView?, url: String?) {
        OpenListLocalApiClient.extractBaiduRefreshToken(url)?.let { token ->
            capturedCredential = token
            statusTip = "已自动获取百度网盘凭证，请点击下方「确认挂载」"
            return
        }
        wv?.evaluateJavascript(
            "(function(){try{return (document.body&&document.body.innerText)||'';}catch(e){return '';}})()"
        ) { raw ->
            if (raw.isNullOrBlank() || raw == "null") return@evaluateJavascript
            val unescaped = raw.trim('"')
                .replace("\\n", "\n")
                .replace("\\\"", "\"")
            OpenListLocalApiClient.extractBaiduRefreshToken(unescaped)?.let { token ->
                capturedCredential = token
                statusTip = "已自动提取百度 refresh_token，请点击下方「确认挂载」"
            }
        }
    }

    // 定时轮询 Cookie / DOM，避免 SPA 前端路由跳转未触发 onPageFinished
    LaunchedEffect(provider, capturedCredential) {
        while (capturedCredential == null) {
            delay(1_500L)
            if (provider == CloudLoginProvider.QUARK) {
                inspectQuarkCookies()
            } else {
                inspectBaiduPage(webViewRef, webViewRef?.url)
            }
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
                // 顶部栏
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(onClick = onDismiss) {
                        Icon(Icons.Default.Close, contentDescription = "关闭")
                    }
                    Text(
                        text = provider.title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 4.dp)
                    )
                    IconButton(onClick = { webViewRef?.reload() }) {
                        Icon(Icons.Default.Refresh, contentDescription = "刷新页面")
                    }
                }

                if (loadProgress in 1..99) {
                    LinearProgressIndicator(
                        progress = { loadProgress / 100f },
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                // 中间内置 WebView
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                webViewRef = this
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.databaseEnabled = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                // 移除 "; wv" 标识，模拟标准现代浏览器 UA 防止网盘登录风控拦截
                                val cleanedUa = settings.userAgentString
                                    .replace("; wv", "")
                                    .replace("Version/4.0 ", "")
                                settings.userAgentString = cleanedUa

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun shouldOverrideUrlLoading(
                                        view: WebView?,
                                        request: WebResourceRequest?
                                    ): Boolean {
                                        val scheme = request?.url?.scheme?.lowercase()
                                        // 拦截自定义 app scheme，避免拉起外部 App 打断登录流
                                        return scheme != "http" && scheme != "https"
                                    }

                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        if (provider == CloudLoginProvider.QUARK) {
                                            inspectQuarkCookies()
                                        }
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        CookieManager.getInstance().flush()
                                        if (provider == CloudLoginProvider.QUARK) {
                                            inspectQuarkCookies()
                                        } else {
                                            inspectBaiduPage(view, url)
                                        }
                                    }
                                }
                                loadUrl(provider.startUrl)
                            }
                        }
                    )
                }

                HorizontalDivider()

                // 底部状态确认与挂载栏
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

                    if (provider == CloudLoginProvider.BAIDU && showManualTokenInput) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            OutlinedTextField(
                                value = manualTokenDraft,
                                onValueChange = { manualTokenDraft = it },
                                label = { Text("粘贴 refresh_token") },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                            Button(
                                onClick = {
                                    val tok = OpenListLocalApiClient.extractBaiduRefreshToken(manualTokenDraft)
                                    if (tok != null) {
                                        onCredentialCaptured(tok)
                                    } else {
                                        statusTip = "未识别到有效的 refresh_token，请确认已完整复制"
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

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Button(
                            onClick = {
                                capturedCredential?.let { onCredentialCaptured(it) }
                            },
                            enabled = capturedCredential != null,
                            modifier = Modifier.weight(1f).heightIn(min = 40.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                        ) {
                            Text(
                                text = if (capturedCredential != null) "检测到已登录，点击完成挂载" else "等待登录完成…",
                                maxLines = 1,
                                softWrap = false,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        if (provider == CloudLoginProvider.BAIDU) {
                            OutlinedButton(
                                onClick = { showManualTokenInput = !showManualTokenInput },
                                modifier = Modifier.heightIn(min = 40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    if (showManualTokenInput) "收起" else "粘贴Token",
                                    maxLines = 1,
                                    softWrap = false,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                        } else {
                            OutlinedButton(
                                onClick = { inspectQuarkCookies() },
                                modifier = Modifier.heightIn(min = 40.dp),
                                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 4.dp)
                            ) {
                                Text(
                                    "重新检测",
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
}
