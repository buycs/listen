package com.xunting.data.prefs

import androidx.datastore.preferences.core.PreferenceDataStoreFactory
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
import java.io.File
import java.nio.file.Files

/**
 * 私有 EMQX 配置单一权威源回归测试：
 * - 显式保存过 pool 后导入私有 JSON，必须切为 private 且四字段原子持久化；
 * - 无有效节点地址的导入必须拒绝，不改写现有模式/凭据；
 * - 配对指纹为非敏感 12 位小写十六进制摘要，配置变化时随之变化。
 */
class MqttConfigImportTest {

    private val sampleAesKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY="

    @Test
    fun `import private json switches explicit pool mode and persists all four fields`() = runBlocking {
        val dir = Files.createTempDirectory("xunting-prefs-import").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(dir, "xunting-test.preferences_pb") }
            )
            val prefs = XuntingPreferences(store)
            prefs.saveEmqxConfig(
                tlsUrl = "ssl://old.example.com:8883",
                wssUrl = "wss://old.example.com:8084/mqtt",
                username = "old_user",
                password = "old_password"
            )
            prefs.setMqttMode("pool")
            assertEquals("pool", prefs.settingsFlow.first().mqttMode)

            val result = prefs.importEmqxConfigJson(
                """
                {
                  "brokerTlsUrl": "ssl://new.example.com:8883",
                  "brokerWssUrl": "wss://new.example.com:8084/mqtt",
                  "username": "new_user",
                  "password": "new_password",
                  "pin": "2468"
                }
                """.trimIndent()
            )
            assertTrue(result.isSuccess)

            // 重新读取同一 DataStore，验证持久化结果不是内存瞬时值
            val saved = XuntingPreferences(store).settingsFlow.first()
            assertEquals("private", saved.mqttMode)
            assertEquals("ssl://new.example.com:8883", saved.mqttTlsUrl)
            assertEquals("wss://new.example.com:8084/mqtt", saved.mqttWssUrl)
            assertEquals("new_user", saved.mqttUsername)
            assertEquals("new_password", saved.mqttPassword)
            assertEquals("2468", saved.pin)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `import json without any broker address is rejected without mutating existing config`() = runBlocking {
        val dir = Files.createTempDirectory("xunting-prefs-reject").toFile()
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        try {
            val store = PreferenceDataStoreFactory.create(
                scope = scope,
                produceFile = { File(dir, "xunting-test.preferences_pb") }
            )
            val prefs = XuntingPreferences(store)
            prefs.saveEmqxConfig(
                tlsUrl = "ssl://keep.example.com:8883",
                wssUrl = "wss://keep.example.com:8084/mqtt",
                username = "keep_user",
                password = "keep_password"
            )
            prefs.setMqttMode("pool")

            val result = prefs.importEmqxConfigJson(
                """{"username":"new_user","password":"new_password"}"""
            )
            assertTrue(result.isFailure)
            assertTrue(result.exceptionOrNull()?.message?.contains("TLS") == true)

            val saved = prefs.settingsFlow.first()
            assertEquals("pool", saved.mqttMode)
            assertEquals("ssl://keep.example.com:8883", saved.mqttTlsUrl)
            assertEquals("wss://keep.example.com:8084/mqtt", saved.mqttWssUrl)
            assertEquals("keep_user", saved.mqttUsername)
            assertEquals("keep_password", saved.mqttPassword)
        } finally {
            scope.cancel()
            dir.deleteRecursively()
        }
    }

    @Test
    fun `resolve mqtt mode respects explicit mode and infers private only from legacy tls or wss`() {
        assertEquals("pool", XuntingPreferences.resolveMqttMode("pool", "ssl://a:8883", "wss://a:8084/mqtt"))
        assertEquals("private", XuntingPreferences.resolveMqttMode("private", "", ""))
        assertEquals("private", XuntingPreferences.resolveMqttMode(null, "ssl://a:8883", ""))
        assertEquals("private", XuntingPreferences.resolveMqttMode(null, "", "wss://a:8084/mqtt"))
        assertEquals("pool", XuntingPreferences.resolveMqttMode(null, "", ""))
    }

    @Test
    fun `pairing revision is 12 lowercase hex and changes when private config changes`() {
        val base = AppSettings(
            deviceId = "xt-rev001",
            pin = "6789",
            mqttMode = "private",
            mqttTlsUrl = "ssl://private.example.com:8883",
            mqttWssUrl = "wss://private.example.com:8084/mqtt",
            mqttUsername = "secret_user",
            mqttPassword = "secret_password",
            remoteAesKey = sampleAesKey
        )

        val revision = XuntingPreferences.computePairingRevision(base)
        assertTrue(revision.matches(Regex("[0-9a-f]{12}")))
        assertEquals(revision, XuntingPreferences.computePairingRevision(base.copy()))

        assertFalse(revision == XuntingPreferences.computePairingRevision(base.copy(mqttPassword = "other")))
        assertFalse(revision == XuntingPreferences.computePairingRevision(base.copy(mqttWssUrl = "wss://other.example.com:8084/mqtt")))
        assertFalse(revision == XuntingPreferences.computePairingRevision(base.copy(remoteAesKey = "MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=".reversed())))
        assertFalse(revision.contains("secret"))
        assertFalse(revision.contains("private.example.com"))
        assertFalse(revision.contains("6789"))
    }

    @Test
    fun `validate private pairing requires valid wss only in private mode`() {
        val privateValid = AppSettings(
            mqttMode = "private",
            mqttWssUrl = "wss://private.example.com:8084/mqtt",
            mqttUsername = "user",
            mqttPassword = "pass"
        )
        val validated = XuntingPreferences.validatePrivatePairing(privateValid)
        assertEquals("private.example.com", validated?.h)
        assertEquals(8084, validated?.p)
        assertEquals("user", validated?.u)
        assertEquals("pass", validated?.w)

        assertEquals(null, XuntingPreferences.validatePrivatePairing(privateValid.copy(mqttWssUrl = "")))
        assertEquals(null, XuntingPreferences.validatePrivatePairing(privateValid.copy(mqttWssUrl = "wss://")))
        assertEquals(null, XuntingPreferences.validatePrivatePairing(privateValid.copy(mqttMode = "pool")))
    }
}
