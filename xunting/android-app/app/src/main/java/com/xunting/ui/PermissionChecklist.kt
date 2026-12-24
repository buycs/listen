package com.xunting.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.permissions.PermissionChecklistItem
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.permissions.PermissionItemId
import com.xunting.ui.theme.LocalHearthColors

/**
 * 权限与保活体检统一动作分发。
 */
@Composable
fun rememberPermissionChecklistActionHandler(viewModel: MainViewModel): (PermissionItemId) -> Unit {
    val context = LocalContext.current
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.onAppForegrounded()
        if (!granted) KeepAliveHelper.openNotificationSettings(context)
    }
    val legacyStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        viewModel.onAppForegrounded()
        if (result[Manifest.permission.READ_EXTERNAL_STORAGE] != true) {
            KeepAliveHelper.openAppDetails(context)
        }
    }
    return { id ->
        when (id) {
            PermissionItemId.STORAGE -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.R ->
                    KeepAliveHelper.openAllFilesPermission(context)
                else -> legacyStorageLauncher.launch(
                    arrayOf(
                        Manifest.permission.READ_EXTERNAL_STORAGE,
                        Manifest.permission.WRITE_EXTERNAL_STORAGE
                    )
                )
            }
            PermissionItemId.NOTIFICATIONS -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                notificationLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
            } else {
                KeepAliveHelper.openNotificationSettings(context)
            }
            PermissionItemId.BATTERY_OPTIMIZATION -> KeepAliveHelper.requestIgnoreBatteryOptimizations(context)
            PermissionItemId.EXACT_ALARM -> KeepAliveHelper.openExactAlarmPermission(context)
        }
    }
}

/**
 * Hearth 统一「权限与保活体检」清单卡片（1:1 对齐 Demo 文案：体检清单（x/4 通过）+ 重检 + 开启）。
 */
@Composable
fun PermissionChecklistCard(
    items: List<PermissionChecklistItem>,
    onAction: (PermissionItemId) -> Unit,
    onRefresh: () -> Unit,
    modifier: Modifier = Modifier,
    showHeader: Boolean = true,
    showRefresh: Boolean = true
) {
    val colors = MaterialTheme.colorScheme
    val passed = items.count { it.passed }

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (showHeader) {
            SettingsGroupLabel(
                text = "体检清单（$passed/${items.size} 通过）",
                trailing = if (showRefresh) {
                    {
                        HearthCompactPill(
                            height = 28.dp,
                            containerColor = Color.Transparent,
                            horizontalPadding = 8.dp,
                            contentGap = 4.dp,
                            onClick = onRefresh
                        ) {
                            Icon(
                                imageVector = HearthIcons.Refresh,
                                contentDescription = null,
                                tint = colors.primary,
                                modifier = Modifier.size(13.dp)
                            )
                            Text(
                                text = "重检",
                                fontSize = 12.5.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.primary,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                } else {
                    null
                }
            )
        }
        SettingsGroupCard {
            items.forEachIndexed { idx, item ->
                if (idx > 0) SettingsDivider(start = 32.dp)
                PermissionChecklistRow(item = item, onAction = { onAction(item.id) })
            }
        }
    }
}

@Composable
private fun PermissionChecklistRow(
    item: PermissionChecklistItem,
    onAction: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        SettingsStatusDot(
            color = if (item.passed) colors.primary else colors.tertiary,
            size = 7.dp
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Text(
                text = item.title,
                fontSize = 15.sp,
                lineHeight = 21.sp,
                fontWeight = FontWeight.Medium,
                color = colors.onSurface,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.desc,
                fontSize = 12.5.sp,
                lineHeight = 17.sp,
                color = extended.ink3,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (item.passed) {
            HearthChip(
                text = "已就绪",
                tone = HearthChipTone.AccentSoft,
                height = 28.dp,
                horizontalPadding = 10.dp,
                fontSize = 12f
            )
        } else {
            HearthPillButton(
                text = "开启",
                onClick = onAction,
                variant = HearthButtonVariant.Primary,
                height = 34.dp,
                fontSize = 12.5f,
                horizontalPadding = 13.dp
            )
        }
    }
}

/**
 * 首次全新安装启动时的轻量权限向导（HearthDialog 版）。
 */
@Composable
fun PermissionWizardDialog(
    items: List<PermissionChecklistItem>,
    onAction: (PermissionItemId) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val allReady = PermissionChecklistPolicy.missingRequiredCount(items) == 0
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = "权限与保活体检",
        onDismissRequest = onDismiss,
        confirmLabel = if (allReady) "完成" else "跳过，稍后处理",
        dismissLabel = null,
        confirmVariant = if (allReady) HearthButtonVariant.Primary else HearthButtonVariant.Secondary,
        onConfirm = onDismiss
    ) {
        Text(
            text = "开启以下权限后，定时熏听与自动备份才能稳定运行。",
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = colors.onSurfaceVariant
        )
        PermissionChecklistCard(
            items = items,
            onAction = onAction,
            onRefresh = onRefresh,
            showHeader = false,
            showRefresh = false
        )
    }
}
