package com.xunting.remote

import com.xunting.data.db.ScheduleMode
import com.xunting.domain.schedule.ConflictPolicy
import com.xunting.domain.schedule.CopyResult
import com.xunting.domain.schedule.CopySlotsRequest
import com.xunting.domain.schedule.CopyStrategy
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 远程协议扩展测试：
 * - COPY_MODE 旧参数兼容（默认 OVERWRITE+SKIP）与新版可选字段解析；
 * - BATCH_DELETE_SLOTS / CLEAR_MODE 正常解析与异常参数拒收；
 * - COPY_MODE 结构化返回载荷（保留旧 slotIds 并附带统计字段）。
 */
class ScheduleBulkRemoteProtocolTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun obj(raw: String) = json.parseToJsonElement(raw).jsonObject

    private fun assertRejects(payload: String?, expectedMessage: String? = null) {
        val failure = runCatching {
            resolveCopyModeRequest(payload?.let { obj(it) })
        }.exceptionOrNull()
        assertTrue("期望解析失败：$payload", failure is IllegalArgumentException)
        assertFalse(failure?.message.isNullOrBlank())
        if (expectedMessage != null) assertEquals(expectedMessage, failure?.message)
    }

    @Test
    fun `legacy copy mode payload defaults to overwrite with all slots`() {
        val request = resolveCopyModeRequest(obj("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM"}"""))
        assertEquals(
            CopySlotsRequest(
                sourceMode = ScheduleMode.SCHOOL_DAY,
                targetMode = ScheduleMode.CUSTOM,
                slotIds = null,
                strategy = CopyStrategy.OVERWRITE,
                conflictPolicy = ConflictPolicy.SKIP
            ),
            request
        )
        // 兼容 from / to 别名与大小写/空白
        val alias = resolveCopyModeRequest(obj("""{"from":" rest_day ","to":" long_holiday "}"""))
        assertEquals(ScheduleMode.REST_DAY, alias.sourceMode)
        assertEquals(ScheduleMode.LONG_HOLIDAY, alias.targetMode)
        assertEquals(CopyStrategy.OVERWRITE, alias.strategy)
        assertEquals(ConflictPolicy.SKIP, alias.conflictPolicy)
        assertEquals(null, alias.slotIds)
        // optional JSON null treated as omitted
        val nullOptional = resolveCopyModeRequest(
            obj("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":null,"strategy":null,"conflictPolicy":null}""")
        )
        assertEquals(CopySlotsRequest(ScheduleMode.SCHOOL_DAY, ScheduleMode.CUSTOM), nullOptional)
    }

    @Test
    fun `copy mode payload parses subset slot ids strategy and conflict policy`() {
        val request = resolveCopyModeRequest(
            obj(
                """{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":[11,22,33],"strategy":" merge ","conflictPolicy":" append_steps "}"""
            )
        )
        assertEquals(CopySlotsRequest(
            sourceMode = ScheduleMode.SCHOOL_DAY,
            targetMode = ScheduleMode.CUSTOM,
            slotIds = listOf(11L, 22L, 33L),
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.APPEND_STEPS
        ), request)

        val replace = resolveCopyModeRequest(
            obj("""{"sourceMode":"SCHOOL_DAY","targetMode":"REST_DAY","strategy":"OVERWRITE","conflictPolicy":"REPLACE"}""")
        )
        assertEquals(CopyStrategy.OVERWRITE, replace.strategy)
        assertEquals(ConflictPolicy.REPLACE, replace.conflictPolicy)
        // empty array parses as no selected slot（由服务层返回“没有可复制的时间槽”清晰提示）
        val emptyIds = resolveCopyModeRequest(
            obj("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":[]}""")
        )
        assertEquals(emptyList<Long>(), emptyIds.slotIds)
    }

    @Test
    fun `copy mode payload rejects malformed parameters`() {
        assertRejects(null, "缺少 sourceMode")
        assertRejects("{}", "缺少 sourceMode")
        assertRejects("""{"sourceMode":"SCHOOL_DAY"}""", "缺少 targetMode")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"SCHOOL_DAY"}""", "源模式与目标模式不能相同")
        assertRejects("""{"sourceMode":"UNKNOWN","targetMode":"CUSTOM"}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"UNKNOWN"}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","strategy":"DROP"}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","strategy":123}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","conflictPolicy":"QUIT"}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","conflictPolicy":true}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":"1,2"}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":{"ids":[1]}}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":[1,"2"]}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":[1.5]}""")
        assertRejects("""{"sourceMode":"SCHOOL_DAY","targetMode":"CUSTOM","slotIds":[true]}""")
    }

    @Test
    fun `batch delete slots payload parses valid input and rejects malformed parameters`() {
        val valid = resolveBatchDeleteSlotsPayload(
            obj("""{"mode":" rest_day ","slotIds":[4,5]}""")
        )
        assertEquals(BatchDeleteSlotsPayload(ScheduleMode.REST_DAY, listOf(4L, 5L)), valid)

        fun rejects(raw: String?, expected: String? = null) {
            val failure = runCatching {
                resolveBatchDeleteSlotsPayload(raw?.let { obj(it) })
            }.exceptionOrNull()
            assertTrue("期望 BATCH_DELETE_SLOTS 解析失败：$raw", failure is IllegalArgumentException)
            assertFalse(failure?.message.isNullOrBlank())
            if (expected != null) assertEquals(expected, failure?.message)
        }

        rejects(null, "缺少 mode")
        rejects("{}", "缺少 mode")
        rejects("""{"mode":"UNKNOWN","slotIds":[1]}""")
        rejects("""{"mode":"CUSTOM"}""", "缺少 slotIds")
        rejects("""{"mode":"CUSTOM","slotIds":null}""", "缺少 slotIds")
        rejects("""{"mode":"CUSTOM","slotIds":[]}""", "slotIds 必须为非空整数数组")
        rejects("""{"mode":"CUSTOM","slotIds":"1,2"}""", "slotIds 必须为非空整数数组")
        rejects("""{"mode":"CUSTOM","slotIds":[1,"2"]}""", "slotIds 必须为非空整数数组")
        rejects("""{"mode":"CUSTOM","slotIds":[1,2.5]}""", "slotIds 必须为非空整数数组")
    }

    @Test
    fun `clear mode payload parses valid input and rejects malformed parameters`() {
        assertEquals(ScheduleMode.LONG_HOLIDAY, resolveClearModePayload(obj("""{"mode":" long_holiday "}""")))
        assertEquals(ScheduleMode.CUSTOM, resolveClearModePayload(obj("""{"mode":"custom"}""")))

        fun rejects(raw: String?, expected: String? = null) {
            val failure = runCatching {
                resolveClearModePayload(raw?.let { obj(it) })
            }.exceptionOrNull()
            assertTrue("期望 CLEAR_MODE 解析失败：$raw", failure is IllegalArgumentException)
            assertFalse(failure?.message.isNullOrBlank())
            if (expected != null) assertEquals(expected, failure?.message)
        }

        rejects(null, "缺少 mode")
        rejects("{}", "缺少 mode")
        rejects("""{"mode":""}""", "缺少 mode")
        rejects("""{"mode":"UNKNOWN"}""")
    }

    @Test
    fun `copy mode result json keeps legacy slotIds and carries structured stats`() {
        val request = CopySlotsRequest(
            sourceMode = ScheduleMode.SCHOOL_DAY,
            targetMode = ScheduleMode.CUSTOM,
            slotIds = listOf(1L, 2L),
            strategy = CopyStrategy.MERGE,
            conflictPolicy = ConflictPolicy.APPEND_STEPS
        )
        val result = CopyResult(
            copiedSlots = 2,
            skippedSlots = 1,
            replacedSlots = 3,
            appendedSlots = 4,
            copiedSteps = 9,
            targetSlotIds = listOf(100L, 101L)
        )
        val data = buildCopyModeResultJson(result, request)
        assertEquals("100,101", data["slotIds"]?.jsonPrimitive?.content)
        assertEquals("2", data["copiedSlots"]?.jsonPrimitive?.content)
        assertEquals("1", data["skippedSlots"]?.jsonPrimitive?.content)
        assertEquals("3", data["replacedSlots"]?.jsonPrimitive?.content)
        assertEquals("4", data["appendedSlots"]?.jsonPrimitive?.content)
        assertEquals("9", data["copiedSteps"]?.jsonPrimitive?.content)
        assertEquals("MERGE", data["strategy"]?.jsonPrimitive?.content)
        assertEquals("APPEND_STEPS", data["conflictPolicy"]?.jsonPrimitive?.content)

        // 旧版仅传 slotIds 的简明载荷仍保持原结构（无 strategy/conflictPolicy 也可）
        val legacy = buildCopyModeResultJson(
            CopyResult(copiedSlots = 1, copiedSteps = 2, targetSlotIds = listOf(500L))
        )
        assertEquals("500", legacy["slotIds"]?.jsonPrimitive?.content)
        assertEquals("1", legacy["copiedSlots"]?.jsonPrimitive?.content)
        assertEquals("0", legacy["skippedSlots"]?.jsonPrimitive?.content)
        assertFalse(legacy.containsKey("strategy"))
    }
}
