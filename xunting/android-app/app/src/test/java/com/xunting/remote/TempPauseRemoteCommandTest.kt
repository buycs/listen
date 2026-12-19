package com.xunting.remote

import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 远控临时暂停（TEMP_PAUSE / CANCEL_TEMP_PAUSE）路由分发、参数校验与响应结构单测
 */
class TempPauseRemoteCommandTest {

    private val json = Json { ignoreUnknownKeys = true }

    private fun payload(raw: String?): JsonObject? =
        raw?.let { json.parseToJsonElement(it).jsonObject }

    /** 模拟 RemoteCommandRouter.handle 的统一异常捕获，返回统一响应信封 */
    private suspend fun runCommand(
        action: String,
        payload: JsonObject?,
        onTempPause: suspend (Int, Boolean) -> Boolean = { _, _ -> true },
        onCancelTempPause: suspend (Boolean) -> Unit = {},
        stateProvider: () -> TempPauseStateSnapshot = { TempPauseStateSnapshot() },
        onStateMutated: (Boolean) -> Unit = {}
    ): RemoteCommandResponse {
        return try {
            val data: JsonElement = dispatchTempPauseAction(
                action = action,
                payload = payload,
                onTempPause = onTempPause,
                onCancelTempPause = onCancelTempPause,
                stateProvider = stateProvider,
                onStateMutated = onStateMutated
            )
            RemoteCommandResponse(reqId = "req-1", ok = true, action = action, data = data)
        } catch (t: Throwable) {
            RemoteCommandResponse(
                reqId = "req-1",
                ok = false,
                action = action,
                error = t.message ?: "执行失败"
            )
        }
    }

    @Test
    fun `temp pause accepts legal minutes and returns resume timestamp and minutes`() = runBlocking {
        val baseResumeAt = 1_765_900_000_000L
        for (minutes in listOf(5, 10, 1, 60)) {
            var calledMinutes = -1
            var calledAllowToggleOff = true
            val mutations = mutableListOf<Boolean>()
            val resumeAt = baseResumeAt + minutes * 60_000L

            val resp = runCommand(
                action = "TEMP_PAUSE",
                payload = payload("""{"minutes":$minutes}"""),
                onTempPause = { m, allow ->
                    calledMinutes = m
                    calledAllowToggleOff = allow
                    true
                },
                stateProvider = {
                    TempPauseStateSnapshot(
                        tempPauseResumeAtMs = resumeAt,
                        tempPauseMinutes = minutes
                    )
                },
                onStateMutated = { mutations.add(it) }
            )

            assertTrue("minutes=$minutes 应成功", resp.ok)
            assertNull(resp.error)
            assertEquals(minutes, calledMinutes)
            assertFalse(calledAllowToggleOff)
            assertEquals(listOf(false), mutations)

            val data = resp.data?.jsonObject
            assertEquals("true", data?.get("active")?.jsonPrimitive?.content)
            assertEquals(resumeAt.toString(), data?.get("tempPauseUntilMs")?.jsonPrimitive?.content)
            assertEquals(minutes.toString(), data?.get("tempPauseMinutes")?.jsonPrimitive?.content)
        }
    }

    @Test
    fun `temp pause forwards allowToggleOff flag to playback service`() = runBlocking {
        var receivedAllow = false
        val resp = runCommand(
            action = "TEMP_PAUSE",
            payload = payload("""{"minutes":5,"allowToggleOff":true}"""),
            onTempPause = { _, allow ->
                receivedAllow = allow
                true
            },
            stateProvider = { TempPauseStateSnapshot(tempPauseResumeAtMs = 123L, tempPauseMinutes = 5) }
        )
        assertTrue(resp.ok)
        assertTrue(receivedAllow)
    }

    @Test
    fun `temp pause rejects missing and out of range minutes with clear error`() = runBlocking {
        val missingCases = listOf<JsonObject?>(
            null,
            payload("{}")
        )
        for (p in missingCases) {
            var invoked = false
            val resp = runCommand(
                action = "TEMP_PAUSE",
                payload = p,
                onTempPause = { _, _ -> invoked = true; true }
            )
            assertFalse(resp.ok)
            assertEquals("缺少临时暂停分钟数 minutes", resp.error)
            assertNull(resp.data)
            assertFalse(invoked)
        }

        for (minutes in listOf(0, -5, 61, 999)) {
            var invoked = false
            val resp = runCommand(
                action = "TEMP_PAUSE",
                payload = payload("""{"minutes":$minutes}"""),
                onTempPause = { _, _ -> invoked = true; true }
            )
            assertFalse("minutes=$minutes 应被拒绝", resp.ok)
            assertEquals("临时暂停分钟数需在 1~60 之间", resp.error)
            assertNull(resp.data)
            assertFalse(invoked)
        }
    }

    @Test
    fun `temp pause returns error without crash when not playing`() = runBlocking {
        val mutations = mutableListOf<Boolean>()
        val resp = runCommand(
            action = "TEMP_PAUSE",
            payload = payload("""{"minutes":5}"""),
            onTempPause = { _, _ -> false },
            onStateMutated = { mutations.add(it) }
        )
        assertFalse(resp.ok)
        assertEquals("当前未在播放，无法开启临时暂停", resp.error)
        assertNull(resp.data)
        assertTrue(mutations.isEmpty())
    }

    @Test
    fun `cancel temp pause defaults to resume immediately`() = runBlocking {
        val resumeArgs = mutableListOf<Boolean>()
        val mutations = mutableListOf<Boolean>()
        val resp = runCommand(
            action = "CANCEL_TEMP_PAUSE",
            payload = payload("{}"),
            onCancelTempPause = { resumeArgs.add(it) },
            onStateMutated = { mutations.add(it) }
        )
        assertTrue(resp.ok)
        assertEquals(listOf(true), resumeArgs)
        assertEquals(listOf(false), mutations)
        val data = resp.data?.jsonObject
        assertEquals("false", data?.get("active")?.jsonPrimitive?.content)
        assertEquals("true", data?.get("resumed")?.jsonPrimitive?.content)
    }

    @Test
    fun `cancel temp pause with resume false keeps paused state`() = runBlocking {
        val resumeArgs = mutableListOf<Boolean>()
        val resp = runCommand(
            action = "CANCEL_TEMP_PAUSE",
            payload = payload("""{"resume":false}"""),
            onCancelTempPause = { resumeArgs.add(it) }
        )
        assertTrue(resp.ok)
        assertEquals(listOf(false), resumeArgs)
        val data = resp.data?.jsonObject
        assertEquals("false", data?.get("active")?.jsonPrimitive?.content)
        assertEquals("false", data?.get("resumed")?.jsonPrimitive?.content)
    }
}
