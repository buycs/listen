package com.xunting.data.db

import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Room 13 -> 14 显式安全迁移测试：
 * 1) 模拟执行 MIGRATION_13_14，校验对 schedule_steps / play_logs 的显式 ALTER SQL；
 * 2) 核对导出的 14.json schema 中 version=14 且两表 role_ids_json 均为 TEXT NOT NULL DEFAULT '[]'，
 *    与迁移 SQL 100% 匹配（避免 Room Migration 校验失败）。
 */
class Migration13To14Test {

    private fun captureMigrationSql(): List<String> {
        val executed = mutableListOf<String>()
        val proxy = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            if (method.name == "execSQL" && args != null && args.isNotEmpty()) {
                executed += args[0] as String
            }
            when (method.returnType) {
                java.lang.Boolean.TYPE -> false
                java.lang.Integer.TYPE -> 0
                java.lang.Long.TYPE -> 0L
                java.lang.Float.TYPE -> 0f
                java.lang.Double.TYPE -> 0.0
                else -> null
            }
        } as SupportSQLiteDatabase

        XuntingDatabase.MIGRATION_13_14.migrate(proxy)
        return executed
    }

    private fun locateSchema14(): File {
        val candidates = listOf(
            File("schemas/com.xunting.data.db.XuntingDatabase/14.json"),
            File("app/schemas/com.xunting.data.db.XuntingDatabase/14.json"),
            File("../app/schemas/com.xunting.data.db.XuntingDatabase/14.json")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("未找到 schema 14.json，当前目录=${File(".").absolutePath}")
    }

    @Test
    fun `migration 13 to 14 runs explicit additive ALTER statements only`() {
        assertEquals(13, XuntingDatabase.MIGRATION_13_14.startVersion)
        assertEquals(14, XuntingDatabase.MIGRATION_13_14.endVersion)

        val sqls = captureMigrationSql()
        assertEquals(
            listOf(
                "ALTER TABLE schedule_steps ADD COLUMN role_ids_json TEXT NOT NULL DEFAULT '[]'",
                "ALTER TABLE play_logs ADD COLUMN role_ids_json TEXT NOT NULL DEFAULT '[]'"
            ),
            sqls
        )
        // 绝不能出现删表/重建等破坏性 DDL
        assertTrue(sqls.none { it.contains("DROP TABLE", ignoreCase = true) })
        assertTrue(sqls.none { it.contains("DELETE FROM", ignoreCase = true) })
    }

    @Test
    fun `exported schema 14 matches migration column definitions exactly`() {
        val schemaFile = locateSchema14()
        val root = Json.parseToJsonElement(schemaFile.readText(Charsets.UTF_8)).jsonObject
        val database = root["database"]!!.jsonObject
        assertEquals(14, database["version"]!!.jsonPrimitive.intOrNull)

        val entities = database["entities"]!!.jsonArray.associateBy {
            it.jsonObject["tableName"]!!.jsonPrimitive.content
        }
        for (tableName in listOf("schedule_steps", "play_logs")) {
            val entity = entities[tableName]
            assertNotNull("schema 缺少表 $tableName", entity)
            val entityObj = entity!!.jsonObject
            val createSql = entityObj["createSql"]!!.jsonPrimitive.content
            assertTrue(
                "$tableName 建表 SQL 应包含 role_ids_json TEXT NOT NULL DEFAULT '[]'",
                createSql.contains("role_ids_json` TEXT NOT NULL DEFAULT '[]'")
            )
            val field = entityObj["fields"]!!.jsonArray
                .map { it.jsonObject }
                .firstOrNull { it["columnName"]?.jsonPrimitive?.content == "role_ids_json" }
            assertNotNull("$tableName 缺少 role_ids_json 字段", field)
            assertEquals("TEXT", field!!["affinity"]!!.jsonPrimitive.content)
            assertTrue(field["notNull"]!!.jsonPrimitive.booleanOrNull == true)
            assertEquals("'[]'", field["defaultValue"]?.jsonPrimitive?.content)
        }
    }
}
