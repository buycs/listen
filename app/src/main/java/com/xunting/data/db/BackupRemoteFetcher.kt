package com.xunting.data.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.Dns
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.Inet4Address
import java.net.Inet6Address
import java.net.InetAddress
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 网络恢复 JSON 下载器（纯 JVM 可测）：
 * - 严格校验 http:// 或 https:// 协议与合法公网 host；
 * - 防 SSRF：拦截本机回环、链路本地、通配、私有网段与 CGNAT/ULA 地址（含字面量、DNS 解析与每次重定向）；
 * - 限制超时（连接 10s / 读取 15s / 总计 25s）与最大重定向跳数（5）；
 * - 限制响应体大小上限 5MB（兼顾 Content-Length 与 Chunked 流式字节计数）；
 * - 所有异常转换为清晰的中文提示。
 */
class BackupRemoteFetcher(
    private val client: OkHttpClient = defaultClient()
) {
    /**
     * 安全 DNS 解析器：拒绝任何解析到本机回环、链路本地、通配、私有网段或保留段的域名，防止 DNS SSRF。
     */
    class SafePublicDns(
        private val delegate: Dns = Dns.SYSTEM
    ) : Dns {
        override fun lookup(hostname: String): List<InetAddress> {
            val addresses = delegate.lookup(hostname)
            if (addresses.isEmpty()) {
                throw UnknownHostException("无法解析域名: $hostname")
            }
            for (addr in addresses) {
                if (isRestrictedAddress(addr)) {
                    throw IllegalArgumentException(RESTRICTED_ADDRESS_MESSAGE)
                }
            }
            return addresses
        }
    }

    companion object {
        const val MAX_REMOTE_BACKUP_BYTES: Int = 5 * 1024 * 1024
        const val CONNECT_TIMEOUT_SEC: Long = 10L
        const val READ_TIMEOUT_SEC: Long = 15L
        const val CALL_TIMEOUT_SEC: Long = 25L
        const val MAX_REDIRECTS: Int = 5
        const val RESTRICTED_ADDRESS_MESSAGE: String = "不支持访问本机或局域网地址"

        private val REDIRECT_STATUS_CODES = setOf(301, 302, 303, 307, 308)
        private val IPV4_DECIMAL_RE = Regex("^(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})\\.(\\d{1,3})$")
        private val NUMERIC_OR_ENCODED_HOST_RE = Regex("^(?:\\d+|0[xX][0-9a-fA-F]+)$")
        private val AMBIGUOUS_IPV4_PART_RE = Regex("^(?:0\\d+|0[xX][0-9a-fA-F]+|\\d+)$")

        /** 基于现有 OkHttpClient（可选）派生带超时控制、防 SSRF DNS 与关闭自动重定向的实例 */
        fun defaultClient(base: OkHttpClient? = null): OkHttpClient {
            val builder = base?.newBuilder() ?: OkHttpClient.Builder()
            return builder
                .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
                .dns(SafePublicDns())
                .followRedirects(false)
                .followSslRedirects(false)
                .build()
        }

        /** 判断 IP 地址是否属于禁止访问的回环 / 链路本地 / 通配 / 私有 / 多播 / CGNAT / ULA 地址 */
        fun isRestrictedAddress(address: InetAddress): Boolean {
            if (address.isLoopbackAddress ||
                address.isLinkLocalAddress ||
                address.isAnyLocalAddress ||
                address.isSiteLocalAddress ||
                address.isMulticastAddress
            ) {
                return true
            }
            val bytes = address.address
            if (address is Inet4Address && bytes.size == 4) {
                val b0 = bytes[0].toInt() and 0xFF
                val b1 = bytes[1].toInt() and 0xFF
                // 0.0.0.0/8 本网络保留段
                if (b0 == 0) return true
                // 100.64.0.0/10 运营商级 NAT（CGNAT）
                if (b0 == 100 && (b1 and 0xC0) == 64) return true
                // 198.18.0.0/15 基准测试保留段
                if (b0 == 198 && (b1 == 18 || b1 == 19)) return true
            } else if (address is Inet6Address && bytes.size == 16) {
                val b0 = bytes[0].toInt() and 0xFF
                // fc00::/7 唯一本地地址（ULA）
                if ((b0 and 0xFE) == 0xFC) return true
            }
            return false
        }

        /**
         * 纯字符串解析 IPv4 / IPv6 字面量（不触发 DNS 查询，避免无网或测试环境下阻塞）。
         * 非字面量域名返回 null。
         */
        fun parseIpLiteralOrNull(rawHost: String): InetAddress? {
            val host = rawHost.trim().removePrefix("[").removeSuffix("]")
            if (host.isEmpty()) return null
            val v4Match = IPV4_DECIMAL_RE.matchEntire(host)
            if (v4Match != null) {
                val octets = ByteArray(4)
                for (i in 0 until 4) {
                    val part = v4Match.groupValues[i + 1]
                    val value = part.toIntOrNull() ?: return null
                    if (value !in 0..255) return null
                    octets[i] = value.toByte()
                }
                return runCatching { InetAddress.getByAddress(octets) }.getOrNull()
            }
            if (host.contains(':')) {
                val rawBytes = parseIpv6BytesOrNull(host) ?: return null
                return runCatching { InetAddress.getByAddress(rawBytes) }.getOrNull()
            }
            return null
        }

        /** 解析标准 IPv6（含 :: 压缩及尾缀 IPv4-mapped 形式）为 16 字节数组 */
        private fun parseIpv6BytesOrNull(input: String): ByteArray? {
            val zoneCut = input.substringBefore('%')
            val hasIpv4Tail = zoneCut.contains('.')
            val v6Part: String
            val tailBytes: ByteArray?
            if (hasIpv4Tail) {
                val lastColon = zoneCut.lastIndexOf(':')
                if (lastColon < 0) return null
                v6Part = zoneCut.substring(0, lastColon + 1) + "0:0"
                val v4Text = zoneCut.substring(lastColon + 1)
                val v4Match = IPV4_DECIMAL_RE.matchEntire(v4Text) ?: return null
                tailBytes = ByteArray(4) { i ->
                    val v = v4Match.groupValues[i + 1].toIntOrNull() ?: return null
                    if (v !in 0..255) return null
                    v.toByte()
                }
            } else {
                v6Part = zoneCut
                tailBytes = null
            }

            val doubleColonParts = v6Part.split("::")
            if (doubleColonParts.size > 2) return null
            val left = if (doubleColonParts[0].isEmpty()) emptyList() else doubleColonParts[0].split(':')
            val right = if (doubleColonParts.size == 2 && doubleColonParts[1].isNotEmpty()) {
                doubleColonParts[1].split(':')
            } else {
                emptyList()
            }
            val groups = if (doubleColonParts.size == 2) {
                val missing = 8 - left.size - right.size
                if (missing < 1) return null
                left + List(missing) { "0" } + right
            } else {
                if (left.size != 8) return null
                left
            }

            val bytes = ByteArray(16)
            for (i in 0 until 8) {
                val g = groups[i].toIntOrNull(16) ?: return null
                if (g !in 0..0xFFFF) return null
                bytes[i * 2] = ((g ushr 8) and 0xFF).toByte()
                bytes[i * 2 + 1] = (g and 0xFF).toByte()
            }
            if (tailBytes != null) {
                for (i in 0 until 4) {
                    bytes[12 + i] = tailBytes[i]
                }
            }
            return bytes
        }

        private fun isRestrictedHostname(host: String): Boolean {
            val lower = host.trim().trimEnd('.').lowercase()
            if (lower == "localhost" ||
                lower.endsWith(".localhost") ||
                lower.endsWith(".local") ||
                lower == "ip6-localhost" ||
                lower == "ip6-loopback"
            ) {
                return true
            }
            // 拦截纯十进制整数 / 十六进制伪装 IPv4（如 2130706433、0x7f000001）
            if (NUMERIC_OR_ENCODED_HOST_RE.matches(lower)) {
                return true
            }
            // 拦截含八进制/十六进制段的变形 IPv4（如 0177.0.0.1、0x7f.0.0.1）
            val labels = lower.split('.')
            if (labels.size in 2..4 && labels.all { AMBIGUOUS_IPV4_PART_RE.matches(it) }) {
                val hasNonCanonical = labels.size != 4 || labels.any {
                    it.startsWith("0x") || (it.length > 1 && it.startsWith("0"))
                }
                if (hasNonCanonical) return true
            }
            return false
        }

        /** 校验并规范化远程备份 URL：仅允许 http/https 且包含合法非内网/非回环 host */
        fun validateAndNormalizeUrl(rawUrl: String): String {
            val trimmed = rawUrl.trim()
            if (trimmed.isEmpty()) {
                throw IllegalArgumentException("请粘贴备份或分享链接")
            }
            if (trimmed.any { it == '\n' || it == '\r' || it == '\t' || it == ' ' }) {
                throw IllegalArgumentException("链接格式不对，请去掉多余空格或换行")
            }
            val lower = trimmed.lowercase()
            if (!lower.startsWith("http://") && !lower.startsWith("https://")) {
                throw IllegalArgumentException("链接格式不对，请使用 http:// 或 https:// 开头的地址")
            }
            val parsed = trimmed.toHttpUrlOrNull()
                ?: throw IllegalArgumentException("链接格式不对，请检查地址是否完整")
            val host = parsed.host
            if (host.isBlank()) {
                throw IllegalArgumentException("链接格式不对，缺少有效域名")
            }
            if (isRestrictedHostname(host)) {
                throw IllegalArgumentException(RESTRICTED_ADDRESS_MESSAGE)
            }
            val literalIp = parseIpLiteralOrNull(host)
            if (literalIp != null && isRestrictedAddress(literalIp)) {
                throw IllegalArgumentException(RESTRICTED_ADDRESS_MESSAGE)
            }
            return parsed.toString()
        }

        /** 受字节上限保护的 UTF-8 流读取（防止无 Content-Length 的大响应打爆内存） */
        fun readUtf8WithLimit(
            input: InputStream,
            maxBytes: Long = MAX_REMOTE_BACKUP_BYTES.toLong()
        ): String {
            val out = ByteArrayOutputStream()
            val buffer = ByteArray(16 * 1024)
            var total = 0L
            while (true) {
                val read = input.read(buffer)
                if (read < 0) break
                total += read
                if (total > maxBytes) {
                    throw IllegalArgumentException("备份文件超过 5MB 上限，已取消获取")
                }
                out.write(buffer, 0, read)
            }
            return out.toString(Charsets.UTF_8.name())
        }

        private fun friendlyHttpError(code: Int): String = when {
            code == 404 -> "找不到该链接对应的文件（404）"
            code == 401 || code == 403 -> "该链接无权访问（$code）"
            code in 500..599 -> "对方服务器暂时不可用（$code）"
            else -> "获取失败（$code）"
        }
    }

    /** 拉取远程备份 JSON 文本（显式校验每次重定向目标，防 SSRF）；失败时抛出友好文案异常 */
    suspend fun fetchJson(rawUrl: String): String = withContext(Dispatchers.IO) {
        var currentUrl = validateAndNormalizeUrl(rawUrl)
        var redirectCount = 0
        try {
            while (true) {
                val currentHttpUrl = currentUrl.toHttpUrlOrNull()
                    ?: throw IllegalArgumentException("链接格式不对，请检查地址是否完整")
                val request = Request.Builder()
                    .url(currentHttpUrl)
                    .header("Accept", "application/json, text/plain, */*")
                    .header("Cache-Control", "no-cache")
                    .get()
                    .build()

                var nextRedirectUrl: String? = null
                client.newCall(request).execute().use { response ->
                    if (response.code in REDIRECT_STATUS_CODES) {
                        val location = response.header("Location")?.trim().orEmpty()
                        if (location.isEmpty()) {
                            throw IOException("获取失败（${response.code}）")
                        }
                        if (redirectCount >= MAX_REDIRECTS) {
                            throw IOException("重定向次数过多，已取消获取")
                        }
                        val resolvedTarget = runCatching {
                            if (location.startsWith("http://", ignoreCase = true) ||
                                location.startsWith("https://", ignoreCase = true)
                            ) {
                                location
                            } else if (Regex("^[a-zA-Z][a-zA-Z0-9+.-]*:").containsMatchIn(location)) {
                                // 显式拦截 file://、ftp:// 等非 HTTP 协议跳转
                                location
                            } else {
                                currentHttpUrl.resolve(location)?.toString()
                                    ?: throw IllegalArgumentException("重定向地址格式无效")
                            }
                        }.getOrElse { err ->
                            throw (err as? IllegalArgumentException)
                                ?: IllegalArgumentException("重定向地址格式无效")
                        }
                        nextRedirectUrl = validateAndNormalizeUrl(resolvedTarget)
                        return@use
                    }

                    if (!response.isSuccessful) {
                        throw IOException(friendlyHttpError(response.code))
                    }
                    val body = response.body ?: throw IOException("链接返回内容为空，请检查地址")
                    val contentLength = body.contentLength()
                    if (contentLength > MAX_REMOTE_BACKUP_BYTES.toLong()) {
                        throw IllegalArgumentException("备份文件超过 5MB 上限，已取消获取")
                    }
                    return@withContext readUtf8WithLimit(body.byteStream(), MAX_REMOTE_BACKUP_BYTES.toLong())
                }

                if (nextRedirectUrl != null) {
                    redirectCount++
                    currentUrl = nextRedirectUrl!!
                }
            }
            @Suppress("UNREACHABLE_CODE")
            error("unreachable")
        } catch (ce: CancellationException) {
            throw ce
        } catch (e: IllegalArgumentException) {
            throw e
        } catch (_: SocketTimeoutException) {
            throw IOException("网络请求超时，请检查网络或链接后重试")
        } catch (_: UnknownHostException) {
            throw IOException("无法访问该链接，请检查网络与地址是否正确")
        } catch (e: IOException) {
            val msg = e.message.orEmpty()
            if (msg.startsWith("找不到该链接") ||
                msg.startsWith("该链接无权") ||
                msg.startsWith("对方服务器") ||
                msg.startsWith("获取失败") ||
                msg.startsWith("链接返回") ||
                msg.startsWith("重定向次数过多")
            ) {
                throw e
            }
            if (msg.contains("timeout", ignoreCase = true)) {
                throw IOException("网络请求超时，请检查网络或链接后重试")
            }
            throw IOException("无法访问该链接，请检查网络与地址是否正确")
        }
    }
}
