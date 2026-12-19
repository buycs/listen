package com.xunting.remote

import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * 公网出口 IP 解析器单元测试：验证 Cloudflare /cdn-cgi/trace 文本解析与回退地址优先级。
 */
class PublicIpResolverTest {

    @Test
    fun `parseTraceIp extracts IPv4 and IPv6 cleanly`() {
        val sampleV4 = """
            fl=114f514
            h=listen.example.com
            ip=203.0.113.42
            ts=1734270000.123
            visit_scheme=https
        """.trimIndent()
        assertEquals("203.0.113.42", PublicIpResolver.parseTraceIp(sampleV4))

        val sampleV6 = "ip=2408:8207:1234::88\nloc=CN\n"
        assertEquals("2408:8207:1234::88", PublicIpResolver.parseTraceIp(sampleV6))
    }

    @Test
    fun `parseTraceIp returns empty string on invalid or empty response`() {
        assertEquals("", PublicIpResolver.parseTraceIp(null))
        assertEquals("", PublicIpResolver.parseTraceIp(""))
        assertEquals("", PublicIpResolver.parseTraceIp("fl=1\nloc=CN"))
        assertEquals("", PublicIpResolver.parseTraceIp("ip=not-an-ip"))
    }

    @Test
    fun `buildTraceUrls prioritizes configured https remote domain then falls back to 1_1_1_1`() {
        val urls = PublicIpResolver.buildTraceUrls("https://listen.example.com/")
        assertEquals(
            listOf(
                "https://listen.example.com/cdn-cgi/trace",
                PublicIpResolver.FALLBACK_TRACE_URL
            ),
            urls
        )

        val fallbackOnly = PublicIpResolver.buildTraceUrls("http://192.168.1.50:8080")
        assertEquals(listOf(PublicIpResolver.FALLBACK_TRACE_URL), fallbackOnly)
    }
}
