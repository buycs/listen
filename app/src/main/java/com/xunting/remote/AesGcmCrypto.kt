package com.xunting.remote

import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.nio.charset.StandardCharsets
import java.security.SecureRandom
import java.util.Base64
import javax.crypto.Cipher
import javax.crypto.spec.GCMParameterSpec
import javax.crypto.spec.SecretKeySpec

/**
 * 跨端 AES-256-GCM 传输信封（与局域网内置控制台 assets/web/js/crypto.js 字节级完全互通）
 */
@Serializable
data class EncryptedEnvelope(
    val v: Int = 1,
    val iv: String,
    val ct: String
)

/**
 * 端到端加密工具（AES-256-GCM，12 字节随机 IV + 16 字节 Auth Tag）。
 * 使用 java.util.Base64（minSdk=26 及 JVM 单元测试均原生可用）。
 */
object AesGcmCrypto {

    const val KEY_BYTES = 32
    const val IV_BYTES = 12
    private const val TAG_BITS = 128
    private const val TRANSFORMATION = "AES/GCM/NoPadding"

    private val secureRandom = SecureRandom()
    private val json = Json {
        encodeDefaults = true
        ignoreUnknownKeys = true
    }

    /** 生成 32 字节随机密钥并编码为标准 Base64 */
    fun generateKeyBase64(): String {
        val bytes = ByteArray(KEY_BYTES)
        secureRandom.nextBytes(bytes)
        return Base64.getEncoder().encodeToString(bytes)
    }

    fun isValidKeyBase64(keyBase64: String?): Boolean {
        if (keyBase64.isNullOrBlank()) return false
        return runCatching {
            Base64.getDecoder().decode(keyBase64.trim()).size == KEY_BYTES
        }.getOrDefault(false)
    }

    /**
     * 将 UTF-8 明文加密为 JSON 信封：{"v":1,"iv":"<Base64 12B>","ct":"<Base64 密文+16B Tag>"}
     * @param fixedIvForTest 仅用于跨端确定性测试向量校验，生产环境请保持 null
     */
    fun encryptEnvelope(
        plaintextUtf8: String,
        keyBase64: String,
        fixedIvForTest: ByteArray? = null
    ): String {
        val keyBytes = Base64.getDecoder().decode(keyBase64.trim())
        require(keyBytes.size == KEY_BYTES) { "AES-256 密钥长度必须为 32 字节" }

        val iv = if (fixedIvForTest != null) {
            require(fixedIvForTest.size == IV_BYTES) { "GCM IV 长度必须为 12 字节" }
            fixedIvForTest.copyOf()
        } else {
            ByteArray(IV_BYTES).also { secureRandom.nextBytes(it) }
        }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.ENCRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val cipherAndTag = cipher.doFinal(plaintextUtf8.toByteArray(StandardCharsets.UTF_8))

        val envelope = EncryptedEnvelope(
            v = 1,
            iv = Base64.getEncoder().encodeToString(iv),
            ct = Base64.getEncoder().encodeToString(cipherAndTag)
        )
        return json.encodeToString(envelope)
    }

    /**
     * 解密 JSON 信封；密钥错误、密文被篡改或格式非法时均返回 Result.failure，绝不抛出未捕获异常
     */
    fun decryptEnvelope(envelopeJson: String, keyBase64: String): Result<String> = runCatching {
        val keyBytes = Base64.getDecoder().decode(keyBase64.trim())
        require(keyBytes.size == KEY_BYTES) { "AES-256 密钥长度非法" }

        val env = json.decodeFromString<EncryptedEnvelope>(envelopeJson.trim())
        require(env.v == 1) { "不支持的加密信封版本: ${env.v}" }

        val iv = Base64.getDecoder().decode(env.iv)
        require(iv.size == IV_BYTES) { "IV 长度非法: ${iv.size}" }

        val cipherAndTag = Base64.getDecoder().decode(env.ct)
        require(cipherAndTag.size >= 16) { "密文长度非法" }

        val cipher = Cipher.getInstance(TRANSFORMATION)
        cipher.init(Cipher.DECRYPT_MODE, SecretKeySpec(keyBytes, "AES"), GCMParameterSpec(TAG_BITS, iv))
        val plainBytes = cipher.doFinal(cipherAndTag)
        String(plainBytes, StandardCharsets.UTF_8)
    }

    fun encodeBase64UrlUtf8(raw: String): String =
        Base64.getUrlEncoder().withoutPadding().encodeToString(raw.toByteArray(StandardCharsets.UTF_8))

    fun decodeBase64UrlUtf8(b64Url: String): Result<String> = runCatching {
        val normalized = b64Url.trim()
        require(normalized.isNotEmpty()) { "Base64URL 为空" }
        val bytes = Base64.getUrlDecoder().decode(normalized)
        String(bytes, StandardCharsets.UTF_8)
    }
}
