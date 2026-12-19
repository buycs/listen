package com.xunting.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Test

/**
 * 设置页只读行弹窗编辑表单校验测试（纯 JVM）。
 */
class SettingsFormValidatorsTest {

    @Test
    fun `pin requires exactly four digits`() {
        assertNull(SettingsFormValidators.validatePin("2468"))
        assertNull(SettingsFormValidators.validatePin(" 1357 "))
        listOf("", "123", "12345", "12a4", "abcd", "12 4").forEach { bad ->
            assertNotNull("应校验失败：$bad", SettingsFormValidators.validatePin(bad))
        }
    }

    @Test
    fun `public web url allows blank reset and requires http scheme`() {
        assertNull(SettingsFormValidators.validatePublicWebUrl(""))
        assertNull(SettingsFormValidators.validatePublicWebUrl("   "))
        assertNull(SettingsFormValidators.validatePublicWebUrl("https://listen.xunting.workers.dev"))
        assertNull(SettingsFormValidators.validatePublicWebUrl("http://192.168.1.10:8080"))
        assertNotNull(SettingsFormValidators.validatePublicWebUrl("listen.example.com"))
        assertNotNull(SettingsFormValidators.validatePublicWebUrl("ftp://example.com"))
    }

    @Test
    fun `emqx tls and wss urls validate scheme prefixes`() {
        assertNull(SettingsFormValidators.validateTlsUrl(""))
        assertNull(SettingsFormValidators.validateTlsUrl("ssl://broker.example.com:8883"))
        assertNull(SettingsFormValidators.validateTlsUrl("tcp://broker.example.com:1883"))
        assertNotNull(SettingsFormValidators.validateTlsUrl("wss://broker.example.com:8084/mqtt"))

        assertNull(SettingsFormValidators.validateWssUrl(""))
        assertNull(SettingsFormValidators.validateWssUrl("wss://broker.example.com:8084/mqtt"))
        assertNotNull(SettingsFormValidators.validateWssUrl("ssl://broker.example.com:8883"))
        assertNotNull(SettingsFormValidators.validateWssUrl("broker.example.com"))
    }

    @Test
    fun `webdav url allows blank and requires http scheme`() {
        assertNull(SettingsFormValidators.validateWebDavUrl(""))
        assertNull(SettingsFormValidators.validateWebDavUrl("http://127.0.0.1:5244/dav"))
        assertNull(SettingsFormValidators.validateWebDavUrl("https://dav.example.com/dav"))
        assertNotNull(SettingsFormValidators.validateWebDavUrl("127.0.0.1:5244/dav"))
    }

    @Test
    fun `cache limit formatting and secret masking`() {
        assertEquals("不限", SettingsFormValidators.formatCacheLimit(0))
        assertEquals("不限", SettingsFormValidators.formatCacheLimit(-1))
        assertEquals("2 GB", SettingsFormValidators.formatCacheLimit(2048))
        assertEquals("5 GB", SettingsFormValidators.formatCacheLimit(5120))
        assertEquals("20 GB", SettingsFormValidators.formatCacheLimit(20480))
        assertEquals("未设置", SettingsFormValidators.maskSecret(""))
        assertEquals("未设置", SettingsFormValidators.maskSecret("   "))
        assertEquals("••••••", SettingsFormValidators.maskSecret("secret"))
    }
}
