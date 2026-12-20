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
 * Room 14 -> 15 显式迁移验证：LOCAL/NETDISK 来源字段、目录联合唯一索引与下载任务新字段/状态迁移。
 */
class Migration14To15Test {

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
        XuntingDatabase.MIGRATION_14_15.migrate(proxy)
        return executed
    }

    private fun locateSchema15(): File {
        val candidates = listOf(
            File("schemas/com.xunting.data.db.XuntingDatabase/15.json"),
            File("app/schemas/com.xunting.data.db.XuntingDatabase/15.json"),
            File("../app/schemas/com.xunting.data.db.XuntingDatabase/15.json")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("未找到 schema 15.json，当前目录=${File(".").absolutePath}")
    }

    @Test
    fun `migration 14 to 15 adds source columns rebuilds folder unique index and migrates task states`() {
        assertEquals(14, XuntingDatabase.MIGRATION_14_15.startVersion)
        assertEquals(15, XuntingDatabase.MIGRATION_14_15.endVersion)
        val sqls = captureMigrationSql()
        val joined = sqls.joinToString("\n")

        assertTrue(joined.contains("ALTER TABLE folders ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'"))
        assertTrue(joined.contains("ALTER TABLE tracks ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'"))
        assertTrue(joined.contains("ALTER TABLE listening_plans ADD COLUMN source TEXT NOT NULL DEFAULT 'LOCAL'"))
        assertTrue(joined.contains("UPDATE tracks SET source = 'NETDISK'"))
        assertTrue(
            "旧网盘排课必须随目录迁移同步置为 NETDISK",
            sqls.any { it.contains("UPDATE listening_plans SET source = 'NETDISK'") && it.contains("f.source = 'NETDISK'") }
        )
        assertTrue(
            "排课目录匹配需兼容前后斜杠与反斜杠",
            sqls.any { it.contains("listening_plans.source_uri") && it.contains("REPLACE") }
        )
        assertTrue(joined.contains("DROP INDEX IF EXISTS `index_folders_relative_path`"))
        assertTrue(joined.contains("CREATE UNIQUE INDEX IF NOT EXISTS `index_folders_source_relative_path`"))
        assertTrue(joined.contains("ALTER TABLE download_tasks ADD COLUMN completed_files INTEGER NOT NULL DEFAULT 0"))
        assertTrue(joined.contains("UPDATE download_tasks SET status = 'QUEUED' WHERE status IN ('PENDING', 'PAUSED')"))
        assertTrue(joined.contains("UPDATE download_tasks SET status = 'COMPLETED' WHERE status = 'DONE'"))
        assertTrue(sqls.none { it.contains("DROP TABLE", ignoreCase = true) })
    }

    @Test
    fun `exported schema 15 matches source columns composite index and task fields`() {
        val root = Json.parseToJsonElement(locateSchema15().readText(Charsets.UTF_8)).jsonObject
        val database = root["database"]!!.jsonObject
        assertEquals(15, database["version"]!!.jsonPrimitive.intOrNull)
        val entities = database["entities"]!!.jsonArray.associateBy {
            it.jsonObject["tableName"]!!.jsonPrimitive.content
        }

        fun field(entity: String, column: String) = entities[entity]!!.jsonObject["fields"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["columnName"]!!.jsonPrimitive.content == column }

        listOf("folders", "tracks", "listening_plans").forEach { table ->
            val source = field(table, "source")
            assertEquals("TEXT", source["affinity"]!!.jsonPrimitive.content)
            assertTrue(source["notNull"]!!.jsonPrimitive.booleanOrNull == true)
            assertEquals("'LOCAL'", source["defaultValue"]?.jsonPrimitive?.content)
        }
        val folderIndices = entities["folders"]!!.jsonObject["indices"]!!.jsonArray.map { it.jsonObject }
        val composite = folderIndices.firstOrNull { it["name"]!!.jsonPrimitive.content == "index_folders_source_relative_path" }
        assertNotNull(composite)
        assertEquals(true, composite!!["unique"]!!.jsonPrimitive.booleanOrNull)
        assertEquals(
            listOf("source", "relative_path"),
            composite["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
        )

        listOf(
            "title" to "''",
            "completed_files" to "0",
            "total_files" to "1",
            "speed_bytes_per_sec" to "0",
            "updated_at" to "0"
        ).forEach { (column, default) ->
            assertEquals(default, field("download_tasks", column)["defaultValue"]?.jsonPrimitive?.content)
        }
    }
}
