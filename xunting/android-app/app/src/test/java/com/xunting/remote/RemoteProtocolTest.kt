package com.xunting.remote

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
}
