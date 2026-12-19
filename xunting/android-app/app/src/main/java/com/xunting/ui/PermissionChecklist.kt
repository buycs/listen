package com.xunting.ui

import android.Manifest
import android.os.Build
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import com.xunting.permissions.PermissionChecklistItem
import com.xunting.permissions.PermissionChecklistPolicy
import com.xunting.permissions.PermissionItemId
import com.xunting.ui.theme.XuntingDimens

/**
 * 权限与保活体检统一动作分发：
 * - Android 13+ 存储权限：优先弹 READ_MEDIA_AUDIO 系统授权；拒绝后回落「所有文件访问」设置页；
 * - Android 11–12：跳转所有文件访问设置页；Android 10 及以下：弹传统存储权限，拒绝后回落应用详情；
 * - Android 13+ 通知：优先弹 POST_NOTIFICATIONS 系统授权，拒绝后回落通知设置页；
 * - 电池优化 / 精确闹钟：直接跳对应系统设置页。
 * 每次返回或授权结果都会刷新状态，保证清单实时回刷。
 */
@Composable
fun rememberPermissionChecklistActionHandler(viewModel: MainViewModel): (PermissionItemId) -> Unit {
    val context = LocalContext.current
    val mediaAudioLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshKeepAliveStatus()
        if (!granted) KeepAliveHelper.openAllFilesPermission(context)
    }
    val notificationLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) { granted ->
        viewModel.refreshKeepAliveStatus()
        if (!granted) KeepAliveHelper.openNotificationSettings(context)
    }
    val legacyStorageLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) { result ->
        viewModel.refreshKeepAliveStatus()
        if (result.values.none { it }) KeepAliveHelper.openAppDetails(context)
    }
    return { id ->
        when (id) {
            PermissionItemId.STORAGE -> when {
                Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU ->
                    mediaAudioLauncher.launch(Manifest.permission.READ_MEDIA_AUDIO)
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
 * 灰底白卡 + 体检清单行（状态点 + 简短文案 + 右侧操作按钮）的统一「权限与保活体检」卡片。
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
    val missingCount = PermissionChecklistPolicy.missingRequiredCount(items)
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        colors = CardDefaults.cardColors(containerColor = SettingsCardBackground),
        elevation = CardDefaults.cardElevation(defaultElevation = 0.dp)
    ) {
        Column(modifier = Modifier.padding(XuntingDimens.CardPadding)) {
            if (showHeader) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 40.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Text(
                        text = "权限与保活体检",
                        modifier = Modifier.weight(1f),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.SemiBold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Text(
                        text = PermissionChecklistPolicy.summaryText(items),
                        style = MaterialTheme.typography.labelMedium,
                        color = if (missingCount == 0) {
                            MaterialTheme.colorScheme.primary
                        } else {
                            MaterialTheme.colorScheme.error
                        },
                        maxLines = 1,
                        softWrap = false
                    )
                    if (showRefresh) {
                        Spacer(modifier = Modifier.width(8.dp))
                        OutlinedButton(
                            onClick = onRefresh,
                            modifier = Modifier.heightIn(min = 32.dp),
                            contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
                        ) {
                            Text(
                                text = "重新检测",
                                style = MaterialTheme.typography.labelMedium,
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
            items.forEach { item ->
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
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .heightIn(min = 50.dp)
            .padding(vertical = 2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Box(
            modifier = Modifier
                .size(8.dp)
                .clip(CircleShape)
                .background(
                    if (item.passed) {
                        MaterialTheme.colorScheme.primary
                    } else {
                        MaterialTheme.colorScheme.error.copy(alpha = 0.8f)
                    }
                )
        )
        Spacer(modifier = Modifier.width(8.dp))
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 10.dp)
        ) {
            Text(
                text = item.title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
            Text(
                text = item.desc,
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }
        if (item.passed) {
            Text(
                text = "已就绪",
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.primary,
                maxLines = 1,
                softWrap = false
            )
        } else {
            Button(
                onClick = onAction,
                modifier = Modifier.heightIn(min = 34.dp),
                contentPadding = PaddingValues(horizontal = 10.dp, vertical = 2.dp)
            ) {
                Text(
                    text = item.actionLabel,
                    style = MaterialTheme.typography.labelMedium,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
    }
}

/**
 * 首次全新安装启动时的轻量权限向导：
 * - 只在存在关键权限缺失时弹出；
 * - 底部始终提供「跳过，稍后在设置里处理」，绝不强锁阻塞使用；
 * - 授权后返回自动回刷状态，全部就绪后按钮变为「完成」。
 */
@Composable
fun PermissionWizardDialog(
    items: List<PermissionChecklistItem>,
    onAction: (PermissionItemId) -> Unit,
    onRefresh: () -> Unit,
    onDismiss: () -> Unit
) {
    val allReady = PermissionChecklistPolicy.missingRequiredCount(items) == 0
    Dialog(onDismissRequest = onDismiss) {
        Surface(
            shape = RoundedCornerShape(16.dp),
            color = MaterialTheme.colorScheme.surface,
            tonalElevation = 2.dp,
            modifier = Modifier.fillMaxWidth()
        ) {
            Column(modifier = Modifier.padding(16.dp)) {
                Text(
                    text = "权限与保活体检",
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.SemiBold
                )
                Spacer(modifier = Modifier.height(4.dp))
                Text(
                    text = "开启以下权限后，定时熏听、锁屏播控与自动备份才能稳定运行。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
                Spacer(modifier = Modifier.height(10.dp))
                PermissionChecklistCard(
                    items = items,
                    onAction = onAction,
                    onRefresh = onRefresh,
                    showHeader = false,
                    showRefresh = false
                )
                Spacer(modifier = Modifier.height(10.dp))
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    if (allReady) {
                        Button(onClick = onDismiss) {
                            Text("完成", maxLines = 1, softWrap = false)
                        }
                    } else {
                        TextButton(onClick = onDismiss) {
                            Text("跳过，稍后在设置里处理", maxLines = 1, softWrap = false)
                        }
                    }
                }
            }
        }
    }
}
