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
            "http://backup.example.com:8080/share.json",
            BackupRemoteFetcher.validateAndNormalizeUrl("http://backup.example.com:8080/share.json")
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
    fun `validateAndNormalizeUrl rejects loopback link-local private and disguised ssrf targets`() {
        val blockedTargets = listOf(
            "http://127.0.0.1:5244/dav",
            "http://localhost:8080/api/info",
            "http://sub.localhost/backup.json",
            "http://[::1]:5244/",
            "http://0.0.0.0:8080/",
            "http://10.0.0.1/backup.json",
            "http://172.16.0.1/backup.json",
            "http://192.168.1.10:8080/share.json",
            "http://169.254.169.254/latest/meta-data/",
            "http://[fe80::1]/backup.json",
            "http://[fc00::1]/backup.json",
            "http://100.64.0.1/backup.json",
            "http://2130706433/backup.json",
            "http://0x7f000001/backup.json",
            "http://0177.0.0.1/backup.json"
        )
        blockedTargets.forEach { target ->
            try {
                BackupRemoteFetcher.validateAndNormalizeUrl(target)
                fail("应当拦截内网/回环地址: [$target]")
            } catch (e: IllegalArgumentException) {
                assertTrue("错误文案应清晰: ${e.message}", e.message.orEmpty().contains("本机或局域网"))
            }
        }
    }

    @Test
    fun `safePublicDns blocks restricted resolved ips and allows public ip`() {
        val publicIp = java.net.InetAddress.getByAddress(byteArrayOf(93.toByte(), 184.toByte(), 216.toByte(), 34.toByte()))
        val safeDns = BackupRemoteFetcher.SafePublicDns(
            delegate = object : okhttp3.Dns {
                override fun lookup(hostname: String) = listOf(publicIp)
            }
        )
        assertEquals(listOf(publicIp), safeDns.lookup("example.com"))

        val restrictedSamples = listOf(
            java.net.InetAddress.getByAddress(byteArrayOf(127, 0, 0, 1)),
            java.net.InetAddress.getByAddress(byteArrayOf(10, 0, 0, 5)),
            java.net.InetAddress.getByAddress(byteArrayOf(192.toByte(), 168.toByte(), 1, 1)),
            java.net.InetAddress.getByAddress(byteArrayOf(169.toByte(), 254.toByte(), 169.toByte(), 254.toByte())),
            java.net.InetAddress.getByAddress(byteArrayOf(0, 0, 0, 0))
        )
        restrictedSamples.forEach { ip ->
            val dns = BackupRemoteFetcher.SafePublicDns(
                delegate = object : okhttp3.Dns {
                    override fun lookup(hostname: String) = listOf(ip)
                }
            )
            try {
                dns.lookup("evil.example.com")
                fail("应当拦截解析到受限 IP: $ip")
            } catch (e: IllegalArgumentException) {
                assertTrue(e.message.orEmpty().contains("本机或局域网"))
            }
        }
    }

    @Test
    fun `fetchJson validates redirects against ssrf and limits hop count`() = runBlocking {
        val blockedRedirects = listOf(
            "http://127.0.0.1:5244/secret",
            "http://192.168.1.1/a.json",
            "file:///etc/passwd"
        )
        blockedRedirects.forEach { location ->
            val fetcher = BackupRemoteFetcher(
                mockClient { chain ->
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", location)
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                }
            )
            try {
                fetcher.fetchJson("https://example.com/start.json")
                fail("应当拦截 302 跳转至 $location")
            } catch (_: IllegalArgumentException) {
                // 预期拦截
            }
        }

        // 公网合法 302 应正常跟随
        val sampleJson = """{"schemaVersion":3,"modules":["PLANS"],"plans":[]}"""
        val allowedRedirectFetcher = BackupRemoteFetcher(
            mockClient { chain ->
                val url = chain.request().url.toString()
                if (url.endsWith("/start.json")) {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(302)
                        .message("Found")
                        .header("Location", "https://cdn.example.com/final.json")
                        .body("".toResponseBody("text/plain".toMediaType()))
                        .build()
                } else {
                    Response.Builder()
                        .request(chain.request())
                        .protocol(Protocol.HTTP_1_1)
                        .code(200)
                        .message("OK")
                        .body(sampleJson.toResponseBody("application/json".toMediaType()))
                        .build()
                }
            }
        )
        assertEquals(sampleJson, allowedRedirectFetcher.fetchJson("https://example.com/start.json"))

        // 超过 MAX_REDIRECTS 跳应中止
        var step = 0
        val loopFetcher = BackupRemoteFetcher(
            mockClient { chain ->
                step++
                Response.Builder()
                    .request(chain.request())
                    .protocol(Protocol.HTTP_1_1)
                    .code(302)
                    .message("Found")
                    .header("Location", "https://example.com/hop-$step.json")
                    .body("".toResponseBody("text/plain".toMediaType()))
                    .build()
            }
        )
        try {
            loopFetcher.fetchJson("https://example.com/hop-0.json")
            fail("超过跳转上限应报错")
        } catch (e: IOException) {
            assertTrue(e.message.orEmpty().contains("重定向"))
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
