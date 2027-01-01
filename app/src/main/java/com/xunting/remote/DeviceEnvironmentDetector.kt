package com.xunting.remote

import android.content.Context
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.wifi.WifiInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import java.net.Inet4Address

/**
 * 播放端所处网络环境（仅做只读状态检测，不影响任何播控参数）
 */
enum class DeviceEnv(val label: String) {
    HOME_WIFI("居家 Wi-Fi"),
    OUTSIDE_WIFI("外出 Wi-Fi"),
    CELLULAR("移动网络"),
    WIFI_UNSET("Wi-Fi（未设居家）"),
    OFFLINE("未联网")
}

/**
 * 已保存的居家网络指纹（四个字段任一有效非空即视为已配置居家网络）
 */
data class HomeNetworkFingerprint(
    val ssid: String = "",
    val bssid: String = "",
    val gatewayIp: String = "",
    val subnetPrefix: String = ""
) {
    val isConfigured: Boolean
        get() = DeviceEnvironmentPolicy.isHomeNetworkConfigured(
            ssid = ssid,
            bssid = bssid,
            gatewayIp = gatewayIp,
            subnetPrefix = subnetPrefix
        )
}

/** 从当前连接采集到的 Wi-Fi 指纹（供 SET_CURRENT_NETWORK_AS_HOME 落盘） */
data class WifiFingerprint(
    val ssid: String,
    val bssid: String,
    val gatewayIp: String,
    val subnetPrefix: String
)

/**
 * 运行时观测到的网络原始信息（纯数据，便于纯策略单测）
 */
data class NetworkObservation(
    val hasActiveNetwork: Boolean = false,
    val isWifi: Boolean = false,
    val isCellular: Boolean = false,
    val ssid: String? = null,
    val bssid: String? = null,
    val gatewayIp: String? = null,
    val subnetPrefix: String? = null
)

/**
 * 遥测上报用的网络环境快照
 */
data class DeviceEnvironmentSnapshot(
    val env: DeviceEnv = DeviceEnv.OFFLINE,
    val label: String = env.label,
    val currentWifiSsid: String = "",
    val currentSubnet: String = "",
    val currentBssid: String = "",
    val currentGatewayIp: String = "",
    val isHomeNetworkConfigured: Boolean = false
) {
    /** 关键展示字段去重键（用于避免相同展示状态重复触发遥测推送） */
    val displayKey: String
        get() = "$env|$label|$currentWifiSsid|$currentSubnet|$isHomeNetworkConfigured"
}

/**
 * 网络环境判定纯策略（无任何 Android 运行时依赖，便于 JUnit 单测完整覆盖）
 */
object DeviceEnvironmentPolicy {

    private const val UNKNOWN_SSID = "<unknown ssid>"
    private const val PLACEHOLDER_BSSID = "02:00:00:00:00:00"

    /**
     * 清洗 SSID：去除首尾双引号；`<unknown ssid>` / `0x...` / 空白均视作无效空字符串。
     */
    fun sanitizeSsid(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val unquoted = trimmed.removeSurrounding("\"").trim()
        if (unquoted.isEmpty()) return ""
        if (unquoted.equals(UNKNOWN_SSID, ignoreCase = true)) return ""
        if (unquoted.startsWith("0x", ignoreCase = true)) return ""
        return unquoted
    }

    /**
     * 清洗 BSSID：`02:00:00:00:00:00` / 空白视作无效空字符串。
     */
    fun sanitizeBssid(raw: String?): String {
        val trimmed = raw?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        if (trimmed.equals(PLACEHOLDER_BSSID, ignoreCase = true)) return ""
        return trimmed.uppercase()
    }

    /** 清洗网关地址：空白视作无效 */
    fun sanitizeGateway(raw: String?): String {
        val trimmed = raw?.trim()?.trim('"')?.trim().orEmpty()
        if (trimmed.isEmpty() || trimmed == "0.0.0.0") return ""
        return trimmed
    }

    /**
     * 规范化网段前缀：统一输出前 3 段 + `.x`（如 `192.168.124.x`）。
     * 兼容 `192.168.124.` / `192.168.124` / `192.168.124.x` / `192.168.124.55` / `192.168.124.0/24`。
     */
    fun normalizeSubnetPrefix(raw: String?): String {
        val trimmed = raw?.trim()?.trim('"')?.trim().orEmpty()
        if (trimmed.isEmpty()) return ""
        val core = trimmed.substringBefore('/').trim().trimEnd('.')
        if (core.isEmpty()) return ""
        val parts = core.split('.')
        if (parts.size >= 3) {
            val octets = parts.take(3).mapNotNull { it.toIntOrNull() }
            if (octets.size == 3 && octets.all { it in 0..255 }) {
                return "${octets[0]}.${octets[1]}.${octets[2]}.x"
            }
        }
        return trimmed
    }

    fun isHomeNetworkConfigured(
        ssid: String?,
        bssid: String?,
        gatewayIp: String?,
        subnetPrefix: String?
    ): Boolean = sanitizeSsid(ssid).isNotEmpty() ||
        sanitizeBssid(bssid).isNotEmpty() ||
        sanitizeGateway(gatewayIp).isNotEmpty() ||
        normalizeSubnetPrefix(subnetPrefix).isNotEmpty()

    fun isHomeNetworkConfigured(home: HomeNetworkFingerprint): Boolean = isHomeNetworkConfigured(
        ssid = home.ssid,
        bssid = home.bssid,
        gatewayIp = home.gatewayIp,
        subnetPrefix = home.subnetPrefix
    )

    fun evaluate(observation: NetworkObservation, home: HomeNetworkFingerprint): DeviceEnvironmentSnapshot {
        val cleanSsid = sanitizeSsid(observation.ssid)
        val cleanBssid = sanitizeBssid(observation.bssid)
        val cleanGateway = sanitizeGateway(observation.gatewayIp)
        val cleanSubnet = normalizeSubnetPrefix(observation.subnetPrefix)

        val homeSsid = sanitizeSsid(home.ssid)
        val homeBssid = sanitizeBssid(home.bssid)
        val homeGateway = sanitizeGateway(home.gatewayIp)
        val homeSubnet = normalizeSubnetPrefix(home.subnetPrefix)
        val configured = isHomeNetworkConfigured(home)

        val onWifi = observation.hasActiveNetwork && observation.isWifi
        val env = when {
            !observation.hasActiveNetwork || (!observation.isWifi && !observation.isCellular) -> DeviceEnv.OFFLINE
            observation.isCellular && !observation.isWifi -> DeviceEnv.CELLULAR
            observation.isWifi -> {
                if (!configured) {
                    DeviceEnv.WIFI_UNSET
                } else if (matchesHome(
                        currentSsid = cleanSsid,
                        currentBssid = cleanBssid,
                        currentGateway = cleanGateway,
                        currentSubnet = cleanSubnet,
                        homeSsid = homeSsid,
                        homeBssid = homeBssid,
                        homeGateway = homeGateway,
                        homeSubnet = homeSubnet
                    )
                ) {
                    DeviceEnv.HOME_WIFI
                } else {
                    DeviceEnv.OUTSIDE_WIFI
                }
            }
            else -> DeviceEnv.OFFLINE
        }

        return DeviceEnvironmentSnapshot(
            env = env,
            label = env.label,
            currentWifiSsid = if (onWifi) cleanSsid else "",
            currentSubnet = if (onWifi) cleanSubnet else "",
            currentBssid = if (onWifi) cleanBssid else "",
            currentGatewayIp = if (onWifi) cleanGateway else "",
            isHomeNetworkConfigured = configured
        )
    }

    private fun matchesHome(
        currentSsid: String,
        currentBssid: String,
        currentGateway: String,
        currentSubnet: String,
        homeSsid: String,
        homeBssid: String,
        homeGateway: String,
        homeSubnet: String
    ): Boolean {
        // 1) 优先匹配 BSSID（忽略大小写）或 SSID
        if (homeBssid.isNotEmpty() && currentBssid.isNotEmpty() &&
            homeBssid.equals(currentBssid, ignoreCase = true)
        ) {
            return true
        }
        if (homeSsid.isNotEmpty() && currentSsid.isNotEmpty() && homeSsid == currentSsid) {
            return true
        }
        // 2) 系统因未开定位返回未知 SSID/BSSID 时，降级用网关 + 网段（无需定位权限）匹配
        val homeHasGateway = homeGateway.isNotEmpty()
        val homeHasSubnet = homeSubnet.isNotEmpty()
        if (!homeHasGateway && !homeHasSubnet) return false
        val gatewayMatches = !homeHasGateway ||
            (currentGateway.isNotEmpty() && currentGateway == homeGateway)
        val subnetMatches = !homeHasSubnet ||
            (currentSubnet.isNotEmpty() && currentSubnet.equals(homeSubnet, ignoreCase = true))
        return gatewayMatches && subnetMatches
    }
}

/**
 * 播放端网络环境实时检测器：
 * 组合 ConnectivityManager.NetworkCallback + WifiManager + LinkProperties 只读采样，
 * 任何系统调用均以 runCatching 包裹，缺失定位/状态权限或 Android 8~15 差异下绝不崩溃。
 */
class DeviceEnvironmentDetector(private val context: Context) {

    companion object {
        private const val TAG = "DeviceEnvironmentDetector"
    }

    private val connectivityManager: ConnectivityManager? = runCatching {
        context.applicationContext.getSystemService(Context.CONNECTIVITY_SERVICE) as? ConnectivityManager
    }.getOrNull()

    private val wifiManager: WifiManager? = runCatching {
        context.applicationContext.getSystemService(Context.WIFI_SERVICE) as? WifiManager
    }.getOrNull()

    private val _snapshot = MutableStateFlow(DeviceEnvironmentSnapshot())
    val snapshot: StateFlow<DeviceEnvironmentSnapshot> = _snapshot.asStateFlow()

    @Volatile
    private var homeFingerprint: HomeNetworkFingerprint = HomeNetworkFingerprint()

    @Volatile
    private var networkCallbackRegistered: Boolean = false

    private val networkCallback = object : ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network) {
            refreshNow()
        }

        override fun onLost(network: Network) {
            refreshNow()
        }

        override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
            refreshNow()
        }

        override fun onLinkPropertiesChanged(network: Network, linkProperties: LinkProperties) {
            refreshNow()
        }
    }

    fun start() {
        val cm = connectivityManager
        if (cm != null && !networkCallbackRegistered) {
            runCatching {
                cm.registerDefaultNetworkCallback(networkCallback)
                networkCallbackRegistered = true
            }.onFailure {
                Log.w(TAG, "注册网络环境监听失败", it)
            }
        }
        refreshNow()
    }

    fun stop() {
        val cm = connectivityManager
        if (cm != null && networkCallbackRegistered) {
            runCatching { cm.unregisterNetworkCallback(networkCallback) }
            networkCallbackRegistered = false
        }
    }

    /** 更新已保存的居家网络指纹并立即重新判定 */
    fun updateHomeFingerprint(home: HomeNetworkFingerprint) {
        homeFingerprint = home
        refreshNow()
    }

    /** 立即重新读取当前网络状态并发布快照 */
    fun refreshNow() {
        val observation = runCatching { readCurrentObservation() }.getOrDefault(NetworkObservation())
        val next = DeviceEnvironmentPolicy.evaluate(observation, homeFingerprint)
        _snapshot.value = next
    }

    /**
     * 抓取当前连接 Wi-Fi 的指纹，供 SET_CURRENT_NETWORK_AS_HOME 使用。
     * 当前非 Wi-Fi 或四项全空时返回 null。
     */
    suspend fun captureCurrentWifiFingerprint(): WifiFingerprint? = withContext(Dispatchers.IO) {
        val observation = runCatching { readCurrentObservation() }.getOrDefault(NetworkObservation())
        if (!observation.hasActiveNetwork || !observation.isWifi) return@withContext null
        val ssid = DeviceEnvironmentPolicy.sanitizeSsid(observation.ssid)
        val bssid = DeviceEnvironmentPolicy.sanitizeBssid(observation.bssid)
        val gateway = DeviceEnvironmentPolicy.sanitizeGateway(observation.gatewayIp)
        val subnet = DeviceEnvironmentPolicy.normalizeSubnetPrefix(observation.subnetPrefix)
        if (ssid.isEmpty() && bssid.isEmpty() && gateway.isEmpty() && subnet.isEmpty()) {
            return@withContext null
        }
        WifiFingerprint(
            ssid = ssid,
            bssid = bssid,
            gatewayIp = gateway,
            subnetPrefix = subnet
        )
    }

    private fun readCurrentObservation(): NetworkObservation {
        val cm = connectivityManager ?: return NetworkObservation()
        val activeNetwork = runCatching { cm.activeNetwork }.getOrNull() ?: return NetworkObservation()
        val capabilities = runCatching { cm.getNetworkCapabilities(activeNetwork) }.getOrNull()
            ?: return NetworkObservation(hasActiveNetwork = true)
        val isWifi = runCatching {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_WIFI)
        }.getOrDefault(false)
        val isCellular = runCatching {
            capabilities.hasTransport(NetworkCapabilities.TRANSPORT_CELLULAR)
        }.getOrDefault(false)

        val linkProperties = runCatching { cm.getLinkProperties(activeNetwork) }.getOrNull()
        val linkInfo = extractLinkPropertiesInfo(linkProperties)

        var ssid = ""
        var bssid = ""
        if (isWifi) {
            val wifiInfo = readWifiInfo(capabilities)
            ssid = runCatching { wifiInfo?.ssid }.getOrNull().orEmpty()
            bssid = runCatching { wifiInfo?.bssid }.getOrNull().orEmpty()
        }

        return NetworkObservation(
            hasActiveNetwork = true,
            isWifi = isWifi,
            isCellular = isCellular,
            ssid = ssid,
            bssid = bssid,
            gatewayIp = linkInfo.first,
            subnetPrefix = linkInfo.second
        )
    }

    @Suppress("DEPRECATION")
    private fun readWifiInfo(capabilities: NetworkCapabilities?): WifiInfo? {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            val fromCaps = runCatching { capabilities?.transportInfo as? WifiInfo }.getOrNull()
            if (fromCaps != null) return fromCaps
        }
        return runCatching { wifiManager?.connectionInfo }.getOrNull()
    }

    /**
     * 从 LinkProperties 提取 IPv4 默认路由网关与 IPv4 前 3 段网段前缀（无需任何定位权限）。
     */
    private fun extractLinkPropertiesInfo(linkProperties: LinkProperties?): Pair<String, String> {
        if (linkProperties == null) return "" to ""
        var gatewayIp = ""
        runCatching {
            for (route in linkProperties.routes) {
                if (!route.isDefaultRoute) continue
                val gateway = route.gateway
                if (gateway is Inet4Address && !gateway.isLoopbackAddress) {
                    val host = gateway.hostAddress
                    if (!host.isNullOrBlank()) {
                        gatewayIp = host
                        break
                    }
                }
            }
        }
        var subnetPrefix = ""
        runCatching {
            val ipv4 = linkProperties.linkAddresses
                .mapNotNull { it.address }
                .firstOrNull { it is Inet4Address && !it.isLoopbackAddress } as? Inet4Address
            if (ipv4 != null) {
                subnetPrefix = DeviceEnvironmentPolicy.normalizeSubnetPrefix(ipv4.hostAddress)
            }
        }
        return gatewayIp to subnetPrefix
    }
}
