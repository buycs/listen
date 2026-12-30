package com.xunting.data.db

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.util.concurrent.TimeUnit

/**
 * 网络恢复 JSON 下载器（纯 JVM 可测）：
 * - 严格校验 http:// 或 https:// 协议与合法 host；
 * - 限制超时（连接 10s / 读取 15s / 总计 25s）；
 * - 限制响应体大小上限 5MB（兼顾 Content-Length 与 Chunked 流式字节计数）；
 * - 所有异常转换为清晰的中文提示。
 */
class BackupRemoteFetcher(
    private val client: OkHttpClient = defaultClient()
) {
    companion object {
        const val MAX_REMOTE_BACKUP_BYTES: Int = 5 * 1024 * 1024
        const val CONNECT_TIMEOUT_SEC: Long = 10L
        const val READ_TIMEOUT_SEC: Long = 15L
        const val CALL_TIMEOUT_SEC: Long = 25L

        /** 基于现有 OkHttpClient（可选）派生带明确超时控制的实例 */
        fun defaultClient(base: OkHttpClient? = null): OkHttpClient {
            val builder = base?.newBuilder() ?: OkHttpClient.Builder()
            return builder
                .connectTimeout(CONNECT_TIMEOUT_SEC, TimeUnit.SECONDS)
                .readTimeout(READ_TIMEOUT_SEC, TimeUnit.SECONDS)
                .callTimeout(CALL_TIMEOUT_SEC, TimeUnit.SECONDS)
                .followRedirects(true)
                .build()
        }

        /** 校验并规范化远程备份 URL：仅允许 http/https 且包含合法 host */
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
            if (parsed.host.isBlank()) {
                throw IllegalArgumentException("链接格式不对，缺少有效域名")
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

    /** 拉取远程备份 JSON 文本；失败时抛出友好文案异常，仅协程取消继续传播 */
    suspend fun fetchJson(rawUrl: String): String = withContext(Dispatchers.IO) {
        val normalizedUrl = validateAndNormalizeUrl(rawUrl)
        val request = Request.Builder()
            .url(normalizedUrl)
            .header("Accept", "application/json, text/plain, */*")
            .header("Cache-Control", "no-cache")
            .get()
            .build()
        try {
            client.newCall(request).execute().use { response ->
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
                msg.startsWith("链接返回")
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
