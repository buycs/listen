package com.xunting.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
import androidx.datastore.preferences.core.edit
import androidx.datastore.preferences.core.stringPreferencesKey
import com.xunting.AppBrandConfig
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.nio.file.Files

/**
 * 内置默认公网控制页地址、旧 workers.dev 平滑迁移与三级回退顺序测试：
 * 手动填写 > 内置默认公网地址 > 局域网地址（仅开发期内置默认为空时才会走到第三级）。
 */
class PublicWebBaseUrlTest {

    private val default = XuntingPreferences.DEFAULT_PUBLIC_WEB_BASE_URL
    private val legacy = XuntingPreferences.LEGACY_DEFAULT_PUBLIC_WEB_BASE_URL
    private val lan = "http://192.168.1.50:8080"

    @Test
    fun `built-in default is a non-empty https base url without trailing slash`() {
        assertEquals(AppBrandConfig.DEFAULT_PUBLIC_WEB_BASE_URL, default)
        assertEquals("https://listen.xtbox.top", default)
        assertEquals("https://listen.xunting.workers.dev", legacy)
        assertTrue(default.startsWith("https://"))
        assertEquals(false, default.endsWith("/"))
        // 设置页占位提示即内置默认地址：留空即使用
        assertEquals(default, AppBrandConfig.PUBLIC_WEB_URL_PLACEHOLDER)
        assertEquals("$default/version.json", AppBrandConfig.VERSION_MANIFEST_URL)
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
    fun `legacy workers dev default is migrated to new default`() {
        listOf(
            "https://listen.xunting.workers.dev",
            "https://listen.xunting.workers.dev/",
            "https://listen.xunting.workers.dev///",
            "  https://listen.xunting.workers.dev/  ",
            "HTTPS://LISTEN.XUNTING.WORKERS.DEV/"
        ).forEach { oldDefault ->
            assertTrue("应识别为旧默认：$oldDefault", XuntingPreferences.isLegacyDefaultPublicWebUrl(oldDefault))
            assertEquals(default, XuntingPreferences.migrateLegacyPublicWebBaseUrl(oldDefault))
            assertEquals(default, XuntingPreferences.resolveEffectivePublicWebUrl(oldDefault, lan))
        }
        // 空白同样迁移到新默认
        assertEquals(default, XuntingPreferences.migrateLegacyPublicWebBaseUrl(null))
        assertEquals(default, XuntingPreferences.migrateLegacyPublicWebBaseUrl("   "))
        // 旧内置默认地址同样自动纠正为新默认
        assertEquals(
            default,
            XuntingPreferences.resolveEffectivePublicWebUrl("", lan, brandDefault = legacy)
        )
    }

    @Test
    fun `manually configured custom url is preserved and never overwritten`() {
        assertFalse(XuntingPreferences.isLegacyDefaultPublicWebUrl("https://remote.example.com"))
        assertEquals(
            "https://remote.example.com",
            XuntingPreferences.migrateLegacyPublicWebBaseUrl("https://remote.example.com/")
        )
        assertEquals(
            "https://remote.example.com",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://remote.example.com/", lan)
        )
        assertEquals(
            "https://remote.example.com",
            XuntingPreferences.resolveEffectivePublicWebUrl("  https://remote.example.com  ", lan)
        )
        // 填写值带末尾多个斜杠时只去掉末尾斜杠，路径保留
        assertEquals(
            "https://remote.example.com/console",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://remote.example.com/console//", lan)
        )
        // 自定义地址（含历史 workers.dev 风格的子域但并非旧默认）不受迁移影响
        assertEquals(
            "https://listen.xunting.workers.dev.example.com",
            XuntingPreferences.resolveEffectivePublicWebUrl("https://listen.xunting.workers.dev.example.com/", lan)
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

    @Test
    fun `datastore read migrates legacy url and startup migration persists it`() = runBlocking {
        val key = stringPreferencesKey("public_web_base_url")
        val file = Files.createTempFile("xunting-prefs-", ".preferences_pb").toFile()
        file.delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            store.edit { it[key] = "https://listen.xunting.workers.dev/" }
            val prefs = XuntingPreferences(store)
            assertEquals(default, prefs.settingsFlow.first().publicWebBaseUrl)
            assertTrue(prefs.migrateLegacyPublicWebBaseUrlIfNeeded())
            assertEquals(default, store.data.first()[key])
            assertFalse(prefs.migrateLegacyPublicWebBaseUrlIfNeeded())
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun `datastore startup migration fills blank url with new default`() = runBlocking {
        val key = stringPreferencesKey("public_web_base_url")
        val file = Files.createTempFile("xunting-prefs-", ".preferences_pb").toFile()
        file.delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            val prefs = XuntingPreferences(store)
            assertEquals(default, prefs.settingsFlow.first().publicWebBaseUrl)
            assertTrue(prefs.migrateLegacyPublicWebBaseUrlIfNeeded())
            assertEquals(default, store.data.first()[key])
        } finally {
            scope.cancel()
            file.delete()
        }
    }

    @Test
    fun `datastore startup migration preserves custom url verbatim`() = runBlocking {
        val key = stringPreferencesKey("public_web_base_url")
        val file = Files.createTempFile("xunting-prefs-", ".preferences_pb").toFile()
        file.delete()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        val store = PreferenceDataStoreFactory.create(scope = scope) { file }
        try {
            store.edit { it[key] = "https://remote.example.com/" }
            val prefs = XuntingPreferences(store)
            assertEquals("https://remote.example.com", prefs.settingsFlow.first().publicWebBaseUrl)
            assertFalse(prefs.migrateLegacyPublicWebBaseUrlIfNeeded())
            // 原始自定义配置（含末尾斜杠）严格保留，不被改写为新默认
            assertEquals("https://remote.example.com/", store.data.first()[key])
        } finally {
            scope.cancel()
            file.delete()
        }
    }
}
