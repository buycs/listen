package com.xunting.sync

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class CloudLoginUrlPolicyTest {

    @Test
    fun desktopChromeUaHasNoMobileAndroidOrWebViewMarkers() {
        val ua = CloudLoginUrlPolicy.DESKTOP_CHROME_UA
        assertTrue(ua.contains("Windows NT 10.0"))
        assertTrue(ua.contains("Chrome/"))
        assertFalse(ua.contains("Mobile", ignoreCase = true))
        assertFalse(ua.contains("Android", ignoreCase = true))
        assertFalse(ua.contains(" wv", ignoreCase = true))
    }

    @Test
    fun blocksClientSchemesAndDownloadLandingPages() {
        val blocked = listOf(
            "quark://open?url=x",
            "ucbrowser://open?url=x",
            "market://details?id=com.quark.browser",
            "intent://scan/#Intent;scheme=zxing;end",
            "baidunetdisk://open?url=x",
            "bdnetdisk://open?url=x",
            "baiduboxapp://open?url=x",
            "https://h5.sm.cn/blm/mobile-entry-97/index?ref=a",
            "https://pan.quark.cn/download",
            "https://pan.baidu.com/download",
            "https://pan.baidu.com/disk/downloadapp",
            "https://example.com/apps/xunting.apk"
        )
        blocked.forEach { url ->
            assertTrue("应拦截：$url", CloudLoginUrlPolicy.shouldBlockNavigation(url))
        }
    }

    @Test
    fun allowsQuarkWebLoginAndBaiduOAuthAuthorizationUrls() {
        val allowed = listOf(
            "https://pan.quark.cn/",
            "https://drive-pc.quark.cn/",
            "https://pan.baidu.com/",
            "https://pan.baidu.com/disk/home",
            "https://passport.baidu.com/v2/?login",
            "https://openapi.baidu.com/oauth/2.0/authorize?client_id=abc&scope=basic&response_type=code",
            "https://api.oplist.org/baiduyun/callback?code=abc",
            "https://api.oplist.org/"
        )
        allowed.forEach { url ->
            assertFalse("不应拦截：$url", CloudLoginUrlPolicy.shouldBlockNavigation(url))
        }
    }

    @Test
    fun centerScriptIsNonDestructiveInstantAndRequiresRenderableQrSize() {
        listOf("quark", "baidu").forEach { provider ->
            val script = CloudLoginViewportPolicy.buildCenterScript(provider)
            assertTrue(script.contains("getBoundingClientRect"))
            assertTrue(script.contains("scrollTo"))
            assertTrue(script.contains("'instant'"))
            assertTrue(script.contains("80"))
            assertTrue(script.contains("CENTERED"))
            assertTrue(script.contains("MISS"))
            assertTrue(script.contains("qr"))
            listOf(
                "visibility",
                "display",
                "opacity",
                "<style",
                "textContent",
                "setAttribute",
                ".style",
                "innerHTML",
                "removeAttribute",
                "classList"
            ).forEach { forbidden ->
                assertFalse("无损居中脚本不得包含 $forbidden", script.contains(forbidden, ignoreCase = true))
            }
        }
    }

    @Test
    fun centerScrollTargetCalculatesViewportCenterAndClamps() {
        val target = CloudLoginViewportPolicy.computeCenterScrollTarget(
            rectLeft = 1000.0,
            rectTop = 300.0,
            rectWidth = 220.0,
            rectHeight = 220.0,
            currentScrollX = 0.0,
            currentScrollY = 0.0,
            viewportWidth = 360.0,
            viewportHeight = 600.0
        )!!
        assertEquals(930, target.x)
        assertEquals(110, target.y)

        val afterScroll = CloudLoginViewportPolicy.computeCenterScrollTarget(
            rectLeft = -50.0,
            rectTop = 400.0,
            rectWidth = 200.0,
            rectHeight = 200.0,
            currentScrollX = 500.0,
            currentScrollY = 100.0,
            viewportWidth = 360.0,
            viewportHeight = 600.0
        )!!
        assertEquals(370, afterScroll.x)
        assertEquals(300, afterScroll.y)

        val clamped = CloudLoginViewportPolicy.computeCenterScrollTarget(
            rectLeft = 10.0,
            rectTop = 10.0,
            rectWidth = 80.0,
            rectHeight = 80.0,
            currentScrollX = 0.0,
            currentScrollY = 0.0,
            viewportWidth = 360.0,
            viewportHeight = 600.0
        )!!
        assertEquals(0, clamped.x)
        assertEquals(0, clamped.y)

        assertTrue(CloudLoginViewportPolicy.isRenderableQrSize(80.0, 80.0))
        assertFalse(CloudLoginViewportPolicy.isRenderableQrSize(79.9, 200.0))
        assertNull(
            CloudLoginViewportPolicy.computeCenterScrollTarget(
                rectLeft = 100.0,
                rectTop = 100.0,
                rectWidth = 79.0,
                rectHeight = 200.0,
                currentScrollX = 0.0,
                currentScrollY = 0.0,
                viewportWidth = 360.0,
                viewportHeight = 600.0
            )
        )
    }

    @Test
    fun overlayDismissesOnPositioningFailureOrHardTimeout() {
        assertFalse(CloudLoginViewportPolicy.shouldDismissOverlay(3_999L, positioned = false, loadFailed = false))
        assertTrue(CloudLoginViewportPolicy.shouldDismissOverlay(4_000L, positioned = false, loadFailed = false))
        assertTrue(CloudLoginViewportPolicy.shouldDismissOverlay(100L, positioned = true, loadFailed = false))
        assertTrue(CloudLoginViewportPolicy.shouldDismissOverlay(100L, positioned = false, loadFailed = true))
        assertEquals(4_000L, CloudLoginViewportPolicy.OVERLAY_TIMEOUT_MS)
    }

    @Test
    fun baiduSameSessionRequestsUrlAndRawRedirectParsing() {
        val url = BaiduLoginRelayPolicy.buildRequestsUrl()
        assertEquals(
            "https://api.oplist.org/baiduyun/requests?client_uid=&client_key=&driver_txt=baiduyun_go&server_use=true&secret_key=",
            url
        )
        assertTrue(BaiduLoginRelayPolicy.isRequestsUrl(url))
        assertFalse(BaiduLoginRelayPolicy.isRequestsUrl("https://api.oplist.org/baiduyun/login"))

        val rawAuth = "https://openapi.baidu.com/oauth/2.0/authorize?client_id=abc&state=xyz%2B1" +
            "&scope=basic%2Cnetdisk&response_type=code" +
            "&redirect_uri=https%3A%2F%2Fapi.oplist.org%2Fbaiduyun%2Fcallback"
        assertEquals(
            "原样放行官方 OAuth 地址，不得追加或改写 display/state",
            rawAuth,
            BaiduLoginRelayPolicy.parseRequestsRedirectUrl("""{"text":"$rawAuth"}""")
        )
        assertNull(BaiduLoginRelayPolicy.parseRequestsRedirectUrl("""{"text":"https://evil.example/oauth"}"""))
        assertNull(BaiduLoginRelayPolicy.parseRequestsRedirectUrl("not-json"))
    }

    @Test
    fun baiduCallbackPreventsReentryAndParsesTerminalTokenOrError() {
        val callback = "https://api.oplist.org/baiduyun/callback?code=one-time-code"
        assertTrue(BaiduLoginRelayPolicy.isOplistCallbackEndpoint(callback))
        assertFalse(
            "首次进入回调允许加载一次以换取 token",
            BaiduLoginRelayPolicy.shouldBlockBaiduCallbackNavigation(callback, started = false, consumed = false)
        )
        assertTrue(
            "回调处理中再次导航同一 callback 必须拦截",
            BaiduLoginRelayPolicy.shouldBlockBaiduCallbackNavigation(callback, started = true, consumed = false)
        )
        assertTrue(
            "回调已消费后不得重新提交同一 code",
            BaiduLoginRelayPolicy.shouldBlockBaiduCallbackNavigation(callback, started = false, consumed = true)
        )
        assertFalse(
            "非 callback 路径不受回调防重入影响",
            BaiduLoginRelayPolicy.shouldBlockBaiduCallbackNavigation(
                BaiduLoginRelayPolicy.buildRequestsUrl(),
                started = true,
                consumed = true
            )
        )

        val token = "122.9a8b7c6d5e4f3a2b1c0d.YaBcDeFgHiJk"
        val tokenPayload = """{"refresh_token":"$token","access_token":"acc"}"""
        val tokenHash = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(tokenPayload.toByteArray(Charsets.UTF_8))
        assertEquals(
            token,
            BaiduLoginRelayPolicy.parseCallbackResult("https://api.oplist.org/#$tokenHash").refreshToken
        )
        assertTrue(BaiduLoginRelayPolicy.parseCallbackResult("https://api.oplist.org/#$tokenHash").isTerminal)

        val errorPayload = """{"message_err":"invalid client id","client_uid":""}"""
        val errorHash = java.util.Base64.getUrlEncoder().withoutPadding()
            .encodeToString(errorPayload.toByteArray(Charsets.UTF_8))
        val errorResult = BaiduLoginRelayPolicy.parseCallbackResult("https://api.oplist.org/#$errorHash")
        assertEquals("invalid client id", errorResult.errorMessage)
        assertTrue(errorResult.isTerminal)
        assertFalse(BaiduLoginRelayPolicy.parseCallbackResult(callback).isTerminal)
    }

    @Test
    fun baiduRelayRequiresFreshNonEmptyBdussAndLeavesPassportLogin() {
        assertEquals("https://passport.baidu.com/v2/?login", BaiduLoginRelayPolicy.SCAN_LOGIN_URL)
        val clearUrls = BaiduLoginRelayPolicy.CLEAR_COOKIE_URLS
        assertTrue(clearUrls.contains("https://baidu.com"))
        assertTrue(clearUrls.contains("https://passport.baidu.com"))
        assertTrue(clearUrls.contains("https://openapi.baidu.com"))
        assertTrue(clearUrls.contains("https://pan.baidu.com"))

        val expired = BaiduLoginRelayPolicy.expiryCookieHeaders("Cookie: BDUSS=old; STOKEN=s1")
        assertTrue(expired.any { it.startsWith("BDUSS=;") && it.contains("Max-Age=0") })
        assertTrue(expired.any { it.startsWith("STOKEN=;") && it.contains("Domain=.baidu.com") })
        assertTrue(expired.any { it.startsWith("BDUSS_BFESS=;") })

        assertEquals("new-value", BaiduLoginRelayPolicy.extractBduss("pdir=x; BDUSS=new-value; STOKEN=s"))
        assertNull(BaiduLoginRelayPolicy.extractBduss("pdir=x; BDUSS=; STOKEN=s"))

        assertTrue(
            "新 BDUSS 且位于已登录首页时应自动接力 OAuth",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://pan.baidu.com/disk/home",
                cookieHeader = "BDUSS=new-bduss-value; STOKEN=s",
                baselineBduss = "old-bduss-value",
                alreadyAdvanced = false
            )
        )
        assertFalse(
            "旧 BDUSS 与清理前基线相同不得误判已登录",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://pan.baidu.com/disk/home",
                cookieHeader = "BDUSS=old-bduss-value",
                baselineBduss = "old-bduss-value",
                alreadyAdvanced = false
            )
        )
        assertFalse(
            "空 BDUSS 不得触发跳转",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://pan.baidu.com/disk/home",
                cookieHeader = "BDUSS=; STOKEN=s",
                baselineBduss = null,
                alreadyAdvanced = false
            )
        )
        assertFalse(
            "一次性锁已触发后不得重复跳转",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://pan.baidu.com/disk/home",
                cookieHeader = "BDUSS=new-bduss-value",
                baselineBduss = null,
                alreadyAdvanced = true
            )
        )
        assertFalse(
            "仍停留在 passport 登录页时等待跳转",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://passport.baidu.com/v2/?login",
                cookieHeader = "BDUSS=new-bduss-value",
                baselineBduss = null,
                alreadyAdvanced = false
            )
        )
        assertFalse(
            "已位于 OAuth 授权页时不重复加载",
            BaiduLoginRelayPolicy.shouldAdvanceToOAuth(
                currentUrl = "https://openapi.baidu.com/oauth/2.0/authorize?client_id=x",
                cookieHeader = "BDUSS=new-bduss-value",
                baselineBduss = null,
                alreadyAdvanced = false
            )
        )
    }

    @Test
    fun quarkLoginCleanupClearsHostAndRootDomainCookiesBeforeShowingQr() {
        val urls = QuarkLoginCookiePolicy.CLEAR_COOKIE_URLS
        assertTrue(urls.contains("https://pan.quark.cn"))
        assertTrue(urls.contains("https://drive-pc.quark.cn"))
        assertTrue(urls.contains("https://quark.cn"))

        val names = QuarkLoginCookiePolicy.cookieNames("__pus=a; __puus=b; invalid.name=c; tfstk=d")
        assertTrue(names.contains("__pus"))
        assertTrue(names.contains("__puus"))
        assertTrue(names.contains("tfstk"))
        assertFalse(names.contains("invalid.name"))

        val headers = QuarkLoginCookiePolicy.expiryHeaders(names + "__kps")
        assertTrue(headers.any { it.startsWith("__pus=;") && it.contains("Max-Age=0") && it.contains("Path=/") })
        assertTrue(headers.any { it.startsWith("__puus=;") && it.contains("Domain=.quark.cn") })
        assertTrue(headers.any { it.startsWith("__kps=;") })
        assertTrue(headers.any { it.startsWith("tfstk=;") })
    }

    @Test
    fun quarkAutoMountRequiresFreshCompleteCookieAndOneShotLock() {
        val completeNew = "__pus=new-pus; __puus=new-puus"
        val completeOld = "__pus=old-pus; __puus=old-puus"

        assertTrue(
            "新的非空 __pus+__puus 且不同于基线时触发自动挂载",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = completeNew,
                baselineCookie = completeOld,
                alreadyTriggered = false
            )
        )
        assertTrue(
            "进入前清空 Cookie（无基线）时也应触发自动挂载",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = completeNew,
                baselineCookie = null,
                alreadyTriggered = false
            )
        )
        assertFalse(
            "缺少 __puus 不得触发",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = "__pus=new-pus",
                baselineCookie = completeOld,
                alreadyTriggered = false
            )
        )
        assertFalse(
            "空 Cookie 不得触发",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = "__pus=; __puus=",
                baselineCookie = null,
                alreadyTriggered = false
            )
        )
        assertFalse(
            "与进入前基线相同不得误触发",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = completeOld,
                baselineCookie = completeOld,
                alreadyTriggered = false
            )
        )
        assertFalse(
            "一次性锁已触发后不得重复触发",
            QuarkLoginAutoMountPolicy.shouldTriggerAutoMount(
                mergedCookie = completeNew,
                baselineCookie = completeOld,
                alreadyTriggered = true
            )
        )
        assertEquals(600L, QuarkLoginAutoMountPolicy.POST_LOGIN_SETTLE_DELAY_MS)
    }

    @Test
    fun quarkMountButtonShowsLoadingAndAllowsRetryAfterFailure() {
        assertEquals(
            QuarkLoginAutoMountPolicy.ButtonState.WAITING,
            QuarkLoginAutoMountPolicy.buttonState(mounting = false, failed = false, hasCompleteCookie = false)
        )
        assertEquals(
            QuarkLoginAutoMountPolicy.ButtonState.MOUNTING,
            QuarkLoginAutoMountPolicy.buttonState(mounting = true, failed = false, hasCompleteCookie = true)
        )
        assertEquals(
            "失败后保留完整 Cookie 可点击重试挂载",
            QuarkLoginAutoMountPolicy.ButtonState.RETRY,
            QuarkLoginAutoMountPolicy.buttonState(mounting = false, failed = true, hasCompleteCookie = true)
        )
        assertEquals(
            "未获取完整 Cookie 时不能进入重试挂载",
            QuarkLoginAutoMountPolicy.ButtonState.WAITING,
            QuarkLoginAutoMountPolicy.buttonState(mounting = false, failed = true, hasCompleteCookie = false)
        )
    }
}
