package com.xunting.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class OpenListLocalApiClientTest {

    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun quarkUpsertCreatesWhenMissingAndUpdatesWhenExists() {
        val cookie = "__pus=abc123; __puus=def456; other=1"
        assertTrue(OpenListLocalApiClient.isValidQuarkCookie(cookie))
        assertFalse(OpenListLocalApiClient.isValidQuarkCookie("foo=bar"))

        // 首次挂载 -> create
        val createPlan = OpenListLocalApiClient.planQuarkUpsert(emptyList(), cookie)
        assertFalse(createPlan.isUpdate)
        assertEquals("/api/admin/storage/create", createPlan.endpointPath)
        assertNull(createPlan.request.id)
        assertEquals("/quark", createPlan.request.mountPath)
        assertEquals("Quark", createPlan.request.driver)
        assertEquals("native_proxy", createPlan.request.webdavPolicy)

        val serialized = OpenListLocalApiClient.serializeUpsertRequest(createPlan.request)
        val obj = json.parseToJsonElement(serialized).jsonObject
        assertEquals("native_proxy", obj["webdav_policy"]?.jsonPrimitive?.content)
        val addition = json.parseToJsonElement(obj["addition"]!!.jsonPrimitive.content).jsonObject
        assertEquals(cookie, addition["cookie"]?.jsonPrimitive?.content)
        assertEquals("0", addition["root_folder_id"]?.jsonPrimitive?.content)
        assertEquals("file_name", addition["order_by"]?.jsonPrimitive?.content)
        assertEquals("false", addition["use_transcoding_address"]?.jsonPrimitive?.content)

        // 已有夸克挂载 -> update 复用现有 id 与 mount_path
        val existing = listOf(
            OpenListStorageItem(id = 7L, mountPath = "/my_quark", driver = "Quark", order = 2)
        )
        val updatePlan = OpenListLocalApiClient.planQuarkUpsert(existing, cookie)
        assertTrue(updatePlan.isUpdate)
        assertEquals("/api/admin/storage/update", updatePlan.endpointPath)
        assertEquals(7L, updatePlan.request.id)
        assertEquals("/my_quark", updatePlan.request.mountPath)
        assertEquals(2, updatePlan.request.order)
    }

    @Test
    fun baiduUpsertExtractsTokenAndDeduplicatesStorage() {
        val rawPage = """{"access_token":"aaa","refresh_token":"122.9a8b7c6d5e4f3a2b1c0d.YaBcDeFgHiJk"}"""
        val extracted = OpenListLocalApiClient.extractBaiduRefreshToken(rawPage)
        assertEquals("122.9a8b7c6d5e4f3a2b1c0d.YaBcDeFgHiJk", extracted)

        val existing = listOf(
            OpenListStorageItem(id = 3L, mountPath = "/baidu", driver = "BaiduNetdisk")
        )
        val updatePlan = OpenListLocalApiClient.planBaiduUpsert(existing, extracted!!)
        assertTrue(updatePlan.isUpdate)
        assertEquals("/api/admin/storage/update", updatePlan.endpointPath)
        assertEquals(3L, updatePlan.request.id)
        assertEquals("BaiduNetdisk", updatePlan.request.driver)
        assertEquals("native_proxy", updatePlan.request.webdavPolicy)

        val addition = json.parseToJsonElement(updatePlan.request.addition).jsonObject
        assertEquals(extracted, addition["refresh_token"]?.jsonPrimitive?.content)
        assertEquals("official", addition["download_api"]?.jsonPrimitive?.content)
        assertEquals("true", addition["use_online_api"]?.jsonPrimitive?.content)
        assertEquals("netdisk", addition["custom_crack_ua"]?.jsonPrimitive?.content)
        assertTrue(addition["api_url_address"]?.jsonPrimitive?.content.orEmpty().contains("/baiduyun/renewapi"))
        assertFalse("OpenList v4.2.10 字段为 custom_crack_ua，不得再发送旧 crack_ua", addition.containsKey("crack_ua"))
    }

    @Test
    fun quarkCookieMergeAndValidationRequiresBothPusAndPuus() {
        val merged = OpenListLocalApiClient.mergeCookieHeaders(
            "__pus=pus-value; foo=old",
            "Cookie: __puus=puus-value; foo=new"
        )
        assertTrue(merged.contains("__pus=pus-value"))
        assertTrue(merged.contains("__puus=puus-value"))
        assertTrue(merged.contains("foo=new"))
        assertFalse(merged.contains("foo=old"))
        assertTrue(OpenListLocalApiClient.isValidQuarkCookie(merged))
        assertFalse(OpenListLocalApiClient.isValidQuarkCookie("__pus=only-pus"))
        assertFalse(OpenListLocalApiClient.isValidQuarkCookie("__puus=only-puus"))
        assertFalse(OpenListLocalApiClient.isValidQuarkCookie("__pus=; __puus=value"))
    }

    @Test
    fun baiduOAuthRequestUrlAndCallbackParsing() {
        val requestUrl = BaiduLoginRelayPolicy.buildRequestsUrl()
        assertTrue(requestUrl.contains("/baiduyun/requests"))
        assertTrue(requestUrl.contains("driver_txt=baiduyun_go"))
        assertTrue(requestUrl.contains("server_use=true"))
        assertFalse("旧 api.oplist.org/baiduyun/login 已 404，不得继续使用", requestUrl.contains("/baiduyun/login"))

        val authorizeBase = "https://openapi.baidu.com/oauth/2.0/authorize?client_id=abc&scope=basic&response_type=code"
        assertEquals(
            authorizeBase,
            BaiduLoginRelayPolicy.parseRequestsRedirectUrl("""{"text":"$authorizeBase"}""")
        )
        assertEquals(
            authorizeBase,
            OpenListLocalApiClient.parseBaiduOAuthAuthorizeUrl("""{"text":"$authorizeBase"}""")
        )
        assertNull(BaiduLoginRelayPolicy.parseRequestsRedirectUrl("""{"text":"https://evil.example/oauth"}"""))
        assertNull(BaiduLoginRelayPolicy.parseRequestsRedirectUrl("not-json"))

        val core = "https://openapi.baidu.com/oauth/2.0/authorize?client_id=abc&scope=basic%2Cnetdisk" +
            "&response_type=code&redirect_uri=https%3A%2F%2Fapi.oplist.org%2Fbaiduyun%2Fcallback" +
            "&state=xyz%2B1%26k%3Dv"
        assertEquals(
            "官方返回参数原样保留，不额外改写 display/state",
            core,
            BaiduLoginRelayPolicy.parseRequestsRedirectUrl("""{"text":"$core"}""")
        )

        val token = "122.9a8b7c6d5e4f3a2b1c0d.YaBcDeFgHiJk"
        val payload = """{"refresh_token":"$token","access_token":"acc"}"""
        val hash = Base64.getUrlEncoder().withoutPadding().encodeToString(payload.toByteArray(Charsets.UTF_8))
        assertEquals(
            token,
            OpenListLocalApiClient.extractBaiduRefreshTokenFromUrl("https://api.oplist.org/#$hash")
        )

        val errorPayload = """{"message_err":"invalid client id","client_uid":""}"""
        val errorHash = Base64.getUrlEncoder().withoutPadding()
            .encodeToString(errorPayload.toByteArray(Charsets.UTF_8))
        assertEquals(
            "invalid client id",
            OpenListLocalApiClient.extractBaiduCallbackError("https://api.oplist.org/#$errorHash")
        )
    }

    @Test
    fun openListApiErrorsBecomeActionableChineseMessagesWithoutRawJson() {
        val refreshErr = OpenListLocalApiClient.formatOpenListApiError(
            500,
            """{"code":500,"message":"failed init storage: failed to refresh token: invalid refresh token, lifetime changed","data":{"id":1}}""",
            "百度网盘挂载"
        )
        assertTrue(refreshErr.contains("refresh_token"))
        assertTrue(refreshErr.contains("失效") || refreshErr.contains("更新凭证"))
        assertFalse(refreshErr.contains("\"code\""))
        assertFalse(refreshErr.contains("{"))

        val emptyClient = OpenListLocalApiClient.formatOpenListApiError(
            500,
            """{"code":500,"message":"failed init storage: empty ClientID or ClientSecret"}""",
            "百度网盘挂载"
        )
        assertTrue(emptyClient.contains("ClientID"))

        val driverErr = OpenListLocalApiClient.formatOpenListApiError(
            500,
            """{"code":500,"message":"failed get driver new: driver not found"}""",
            "挂载"
        )
        assertTrue(driverErr.contains("驱动"))

        val cookieErr = OpenListLocalApiClient.formatOpenListApiError(
            500,
            """{"code":500,"message":"failed init storage: need login"}""",
            "夸克网盘挂载"
        )
        assertTrue(cookieErr.contains("Cookie") || cookieErr.contains("凭证"))

        val connErr = OpenListLocalApiClient.formatOpenListApiError(
            0,
            "dial tcp 127.0.0.1:5244: connect: connection refused",
            "刷新"
        )
        assertTrue(connErr.contains("服务未就绪"))
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonLoopbackBaseUrl() {
        OpenListLocalApiClient(baseUrl = "http://192.168.1.50:5244")
    }
}
