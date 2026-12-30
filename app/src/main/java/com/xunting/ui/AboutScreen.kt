package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.PathParser
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.AppBrandConfig
import com.xunting.BuildConfig
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.update.UpdateCheckResult
import com.xunting.update.UpdateCheckUiState
import kotlinx.coroutines.delay

/** 关于页可打开的底部弹层 */
private enum class AboutSheet {
    Feedback,
    Notices,
    Update
}

/** 底部长内容弹层（声明 / 更新日志）总高上限（占屏幕高度比例）与固定头部/底栏估算高度 */
private const val NOTICES_SHEET_MAX_FRACTION = 0.8f
private val NOTICES_SHEET_CHROME_HEIGHT = 96.dp
private val UPDATE_SHEET_CHROME_HEIGHT = 176.dp

/**
 * 底部弹层内的轻提示（2.4s 自清）：弹层为独立窗口，Activity 级 Snackbar 会被遮挡，故在弹层内就地提示。
 */
private class AboutSheetNotice(
    val text: () -> String?,
    val notify: (String) -> Unit
)

/** 外链 ↗ 线性图标（与 HearthIcons 同规格：24×24 画布、1.75px 描边、圆头圆角，零 Emoji） */
private val AboutExternalLinkIcon: ImageVector by lazy {
    ImageVector.Builder(
        name = "AboutExternalLink",
        defaultWidth = 24.dp,
        defaultHeight = 24.dp,
        viewportWidth = 24f,
        viewportHeight = 24f
    ).apply {
        val stroke = SolidColor(Color.Black)
        listOf("M7 17 17 7", "M9 7h8v8").forEach { d ->
            addPath(
                pathData = PathParser().parsePathString(d).toNodes().toList(),
                fill = null,
                stroke = stroke,
                strokeLineWidth = 1.75f,
                strokeLineCap = StrokeCap.Round,
                strokeLineJoin = StrokeJoin.Round
            )
        }
    }.build()
}

@Composable
private fun rememberAboutSheetNotice(): AboutSheetNotice {
    var noticeText by remember { mutableStateOf<String?>(null) }
    var noticeNonce by remember { mutableIntStateOf(0) }
    LaunchedEffect(noticeNonce) {
        if (noticeText == null) return@LaunchedEffect
        delay(2400L)
        noticeText = null
    }
    return remember {
        AboutSheetNotice(
            text = { noticeText },
            notify = {
                noticeText = it
                noticeNonce += 1
            }
        )
    }
}

/**
 * 系统设置 → 关于：无框居中品牌区 + 4 项入口 + 检查更新 / 支持项目双按钮 + 淡灰页脚（360dp 常规屏一屏装完）。
 */
@Composable
internal fun AboutSection(viewModel: MainViewModel) {
    val clipboard = LocalClipboardManager.current
    val uriHandler = LocalUriHandler.current
    val updateState by viewModel.updateCheckState.collectAsState()
    val availableUpdate = (updateState as? UpdateCheckUiState.Done)?.result as? UpdateCheckResult.UpdateAvailable
    var sheet by remember { mutableStateOf<AboutSheet?>(null) }
    var manualCheckPending by remember { mutableStateOf(false) }

    // 仅当用户手动点击「检查更新」且结果变为有新版本时，才自动拉起更新弹窗；静默检查进入页绝不自动弹窗
    LaunchedEffect(updateState, manualCheckPending) {
        if (!manualCheckPending) return@LaunchedEffect
        if (updateState is UpdateCheckUiState.Done) {
            if (AboutPagePolicy.shouldAutoOpenUpdateSheet(manualTriggerPending = true, state = updateState)) {
                sheet = AboutSheet.Update
            }
            manualCheckPending = false
        }
    }

    fun tryOpenUrl(url: String): Boolean = runCatching { uriHandler.openUri(url) }.isSuccess

    fun copyText(text: String) {
        clipboard.setText(AnnotatedString(text))
    }

    // 页面级外链统一兜底：打开失败即复制链接并 Snackbar 轻提示
    fun openExternal(url: String) {
        if (!tryOpenUrl(url)) {
            copyText(url)
            viewModel.showToast(AboutPagePolicy.LINK_OPEN_FAILED_NOTICE)
        }
    }

    AboutBrandHeader(
        availableUpdate = availableUpdate,
        onOpenUpdateSheet = { sheet = AboutSheet.Update }
    )

    SettingsGroupCard {
        AboutMenuRow(
            title = "使用指南",
            desc = "快速上手、排课挂载与防断播说明",
            onClick = { openExternal(AboutPagePolicy.USER_GUIDE_URL) }
        )
        AboutMenuDivider()
        AboutMenuRow(
            title = "交流与反馈",
            desc = "公众号动态、熏听交流、邮件与 Issues",
            onClick = { sheet = AboutSheet.Feedback }
        )
        AboutMenuDivider()
        AboutMenuRow(
            title = "开源仓库",
            desc = "AGPL-3.0 开源项目，欢迎来 GitHub 逛逛",
            onClick = { openExternal(AppBrandConfig.PROJECT_HOME_URL) }
        )
        AboutMenuDivider()
        AboutMenuRow(
            title = "第三方开源声明",
            desc = "内置 OpenList、Media3 等开源组件清单",
            onClick = { sheet = AboutSheet.Notices }
        )
    }

    AboutActionButtons(
        updateState = updateState,
        onCheckUpdate = {
            manualCheckPending = true
            viewModel.checkAppUpdate()
        },
        onOpenSponsor = { openExternal(AboutPagePolicy.SPONSOR_URL) }
    )

    AboutUpdateFailureBanner(updateState = updateState)

    AboutPageFooter()

    when (sheet) {
        AboutSheet.Feedback -> AboutFeedbackSheet(
            onDismiss = { sheet = null },
            tryOpenUrl = ::tryOpenUrl,
            copyText = ::copyText
        )
        AboutSheet.Notices -> AboutNoticesSheet(
            onDismiss = { sheet = null },
            tryOpenUrl = ::tryOpenUrl,
            copyText = ::copyText
        )
        AboutSheet.Update -> availableUpdate?.let { update ->
            AboutUpdateSheet(
                update = update,
                onDismiss = { sheet = null },
                onDownload = {
                    sheet = null
                    openExternal(update.downloadUrl)
                }
            )
        }
        null -> Unit
    }
}

/** 顶部无框居中品牌区：应用图标 + 标题 + 单行副标（口号 · 版本 · 协议）；有新版时紧邻版本信息显示轻巧提示条 */
@Composable
private fun AboutBrandHeader(
    availableUpdate: UpdateCheckResult.UpdateAvailable?,
    onOpenUpdateSheet: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val subtitle = remember(BuildConfig.VERSION_NAME) {
        buildAnnotatedString {
            append(AboutPagePolicy.SLOGAN)
            withStyle(SpanStyle(color = extended.ink3)) {
                append(AboutPagePolicy.subtitleSuffix(BuildConfig.VERSION_NAME))
            }
        }
    }
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 12.dp, bottom = 2.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        AboutBrandIcon()
        Text(
            text = AppBrandConfig.APP_DISPLAY_NAME,
            modifier = Modifier.padding(top = 2.dp),
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = subtitle,
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (availableUpdate != null) {
            AboutUpdateAvailableChip(
                versionName = availableUpdate.latestVersionName,
                onClick = onOpenUpdateSheet
            )
        }
    }
}

/** 静默检查发现新版本时的轻巧可点击提示条：单行紧凑不撑高页面，点击拉起同一个底部更新弹窗 */
@Composable
private fun AboutUpdateAvailableChip(versionName: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = Modifier
            .padding(top = 2.dp)
            .clip(CircleShape)
            .background(colors.primaryContainer)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 4.dp),
        contentAlignment = Alignment.Center
    ) {
        Text(
            text = AboutPagePolicy.updateBannerText(versionName),
            fontSize = 11.5.sp,
            lineHeight = 15.sp,
            fontWeight = FontWeight.Medium,
            color = colors.onPrimaryContainer,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/** 墨绿渐变圆角应用图标 */
@Composable
private fun AboutBrandIcon() {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Box(
        modifier = Modifier
            .size(56.dp)
            .clip(RoundedCornerShape(17.dp))
            .background(
                Brush.linearGradient(
                    colors = listOf(colors.primary, extended.accentDeep)
                )
            ),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = HearthIcons.BrandMark,
            contentDescription = null,
            tint = colors.onPrimary,
            modifier = Modifier.size(30.dp)
        )
    }
}

/** 入口卡片内分割线：左右各缩进 16dp 的 0.5dp 极淡细线 */
@Composable
private fun AboutMenuDivider() {
    HorizontalDivider(
        modifier = Modifier.padding(horizontal = 16.dp),
        thickness = 0.5.dp,
        color = LocalHearthColors.current.line
    )
}

/** 入口行：深炭色主标题 + 柔和暖灰副标（间距 2dp，上下内边距 12dp），右侧 35% 透明度淡箭头 */
@Composable
private fun AboutMenuRow(title: String, desc: String, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
            .padding(horizontal = 16.dp, vertical = 12.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp)
        ) {
            Text(
                text = title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = desc,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        Spacer(modifier = Modifier.width(8.dp))
        Icon(
            imageVector = HearthIcons.ChevronRight,
            contentDescription = null,
            tint = colors.onSurface.copy(alpha = 0.35f),
            modifier = Modifier.size(16.dp)
        )
    }
}

/** 等宽并排双按钮：左「检查更新」松烟绿实心；右「支持项目」暖白细描边（开关闭合时不渲染，左键铺满） */
@Composable
private fun AboutActionButtons(
    updateState: UpdateCheckUiState,
    onCheckUpdate: () -> Unit,
    onOpenSponsor: () -> Unit
) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        HearthPillButton(
            text = AboutPagePolicy.updateButtonLabel(updateState),
            icon = HearthIcons.Refresh,
            onClick = onCheckUpdate,
            modifier = Modifier.weight(1f),
            variant = HearthButtonVariant.Primary,
            shape = RoundedCornerShape(16.dp),
            height = 48.dp,
            enabled = updateState !is UpdateCheckUiState.Checking,
            fontSize = 14f
        )
        if (BuildConfig.ENABLE_SPONSOR_ENTRY) {
            AboutSponsorButton(
                modifier = Modifier.weight(1f),
                onClick = onOpenSponsor
            )
        }
    }
}

@Composable
private fun AboutSponsorButton(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthCompactPill(
        modifier = modifier,
        height = 48.dp,
        shape = RoundedCornerShape(16.dp),
        containerColor = colors.surface,
        borderColor = extended.lineStrong,
        contentGap = 6.dp,
        onClick = onClick
    ) {
        Text(
            text = "支持项目",
            fontSize = 14.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.primary,
            maxLines = 1,
            softWrap = false
        )
        Icon(
            imageVector = AboutExternalLinkIcon,
            contentDescription = null,
            tint = colors.primary.copy(alpha = 0.82f),
            modifier = Modifier.size(14.dp)
        )
    }
}

/** 检查更新失败提示：仅在失败时展示轻量错误条；有新版本改由版本信息旁轻提示与底部弹窗承接，避免挤压布局 */
@Composable
private fun AboutUpdateFailureBanner(updateState: UpdateCheckUiState) {
    val failed = (updateState as? UpdateCheckUiState.Done)?.result as? UpdateCheckResult.Failed
    if (failed != null) {
        HearthNoticeBanner(
            text = failed.reason,
            tone = HearthChipTone.DangerSoft
        )
    }
}

/** 发现新版本 Hearth v3 底部弹窗：顶部版本号与更新日期、中间限高可滚动更新日志、底部「稍后再说 / 前往下载」双按钮 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutUpdateSheet(
    update: UpdateCheckResult.UpdateAvailable,
    onDismiss: () -> Unit,
    onDownload: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.coerceAtLeast(0)
    val maxContentHeight = (screenHeightDp.dp * NOTICES_SHEET_MAX_FRACTION - UPDATE_SHEET_CHROME_HEIGHT)
        .coerceAtLeast(180.dp)
    val notes = remember(update.releaseNotes) {
        update.releaseNotes.ifEmpty { listOf(AboutPagePolicy.UPDATE_EMPTY_NOTES_TEXT) }
    }

    HearthBottomSheet(
        title = AboutPagePolicy.UPDATE_SHEET_TITLE,
        subtitle = AboutPagePolicy.updateSheetSubtitle(update.latestVersionName, update.releaseDate),
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = AboutPagePolicy.UPDATE_LATER_LABEL,
                onClick = onDismiss,
                modifier = Modifier.weight(1f),
                variant = HearthButtonVariant.Secondary,
                shape = RoundedCornerShape(14.dp),
                height = 46.dp,
                fontSize = 14f
            )
            HearthPillButton(
                text = AboutPagePolicy.UPDATE_DOWNLOAD_LABEL,
                icon = HearthIcons.Download,
                onClick = onDownload,
                modifier = Modifier.weight(1f),
                variant = HearthButtonVariant.Primary,
                shape = RoundedCornerShape(14.dp),
                height = 46.dp,
                fontSize = 14f
            )
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxContentHeight)
                .verticalScroll(rememberScrollState())
                .padding(top = 4.dp, bottom = 6.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            HearthSurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Text(
                        text = "更新内容",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = extended.ink3
                    )
                    notes.forEach { note ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(8.dp),
                            verticalAlignment = Alignment.Top
                        ) {
                            Text(
                                text = "•",
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                fontWeight = FontWeight.Bold,
                                color = colors.primary
                            )
                            Text(
                                text = note,
                                modifier = Modifier.weight(1f),
                                fontSize = 13.sp,
                                lineHeight = 19.sp,
                                color = colors.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 页脚：底部安全区上方居中一行淡灰小字 */
@Composable
private fun AboutPageFooter() {
    Text(
        text = "拾级伴听 · 为家庭日常而做的开源熏听工具",
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 10.dp),
        fontSize = 11.5.sp,
        lineHeight = 16.sp,
        color = LocalHearthColors.current.offline,
        textAlign = TextAlign.Center,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis
    )
}

/** 交流与反馈：按使用门槛从低到高的三张等高卡片 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutFeedbackSheet(
    onDismiss: () -> Unit,
    tryOpenUrl: (String) -> Boolean,
    copyText: (String) -> Unit
) {
    val notice = rememberAboutSheetNotice()

    fun openExternal(url: String) {
        if (!tryOpenUrl(url)) {
            copyText(url)
            notice.notify(AboutPagePolicy.LINK_OPEN_FAILED_NOTICE)
        }
    }

    HearthBottomSheet(title = "交流与反馈", onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(top = 4.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            notice.text()?.let { AboutSheetNotice(text = it) }
            AboutFeedbackCard(
                title = "公众号「${AboutPagePolicy.OFFICIAL_ACCOUNT_NAME}」",
                desc = "更新动态、熏听交流与留言",
                badge = "首选",
                onClick = {
                    copyText(AboutPagePolicy.OFFICIAL_ACCOUNT_NAME)
                    notice.notify("已复制公众号名称「${AboutPagePolicy.OFFICIAL_ACCOUNT_NAME}」")
                },
                copyContentDescription = "复制公众号名称",
                onCopy = {
                    copyText(AboutPagePolicy.OFFICIAL_ACCOUNT_NAME)
                    notice.notify("已复制公众号名称「${AboutPagePolicy.OFFICIAL_ACCOUNT_NAME}」")
                }
            )
            AboutFeedbackCard(
                title = "邮件反馈",
                desc = AboutPagePolicy.SUPPORT_EMAIL,
                onClick = {
                    if (!tryOpenUrl(AboutPagePolicy.feedbackMailToUri())) {
                        copyText(AboutPagePolicy.SUPPORT_EMAIL)
                        notice.notify(AboutPagePolicy.MAIL_APP_MISSING_NOTICE)
                    }
                },
                copyContentDescription = "复制邮箱地址",
                onCopy = {
                    copyText(AboutPagePolicy.SUPPORT_EMAIL)
                    notice.notify("已复制邮箱地址")
                }
            )
            AboutFeedbackCard(
                title = "GitHub Issues",
                desc = "面向技术用户的公开问题与建议入口",
                onClick = { openExternal(AppBrandConfig.PROJECT_ISSUES_URL) }
            )
        }
    }
}

/**
 * 反馈通道卡：主标题（可紧跟轻量小标签）+ 单行副标；右侧为复制图标或淡灰外链图标，三卡等高。
 * onCopy 非空时右侧渲染复制图标（点击复制），否则渲染外链图标。
 */
@Composable
private fun AboutFeedbackCard(
    title: String,
    desc: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    badge: String? = null,
    copyContentDescription: String = "复制",
    onCopy: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthSurfaceCard(
        modifier = modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        onClick = onClick
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, top = 12.dp, bottom = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Column(
                modifier = Modifier.weight(1f),
                verticalArrangement = Arrangement.spacedBy(2.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = title,
                        fontSize = 15.sp,
                        lineHeight = 21.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.onSurface,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    if (badge != null) {
                        HearthChip(
                            text = badge,
                            tone = HearthChipTone.AccentSoft,
                            height = 20.dp,
                            fontSize = 11f,
                            horizontalPadding = 8.dp
                        )
                    }
                }
                Text(
                    text = desc,
                    fontSize = 12.5.sp,
                    lineHeight = 17.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            if (onCopy != null) {
                SettingsCopyIconButton(contentDescription = copyContentDescription, onClick = onCopy)
            } else {
                Box(
                    modifier = Modifier.size(36.dp),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = AboutExternalLinkIcon,
                        contentDescription = null,
                        tint = colors.onSurface.copy(alpha = 0.4f),
                        modifier = Modifier.size(16.dp)
                    )
                }
            }
        }
    }
}

/**
 * 第三方开源声明：原生结构化底部弹层。
 * 拖手与标题栏由 HearthBottomSheet 固定在顶部；仅内容区滚动，且内容区高度封顶，保证弹层总高不超过屏幕 80%、绝不顶穿状态栏。
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun AboutNoticesSheet(
    onDismiss: () -> Unit,
    tryOpenUrl: (String) -> Boolean,
    copyText: (String) -> Unit
) {
    val notice = rememberAboutSheetNotice()
    val screenHeightDp = LocalConfiguration.current.screenHeightDp.coerceAtLeast(0)
    val maxContentHeight = (screenHeightDp.dp * NOTICES_SHEET_MAX_FRACTION - NOTICES_SHEET_CHROME_HEIGHT)
        .coerceAtLeast(200.dp)
    val extended = LocalHearthColors.current

    fun openExternal(url: String) {
        if (!tryOpenUrl(url)) {
            copyText(url)
            notice.notify(AboutPagePolicy.LINK_OPEN_FAILED_NOTICE)
        }
    }

    HearthBottomSheet(title = "第三方开源声明", onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(max = maxContentHeight)
                .verticalScroll(rememberScrollState())
                .padding(top = 2.dp, bottom = 8.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            notice.text()?.let { AboutSheetNotice(text = it) }
            Text(
                text = AboutPagePolicy.NOTICES_INTRO,
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3
            )
            AboutPagePolicy.coreComponents.forEach { component ->
                AboutNoticeComponentCard(
                    component = component,
                    onClick = { openExternal(component.sourceUrl) }
                )
            }
            Text(
                text = AboutPagePolicy.FRAMEWORK_SECTION_TITLE,
                modifier = Modifier.padding(top = 4.dp),
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                letterSpacing = 0.8.sp,
                color = extended.ink3
            )
            AboutFrameworkTags()
            HearthSurfaceCard(
                modifier = Modifier.fillMaxWidth(),
                cornerRadius = 16.dp
            ) {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Text(
                        text = AboutPagePolicy.CONTENT_NEUTRALITY_TITLE,
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        fontWeight = FontWeight.SemiBold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        text = AboutPagePolicy.CONTENT_NEUTRALITY_DISCLAIMER,
                        fontSize = 12.sp,
                        lineHeight = 17.sp,
                        color = extended.ink3
                    )
                }
            }
            AboutNoticesFileLink(
                modifier = Modifier.align(Alignment.CenterHorizontally),
                onClick = { openExternal(AboutPagePolicy.NOTICES_FILE_URL) }
            )
        }
    }
}

/** 核心内置组件卡：组件名 + 协议胶囊 + 极淡外链图标，下行「版本 · 极简用途」，整卡可点击打开上游仓库 */
@Composable
private fun AboutNoticeComponentCard(component: AboutNoticeComponent, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    HearthSurfaceCard(
        modifier = Modifier.fillMaxWidth(),
        cornerRadius = 16.dp,
        onClick = onClick
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = component.name,
                    modifier = Modifier.weight(1f),
                    fontSize = 14.5.sp,
                    lineHeight = 20.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                HearthChip(
                    text = component.license,
                    tone = HearthChipTone.AmberSoft,
                    height = 24.dp,
                    fontSize = 11.5f
                )
                Icon(
                    imageVector = AboutExternalLinkIcon,
                    contentDescription = null,
                    tint = colors.onSurface.copy(alpha = 0.4f),
                    modifier = Modifier.size(14.dp)
                )
            }
            Text(
                text = "${component.version} · ${component.purpose}",
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
    }
}

/** 主要开源框架错落轻标签云：FlowRow 自然折行，暖米灰微底色，无重复协议章 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun AboutFrameworkTags() {
    FlowRow(
        modifier = Modifier.fillMaxWidth(),
        horizontalArrangement = Arrangement.spacedBy(8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        AboutPagePolicy.frameworkTags.forEach { tag ->
            HearthChip(
                text = tag,
                tone = HearthChipTone.SurfaceVariant,
                height = 30.dp,
                fontSize = 12.5f
            )
        }
    }
}

/** 底部合规兜底外链：浅灰文字链，跳转源码仓库中的完整依赖清单 */
@Composable
private fun AboutNoticesFileLink(modifier: Modifier = Modifier, onClick: () -> Unit) {
    val extended = LocalHearthColors.current
    Box(
        modifier = modifier
            .clip(CircleShape)
            .clickable(onClick = onClick)
            .padding(horizontal = 12.dp, vertical = 6.dp),
        contentAlignment = Alignment.Center
    ) {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp)
        ) {
            Text(
                text = AboutPagePolicy.NOTICES_FILE_LINK_TEXT,
                fontSize = 11.5.sp,
                lineHeight = 15.sp,
                color = extended.offline,
                maxLines = 1,
                softWrap = false,
                overflow = TextOverflow.Ellipsis
            )
            Icon(
                imageVector = AboutExternalLinkIcon,
                contentDescription = null,
                tint = extended.offline,
                modifier = Modifier.size(12.dp)
            )
        }
    }
}

@Composable
private fun AboutSheetNotice(text: String) {
    HearthNoticeBanner(
        text = text,
        tone = HearthChipTone.AccentSoft,
        icon = HearthIcons.Info
    )
}
