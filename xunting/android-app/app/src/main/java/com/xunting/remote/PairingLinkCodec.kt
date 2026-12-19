package com.xunting.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.net.URI

/**
 * 私有 Broker 紧凑连接信息（仅 m == "private" 时携带）
 */
@Serializable
data class PrivateBrokerCompact(
    val h: String,
    val p: Int = 8084,
    val u: String = "",
    val w: String = "",
    val path: String = "/mqtt"
)

/**
 * v2 紧凑扫码配对载荷（用于 URL Hash `#cfg=<base64url>`）
 */
@Serializable
data class PairingQrPayloadV2(
    val v: Int = 2,
    val m: String = MqttNodePool.MODE_POOL,
    val d: String,
    val k: String,
    val lan: String? = null,
    val pub: String? = null,
    val b: PrivateBrokerCompact? = null,
    val pin: String? = null
)

/**
 * URL Hash `#cfg=` 编解码器（支持 v2 完整链接 / `#cfg=...` 片段 / 旧版 v1 JSON 兼容）
 */
object PairingLinkCodec {

    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
        explicitNulls = false
    }

    fun encodeCompactJson(payload: PairingQrPayloadV2): String = json.encodeToString(payload)

    /**
     * 生成完整配对链接：
     * - 若填写了公网 Pages 域名 `pub`，生成 `https://your.domain/#cfg=<base64url>`
     * - 若未填写，则生成 `#cfg=<base64url>`
     */
    fun encodeToUrl(payload: PairingQrPayloadV2, webBaseUrl: String? = payload.pub): String {
        val compact = encodeCompactJson(payload)
        val b64Url = AesGcmCrypto.encodeBase64UrlUtf8(compact)
        val base = webBaseUrl?.trim()?.trimEnd('/').orEmpty()
        return if (base.isNotBlank()) "$base/#cfg=$b64Url" else "#cfg=$b64Url"
    }

    /**
     * 解析完整配对 URL 或 `#cfg=...` 片段
     */
    fun decodeFromUrlOrHash(raw: String): Result<PairingQrPayloadV2> = runCatching {
        val trimmed = raw.trim()
        val markerIdx = trimmed.indexOf("#cfg=")
        val encoded = when {
            markerIdx >= 0 -> trimmed.substring(markerIdx + "#cfg=".length).substringBefore('&').trim()
            trimmed.startsWith("cfg=") -> trimmed.substring("cfg=".length).substringBefore('&').trim()
            else -> trimmed
        }
        val decodedJson = AesGcmCrypto.decodeBase64UrlUtf8(encoded).getOrThrow()
        val parsed = json.decodeFromString<PairingQrPayloadV2>(decodedJson)
        require(parsed.d.isNotBlank()) { "缺少设备 ID" }
        require(AesGcmCrypto.isValidKeyBase64(parsed.k)) { "AES 密钥无效" }
        parsed
    }

    /**
     * 从旧版 WSS URL（如 `wss://xxx.emqxsl.com:8084/mqtt`）解析出紧凑 PrivateBrokerCompact
     */
    fun parsePrivateBrokerFromWss(wssUrl: String, username: String, password: String): PrivateBrokerCompact? {
        val trimmed = wssUrl.trim()
        if (trimmed.isBlank()) return null
        val normalized = if ("://" in trimmed) trimmed else "wss://$trimmed"
        return runCatching {
            val uri = URI(normalized)
            val host = uri.host ?: return null
            val port = if (uri.port > 0) uri.port else 8084
            val path = uri.rawPath?.takeIf { it.isNotBlank() } ?: "/mqtt"
            PrivateBrokerCompact(
                h = host,
                p = port,
                u = username.trim(),
                w = password,
                path = path
            )
        }.getOrNull()
    }
}
