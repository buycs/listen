package com.xunting.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RemoteProtocolTest {

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
    }

    @Test
    fun `pairing qr payload round-trip serialization stays compact`() {
        val payload = PairingQrPayload(
            v = 1,
            wss = "wss://demo.emqxsl.com:8084/mqtt",
            u = "xunting",
            p = "secret123",
            d = "xt-12345678",
            pin = "1234"
        )
        val encoded = json.encodeToString(payload)
        assertTrue(encoded.length < 180)
        val decoded = json.decodeFromString<PairingQrPayload>(encoded)
        assertEquals(payload, decoded)
    }

    @Test
    fun `remote command request parses action, pin and payload`() {
        val raw = """{"reqId":"r1","pin":"1234","action":"SET_SPEED","payload":{"speed":1.25}}"""
        val req = json.decodeFromString<RemoteCommandRequest>(raw)
        assertEquals("r1", req.reqId)
        assertEquals("1234", req.pin)
        assertEquals("SET_SPEED", req.action)
        assertTrue(req.payload?.containsKey("speed") == true)
    }

    @Test
    fun `global pause epoch clamps the long max value rounded by javascript`() {
        // JS 把 9223372036854775807 舍入成 2^63 后序列化出的实际报文
        val payload = json.parseToJsonElement("""{"untilEpochSec":9223372036854776000}""").jsonObject
        assertEquals(Long.MAX_VALUE, payload.epochSecOrNull("untilEpochSec"))
    }

    @Test
    fun `global pause epoch accepts the exact long max value as string`() {
        val payload = json.parseToJsonElement("""{"untilEpochSec":"9223372036854775807"}""").jsonObject
        assertEquals(Long.MAX_VALUE, payload.epochSecOrNull("untilEpochSec"))
    }

    @Test
    fun `global pause epoch parses plain values and rejects garbage`() {
        val payload = json.parseToJsonElement("""{"untilEpochSec":4102444800,"bogus":"abc"}""").jsonObject
        assertEquals(4102444800L, payload.epochSecOrNull("untilEpochSec"))
        assertNull(payload.epochSecOrNull("missing"))
        assertNull(payload.epochSecOrNull("bogus"))
    }

    @Test
    fun `upsert plan resumeEnabled mapping preserves legacy web requests`() {
        // 旧版 Web 未携带 resumeEnabled（null）时：完整保留原 playMode，绝不误关续播
        assertEquals("SEQ_RESUME", resolvePlanPlayModeWithResume("SEQ_RESUME", null))
        assertEquals("ALL", resolvePlanPlayModeWithResume("ALL", null))
        assertEquals("SLIDING_WINDOW", resolvePlanPlayModeWithResume("SLIDING_WINDOW", null))

        // 新版 Web 显式携带 resumeEnabled：按方案 B 映射
        assertEquals("SEQ_RESUME", resolvePlanPlayModeWithResume("ALL", true))
        assertEquals("ALL", resolvePlanPlayModeWithResume("SEQ_RESUME", false))

        // 非顺序模式不受 resumeEnabled 误覆盖
        assertEquals("SLIDING_WINDOW", resolvePlanPlayModeWithResume("SLIDING_WINDOW", true))
        assertEquals("EBBINGHAUS", resolvePlanPlayModeWithResume("EBBINGHAUS", false))
    }

    @Test
    fun `listening plan dto keeps backward compatibility for loopAtEnd and resumeEnabled`() {
        val legacyJson = """{"id":1,"name":"老计划","playMode":"SEQ_RESUME"}"""
        val decoded = json.decodeFromString<ListeningPlanDto>(legacyJson)
        assertTrue(decoded.loopAtEnd)
        assertEquals(false, decoded.resumeEnabled)
        assertEquals("SEQ_RESUME", decoded.playMode)
    }

    @Test
    fun `sliding window nullable resumeEnabled preserves legacy json and merges explicit value`() {
        // 模拟旧版 Web 未携带 resumeEnabled 且 modeParamsJson 不含该键 -> 保留原有 false
        val existingRaw = """{"targetRounds":4,"resumeRewindSec":60,"resumeEnabled":false}"""
        val legacyMerged = com.xunting.domain.compiler.PlanModeParams.merge(
            existingRaw = com.xunting.domain.compiler.PlanModeParams.encode(
                com.xunting.domain.compiler.PlanModeParams.mergeJson(existingRaw, """{"resumeRewindSec":120}""")
            ),
            resumeEnabled = null
        )
        assertEquals(false, legacyMerged.resumeEnabled)
        assertEquals(120, legacyMerged.resumeRewindSec)
        assertEquals(4, legacyMerged.targetRounds)

        // 显式携带 resumeEnabled = true -> 合并写入且不改写 SLIDING_WINDOW playMode
        assertEquals("SLIDING_WINDOW", resolvePlanPlayModeWithResume("SLIDING_WINDOW", true))
        val explicitTrue = com.xunting.domain.compiler.PlanModeParams.merge(
            existingRaw = com.xunting.domain.compiler.PlanModeParams.encode(legacyMerged),
            resumeEnabled = true
        )
        assertEquals(true, explicitTrue.resumeEnabled)
        assertEquals(true, com.xunting.domain.compiler.PlanModeParams.isSlidingResumeEnabled(
            com.xunting.domain.compiler.PlanModeParams.encode(explicitTrue)
        ))
    }

    @Test
    fun `clear queue action dispatches case insensitively and notifies state mutation`() = runBlocking {
        val raw = """{"reqId":"r2","pin":"1234","action":"CLEAR_QUEUE","payload":null}"""
        val req = json.decodeFromString<RemoteCommandRequest>(raw)
        assertEquals("r2", req.reqId)
        assertEquals("1234", req.pin)
        assertEquals("CLEAR_QUEUE", req.action)
        assertNull(req.payload)

        for (action in listOf("CLEAR_QUEUE", "clear_queue")) {
            var cleared = 0
            val mutated = mutableListOf<Boolean>()
            dispatchClearQueueAction(
                action = action,
                onClearQueue = { cleared++ },
                onStateMutated = { mutated.add(it) }
            )
            assertEquals(1, cleared)
            assertEquals(listOf(false), mutated)
        }

        val failed = runCatching {
            dispatchClearQueueAction(
                action = "UNKNOWN_ACTION",
                onClearQueue = {},
                onStateMutated = {}
            )
        }
        assertTrue(failed.isFailure)
        assertEquals("未知指令: UNKNOWN_ACTION", failed.exceptionOrNull()?.message)
    }
}
