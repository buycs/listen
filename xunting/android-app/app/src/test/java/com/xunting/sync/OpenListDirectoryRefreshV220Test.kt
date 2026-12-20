package com.xunting.sync

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.yield
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.boolean
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Web v220 网盘手动刷新穿透 OpenList 30 分钟缓存单测：
 * 1. WebDAV 路径规范化（根目录、中文、空格、/dav 剥离）；
 * 2. forceRefresh=false / 外部 WebDAV 不触发 /api/fs/list；
 * 3. 复用缓存 Token 触发 refresh=true，仅 401 时串行刷新一次并重试；
 * 4. 2 秒防抖与单飞去重；
 * 5. 穿透失败/超时/未就绪时返回失败供上层记录日志并平滑降级，不抛出阻塞。
 */
class OpenListDirectoryRefreshV220Test {

    private val localUrl = "http://127.0.0.1:5244/dav"
    private val externalUrl = "https://dav.example.com/dav"
    private val json = Json { ignoreUnknownKeys = true }

    @Test
    fun `webdav paths normalize to openlist fs paths`() {
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath(null))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath(""))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("   "))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/"))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/dav"))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/dav/"))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/DAV///"))
        assertEquals("/", OpenListDirectoryRefreshPolicy.toOpenListFsPath("\\dav\\"))

        // URL 编码中文与空格正确解码，剥离 /dav 前缀
        assertEquals(
            "/夸克网盘/英语 启蒙",
            OpenListDirectoryRefreshPolicy.toOpenListFsPath(
                "/dav/%E5%A4%B8%E5%85%8B%E7%BD%91%E7%9B%98/%E8%8B%B1%E8%AF%AD%20%E5%90%AF%E8%92%99"
            )
        )
        assertEquals(
            "/百度网盘/StoryLevel/Level C",
            OpenListDirectoryRefreshPolicy.toOpenListFsPath("/dav/百度网盘/StoryLevel/Level%20C")
        )
        // 字面加号不被误解码为空格
        assertEquals("/quark/a+b", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/dav/quark/a+b"))
        // 仅剥离最前导 /dav 段，路径中间同名目录保留
        assertEquals("/dav/x", OpenListDirectoryRefreshPolicy.toOpenListFsPath("/dav/dav/x"))
        assertEquals("/夸克网盘/英语", OpenListDirectoryRefreshPolicy.toOpenListFsPath("夸克网盘/英语"))
    }

    @Test
    fun `fs list request body contains refresh true and expected fields`() {
        val body = OpenListDirectoryRefreshPolicy.buildFsListRequestBody(
            "/dav/%E4%B8%AD%E6%96%87/%E8%8B%B1%E8%AF%AD%20%E5%90%AF%E8%92%99"
        )
        val obj = json.parseToJsonElement(body).jsonObject
        assertEquals("/中文/英语 启蒙", obj["path"]!!.jsonPrimitive.content)
        assertEquals("", obj["password"]!!.jsonPrimitive.content)
        assertEquals(1, obj["page"]!!.jsonPrimitive.content.toInt())
        assertEquals(0, obj["per_page"]!!.jsonPrimitive.content.toInt())
        assertTrue(obj["refresh"]!!.jsonPrimitive.boolean)
        assertEquals("/api/fs/list", OpenListDirectoryRefreshPolicy.FS_LIST_ENDPOINT)
    }

    @Test
    fun `forceRefresh false or external webdav never triggers fs list`() = runBlocking {
        var bypassCalls = 0
        val skipped = OpenListDirectoryRefreshPolicy.runBypassIfNeeded(
            forceRefresh = false,
            sourceBaseUrl = localUrl,
            remotePath = "/quark",
            onBypass = {
                bypassCalls++
                Result.success(Unit)
            }
        )
        assertNull(skipped)
        assertEquals(0, bypassCalls)
        assertFalse(OpenListDirectoryRefreshPolicy.shouldBypassCache(false, localUrl))

        var refreshCalls = 0
        val bypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = { Result.success("unexpected") },
            refreshCall = { _, _ ->
                refreshCalls++
                Result.success(Unit)
            }
        )
        val externalRes = bypass.refresh(externalUrl, "/quark")
        assertTrue(externalRes.isSuccess)
        assertEquals(0, refreshCalls)
        assertFalse(OpenListDirectoryRefreshPolicy.shouldBypassCache(true, externalUrl))
    }

    @Test
    fun `forceRefresh true reuses cached token and retries once on 401`() = runBlocking {
        val usedTokens = mutableListOf<String>()
        val usedPaths = mutableListOf<String>()
        var refresherCalls = 0
        var refreshCalls = 0
        val bypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = { failedToken ->
                refresherCalls++
                assertEquals("cached-token", failedToken)
                Result.success("fresh-token")
            },
            refreshCall = { token, fsPath ->
                refreshCalls++
                usedTokens.add(token)
                usedPaths.add(fsPath)
                if (token == "cached-token") {
                    Result.failure(OpenListApiException(401, "token is expired"))
                } else {
                    Result.success(Unit)
                }
            }
        )
        val result = bypass.refresh(localUrl, "/dav/%E4%B8%AD%E6%96%87")
        assertTrue(result.isSuccess)
        assertEquals(2, refreshCalls)
        assertEquals(listOf("cached-token", "fresh-token"), usedTokens)
        assertEquals(listOf("/中文", "/中文"), usedPaths)
        assertEquals(1, refresherCalls)
    }

    @Test
    fun `successful refresh does not refresh token and non 401 failure does not relogin`() = runBlocking {
        var refresherCalls = 0
        var refreshCalls = 0
        val okBypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = {
                refresherCalls++
                Result.success("fresh-token")
            },
            refreshCall = { _, _ ->
                refreshCalls++
                Result.success(Unit)
            }
        )
        assertTrue(okBypass.refresh(localUrl, "/quark").isSuccess)
        assertEquals(1, refreshCalls)
        assertEquals(0, refresherCalls)

        val failBypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = {
                refresherCalls++
                Result.success("fresh-token")
            },
            refreshCall = { _, _ -> Result.failure(OpenListApiException(429, "rate limited")) }
        )
        val failed = failBypass.refresh(localUrl, "/baidu")
        assertTrue(failed.isFailure)
        assertEquals(0, refresherCalls)
    }

    @Test
    fun `same path debounces within 2 seconds and single flights concurrent calls`() = runBlocking {
        var now = 10_000L
        var calls = 0
        val debounceBypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = { Result.success("fresh-token") },
            refreshCall = { _, _ ->
                calls++
                Result.success(Unit)
            },
            nowMs = { now },
            debounceMs = 2_000L
        )
        assertTrue(debounceBypass.refresh(localUrl, "/quark").isSuccess)
        assertTrue(debounceBypass.refresh(localUrl, "/quark").isSuccess)
        assertEquals(1, calls)
        now += 2_000L
        assertTrue(debounceBypass.refresh(localUrl, "/quark").isSuccess)
        assertEquals(2, calls)

        val gate = CompletableDeferred<Unit>()
        var singleFlightCalls = 0
        val singleFlightBypass = OpenListDirectoryCacheBypass(
            isServiceReady = { true },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = { Result.success("fresh-token") },
            refreshCall = { _, _ ->
                singleFlightCalls++
                gate.await()
                Result.success(Unit)
            },
            nowMs = { 1_000L },
            debounceMs = 0L
        )
        val first = async { singleFlightBypass.refresh(localUrl, "/quark") }
        val second = async { singleFlightBypass.refresh(localUrl, "/quark") }
        while (singleFlightCalls == 0) yield()
        gate.complete(Unit)
        val results = awaitAll(first, second)
        assertTrue(results.all { it.isSuccess })
        assertEquals(1, singleFlightCalls)
    }

    @Test
    fun `penetration failure and service not ready degrade without throwing`() = runBlocking {
        var failureLogs = 0
        val failure = OpenListDirectoryRefreshPolicy.runBypassIfNeeded(
            forceRefresh = true,
            sourceBaseUrl = localUrl,
            remotePath = "/quark",
            onBypass = { Result.failure(IllegalStateException("timeout")) },
            onFailure = { failureLogs++ }
        )
        assertTrue(failure!!.isFailure)
        assertEquals(1, failureLogs)

        val thrown = OpenListDirectoryRefreshPolicy.runBypassIfNeeded(
            forceRefresh = true,
            sourceBaseUrl = localUrl,
            remotePath = "/quark",
            onBypass = { throw IllegalStateException("boom") },
            onFailure = { failureLogs++ }
        )
        assertTrue(thrown!!.isFailure)
        assertEquals(2, failureLogs)

        var refreshCalls = 0
        val notReadyBypass = OpenListDirectoryCacheBypass(
            isServiceReady = { false },
            cachedTokenProvider = { "cached-token" },
            tokenRefresher = { Result.success("fresh-token") },
            refreshCall = { _, _ ->
                refreshCalls++
                Result.success(Unit)
            }
        )
        val notReady = notReadyBypass.refresh(localUrl, "/quark")
        assertTrue(notReady.isFailure)
        assertEquals(0, refreshCalls)
    }
}
