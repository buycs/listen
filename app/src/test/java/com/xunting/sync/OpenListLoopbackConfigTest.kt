package com.xunting.sync

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.nio.file.Files

/**
 * OpenList 回环绑定配置单测：
 * 确保启动前强制将 scheme.address 锁定为 127.0.0.1，且保留原有配置字段。
 */
class OpenListLoopbackConfigTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun newTempDir(): File = Files.createTempDirectory("openlist-loopback-test").toFile()

    @Test
    fun `empty data dir creates loopback config and stays fresh until real data exists`() {
        val dir = newTempDir()
        try {
            assertTrue(OpenListLoopbackConfig.isFreshDataDir(dir))
            val configFile = OpenListLoopbackConfig.ensureLoopbackBindConfig(dir)
            assertTrue(configFile.isFile)

            val root = json.parseToJsonElement(configFile.readText(Charsets.UTF_8)) as JsonObject
            val scheme = root["scheme"] as JsonObject
            assertEquals("127.0.0.1", (scheme["address"] as JsonPrimitive).contentOrNull)
            assertEquals(5244, (scheme["http_port"] as JsonPrimitive).intOrNull)

            // 仅存在预写 config.json 时仍应视为空库，避免首次初始化被跳过
            assertTrue(OpenListLoopbackConfig.isFreshDataDir(dir))

            // 出现真实数据文件后不再视为空库
            File(dir, "data.db").writeText("sqlite")
            assertFalse(OpenListLoopbackConfig.isFreshDataDir(dir))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `existing config with 0_0_0_0 is rewritten to loopback preserving all other keys`() {
        val dir = newTempDir()
        try {
            val configFile = File(dir, "config.json")
            configFile.writeText(
                """
                {
                  "jwt_secret": "keep-me",
                  "database": { "type": "sqlite3", "db_file": "data.db" },
                  "scheme": {
                    "address": "0.0.0.0",
                    "http_port": 5244,
                    "https_port": -1,
                    "unix_file": ""
                  }
                }
                """.trimIndent(),
                Charsets.UTF_8
            )

            OpenListLoopbackConfig.ensureLoopbackBindConfig(dir)
            val root = json.parseToJsonElement(configFile.readText(Charsets.UTF_8)) as JsonObject
            assertEquals("keep-me", (root["jwt_secret"] as JsonPrimitive).contentOrNull)
            val db = root["database"] as JsonObject
            assertEquals("sqlite3", (db["type"] as JsonPrimitive).contentOrNull)
            val scheme = root["scheme"] as JsonObject
            assertEquals("127.0.0.1", (scheme["address"] as JsonPrimitive).contentOrNull)
            assertEquals(5244, (scheme["http_port"] as JsonPrimitive).intOrNull)
            assertEquals(-1, (scheme["https_port"] as JsonPrimitive).intOrNull)
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `already loopback config stays idempotent and corrupted json recovers safely`() {
        val dir = newTempDir()
        try {
            val configFile = File(dir, "config.json")
            val original = """{"jwt_secret":"abc","scheme":{"address":"127.0.0.1","http_port":5244}}"""
            configFile.writeText(original, Charsets.UTF_8)
            OpenListLoopbackConfig.ensureLoopbackBindConfig(dir)
            assertEquals(original, configFile.readText(Charsets.UTF_8))

            configFile.writeText("{not valid json", Charsets.UTF_8)
            OpenListLoopbackConfig.ensureLoopbackBindConfig(dir)
            val recovered = json.parseToJsonElement(configFile.readText(Charsets.UTF_8)) as JsonObject
            val scheme = recovered["scheme"] as JsonObject
            assertEquals("127.0.0.1", (scheme["address"] as JsonPrimitive).contentOrNull)
            assertEquals(5244, (scheme["http_port"] as JsonPrimitive).intOrNull)
        } finally {
            dir.deleteRecursively()
        }
    }
}
