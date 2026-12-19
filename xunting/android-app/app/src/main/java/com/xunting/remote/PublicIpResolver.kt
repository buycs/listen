package com.xunting.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.util.Log
import com.xunting.BuildConfig
import com.xunting.data.prefs.XuntingPreferences
import com.xunting.diagnostics.DiagnosticsSanitizer
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 播放端公网出口 IP 轻量探测与缓存器：
 * - 仅在 App 启动及网络状态变化（特别是 Wi-Fi 连上）时异步请求一次 `/cdn-cgi/trace`，严禁高频轮询；
 * - 优先请求已配置的 Cloudflare 远程控制域名下的 `/cdn-cgi/trace`，失败回退 `https://1.1.1.1/cdn-cgi/trace`；
 * - 探测失败时置空缓存，绝不影响播放与 MQTT 主流程。
 */
class PublicIpResolver(
    private val context: Context,
    private val scope: CoroutineScope,
    private val prefs: XuntingPreferences,
    private val onNetworkTelemetryChanged: () -> Unit
) {
    companion object {
        private const val TAG = "PublicIpResolver"
        const val FALLBACK_TRACE_URL = "https://1.1.1.1/cdn-cgi/trace"
        private const val TRACE_PATH = "/cdn-cgi/trace"

        /** 从 Cloudflare `/cdn-cgi/trace` 纯文本中提取 `ip=` 后的出口 IP */
        fun parseTraceIp(body: String?): String {
            if (body.isNullOrBlank()) return ""
            val line = body.lineSequence()
                .map { it.trim() }
                .firstOrNull { it.startsWith("ip=", ignoreCase = true) }
                ?: return ""
            val ip = line.substringAfter('=').trim()
            return if (isValidIpLiteral(ip)) ip else ""
        }

        /** 根据远程控制基础域名构造优先探测的 `/cdn-cgi/trace` 地址列表 */
        fun buildTraceUrls(remoteBaseUrl: String?): List<String> {
            val urls = mutableListOf<String>()
            val base = remoteBaseUrl?.trim()?.trimEnd('/').orEmpty()
            if (base.startsWith("https://", ignoreCase = true)) {
                urls.add("$base$TRACE_PATH")
            }
            if (FALLBACK_TRACE_URL !in urls) {
                urls.add(FALLBACK_TRACE_URL)
            }
            return urls
        }

        private fun isValidIpLiteral(ip: String): Boolean {
            if (ip.isBlank() || ip.length > 64) return false
            if (ip.any { it.isWhitespace() }) return false
            return ip.contains('.') || ip.contains(':')
        }
    }

    private val client = OkHttpClient.Builder()
        .connectTimeout(4, TimeUnit.SECONDS)
        .readTimeout(4, TimeUnit.SECONDS)
        .callTimeout(6, TimeUnit.SECONDS)
        .retryOnConnectionFailure(false)
        .build()

    @Volatile
    private var cachedIp: String = ""

    private val refreshing = AtomicBoolean(false)
    private val started = AtomicBoolean(false)

    fun currentPublicIp(): String = cachedIp

    /** 启动一次初始探测并监听网络切换 */
    fun start() {
        if (!started.compareAndSet(false, true)) return
        refreshAsync("app_start")
        registerNetworkCallback()
    }

    /** 异步刷新一次出口 IP，并发调用自动合并 */
    fun refreshAsync(reason: String) {
        if (!refreshing.compareAndSet(false, true)) return
        scope.launch(Dispatchers.IO) {
            try {
                // 与配对码 / 局域网服务同一口径：手动填写 > 内置默认公网地址，优先经同一公网域名探测出口 IP
                val remoteBaseUrl = runCatching {
                    com.xunting.data.prefs.XuntingPreferences.resolveEffectivePublicWebUrl(
                        configured = prefs.getSettings().publicWebBaseUrl
                    )
                }.getOrDefault("")
                val urls = buildTraceUrls(remoteBaseUrl)
                var resolved = ""
                for (url in urls) {
                    resolved = fetchTraceIp(url)
                    if (resolved.isNotBlank()) break
                }
                val previous = cachedIp
                cachedIp = resolved
                if (resolved != previous) {
                    if (BuildConfig.DEBUG) {
                        Log.i(
                            TAG,
                            "出口 IP 更新($reason): ${DiagnosticsSanitizer.maskIpAddress(resolved.ifBlank { "<empty>" })}"
                        )
                    }
                    onNetworkTelemetryChanged()
                }
            } catch (t: Throwable) {
                Log.w(TAG, "探测公网出口 IP 异常($reason): ${t.message}")
                val previous = cachedIp
                cachedIp = ""
                if (previous.isNotBlank()) {
                    onNetworkTelemetryChanged()
                }
            } finally {
                refreshing.set(false)
            }
        }
    }

    private fun fetchTraceIp(url: String): String {
        return runCatching {
            val req = Request.Builder()
                .url(url)
                .header("Cache-Control", "no-cache")
                .get()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@runCatching ""
                parseTraceIp(resp.body?.string())
            }
        }.getOrDefault("")
    }

    private fun registerNetworkCallback() {
        runCatching {
            val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager ?: return
            cm.registerDefaultNetworkCallback(object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(network: Network) {
                    refreshAsync("network_available")
                    onNetworkTelemetryChanged()
                }

                override fun onCapabilitiesChanged(network: Network, caps: NetworkCapabilities) {
                    if (caps.hasTransport(NetworkCapabilities.TRANSPORT_WIFI) && cachedIp.isBlank()) {
                        refreshAsync("wifi_capabilities")
                    }
                }

                override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
                    // 路由器重新分配局域网 IP 时立即刷新一次遥测
                    onNetworkTelemetryChanged()
                }

                override fun onLost(network: Network) {
                    cachedIp = ""
                    onNetworkTelemetryChanged()
                }
            })
        }.onFailure {
            Log.w(TAG, "注册网络状态监听失败: ${it.message}")
        }
    }
}
