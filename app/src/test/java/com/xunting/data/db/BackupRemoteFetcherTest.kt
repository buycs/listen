package com.xunting.data.db

import kotlinx.coroutines.runBlocking
import okhttp3.Interceptor
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Protocol
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okio.Buffer
import okio.BufferedSource
import okio.ForwardingSource
import okio.buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.ByteArrayInputStream
import java.io.IOException
import java.net.SocketTimeoutException

/**
 * 网络恢复下载器单元测试：
 * - URL 协议与格式校验；
 * - 5MB 响应体上限（Content-Length 与无长度流式传输）；
 * - HTTP 状态码与超时等异常的友好中文提示。
 */
class BackupRemoteFetcherTest {

    private fun mockClient(interceptor: Interceptor): OkHttpClient =
        OkHttpClient.Builder().addInterceptor(interceptor).build()

    @Test
    fun `validateAndNormalizeUrl allows http and https and rejects unsafe schemes`() {
        assertEquals(
            "https://example.com/backup.json",
            BackupRemoteFetcher.validateAndNormalizeUrl("  https://example.com/backup.json  ")
        )
        assertEquals(
            "http://192.168.1.10:8080/share.json",
            BackupRemoteFetcher.validateAndNormalizeUrl("http://192.168.1.10:8080/share.json")
        )

        val invalidUrls = listOf(
            "",
            "   ",
            "ftp://example.com/backup.json",
            "file:///sdcard/backup.json",
            "content://com.xunting/file",
            "javascript:alert(1)",
            "https://example.com/a b.json",
            "https://"
        )
        invalidUrls.forEach { bad ->
            try {
                BackupRemoteFetcher.validateAndNormalizeUrl(bad)
                fail("应当拒绝非法链接: [$bad]")
            } catch (_: IllegalArgumentException) {
                // 预期拦截
            }
        }
    }

    @Test
    fun `readUtf8WithLimit accepts exact limit and aborts on limit plus one`() {
        val exact = ByteArray(1024) { 'a'.code.toByte() }
        assertEquals(1024, BackupRemoteFetcher.readUtf8WithLimit(ByteArrayInputStream(exact), 1024L).length)

        val over = ByteArray(1025) { 'b'.code.toByte() }
        try {
            BackupRemoteFetcher.readUtf8WithLimit(ByteArrayInputStream(over), 1024L)
            fail("超过上限必须抛异常")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("5MB"))
        }
    }

    @Test
    fun `fetchJson succeeds for valid 200 response`() = runBlocking {
        val sampleJson = """{"schemaVersion":4,"modules":["PLANS"],"plans":[]}"""
        val fetcher = BackupRemoteFetcher(
            mockClient { chain ->
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(sampleJson.toResponseBody("application/json".toMediaType()))
                    .build()
            }
        )
        assertEquals(sampleJson, fetcher.fetchJson("https://example.com/share.json"))
    }

    @Test
    fun `fetchJson maps http errors and timeout to friendly messages`() = runBlocking {
        val statusExpectations = mapOf(
            404 to "404",
            403 to "403",
            500 to "500"
        )
        statusExpectations.forEach { (code, token) ->
            val fetcher = BackupRemoteFetcher(
                mockClient { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(code)
                        .message("ERR")
                        .body("error".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            )
            try {
                fetcher.fetchJson("https://example.com/missing.json")
                fail("HTTP $code 应抛出异常")
            } catch (e: IOException) {
                assertTrue("应包含状态码 $token: ${e.message}", e.message.orEmpty().contains(token))
            }
        }

        val timeoutFetcher = BackupRemoteFetcher(
            mockClient { throw SocketTimeoutException("read timed out") }
        )
        try {
            timeoutFetcher.fetchJson("https://example.com/slow.json")
            fail("超时应抛出异常")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("超时"))
        }
    }

    @Test
    fun `fetchJson rejects oversized content length and chunked stream over 5MB`() = runBlocking {
        val oversizedBytes = BackupRemoteFetcher.MAX_REMOTE_BACKUP_BYTES + 1
        val contentLengthFetcher = BackupRemoteFetcher(
            mockClient { chain ->
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = oversizedBytes.toLong()
                    override fun source(): BufferedSource = Buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
        )
        try {
            contentLengthFetcher.fetchJson("https://example.com/huge.json")
            fail("超过 5MB Content-Length 必须拒收")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("5MB"))
        }

        // 无 Content-Length (-1L) 的 chunked 流式超大响应同样必须在流读取时中止
        val chunkedFetcher = BackupRemoteFetcher(
            mockClient { chain ->
                val rawChunk = ByteArray(oversizedBytes) { 'x'.code.toByte() }
                val streamingSource = object : ForwardingSource(Buffer().write(rawChunk)) {}
                val body = object : okhttp3.ResponseBody() {
                    override fun contentType() = "application/json".toMediaType()
                    override fun contentLength() = -1L
                    override fun source(): BufferedSource = streamingSource.buffer()
                }
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(200)
                    .message("OK")
                    .body(body)
                    .build()
            }
        )
        try {
            chunkedFetcher.fetchJson("https://example.com/huge-chunked.json")
            fail("无 Content-Length 的超 5MB 流必须中止")
        } catch (e: IllegalArgumentException) {
            assertTrue(e.message.orEmpty().contains("5MB"))
        }
    }
}
