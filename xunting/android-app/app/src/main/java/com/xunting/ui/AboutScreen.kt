package com.xunting.ui

import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.AppBrandConfig
import com.xunting.BuildConfig
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.update.UpdateCheckResult
import com.xunting.update.UpdateCheckUiState

/**
 * 系统设置 → 关于（L2，1:1 对齐 hearth-app-flagship.html）。
 */
@Composable
internal fun AboutSection(viewModel: MainViewModel) {
    val context = LocalContext.current
    val updateState by viewModel.updateCheckState.collectAsState()
    var showNotices by remember { mutableStateOf(false) }
    val noticesText = remember { loadThirdPartyNotices(context) }

    AboutBrandHero()

    SettingsGroupCard {
        SettingsListRow(
            title = "项目主页",
            desc = "github.com/buycs/listen",
            onClick = { openExternalUrl(context, AppBrandConfig.PROJECT_HOME_URL) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "使用说明",
            desc = "旧手机部署、配对与常见问题",
            onClick = { openExternalUrl(context, AppBrandConfig.PROJECT_README_URL) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "问题反馈",
            desc = "提交问题或功能建议",
            onClick = { openExternalUrl(context, AppBrandConfig.PROJECT_ISSUES_URL) }
        )
        SettingsDivider(start = 15.dp)
        SettingsListRow(
            title = "第三方开源声明",
            desc = "ExoPlayer / Ktor / OpenList 等",
            onClick = { showNotices = true }
        )
    }

    AboutUpdateFooter(
        updateState = updateState,
        onCheckUpdate = { viewModel.checkAppUpdate() },
        onDownload = { url -> openExternalUrl(context, url) }
    )

    if (showNotices) {
        HearthDialog(
            title = "第三方开源声明",
            onDismissRequest = { showNotices = false },
            confirmLabel = "关闭",
            dismissLabel = null,
            confirmVariant = HearthButtonVariant.Secondary,
            onConfirm = { showNotices = false }
        ) {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .heightIn(max = 360.dp)
                    .verticalScroll(rememberScrollState())
            ) {
                Text(
                    text = noticesText,
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
    }
}

@Composable
private fun AboutBrandHero() {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(horizontal = 16.dp, vertical = 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(6.dp)
    ) {
        Box(
            modifier = Modifier
                .size(58.dp)
                .clip(RoundedCornerShape(18.dp))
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
                modifier = Modifier.size(32.dp)
            )
        }
        Text(
            text = AppBrandConfig.APP_DISPLAY_NAME,
            fontSize = 20.sp,
            lineHeight = 26.sp,
            fontWeight = FontWeight.SemiBold,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            modifier = Modifier.padding(top = 4.dp)
        )
        Text(
            text = "让熏听自然发生",
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
        Text(
            text = "拾级伴听 · 版本 ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${AppBrandConfig.APP_LICENSE_NAME}",
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            color = extended.ink3,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis
        )
    }
}

@Composable
private fun AboutUpdateFooter(
    updateState: UpdateCheckUiState,
    onCheckUpdate: () -> Unit,
    onDownload: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val buttonLabel = when (val state = updateState) {
        is UpdateCheckUiState.Checking -> "正在检查更新…"
        is UpdateCheckUiState.Done -> when (state.result) {
            is UpdateCheckResult.UpToDate -> "当前已是最新版本（v${BuildConfig.VERSION_NAME}）"
            else -> "检查更新"
        }
        is UpdateCheckUiState.Idle -> "检查更新"
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .padding(top = 4.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)
    ) {
        HearthPillButton(
            text = buttonLabel,
            icon = HearthIcons.Refresh,
            onClick = onCheckUpdate,
            variant = HearthButtonVariant.Primary,
            enabled = updateState !is UpdateCheckUiState.Checking,
            height = 46.dp,
            fontSize = 15f,
            modifier = Modifier.fillMaxWidth()
        )

        if (updateState is UpdateCheckUiState.Done) {
            when (val result = updateState.result) {
                is UpdateCheckResult.UpToDate -> Unit
                is UpdateCheckResult.Failed -> HearthNoticeBanner(
                    text = result.reason,
                    tone = HearthChipTone.DangerSoft
                )
                is UpdateCheckResult.UpdateAvailable -> SettingsGroupCard {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 15.dp, vertical = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Text(
                            text = "发现新版本 ${result.latestVersionName}（${result.latestVersionCode}）",
                            fontSize = 14.sp,
                            fontWeight = FontWeight.SemiBold,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                        )
                        result.releaseNotes.forEach { note ->
                            Text(
                                text = "• $note",
                                fontSize = 12.5.sp,
                                lineHeight = 18.sp,
                                color = colors.onSurfaceVariant
                            )
                        }
                        HearthPillButton(
                            text = "前往下载",
                            icon = HearthIcons.Download,
                            onClick = { onDownload(result.downloadUrl) },
                            variant = HearthButtonVariant.Primary,
                            height = 40.dp,
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp)
                        )
                    }
                }
            }
        }
    }
}

private fun openExternalUrl(context: Context, url: String) {
    runCatching {
        context.startActivity(
            Intent(Intent.ACTION_VIEW, Uri.parse(url)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        )
    }
}

private fun loadThirdPartyNotices(context: Context): String {
    return runCatching {
        context.assets.open("THIRD_PARTY_NOTICES.md").bufferedReader(Charsets.UTF_8).use { it.readText() }
    }.getOrElse {
        "第三方开源声明未随安装包提供，请查看仓库根目录 THIRD_PARTY_NOTICES.md。"
    }
}
