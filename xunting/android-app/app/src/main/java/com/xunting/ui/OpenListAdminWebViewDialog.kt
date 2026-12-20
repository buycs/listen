package com.xunting.ui

import android.annotation.SuppressLint
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebChromeClient
import android.webkit.WebResourceError
import android.webkit.WebResourceRequest
import android.webkit.WebSettings
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import kotlinx.coroutines.delay

/**
 * 应用内全屏 OpenList 管理页：
 * - 不再跳外部浏览器，熏听机保持前台，内嵌 libopenlist.so 不被系统冻结；
 * - WebView 显式 MATCH_PARENT + JS/DOM Storage + 宽视口 + Cookie 持久化，避免 SPA 白屏与登录 token 丢失；
 * - 顶栏保留关闭、刷新、复制托管管理密码（提示账号 admin）与外部打开兜底；
 * - 返回手势优先 WebView 历史返回，回到首页后再关闭弹窗。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OpenListAdminWebViewDialog(
    managedPassword: String,
    onDismiss: () -> Unit,
    onEnsureOpenListStarted: () -> Unit,
    awaitOpenListReady: suspend () -> Boolean
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val adminUrl = remember { OpenListAdminPagePolicy.normalizeAdminUrl() }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewReady by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var noticeText by remember { mutableStateOf<String?>(null) }
    var noticeNonce by remember { mutableIntStateOf(0) }

    fun notify(message: String) {
        noticeText = message
        noticeNonce += 1
    }

    fun handleBack() {
        val wv = webViewRef
        when (OpenListAdminPagePolicy.resolveBackAction(wv?.canGoBack() == true)) {
            OpenListAdminBackAction.WEBVIEW_GO_BACK -> wv?.goBack()
            OpenListAdminBackAction.CLOSE_DIALOG -> onDismiss()
        }
    }

    fun refreshPage() {
        onEnsureOpenListStarted()
        val wv = webViewRef
        if (wv == null) {
            reloadNonce += 1
        } else {
            loadError = null
            loading = true
            wv.loadUrl(adminUrl)
        }
    }

    fun copyManagedPassword() {
        when (val result = OpenListAdminPagePolicy.resolveCopyPassword(managedPassword)) {
            is OpenListAdminCopyPasswordResult.Copied -> {
                clipboard.setText(AnnotatedString(result.password))
                notify(result.toast)
            }
            is OpenListAdminCopyPasswordResult.Unavailable -> notify(result.toast)
        }
    }

    fun openExternally() {
        runCatching {
            val activity = context.findForegroundActivity()
            if (!BackupShareIntentFactory.isUsableForegroundActivity(activity)) {
                error("当前页面已不可用")
            }
            activity!!.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(adminUrl)))
        }.onFailure {
            notify("未找到可用浏览器，请手动访问 $adminUrl")
        }
    }

    LaunchedEffect(noticeNonce) {
        if (noticeText == null) return@LaunchedEffect
        delay(2400L)
        noticeText = null
    }

    LaunchedEffect(reloadNonce, webViewReady) {
        if (!webViewReady) return@LaunchedEffect
        val wv = webViewRef ?: return@LaunchedEffect
        onEnsureOpenListStarted()
        val ready = runCatching { awaitOpenListReady() }.getOrDefault(false)
        if (!ready) {
            loading = false
            loadError = "本机 OpenList 尚未就绪，请点击「刷新」重试"
            return@LaunchedEffect
        }
        loadError = null
        loading = true
        loadProgress = 0
        wv.loadUrl(adminUrl)
    }

    DisposableEffect(Unit) {
        onDispose {
            runCatching { CookieManager.getInstance().flush() }
            runCatching {
                webViewRef?.stopLoading()
                (webViewRef?.parent as? ViewGroup)?.removeView(webViewRef)
                webViewRef?.destroy()
                webViewRef = null
            }
        }
    }

    Dialog(
        onDismissRequest = { handleBack() },
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        BackHandler(enabled = true) { handleBack() }
        Surface(modifier = Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {
            Column(modifier = Modifier.fillMaxSize().imePadding()) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 4.dp, vertical = 2.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    IconButton(
                        onClick = onDismiss,
                        modifier = Modifier.size(38.dp)
                    ) {
                        Icon(
                            Icons.Default.Close,
                            contentDescription = "关闭 OpenList 管理页",
                            modifier = Modifier.size(20.dp)
                        )
                    }
                    Text(
                        text = OpenListAdminPagePolicy.ADMIN_TITLE,
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        modifier = Modifier.weight(1f).padding(horizontal = 2.dp)
                    )
                    TextButton(
                        onClick = { refreshPage() },
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            "刷新",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    TextButton(
                        onClick = { copyManagedPassword() },
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            "复制密码",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                    TextButton(
                        onClick = { openExternally() },
                        contentPadding = PaddingValues(horizontal = 5.dp, vertical = 2.dp),
                        modifier = Modifier.heightIn(min = 34.dp)
                    ) {
                        Text(
                            "外部打开",
                            style = MaterialTheme.typography.labelSmall,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
                HorizontalDivider()
                noticeText?.let { message ->
                    Surface(
                        color = MaterialTheme.colorScheme.primaryContainer,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Text(
                            text = message,
                            style = MaterialTheme.typography.labelMedium,
                            color = MaterialTheme.colorScheme.onPrimaryContainer,
                            modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
                if (loading) {
                    if (loadProgress in 1..99) {
                        LinearProgressIndicator(
                            progress = { loadProgress / 100f },
                            modifier = Modifier.fillMaxWidth()
                        )
                    } else {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
                    }
                }
                Box(modifier = Modifier.weight(1f).fillMaxWidth()) {
                    AndroidView(
                        modifier = Modifier.fillMaxSize(),
                        factory = { ctx ->
                            WebView(ctx).apply {
                                // Compose AndroidView 默认 WRAP_CONTENT 会让 100vh 计算为 0（SPA 白屏），必须显式 MATCH_PARENT
                                layoutParams = ViewGroup.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.MATCH_PARENT
                                )
                                val cm = CookieManager.getInstance()
                                cm.setAcceptCookie(true)
                                cm.setAcceptThirdPartyCookies(this, true)

                                settings.javaScriptEnabled = true
                                settings.domStorageEnabled = true
                                settings.useWideViewPort = true
                                settings.loadWithOverviewMode = true
                                settings.mixedContentMode = WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE
                                settings.setSupportZoom(true)
                                settings.builtInZoomControls = true
                                settings.displayZoomControls = false

                                webChromeClient = object : WebChromeClient() {
                                    override fun onProgressChanged(view: WebView?, newProgress: Int) {
                                        loadProgress = newProgress
                                    }
                                }
                                webViewClient = object : WebViewClient() {
                                    override fun onPageStarted(view: WebView?, url: String?, favicon: Bitmap?) {
                                        loading = true
                                        loadError = null
                                    }

                                    override fun onPageFinished(view: WebView?, url: String?) {
                                        loading = false
                                        loadProgress = 100
                                        runCatching { CookieManager.getInstance().flush() }
                                    }

                                    override fun onReceivedError(
                                        view: WebView?,
                                        request: WebResourceRequest?,
                                        error: WebResourceError?
                                    ) {
                                        if (request?.isForMainFrame != true) return
                                        loading = false
                                        val desc = error?.description?.toString().orEmpty().take(80)
                                        loadError = "管理页加载失败${if (desc.isBlank()) "" else "：$desc"}，请点击「刷新」重试"
                                    }
                                }
                                webViewRef = this
                                webViewReady = true
                                // 由 LaunchedEffect 等待 OpenList 就绪后 loadUrl
                            }
                        },
                        update = { wv -> webViewRef = wv }
                    )

                    if (loading && loadProgress == 0 && loadError == null) {
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                CircularProgressIndicator(modifier = Modifier.size(24.dp), strokeWidth = 2.dp)
                                Text(
                                    text = "正在打开 OpenList 管理页…",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                        }
                    }
                    loadError?.let { error ->
                        Box(
                            modifier = Modifier
                                .fillMaxSize()
                                .background(MaterialTheme.colorScheme.background),
                            contentAlignment = Alignment.Center
                        ) {
                            Column(
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp),
                                modifier = Modifier.padding(24.dp)
                            ) {
                                Text(
                                    text = error,
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.error
                                )
                                Button(onClick = { refreshPage() }) { Text("重试") }
                            }
                        }
                    }
                }
            }
        }
    }
}
