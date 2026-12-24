package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalClipboardManager
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.data.prefs.AppSettings
import com.xunting.sync.CacheLruEvictor
import com.xunting.sync.CacheStatsSnapshot
import com.xunting.sync.OpenListBootstrapPolicy
import com.xunting.sync.OpenListLocalApiClient
import com.xunting.sync.OpenListPhase
import com.xunting.sync.OpenListProcessState
import com.xunting.sync.OpenListStorageItem
import com.xunting.ui.theme.LocalHearthColors
import java.util.Locale

/**
 * 系统设置 → 网盘与缓存（L2，1:1 对齐 hearth-app-flagship.html）：
 * - 夸克/百度网盘各收为单行（色点状态 + 右侧 32–34dp 紧凑按钮）；
 * - 离线缓存：单行标题 + 进度条 + 直接一行上限胶囊（去多余小标题）；
 * - 进阶：内嵌 OpenList 与 WebDAV（L3）。
 */
@Composable
internal fun StorageSection(
    settings: AppSettings,
    openListState: OpenListProcessState,
    cloudMounts: List<OpenListStorageItem>,
    cloudMountBusy: Boolean,
    cacheStats: CacheStatsSnapshot,
    cacheEvicting: Boolean,
    onOpenOpenListAdvanced: () -> Unit,
    viewModel: MainViewModel,
    onShowInfo: (String, String) -> Unit
) {
    LaunchedEffect(Unit) {
        viewModel.refreshCacheStats()
    }
    LaunchedEffect(openListState.alive) {
        if (openListState.alive) {
            viewModel.refreshCloudMounts(silent = true)
        }
    }

    val quarkMount = cloudMounts.firstOrNull {
        it.driver.equals(OpenListLocalApiClient.DRIVER_QUARK, ignoreCase = true)
    }
    val baiduMount = cloudMounts.firstOrNull {
        it.driver.equals(OpenListLocalApiClient.DRIVER_BAIDU, ignoreCase = true)
    }

    CloudMountSectionCard(
        quarkMount = quarkMount,
        baiduMount = baiduMount,
        busy = cloudMountBusy,
        onRefresh = { viewModel.refreshCloudMounts(silent = false) },
        onLoginQuark = { viewModel.requestCloudRelogin(CloudLoginProvider.QUARK) },
        onUnmountQuark = { m -> viewModel.unmountCloudStorage(m.id, "夸克网盘") },
        onLoginBaidu = { viewModel.requestCloudRelogin(CloudLoginProvider.BAIDU) },
        onUnmountBaidu = { m -> viewModel.unmountCloudStorage(m.id, "百度网盘") }
    )

    CloudCacheSectionCard(
        cacheStats = cacheStats,
        cacheLimitMb = settings.cacheLimitMb,
        cacheEvicting = cacheEvicting,
        onEvictNow = { viewModel.evictCacheLruNow() },
        onSelectLimitMb = { viewModel.setCacheLimitMb(it) },
        onShowInfo = onShowInfo
    )

    val olStatusLabel = openListPhaseLabel(openListState.phase)
    SettingsGroupLabel("进阶")
    SettingsGroupCard {
        SettingsListRow(
            icon = HearthIcons.Sliders,
            iconTone = if (openListState.phase == OpenListPhase.ERROR) SettingsBadgeTone.Danger else SettingsBadgeTone.Neutral,
            title = "内嵌 OpenList 与 WebDAV",
            desc = olStatusLabel,
            onClick = onOpenOpenListAdvanced
        )
    }
}

/**
 * 系统设置 → 网盘与缓存 → OpenList 与 WebDAV（L3，合并 1 张主卡，1:1 对齐 Demo）。
 */
@Composable
internal fun StorageOpenListSubPage(
    settings: AppSettings,
    openListState: OpenListProcessState,
    viewModel: MainViewModel
) {
    val clipboard = LocalClipboardManager.current
    val cloudSources by viewModel.cloudSources.collectAsState()
    val primarySource = cloudSources.firstOrNull()
    var openListUrl by remember(primarySource?.baseUrl) {
        mutableStateOf(primarySource?.baseUrl ?: OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL)
    }
    val openListUser = primarySource?.username.orEmpty()
    val openListPass = primarySource?.password.orEmpty()
    var showOpenListAdminDialog by rememberSaveable { mutableStateOf(false) }
    var showResetPassConfirm by rememberSaveable { mutableStateOf(false) }
    var showEditWebDavUrl by remember { mutableStateOf(false) }

    val managedPassword = settings.openListAdminPassword.ifBlank { openListPass }
    val effectiveWebDavUrl = openListUrl.ifBlank { OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL }

    SettingsGroupCard {
        // 1. OpenList 进程（运行态固定展示「运行中 · 端口 5244」，不重复拼接）
        SettingsActionRow(
            title = "OpenList 进程",
            desc = formatOpenListProcessDesc(openListState)
        ) {
            HearthPillButton(
                text = "重启",
                onClick = { viewModel.restartOpenList() },
                variant = HearthButtonVariant.Secondary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)

        // 2. 应用内管理页（5244）
        SettingsActionRow(
            title = "应用内管理页（5244）",
            desc = "不跳外部浏览器，防后台冻结"
        ) {
            HearthPillButton(
                text = "打开",
                onClick = {
                    viewModel.ensureOpenListStartedForAdmin()
                    showOpenListAdminDialog = true
                },
                variant = HearthButtonVariant.Primary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)

        // 3. 托管管理密码与入口（1:1 对齐 Demo：仅保留单一「复制」按钮）
        SettingsActionRow(
            title = "托管管理密码与入口",
            desc = "账号 admin · 已自动托管"
        ) {
            HearthPillButton(
                text = "复制",
                onClick = {
                    if (managedPassword.isNotBlank()) {
                        clipboard.setText(AnnotatedString(managedPassword))
                        viewModel.showToast("已复制 OpenList 管理密码")
                    } else {
                        viewModel.showToast("管理密码尚未初始化")
                    }
                },
                variant = HearthButtonVariant.Secondary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)

        // 4. 重置管理密码
        SettingsActionRow(
            title = "重置管理密码",
            desc = "重新生成 OpenList 登录密码"
        ) {
            HearthPillButton(
                text = "重置",
                onClick = { showResetPassConfirm = true },
                variant = HearthButtonVariant.DangerSoft,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
        SettingsDivider(start = 15.dp)

        // 5. 手动 WebDAV 地址
        SettingsActionRow(
            title = "手动 WebDAV 地址",
            desc = effectiveWebDavUrl,
            onClick = { showEditWebDavUrl = true }
        ) {
            SettingsCopyIconButton(
                contentDescription = "复制 WebDAV 地址",
                onClick = {
                    clipboard.setText(AnnotatedString(effectiveWebDavUrl))
                    viewModel.showToast("已复制 WebDAV 地址")
                }
            )
        }
        SettingsDivider(start = 15.dp)

        // 6. 测试 WebDAV 连通性
        SettingsActionRow(
            title = "测试 WebDAV 连通性",
            desc = "本机自动使用托管凭据"
        ) {
            HearthPillButton(
                text = "测试",
                onClick = { viewModel.testOpenListConnection() },
                variant = HearthButtonVariant.Secondary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 12.dp
            )
        }
    }

    if (showResetPassConfirm) {
        HearthConfirmDialog(
            title = "重置 OpenList 管理密码？",
            message = "将自动生成并托管新密码，同步刷新本地 WebDAV。",
            confirmLabel = "确认重置",
            dismissLabel = "取消",
            isDestructive = true,
            onConfirm = {
                showResetPassConfirm = false
                viewModel.resetOpenListPassword()
            },
            onDismiss = { showResetPassConfirm = false }
        )
    }

    if (showEditWebDavUrl) {
        SettingsEditDialog(
            title = "手动 WebDAV 地址",
            label = "WebDAV 地址",
            initialValue = openListUrl,
            placeholder = OpenListBootstrapPolicy.DEFAULT_LOCAL_WEBDAV_URL,
            keyboardType = KeyboardType.Uri,
            validate = SettingsFormValidators::validateWebDavUrl,
            onDismiss = { showEditWebDavUrl = false },
            onSave = { raw ->
                val clean = raw.trim()
                showEditWebDavUrl = false
                openListUrl = clean
                viewModel.saveOpenListSource(clean, openListUser, openListPass)
            }
        )
    }

    if (showOpenListAdminDialog) {
        OpenListAdminWebViewDialog(
            managedPassword = managedPassword,
            onDismiss = { showOpenListAdminDialog = false },
            onEnsureOpenListStarted = { viewModel.ensureOpenListStartedForAdmin() },
            awaitOpenListReady = { viewModel.awaitOpenListReadyForAdmin() }
        )
    }
}

private fun formatOpenListProcessDesc(state: OpenListProcessState): String {
    if (state.phase == OpenListPhase.RUNNING) return "运行中 · 端口 5244"
    val label = openListPhaseLabel(state.phase)
    val msg = state.message.trim()
    return when {
        msg.isEmpty() -> label
        msg.startsWith(label) -> msg
        else -> "$label · $msg"
    }
}

private fun openListPhaseLabel(phase: OpenListPhase): String = when (phase) {
    OpenListPhase.RUNNING -> "运行中"
    OpenListPhase.STARTING -> "启动中"
    OpenListPhase.MISSING_BINARY -> "未内置二进制"
    OpenListPhase.ERROR -> "异常已停止"
    OpenListPhase.STOPPED -> "已停止"
}

@Composable
private fun CloudMountSectionCard(
    quarkMount: OpenListStorageItem?,
    baiduMount: OpenListStorageItem?,
    busy: Boolean,
    onRefresh: () -> Unit,
    onLoginQuark: () -> Unit,
    onUnmountQuark: (OpenListStorageItem) -> Unit,
    onLoginBaidu: () -> Unit,
    onUnmountBaidu: (OpenListStorageItem) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    SettingsGroupLabel(
        text = "网盘一键登录",
        trailing = {
            HearthCompactPill(
                height = 28.dp,
                containerColor = Color.Transparent,
                horizontalPadding = 8.dp,
                contentGap = 4.dp,
                enabled = !busy,
                onClick = onRefresh
            ) {
                Icon(
                    imageVector = HearthIcons.Refresh,
                    contentDescription = null,
                    tint = colors.primary,
                    modifier = Modifier.size(13.dp)
                )
                Text(
                    text = "刷新",
                    fontSize = 12.5.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.primary,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    )
    SettingsGroupCard {
        CloudDriveSingleRow(
            name = "夸克网盘",
            mount = quarkMount,
            busy = busy,
            onLogin = onLoginQuark,
            onUnmount = onUnmountQuark
        )
        SettingsDivider(start = 15.dp)
        CloudDriveSingleRow(
            name = "百度网盘",
            mount = baiduMount,
            busy = busy,
            onLogin = onLoginBaidu,
            onUnmount = onUnmountBaidu
        )
    }
}

/** 夸克/百度各收为单行：未挂载/失效右侧 1 颗主色「登录」，已挂载右侧「重登」+「解绑」 */
@Composable
private fun CloudDriveSingleRow(
    name: String,
    mount: OpenListStorageItem?,
    busy: Boolean,
    onLogin: () -> Unit,
    onUnmount: (OpenListStorageItem) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val isHealthy = mount != null && !mount.disabled &&
        (mount.status.equals("work", ignoreCase = true) || mount.status.isBlank())
    val dotColor = when {
        mount == null -> extended.offline
        mount.disabled -> colors.tertiary
        isHealthy -> colors.primary
        else -> colors.error
    }
    val statusText = when {
        mount == null -> "未挂载"
        mount.disabled -> "已停用（${mount.mountPath}）"
        isHealthy -> "已挂载（${mount.mountPath}）"
        else -> "登录已过期"
    }
    SettingsActionRow(
        title = name,
        desc = statusText,
        leadingDotColor = dotColor
    ) {
        if (isHealthy && mount.id > 0L) {
            HearthPillButton(
                text = "重登",
                onClick = onLogin,
                variant = HearthButtonVariant.Secondary,
                enabled = !busy,
                height = 32.dp,
                fontSize = 12f,
                horizontalPadding = 10.dp
            )
            HearthPillButton(
                text = "解绑",
                onClick = { onUnmount(mount) },
                variant = HearthButtonVariant.DangerSoft,
                enabled = !busy,
                height = 32.dp,
                fontSize = 12f,
                horizontalPadding = 10.dp
            )
        } else {
            HearthPillButton(
                text = if (busy) "处理中…" else "登录",
                onClick = onLogin,
                variant = HearthButtonVariant.Primary,
                enabled = !busy,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 13.dp
            )
        }
    }
}

@Composable
private fun CloudCacheSectionCard(
    cacheStats: CacheStatsSnapshot,
    cacheLimitMb: Int,
    cacheEvicting: Boolean,
    onEvictNow: () -> Unit,
    onSelectLimitMb: (Int) -> Unit,
    onShowInfo: (String, String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val limitLabel = SettingsFormValidators.formatCacheLimit(cacheLimitMb)
    val usedLabel = formatCacheUsedLabel(cacheStats.usedMb)
    val progressFraction = if (cacheLimitMb > 0) {
        (cacheStats.usedMb.toFloat() / cacheLimitMb.toFloat()).coerceIn(0f, 1f)
    } else if (cacheStats.usedMb > 0) {
        0.15f
    } else {
        0f
    }

    SettingsGroupLabel("离线缓存")
    SettingsGroupCard {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 15.dp, vertical = 12.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Column(modifier = Modifier.weight(1f)) {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Text(
                            text = "已用 $usedLabel / $limitLabel",
                            modifier = Modifier.weight(1f, fill = false),
                            fontSize = 15.sp,
                            lineHeight = 21.sp,
                            fontWeight = FontWeight.Medium,
                            color = colors.onSurface,
                            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Spacer(modifier = Modifier.width(4.dp))
                        InfoHelpButton(
                            onClick = {
                                onShowInfo(
                                    "缓存自动清理",
                                    "超限自动清理最久未听副本，不会删除网盘原文件。"
                                )
                            }
                        )
                    }
                    Text(
                        text = "超限自动清理最久未听副本，不删源文件",
                        fontSize = 12.5.sp,
                        lineHeight = 17.sp,
                        color = extended.ink3,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
                HearthPillButton(
                    text = if (cacheEvicting) "清理中…" else "清理",
                    onClick = onEvictNow,
                    variant = HearthButtonVariant.Secondary,
                    enabled = !cacheEvicting,
                    height = 34.dp,
                    fontSize = 12.5f,
                    horizontalPadding = 12.dp
                )
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .height(5.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceVariant)
            ) {
                Box(
                    modifier = Modifier
                        .fillMaxWidth(progressFraction)
                        .fillMaxHeight()
                        .clip(CircleShape)
                        .background(if (progressFraction > 0.88f) colors.tertiary else colors.primary)
                )
            }

            // 单行等宽 5 颗上限胶囊（360dp 窄屏不折行、左右齐平）
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                CacheLruEvictor.SUPPORTED_LIMIT_OPTIONS_MB.forEach { optMb ->
                    val label = if (optMb <= 0) "不限" else "${optMb / 1024} GB"
                    val selected = cacheLimitMb == optMb
                    val activeFg = if (extended.isDark) colors.primary else colors.onPrimaryContainer
                    HearthCompactPill(
                        height = 32.dp,
                        shape = CircleShape,
                        containerColor = if (selected) colors.primaryContainer else colors.surfaceVariant,
                        horizontalPadding = 2.dp,
                        onClick = { onSelectLimitMb(optMb) },
                        modifier = Modifier.weight(1f)
                    ) {
                        Text(
                            text = label,
                            fontSize = 12.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                            color = if (selected) activeFg else colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

internal fun formatCacheUsedLabel(usedMb: Int): String =
    if (usedMb >= 1024) {
        String.format(Locale.US, "%.2f GB", usedMb / 1024.0)
    } else {
        "$usedMb MB"
    }
