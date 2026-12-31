package com.xunting.data.db

import android.database.Cursor
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.lang.reflect.Proxy

/**
 * Room 15 -> 16 迁移验证与导出 schema 16.json 结构校验。
 */
class Migration15To16Test {

    private fun fakeCursor(columns: List<String>, rows: List<List<Any?>>): Cursor {
        var index = -1
        return Proxy.newProxyInstance(
            Cursor::class.java.classLoader,
            arrayOf(Cursor::class.java)
        ) { _, method, args ->
            when (method.name) {
                "moveToNext" -> {
                    index++
                    index < rows.size
                }
                "getColumnIndex" -> columns.indexOf(args?.get(0) as? String)
                "getString" -> rows[index][args!![0] as Int]?.toString()
                "getInt" -> when (val v = rows[index][args!![0] as Int]) {
                    is Number -> v.toInt()
                    is Boolean -> if (v) 1 else 0
                    is String -> v.toInt()
                    else -> 0
                }
                "getLong" -> (rows[index][args!![0] as Int] as? Number)?.toLong() ?: 0L
                "getFloat" -> (rows[index][args!![0] as Int] as? Number)?.toFloat() ?: 0f
                "isNull" -> rows[index][args!![0] as Int] == null
                "close" -> Unit
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as Cursor
    }

    private fun locateSchema16(): File {
        val candidates = listOf(
            File("schemas/com.xunting.data.db.XuntingDatabase/16.json"),
            File("app/schemas/com.xunting.data.db.XuntingDatabase/16.json"),
            File("../app/schemas/com.xunting.data.db.XuntingDatabase/16.json")
        )
        return candidates.firstOrNull { it.exists() }
            ?: error("未找到 schema 16.json，当前目录=${File(".").absolutePath}")
    }

    @Test
    fun `migration 15 to 16 reuses unified migrator drops steps before slots and writes days_of_week`() {
        assertEquals(15, XuntingDatabase.MIGRATION_15_16.startVersion)
        assertEquals(16, XuntingDatabase.MIGRATION_15_16.endVersion)

        val execLog = mutableListOf<Pair<String, Array<Any?>?>>()
        val proxyDb = Proxy.newProxyInstance(
            SupportSQLiteDatabase::class.java.classLoader,
            arrayOf(SupportSQLiteDatabase::class.java)
        ) { _, method, args ->
            when (method.name) {
                "query" -> {
                    val sql = args?.get(0) as? String ?: ""
                    when {
                        sql.startsWith("PRAGMA table_info(`schedule_slots`)") -> fakeCursor(
                            listOf("cid", "name"),
                            listOf(listOf(0, "id"), listOf(1, "mode"), listOf(2, "start_time"))
                        )
                        sql.contains("FROM mode_weekday_configs") -> fakeCursor(
                            listOf("mode", "weekdays_mask"),
                            listOf(
                                listOf("SCHOOL_DAY", 0b0011111),
                                listOf("REST_DAY", 0b1100000),
                                listOf("CUSTOM", 0)
                            )
                        )
                        sql.contains("FROM schedule_slots") -> fakeCursor(
                            listOf("id", "mode", "start_time", "label", "enabled", "speaker_vol_override", "headset_vol_override"),
                            listOf(
                                listOf(1L, "SCHOOL_DAY", "07:20", "上学", 1, null, null),
                                listOf(2L, "CUSTOM", "10:00", "未绑", 1, null, null)
                            )
                        )
                        sql.contains("FROM schedule_steps") -> fakeCursor(
                            listOf(
                                "id", "slot_id", "order_index", "plan_id", "stop_type", "repeat_count",
                                "duration_limit_min", "max_duration_min", "speed", "enabled",
                                "mode_params_json", "role_ids_json"
                            ),
                            listOf(
                                listOf(10L, 1L, 0, 100L, "BY_DURATION", 1, 20, null, null, 1, null, "[]"),
                                listOf(20L, 2L, 0, 101L, "BY_DURATION", 1, 15, null, null, 1, null, "[]")
                            )
                        )
                        else -> fakeCursor(emptyList(), emptyList())
                    }
                }
                "execSQL" -> {
                    val sql = args!![0] as String
                    @Suppress("UNCHECKED_CAST")
                    val bindArgs = if (args.size > 1) args[1] as? Array<Any?> else null
                    execLog += sql to bindArgs
                    Unit
                }
                else -> when (method.returnType) {
                    java.lang.Boolean.TYPE -> false
                    java.lang.Integer.TYPE -> 0
                    java.lang.Long.TYPE -> 0L
                    java.lang.Float.TYPE -> 0f
                    java.lang.Double.TYPE -> 0.0
                    else -> null
                }
            }
        } as SupportSQLiteDatabase

        XuntingDatabase.MIGRATION_15_16.migrate(proxyDb)

        val dropStepsIdx = execLog.indexOfFirst { it.first.contains("DROP TABLE IF EXISTS schedule_steps") }
        val dropSlotsIdx = execLog.indexOfFirst { it.first.contains("DROP TABLE IF EXISTS schedule_slots") }
        assertTrue("应先删除子表再重建父表防级联误删", dropStepsIdx in 0 until dropSlotsIdx)

        val slotInserts = execLog.filter { it.first.trimStart().startsWith("INSERT INTO schedule_slots") }
        assertEquals(2, slotInserts.size)
        val regularBind = slotInserts.single { it.second!![1] == "REGULAR" }.second!!
        val holidayBind = slotInserts.single { it.second!![1] == "HOLIDAY" }.second!!
        assertEquals("1,2,3,4,5", regularBind[7])
        assertEquals("1,2,3,4,5,6,7", holidayBind[7])

        // 防呆兜底 SQL 存在
        assertTrue(execLog.any { it.first.contains("UPDATE schedule_slots SET days_of_week = '1,2,3,4,5,6,7'") })
    }

    @Test
    fun `exported schema 16 has days_of_week column and non-unique composite index`() {
        val root = Json.parseToJsonElement(locateSchema16().readText(Charsets.UTF_8)).jsonObject
        val database = root["database"]!!.jsonObject
        assertEquals(16, database["version"]!!.jsonPrimitive.intOrNull)

        val entities = database["entities"]!!.jsonArray.associateBy {
            it.jsonObject["tableName"]!!.jsonPrimitive.content
        }
        val slotEntity = entities["schedule_slots"]!!.jsonObject
        val daysField = slotEntity["fields"]!!.jsonArray
            .map { it.jsonObject }
            .first { it["columnName"]!!.jsonPrimitive.content == "days_of_week" }
        assertEquals("TEXT", daysField["affinity"]!!.jsonPrimitive.content)
        assertTrue(daysField["notNull"]!!.jsonPrimitive.booleanOrNull == true)
        assertEquals("'1,2,3,4,5,6,7'", daysField["defaultValue"]?.jsonPrimitive?.content)

        val indices = slotEntity["indices"]!!.jsonArray.map { it.jsonObject }
        val modeTimeIndex = indices.first { it["name"]!!.jsonPrimitive.content == "index_schedule_slots_mode_start_time" }
        assertFalse("必须移除 UNIQUE(mode, start_time) 限制", modeTimeIndex["unique"]!!.jsonPrimitive.booleanOrNull == true)
        assertEquals(
            listOf("mode", "start_time"),
            modeTimeIndex["columnNames"]!!.jsonArray.map { it.jsonPrimitive.content }
        )
    }
}
