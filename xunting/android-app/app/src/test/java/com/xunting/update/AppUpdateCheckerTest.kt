package com.xunting.update

import kotlinx.coroutines.CancellationException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException

/**
 * 静态版本清单 version.json 解析、versionCode 比对与异常兜底测试（纯 JVM）。
 */
class AppUpdateCheckerTest {

    private val validManifest = """
        {
          "latestVersionCode": 10,
          "latestVersionName": "1.0.6",
          "releaseNotes": ["  新增权限向导  ", "", "  修复若干问题"],
          "downloadUrl": "https://github.com/buycs/listen/releases",
          "extraIgnoredField": "ignored"
        }
    """.trimIndent()

    @Test
    fun `parses valid manifest and ignores unknown fields`() {
        val manifest = AppUpdateChecker.parseManifest(validManifest)
        assertNotNull(manifest)
        assertEquals(10, manifest!!.latestVersionCode)
        assertEquals("1.0.6", manifest.latestVersionName)
        // 解析保留原始条目（空条目在 compare 阶段再过滤）
        assertEquals(3, manifest.releaseNotes.size)
        assertEquals("https://github.com/buycs/listen/releases", manifest.downloadUrl)
    }

    @Test
    fun `newer remote version yields update available with trimmed notes and download url`() {
        val result = AppUpdateChecker.check(currentVersionCode = 9, rawJson = validManifest)
        val update = result as UpdateCheckResult.UpdateAvailable
        assertEquals(10, update.latestVersionCode)
        assertEquals("1.0.6", update.latestVersionName)
        assertEquals(listOf("新增权限向导", "修复若干问题"), update.releaseNotes)
        assertEquals("https://github.com/buycs/listen/releases", update.downloadUrl)
    }

    @Test
    fun `equal or older remote version is reported as up to date`() {
        assertEquals(
            10,
            (AppUpdateChecker.check(10, validManifest) as UpdateCheckResult.UpToDate).latestVersionCode
        )
        assertEquals(
            10,
            (AppUpdateChecker.check(11, validManifest) as UpdateCheckResult.UpToDate).latestVersionCode
        )
    }

    @Test
    fun `blank version name falls back to version code`() {
        val raw = """{"latestVersionCode":12,"latestVersionName":"   ","releaseNotes":[],"downloadUrl":"https://example.com/releases"}"""
        val update = AppUpdateChecker.check(9, raw) as UpdateCheckResult.UpdateAvailable
        assertEquals("12", update.latestVersionName)
    }

    @Test
    fun `malformed or incomplete manifests fail gracefully without throwing`() {
        val badInputs = listOf(
            null,
            "",
            "   ",
            "not-json",
            "[]",
            """{"latestVersionCode": 10}""", // 缺少 downloadUrl
            """{"latestVersionCode": 0, "downloadUrl": "https://example.com"}""",
            """{"latestVersionCode": -3, "latestVersionName": "x", "downloadUrl": "https://example.com"}""",
            """{"latestVersionCode": "abc", "downloadUrl": "https://example.com"}"""
        )
        badInputs.forEach { raw ->
            val result = AppUpdateChecker.check(9, raw)
            assertTrue("应返回 Failed：$raw", result is UpdateCheckResult.Failed)
            assertEquals(AppUpdateChecker.INVALID_MANIFEST_MESSAGE, (result as UpdateCheckResult.Failed).reason)
            assertNull(AppUpdateChecker.parseManifest(raw))
        }
    }

    @Test
    fun `fetch exception and null response are converted to friendly failure results`() {
        val thrown = AppUpdateChecker.checkWithFetch(9) { throw IOException("timeout") }
        assertTrue(thrown is UpdateCheckResult.Failed)
        assertEquals(AppUpdateChecker.NETWORK_FAILURE_MESSAGE, (thrown as UpdateCheckResult.Failed).reason)

        val missing = AppUpdateChecker.checkWithFetch(9) { null }
        assertTrue(missing is UpdateCheckResult.Failed)
        assertEquals(AppUpdateChecker.INVALID_MANIFEST_MESSAGE, (missing as UpdateCheckResult.Failed).reason)

        val ok = AppUpdateChecker.checkWithFetch(9) { validManifest }
        assertTrue(ok is UpdateCheckResult.UpdateAvailable)
    }

    @Test
    fun `cancellation is rethrown instead of being swallowed`() {
        var rethrown = false
        try {
            AppUpdateChecker.checkWithFetch(9) { throw CancellationException("cancelled") }
        } catch (_: CancellationException) {
            rethrown = true
        }
        assertTrue(rethrown)
    }

    @Test
    fun `bom prefixed manifest is accepted`() {
        val withBom = "\uFEFF" + validManifest
        val result = AppUpdateChecker.check(9, withBom)
        assertTrue(result is UpdateCheckResult.UpdateAvailable)
        assertFalse((result as UpdateCheckResult.UpdateAvailable).releaseNotes.isEmpty())
    }
}
