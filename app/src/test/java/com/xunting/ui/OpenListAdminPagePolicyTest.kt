package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OpenListAdminPagePolicyTest {

    @Test
    fun `admin page url always normalizes to canonical loopback home`() {
        val canonical = "http://127.0.0.1:5244/"
        listOf(
            null,
            "",
            "   ",
            "http://127.0.0.1:5244",
            "http://127.0.0.1:5244/dav",
            "http://localhost:5244",
            "127.0.0.1:5244",
            "HTTP://LOCALHOST:5244/#/login",
            "https://example.com/admin",
            "http://127.0.0.1:9999/"
        ).forEach { raw ->
            assertEquals(raw.toString(), canonical, OpenListAdminPagePolicy.normalizeAdminUrl(raw))
        }
    }

    @Test
    fun `only loopback port 5244 is accepted as local admin page`() {
        assertTrue(OpenListAdminPagePolicy.isLocalAdminUrl("http://127.0.0.1:5244/"))
        assertTrue(OpenListAdminPagePolicy.isLocalAdminUrl("http://localhost:5244/#/main"))
        assertTrue(OpenListAdminPagePolicy.isLocalAdminUrl("https://127.0.0.1:5244/login"))
        assertFalse(OpenListAdminPagePolicy.isLocalAdminUrl("http://127.0.0.1:5245/"))
        assertFalse(OpenListAdminPagePolicy.isLocalAdminUrl("http://192.168.1.9:5244/"))
        assertFalse(OpenListAdminPagePolicy.isLocalAdminUrl("https://example.com/"))
        assertFalse(OpenListAdminPagePolicy.isLocalAdminUrl("127.0.0.1:5244"))
        assertFalse(OpenListAdminPagePolicy.isLocalAdminUrl("about:blank"))
    }

    @Test
    fun `back gesture prefers webview history and closes dialog only at home`() {
        assertEquals(
            OpenListAdminBackAction.WEBVIEW_GO_BACK,
            OpenListAdminPagePolicy.resolveBackAction(canWebViewGoBack = true)
        )
        assertEquals(
            OpenListAdminBackAction.CLOSE_DIALOG,
            OpenListAdminPagePolicy.resolveBackAction(canWebViewGoBack = false)
        )
    }

    @Test
    fun `copy password reuses managed password and mentions admin account`() {
        val copied = OpenListAdminPagePolicy.resolveCopyPassword("  xt_managed_123  ")
        assertTrue(copied is OpenListAdminCopyPasswordResult.Copied)
        val value = copied as OpenListAdminCopyPasswordResult.Copied
        assertEquals("xt_managed_123", value.password)
        assertTrue(value.toast.contains("admin"))
        assertTrue(value.toast.contains("复制"))
        assertTrue(value.toast.contains("粘贴"))

        val fallback = OpenListAdminPagePolicy.resolveCopyPassword("", " xt_fallback ")
        assertTrue(fallback is OpenListAdminCopyPasswordResult.Copied)
        assertEquals("xt_fallback", (fallback as OpenListAdminCopyPasswordResult.Copied).password)

        val missing = OpenListAdminPagePolicy.resolveCopyPassword("  ", null)
        assertTrue(missing is OpenListAdminCopyPasswordResult.Unavailable)
        assertTrue((missing as OpenListAdminCopyPasswordResult.Unavailable).toast.contains("尚未"))
    }

    @Test
    fun `token injection url check strictly requires loopback host matching port and no userInfo`() {
        assertTrue(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://127.0.0.1:5244/"))
        assertTrue(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://localhost:5244/@manage"))
        assertTrue(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("https://LOCALHOST:5244/login"))

        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl(null))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl(""))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://127.0.0.1/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://127.0.0.1:5245/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://127.0.0.1.evil.com:5244/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://127.0.0.1@evil.com:5244/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("http://192.168.1.10:5244/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("https://example.com:5244/"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("javascript:alert(1)"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("file:///etc/passwd"))
        assertFalse(OpenListAdminPagePolicy.isAllowedTokenInjectionUrl("about:blank"))
    }

    @Test
    fun `shouldInjectManagedToken enforces single-shot guard and non-blank token`() {
        assertTrue(
            OpenListAdminPagePolicy.shouldInjectManagedToken(
                currentUrl = "http://127.0.0.1:5244/",
                managedToken = "tok_abc",
                alreadyInjected = false
            )
        )
        assertFalse(
            OpenListAdminPagePolicy.shouldInjectManagedToken(
                currentUrl = "http://127.0.0.1:5244/",
                managedToken = "tok_abc",
                alreadyInjected = true
            )
        )
        assertFalse(
            OpenListAdminPagePolicy.shouldInjectManagedToken(
                currentUrl = "http://127.0.0.1:5244/",
                managedToken = "   ",
                alreadyInjected = false
            )
        )
        assertFalse(
            OpenListAdminPagePolicy.shouldInjectManagedToken(
                currentUrl = "https://evil.example:5244/",
                managedToken = "tok_abc",
                alreadyInjected = false
            )
        )
    }

    @Test
    fun `buildTokenInjectionScript escapes special characters and skips blank token`() {
        assertEquals(null, OpenListAdminPagePolicy.buildTokenInjectionScript("   "))

        val script = OpenListAdminPagePolicy.buildTokenInjectionScript("tok'\"\\\n<tag>")
        assertTrue(script != null)
        assertTrue(script!!.contains("window.localStorage.setItem('token','"))
        assertTrue(script.contains("/@manage"))
        assertTrue(script.contains("\\'\\\"\\\\\\n\\u003Ctag\\u003E"))
        assertFalse(script.contains("<tag>"))
    }
}
