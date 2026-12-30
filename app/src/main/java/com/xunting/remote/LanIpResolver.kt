package com.xunting.remote

/**
 * 候选网络接口快照（纯数据，便于 JVM 单元测试完整覆盖 VPN/蜂窝过滤逻辑）。
 */
data class LanInterfaceCandidate(
    val name: String,
    val isUp: Boolean = true,
    val isLoopback: Boolean = false,
    val isVirtual: Boolean = false,
    val isPointToPoint: Boolean = false,
    val ipv4Addresses: List<String> = emptyList()
)

/**
 * 局域网 IPv4 地址纯策略选择器：
 * - 严格排除 VPN / 虚拟隧道 / 容器虚拟网卡及蜂窝移动数据网卡；
 * - 仅接受 Wi-Fi / 有线以太网真实局域网接口上的 RFC 1918 私网 IPv4；
 * - 明确剔除回环、链路本地、CGNAT（100.64/10）、代理 FakeIP（198.18/15）与公网地址。
 */
object LanIpResolver {

    private val EXCLUDED_PREFIXES = listOf(
        // VPN / 虚拟隧道 / 容器虚拟接口
        "tun", "tap", "ppp", "wg", "utun", "ipsec", "vti", "xfrm",
        "tailscale", "wireguard", "openvpn", "clash", "mihomo", "sing",
        "dummy", "sit", "gre", "ip6tnl", "lo", "docker", "veth", "virbr",
        "p2p", "bt-pan", "ap", "swlan",
        // 蜂窝移动数据接口
        "rmnet", "ccmni", "pdp", "wwan", "ril", "v4-rmnet", "v4-ccmni",
        "clat", "qmi", "mbim", "seth_lte", "epdg", "ims"
    )

    private val WIFI_PREFIXES = listOf("wlan", "wifi", "wl")
    private val ETHERNET_PREFIXES = listOf("eth", "en", "usb", "rndis")

    /** 判断网卡名称是否属于 VPN / 虚拟隧道 / 蜂窝移动数据黑名单。 */
    fun isExcludedInterfaceName(name: String): Boolean {
        val clean = name.trim().lowercase()
        if (clean.isEmpty()) return true
        return EXCLUDED_PREFIXES.any { clean.startsWith(it) }
    }

    /**
     * 局域网接口优先级：Wi-Fi = 2，有线以太网 = 1，其余（含黑名单或未知接口）= 0。
     */
    fun interfacePriority(name: String): Int {
        val clean = name.trim().lowercase()
        if (isExcludedInterfaceName(clean)) return 0
        return when {
            WIFI_PREFIXES.any { clean.startsWith(it) } -> 2
            ETHERNET_PREFIXES.any { clean.startsWith(it) } -> 1
            else -> 0
        }
    }

    /**
     * 局域网 RFC 1918 IPv4 优先级：
     * 192.168/16 = 3，172.16/12 = 2，10/8 = 1，其余（含 127、169.254、100.64/10、198.18/15、公网）= 0。
     */
    fun lanIpv4Priority(ip: String): Int {
        val parts = ip.trim().split('.')
        if (parts.size != 4) return 0
        val octets = IntArray(4)
        for (i in 0..3) {
            val part = parts[i]
            if (part.isEmpty() || part.length > 3 || !part.all { it.isDigit() }) return 0
            val value = part.toIntOrNull() ?: return 0
            if (value !in 0..255) return 0
            octets[i] = value
        }
        val a = octets[0]
        val b = octets[1]
        return when {
            a == 127 -> 0
            a == 169 && b == 254 -> 0
            a == 100 && b in 64..127 -> 0
            a == 198 && b in 18..19 -> 0
            a >= 224 -> 0
            a == 192 && b == 168 -> 3
            a == 172 && b in 16..31 -> 2
            a == 10 -> 1
            else -> 0
        }
    }

    fun isValidLanIpv4(ip: String): Boolean = lanIpv4Priority(ip) > 0

    /**
     * 从候选网卡列表中选出最优真实局域网 IPv4（按接口优先级降序、网段优先级降序）。
     */
    fun selectBestLanIpv4(candidates: List<LanInterfaceCandidate>): String? {
        var bestIp: String? = null
        var bestIfacePrio = 0
        var bestIpPrio = 0

        for (candidate in candidates) {
            if (!candidate.isUp || candidate.isLoopback || candidate.isVirtual || candidate.isPointToPoint) {
                continue
            }
            val ifacePrio = interfacePriority(candidate.name)
            if (ifacePrio <= 0) continue

            for (rawIp in candidate.ipv4Addresses) {
                val ip = rawIp.trim()
                val ipPrio = lanIpv4Priority(ip)
                if (ipPrio <= 0) continue
                if (ifacePrio > bestIfacePrio || (ifacePrio == bestIfacePrio && ipPrio > bestIpPrio)) {
                    bestIfacePrio = ifacePrio
                    bestIpPrio = ipPrio
                    bestIp = ip
                }
            }
        }
        return bestIp
    }
}
