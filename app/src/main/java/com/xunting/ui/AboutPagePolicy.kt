package com.xunting.ui

import com.xunting.AppBrandConfig
import com.xunting.update.UpdateCheckResult
import com.xunting.update.UpdateCheckUiState

/** 第三方开源声明 · 核心内置组件（GPL / AGPL，整卡可点击查看上游源码） */
data class AboutNoticeComponent(
    val name: String,
    val version: String,
    val license: String,
    val purpose: String,
    val sourceUrl: String
)

/**
 * 关于页外链、轻提示文案、检查更新按钮文案与第三方开源声明结构化目录（纯 Kotlin，无 Android 依赖，便于单测）。
 * - 声明目录与仓库根目录 THIRD_PARTY_NOTICES.md 保持一致，界面只渲染结构化字段，绝不直接展示原始 Markdown；
 * - 「检查更新」按钮文案随现有手动检查更新状态变化。
 */
object AboutPagePolicy {
    /** 使用指南（文档站） */
    const val USER_GUIDE_URL: String = "https://docs.xtbox.top/listen"

    /** 支持项目（右侧按钮是否渲染由 BuildConfig.ENABLE_SPONSOR_ENTRY 控制） */
    const val SPONSOR_URL: String = "https://xtbox.top/sponsor"

    /** 公众号名称 */
    const val OFFICIAL_ACCOUNT_NAME: String = "拾级伴学"

    /** 反馈邮箱与预填主题 */
    const val SUPPORT_EMAIL: String = "support@xtbox.top"
    const val FEEDBACK_MAIL_SUBJECT: String = "[拾级伴听反馈]"

    const val LINK_OPEN_FAILED_NOTICE: String = "未能打开链接，已复制到剪贴板"
    const val MAIL_APP_MISSING_NOTICE: String = "未找到邮件应用，已复制邮箱地址"

    /** 顶部单行副标前半句（口号），后半段由 subtitleSuffix 接续 */
    const val SLOGAN: String = "循声而行，拾级而上"

    const val UPDATE_IDLE_LABEL: String = "检查更新"
    const val UPDATE_CHECKING_LABEL: String = "正在检查…"
    const val UPDATE_UP_TO_DATE_LABEL: String = "已是最新"

    const val UPDATE_SHEET_TITLE: String = "发现新版本"
    const val UPDATE_DOWNLOAD_LABEL: String = "前往下载"
    const val UPDATE_LATER_LABEL: String = "稍后再说"
    const val UPDATE_EMPTY_NOTES_TEXT: String = "包含若干体验优化与问题修复"

    const val NOTICES_INTRO: String = "拾级伴听基于 AGPL-3.0 协议开源。内置 Jellyfin FFmpeg 为未修改上游构建；arm64-v8a 版 OpenList 基于上游 v4.2.10（7c26f10）源码按 16 KB 内存页兼容参数自行交叉编译，点击下方卡片可查看对应上游源码。"
    const val CONTENT_NEUTRALITY_TITLE: String = "内容中立与网盘免责声明"
    const val CONTENT_NEUTRALITY_DISCLAIMER: String = "本应用为纯本地与个人音频播放工具，不内置、不提供、不传播任何音频内容；可选网盘挂载仅用于访问用户自有合法网盘账号，请自行遵守版权法规及对应网盘服务条款。"
    const val FRAMEWORK_SECTION_TITLE: String = "主要开源框架 · Apache-2.0"
    const val NOTICES_FILE_LINK_TEXT: String = "完整依赖清单见源码仓库 THIRD_PARTY_NOTICES"

    /** 完整依赖清单：源码仓库根目录 THIRD_PARTY_NOTICES.md */
    val NOTICES_FILE_URL: String = AppBrandConfig.PROJECT_HOME_URL + "/blob/main/THIRD_PARTY_NOTICES.md"

    /** 核心内置组件（GPL / AGPL） */
    val coreComponents: List<AboutNoticeComponent> = listOf(
        AboutNoticeComponent(
            name = "OpenList",
            version = "v4.2.10 (7c26f10)",
            license = "AGPL-3.0",
            purpose = "网盘挂载服务",
            sourceUrl = "https://github.com/OpenListTeam/OpenList"
        ),
        AboutNoticeComponent(
            name = "Jellyfin Media3 FFmpeg",
            version = "1.5.0+1",
            license = "GPL-3.0",
            purpose = "FLAC / ALAC 等音频软解扩展",
            sourceUrl = "https://github.com/jellyfin/jellyfin-androidx-media"
        )
    )

    /** 主要开源框架（均为 Apache-2.0）轻标签，按展示顺序 */
    val frameworkTags: List<String> = listOf(
        "Jetpack Compose",
        "AndroidX Media3",
        "Room",
        "Ktor",
        "OkHttp",
        "HiveMQ MQTT",
        "ZXing"
    )

    /** 界面内绝不出现的原始 Markdown 符号 */
    private val rawMarkdownMarkers = listOf("#", "|", "---", "`", "**")

    /** 顶部单行副标后半段：版本号 + 协议（不展示括号构建号） */
    fun subtitleSuffix(versionName: String): String =
        " · v$versionName · ${AppBrandConfig.APP_LICENSE_NAME}"

    /** 「检查更新」主按钮文案：检查中 / 已是最新 / 其余回到默认 */
    fun updateButtonLabel(state: UpdateCheckUiState): String = when (state) {
        UpdateCheckUiState.Checking -> UPDATE_CHECKING_LABEL
        UpdateCheckUiState.Idle -> UPDATE_IDLE_LABEL
        is UpdateCheckUiState.Done -> when (state.result) {
            is UpdateCheckResult.UpToDate -> UPDATE_UP_TO_DATE_LABEL
            else -> UPDATE_IDLE_LABEL
        }
    }

    /** 规范化展示版本号：去除多余空白与重复前导 v/V，避免拼接出 "vv1.0.10" */
    private fun normalizeVersionLabel(versionName: String): String =
        versionName.trim().removePrefix("v").removePrefix("V").trim()

    /** 静默发现新版本时，关于页版本信息下方的轻巧单行提示文案 */
    fun updateBannerText(versionName: String): String {
        val label = normalizeVersionLabel(versionName)
        return "发现新版本 v$label · 查看更新 ›"
    }

    /** 更新弹窗副标题：展示版本号与可选更新日期（旧清单无日期字段时仅展示版本号） */
    fun updateSheetSubtitle(versionName: String, releaseDate: String = ""): String {
        val label = normalizeVersionLabel(versionName)
        val date = releaseDate.trim()
        return if (date.isNotEmpty()) "v$label · 更新日期 $date" else "v$label"
    }

    /** 仅当用户本次手动点击「检查更新」且检测到新版本时自动拉起更新弹窗；静默检查绝不自动弹窗 */
    fun shouldAutoOpenUpdateSheet(manualTriggerPending: Boolean, state: UpdateCheckUiState): Boolean {
        if (!manualTriggerPending) return false
        val done = state as? UpdateCheckUiState.Done ?: return false
        return done.result is UpdateCheckResult.UpdateAvailable
    }

    /** 反馈邮件 mailTo 链接（RFC 6068 subject 参数预填主题） */
    fun feedbackMailToUri(): String =
        "mailto:$SUPPORT_EMAIL?subject=${percentEncodeUtf8(FEEDBACK_MAIL_SUBJECT)}"

    fun hasRawMarkdown(text: String): Boolean = rawMarkdownMarkers.any { text.contains(it) }

    /** 声明弹层会渲染到界面的全部文案（供单测兜底校验） */
    fun noticeDisplayTexts(): List<String> = buildList {
        add(NOTICES_INTRO)
        add(CONTENT_NEUTRALITY_TITLE)
        add(CONTENT_NEUTRALITY_DISCLAIMER)
        add(FRAMEWORK_SECTION_TITLE)
        add(NOTICES_FILE_LINK_TEXT)
        coreComponents.forEach { component ->
            add(component.name)
            add(component.version)
            add(component.license)
            add(component.purpose)
        }
        frameworkTags.forEach { tag -> add(tag) }
    }

    /** 未保留字符按 UTF-8 百分号编码（RFC 3986），用于 mailTo 主题预填 */
    internal fun percentEncodeUtf8(text: String): String = buildString {
        text.toByteArray(Charsets.UTF_8).forEach { byte ->
            val code = byte.toInt() and 0xFF
            val char = code.toChar()
            val unreserved = char in 'a'..'z' || char in 'A'..'Z' || char in '0'..'9' ||
                char == '-' || char == '.' || char == '_' || char == '~'
            if (unreserved) {
                append(char)
            } else {
                append('%')
                append(code.toString(16).uppercase().padStart(2, '0'))
            }
        }
    }
}
