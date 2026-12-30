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
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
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
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens
import kotlinx.coroutines.delay

/**
 * 应用内全屏 OpenList 管理页（炉边 Hearth 风格）：
 * - 不再跳外部浏览器，熏听机保持前台，内嵌 libopenlist.so 不被系统冻结；
 * - WebView 显式 MATCH_PARENT + JS/DOM Storage + 宽视口 + Cookie 持久化，避免 SPA 白屏与登录 token 丢失；
 * - 严格匹配本机 OpenList 同源且拿到托管 Token 时执行单次注入免登并进入 /@manage（防失效死循环）；
 * - 保留顶栏 Hearth 风格「复制密码」「刷新」「外部打开」兜底，获取 Token 失败或停留登录页均可一键粘贴；
 * - 返回手势优先 WebView 历史返回，回到首页后再关闭弹窗。
 */
@SuppressLint("SetJavaScriptEnabled")
@Composable
fun OpenListAdminWebViewDialog(
    managedPassword: String,
    onDismiss: () -> Unit,
    onEnsureOpenListStarted: () -> Unit,
    awaitOpenListReady: suspend () -> Boolean,
    fetchManagedToken: suspend () -> String? = { null }
) {
    val context = LocalContext.current
    val clipboard = LocalClipboardManager.current
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val adminUrl = remember { OpenListAdminPagePolicy.normalizeAdminUrl() }

    var webViewRef by remember { mutableStateOf<WebView?>(null) }
    var webViewReady by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var loadProgress by remember { mutableIntStateOf(0) }
    var loadError by remember { mutableStateOf<String?>(null) }
    var reloadNonce by remember { mutableIntStateOf(0) }
    var noticeText by remember { mutableStateOf<String?>(null) }
    var noticeNonce by remember { mutableIntStateOf(0) }
    var resolvedToken by remember { mutableStateOf<String?>(null) }
    var tokenInjectedOnce by remember { mutableStateOf(false) }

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
            loadError = "本机 OpenList 尚未就绪，请点击「重新加载」重试"
            return@LaunchedEffect
        }
        if (!tokenInjectedOnce && resolvedToken.isNullOrBlank()) {
            resolvedToken = runCatching { fetchManagedToken() }.getOrNull()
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
        Column(
            modifier = Modifier
                .fillMaxSize()
                .background(colors.background)
                .statusBarsPadding()
                .navigationBarsPadding()
                .imePadding()
        ) {
            // Hearth 单行顶栏（关闭 / 标题 / 复制密码 / 刷新 / 外部打开）
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(min = 54.dp)
                    .background(colors.background)
                    .padding(horizontal = XuntingDimens.PageHorizontal, vertical = 8.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, extended.line, CircleShape)
                        .clickable(onClick = onDismiss),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Close,
                        contentDescription = "关闭 OpenList 管理页",
                        tint = colors.onSurface,
                        modifier = Modifier.size(17.dp)
                    )
                }
                Text(
                    text = OpenListAdminPagePolicy.ADMIN_TITLE,
                    modifier = Modifier.weight(1f),
                    fontSize = 16.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                HearthPillButton(
                    text = "复制密码",
                    onClick = { copyManagedPassword() },
                    variant = HearthButtonVariant.Tonal,
                    height = 32.dp,
                    fontSize = 12f,
                    horizontalPadding = 10.dp
                )
                SettingsRefreshIconButton(
                    contentDescription = "刷新 OpenList 管理页",
                    refreshing = loading,
                    onClick = { refreshPage() },
                    size = 32.dp,
                    iconSize = 15.dp
                )
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, extended.line, CircleShape)
                        .clickable(onClick = { openExternally() }),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Share,
                        contentDescription = "在外部浏览器打开",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(15.dp)
                    )
                }
            }
            HorizontalDivider(thickness = 1.dp, color = extended.line)

            noticeText?.let { message ->
                HearthNoticeBanner(
                    text = message,
                    tone = HearthChipTone.AccentSoft,
                    icon = HearthIcons.Info,
                    modifier = Modifier.padding(horizontal = XuntingDimens.PageHorizontal, vertical = 8.dp)
                )
            }

            if (loading) {
                val fraction = (loadProgress / 100f).coerceIn(0.08f, 1f)
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(2.dp)
                        .background(extended.surface3)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxHeight()
                            .fillMaxWidth(fraction)
                            .background(colors.primary)
                    )
                }
            }

            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxWidth()
            ) {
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
                                    val tokenToInject = resolvedToken
                                    if (OpenListAdminPagePolicy.shouldInjectManagedToken(
                                            currentUrl = url,
                                            managedToken = tokenToInject,
                                            alreadyInjected = tokenInjectedOnce
                                        )
                                    ) {
                                        val script = OpenListAdminPagePolicy.buildTokenInjectionScript(tokenToInject!!)
                                        if (script != null) {
                                            tokenInjectedOnce = true
                                            view?.evaluateJavascript(script, null)
                                        }
                                    }
                                }

                                override fun onReceivedError(
                                    view: WebView?,
                                    request: WebResourceRequest?,
                                    error: WebResourceError?
                                ) {
                                    if (request?.isForMainFrame != true) return
                                    loading = false
                                    val desc = error?.description?.toString().orEmpty().take(80)
                                    loadError = "管理页加载失败${if (desc.isBlank()) "" else "：$desc"}，请点击「重新加载」重试"
                                }
                            }
                            webViewRef = this
                            webViewReady = true
                            // 由 LaunchedEffect 等待 OpenList 就绪并尝试获取托管 Token 后 loadUrl
                        }
                    },
                    update = { wv -> webViewRef = wv }
                )

                if (loading && loadProgress == 0 && loadError == null) {
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.background),
                        contentAlignment = Alignment.Center
                    ) {
                        HearthSurfaceCard(
                            modifier = Modifier
                                .padding(horizontal = 32.dp)
                                .widthIn(max = 320.dp),
                            cornerRadius = 20.dp
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 24.dp, vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(10.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(CircleShape)
                                        .background(colors.primaryContainer),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = HearthIcons.Cloud,
                                        contentDescription = null,
                                        tint = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Text(
                                    text = "正在连接本机 OpenList…",
                                    fontSize = 15.sp,
                                    fontWeight = FontWeight.SemiBold,
                                    color = colors.onSurface,
                                    textAlign = TextAlign.Center
                                )
                                Text(
                                    text = "已就绪后将自动免填密码进入管理页",
                                    fontSize = 12.5.sp,
                                    color = extended.ink3,
                                    textAlign = TextAlign.Center
                                )
                            }
                        }
                    }
                }

                loadError?.let { error ->
                    Box(
                        modifier = Modifier
                            .fillMaxSize()
                            .background(colors.background),
                        contentAlignment = Alignment.Center
                    ) {
                        HearthSurfaceCard(
                            modifier = Modifier
                                .padding(horizontal = 28.dp)
                                .widthIn(max = 340.dp),
                            cornerRadius = 20.dp
                        ) {
                            Column(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 22.dp, vertical = 22.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                                verticalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                Box(
                                    modifier = Modifier
                                        .size(44.dp)
                                        .clip(RoundedCornerShape(14.dp))
                                        .background(extended.dangerSoft),
                                    contentAlignment = Alignment.Center
                                ) {
                                    Icon(
                                        imageVector = HearthIcons.AlertCircle,
                                        contentDescription = null,
                                        tint = colors.error,
                                        modifier = Modifier.size(22.dp)
                                    )
                                }
                                Text(
                                    text = error,
                                    fontSize = 13.5.sp,
                                    lineHeight = 20.sp,
                                    color = colors.onSurfaceVariant,
                                    textAlign = TextAlign.Center
                                )
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    HearthPillButton(
                                        text = "复制密码",
                                        onClick = { copyManagedPassword() },
                                        variant = HearthButtonVariant.Secondary,
                                        height = 42.dp,
                                        modifier = Modifier.weight(1f)
                                    )
                                    HearthPillButton(
                                        text = "重新加载",
                                        onClick = { refreshPage() },
                                        variant = HearthButtonVariant.Primary,
                                        height = 42.dp,
                                        modifier = Modifier.weight(1f)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
