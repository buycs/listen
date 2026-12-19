package com.xunting.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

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
    }

    @Test(expected = IllegalArgumentException::class)
    fun rejectsNonLoopbackBaseUrl() {
        OpenListLocalApiClient(baseUrl = "http://192.168.1.50:5244")
    }
}
