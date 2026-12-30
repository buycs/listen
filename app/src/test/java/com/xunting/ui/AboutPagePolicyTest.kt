package com.xunting.ui

import com.xunting.update.UpdateCheckResult
import com.xunting.update.UpdateCheckUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class AboutPagePolicyTest {

    @Test
    fun `guide link points to listen docs and sponsor link points to docs site root`() {
        assertEquals("https://docs.xtbox.top/listen", AboutPagePolicy.USER_GUIDE_URL)
        assertEquals("https://xtbox.top/sponsor", AboutPagePolicy.SPONSOR_URL)
    }

    @Test
    fun `feedback mailto uri keeps plain address and percent-encodes subject`() {
        assertEquals("support@xtbox.top", AboutPagePolicy.SUPPORT_EMAIL)
        assertEquals(
            "mailto:support@xtbox.top?subject=%5B%E6%8B%BE%E7%BA%A7%E4%BC%B4%E5%90%AC%E5%8F%8D%E9%A6%88%5D",
            AboutPagePolicy.feedbackMailToUri()
        )
    }

    @Test
    fun `wechat entry copies the official account name only`() {
        assertEquals("拾级伴学", AboutPagePolicy.OFFICIAL_ACCOUNT_NAME)
    }

    @Test
    fun `single-line subtitle is slogan followed by version and license without build number`() {
        assertEquals("循声而行，拾级而上", AboutPagePolicy.SLOGAN)
        assertEquals(" · v1.0.9 · AGPL-3.0", AboutPagePolicy.subtitleSuffix("1.0.9"))
        assertEquals(" · v2.1.0 · AGPL-3.0", AboutPagePolicy.subtitleSuffix("2.1.0"))
        val whole = AboutPagePolicy.SLOGAN + AboutPagePolicy.subtitleSuffix("1.0.9")
        assertEquals("循声而行，拾级而上 · v1.0.9 · AGPL-3.0", whole)
        assertFalse(whole.contains("("))
    }

    @Test
    fun `check-update button label reflects existing update state`() {
        assertEquals("检查更新", AboutPagePolicy.updateButtonLabel(UpdateCheckUiState.Idle))
        assertEquals("正在检查…", AboutPagePolicy.updateButtonLabel(UpdateCheckUiState.Checking))

        val upToDate = AboutPagePolicy.updateButtonLabel(
            UpdateCheckUiState.Done(UpdateCheckResult.UpToDate(latestVersionCode = 13, latestVersionName = "1.0.9"))
        )
        assertEquals("已是最新", upToDate)

        val updateAvailable = AboutPagePolicy.updateButtonLabel(
            UpdateCheckUiState.Done(
                UpdateCheckResult.UpdateAvailable(
                    latestVersionCode = 14,
                    latestVersionName = "1.0.10",
                    releaseNotes = emptyList(),
                    downloadUrl = "https://example.com/app.apk"
                )
            )
        )
        assertEquals("检查更新", updateAvailable)

        val failed = AboutPagePolicy.updateButtonLabel(
            UpdateCheckUiState.Done(UpdateCheckResult.Failed("网络异常"))
        )
        assertEquals("检查更新", failed)
    }

    @Test
    fun `core embedded components match copyleft notices`() {
        assertEquals(2, AboutPagePolicy.coreComponents.size)

        val openList = AboutPagePolicy.coreComponents[0]
        assertEquals("OpenList", openList.name)
        assertEquals("v4.2.10 (7c26f10)", openList.version)
        assertEquals("AGPL-3.0", openList.license)
        assertEquals("https://github.com/OpenListTeam/OpenList", openList.sourceUrl)

        val ffmpeg = AboutPagePolicy.coreComponents[1]
        assertEquals("Jellyfin Media3 FFmpeg", ffmpeg.name)
        assertEquals("1.5.0+1", ffmpeg.version)
        assertEquals("GPL-3.0", ffmpeg.license)
        assertEquals("FLAC / ALAC 等音频软解扩展", ffmpeg.purpose)
        assertFalse(ffmpeg.purpose.contains("WMA"))
        assertFalse(ffmpeg.purpose.contains("APE"))
        assertEquals("https://github.com/jellyfin/jellyfin-androidx-media", ffmpeg.sourceUrl)

        AboutPagePolicy.coreComponents.forEach { component ->
            assertTrue(component.name.isNotBlank())
            assertTrue(component.purpose.isNotBlank())
            assertTrue(component.sourceUrl.startsWith("https://"))
        }
    }

    @Test
    fun `framework tag cloud lists the seven apache frameworks in display order`() {
        assertEquals(
            listOf("Jetpack Compose", "AndroidX Media3", "Room", "Ktor", "OkHttp", "HiveMQ MQTT", "ZXing"),
            AboutPagePolicy.frameworkTags
        )
        assertEquals("主要开源框架 · Apache-2.0", AboutPagePolicy.FRAMEWORK_SECTION_TITLE)
    }

    @Test
    fun `full notices link targets the notices file in the source repository`() {
        assertEquals(
            "https://github.com/buycs/listen/blob/main/THIRD_PARTY_NOTICES.md",
            AboutPagePolicy.NOTICES_FILE_URL
        )
        assertEquals("完整依赖清单见源码仓库 THIRD_PARTY_NOTICES", AboutPagePolicy.NOTICES_FILE_LINK_TEXT)
    }

    @Test
    fun `notices intro states openlist 16kb rebuild and content neutrality disclaimer`() {
        assertTrue(AboutPagePolicy.NOTICES_INTRO.contains("7c26f10"))
        assertTrue(AboutPagePolicy.NOTICES_INTRO.contains("16 KB"))
        assertTrue(AboutPagePolicy.CONTENT_NEUTRALITY_DISCLAIMER.isNotBlank())
        assertFalse(AboutPagePolicy.hasRawMarkdown(AboutPagePolicy.CONTENT_NEUTRALITY_TITLE))
        assertFalse(AboutPagePolicy.hasRawMarkdown(AboutPagePolicy.CONTENT_NEUTRALITY_DISCLAIMER))
    }

    @Test
    fun `notices screen text never contains raw markdown symbols`() {
        val texts = AboutPagePolicy.noticeDisplayTexts()
        assertTrue(texts.size > 10)
        texts.forEach { text ->
            assertFalse("raw markdown in: $text", AboutPagePolicy.hasRawMarkdown(text))
        }
    }

    @Test
    fun `raw markdown detector recognizes every forbidden marker`() {
        listOf("# 标题", "a | b", "---", "`code`", "**bold**").forEach { text ->
            assertTrue(text, AboutPagePolicy.hasRawMarkdown(text))
        }
        assertFalse(AboutPagePolicy.hasRawMarkdown("v4.2.10 · 网盘挂载服务"))
        assertFalse(AboutPagePolicy.hasRawMarkdown("完整依赖清单见源码仓库 THIRD_PARTY_NOTICES"))
    }

    @Test
    fun `update banner and sheet subtitle format version and optional date cleanly`() {
        assertEquals("发现新版本 v1.0.10 · 查看更新 ›", AboutPagePolicy.updateBannerText("1.0.10"))
        assertEquals("发现新版本 v1.0.10 · 查看更新 ›", AboutPagePolicy.updateBannerText("v1.0.10"))
        assertEquals("v1.0.10 · 更新日期 2026-12-27", AboutPagePolicy.updateSheetSubtitle("1.0.10", "2026-12-27"))
        assertEquals("v1.0.10 · 更新日期 2026-12-27", AboutPagePolicy.updateSheetSubtitle("V1.0.10", " 2026-12-27 "))
        assertEquals("v1.0.10", AboutPagePolicy.updateSheetSubtitle("1.0.10", ""))
        assertEquals("v1.0.10", AboutPagePolicy.updateSheetSubtitle("v1.0.10"))
    }

    @Test
    fun `update sheet auto-opens only for manual check yielding update available`() {
        val updateAvailable = UpdateCheckUiState.Done(
            UpdateCheckResult.UpdateAvailable(
                latestVersionCode = 14,
                latestVersionName = "1.0.10",
                releaseNotes = listOf("优化弹窗体验"),
                downloadUrl = "https://xtbox.top/download/listen",
                releaseDate = "2026-12-27"
            )
        )
        val upToDate = UpdateCheckUiState.Done(UpdateCheckResult.UpToDate(14, "1.0.10"))
        val failed = UpdateCheckUiState.Done(UpdateCheckResult.Failed("网络异常"))

        // 手动触发 + 有新版本 → 自动弹出
        assertTrue(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = updateAvailable))
        // 静默检查进入页面 → 绝不自动弹出
        assertFalse(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = false, state = updateAvailable))
        // 手动触发但无新版/失败/检查中/空闲 → 不弹出
        assertFalse(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = upToDate))
        assertFalse(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = failed))
        assertFalse(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = UpdateCheckUiState.Checking))
        assertFalse(AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = UpdateCheckUiState.Idle))
    }
}
