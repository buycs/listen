package com.xunting.data.prefs

import com.xunting.AppBrandConfig
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 内置默认公网控制页地址与三级回退顺序测试：
 * 手动填写 > 内置默认公网地址 > 局域网地址（仅开发期内置默认为空时才会走到第三级）。
 */
class PublicWebBaseUrlTest {

    private val default = XuntingPreferences.DEFAULT_PUBLIC_WEB_BASE_URL
    private val lan = "http://192.168.1.50:8080"

    @Test
    fun `built-in default is a non-empty https base url without trailing slash`() {
        assertEquals(AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL, default)
        assertEquals("https://listen.xunting.workers.dev", default)
        assertTrue(default.startsWith("https://"))
        assertEquals(false, default.endsWith("/"))
        // 设置页占位提示即内置默认地址：留空即使用
        assertEquals(default, AppBrandConfig.PUBLIC_WEB_URL_PLACEHOLDER)
    }

    @Test
    fun `blank configured url falls back to built-in default instead of lan url`() {
        listOf(null, "", "   ").forEach { configured ->
            assertEquals(default, XuntingPreferences.resolveEffectivePublicWebUrl(configured, lan))
        }
        // 未传局域网地址时同样落到内置默认
        assertEquals(default, XuntingPreferences.resolveEffectivePublicWebUrl(""))
        assertEquals(default, XuntingPreferences.resolveEffectivePublicWebUrl(null, null))
    }

    @Test
    fun `manually configured url wins over built-in default`() {
        assertEquals(
            "https://remote.example.com",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://remote.example.com/", lan)
        )
        assertEquals(
            "  https://remote.example.com  ".trim(),
            XuntingPreferences.resolveEffectivePublicWebUrl("  https://remote.example.com  ", lan)
        )
        // 填写值带末尾多个斜杠时只去掉末尾斜杠，路径保留
        assertEquals(
            "https://remote.example.com/console",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://remote.example.com/console//", lan)
        )
    }

    @Test
    fun `invalid configured url is ignored and falls back to built-in default`() {
        listOf("not-a-url", "ftp://remote.example.com", "remote.example.com").forEach { invalid ->
            assertEquals(invalid, default, XuntingPreferences.resolveEffectivePublicWebUrl(invalid, lan))
        }
    }

    @Test
    fun `lan url is only used when built-in default is also blank`() {
        // 开发期内置默认留空：才回退局域网地址，保证局域网内仍可完成配对
        assertEquals(lan, XuntingPreferences.resolveEffectivePublicWebUrl("", lan, brandDefault = ""))
        assertEquals(lan, XuntingPreferences.resolveEffectivePublicWebUrl(null, "$lan/", brandDefault = "  "))
        // 即便此时用户手动填写了地址，仍以手动填写为准
        assertEquals(
            "https://remote.example.com",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://remote.example.com", lan, brandDefault = "")
        )
        // 三者皆空返回空串，交给调用方降级处理
        assertEquals("", XuntingPreferences.resolveEffectivePublicWebUrl("", "", brandDefault = ""))
        assertEquals("", XuntingPreferences.resolveEffectivePublicWebUrl(null, null, brandDefault = null))
    }

    @Test
    fun `normalizePublicWebBaseUrl keeps only http and https addresses`() {
        assertEquals("", XuntingPreferences.normalizePublicWebBaseUrl(null))
        assertEquals("", XuntingPreferences.normalizePublicWebBaseUrl("   "))
        assertEquals("", XuntingPreferences.normalizePublicWebBaseUrl("listen.example.com"))
        assertEquals("", XuntingPreferences.normalizePublicWebBaseUrl("javascript:alert(1)"))
        assertEquals("http://192.168.1.50:8080", XuntingPreferences.normalizePublicWebBaseUrl("$lan/"))
        // 仅校验协议前缀（忽略大小写），地址本身原样保留
        assertEquals("HTTPS://remote.example.com", XuntingPreferences.normalizePublicWebBaseUrl(" HTTPS://remote.example.com/// "))
    }
}
