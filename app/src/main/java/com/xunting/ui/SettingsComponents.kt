package com.xunting.ui

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens

/**
 * 设置页 Hearth 公共组件库（1:1 对齐 hearth-app-flagship.html `.group` / `.row` / `.s-ic`）：
 * 全站等宽数字（tnum）、零 Emoji、零 M3 粗边 Switch / OutlinedTextField / AlertDialog。
 */

enum class SettingsBadgeTone {
    Accent,
    Amber,
    Danger,
    Neutral
}

@Composable
fun SettingsGroupLabel(
    text: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    HearthSectionHeader(
        title = text,
        modifier = modifier.padding(top = 6.dp, bottom = 2.dp),
        trailing = trailing
    )
}

/** 炉边 Hearth 轻浮圆角卡片容器 */
@Composable
fun SettingsGroupCard(
    modifier: Modifier = Modifier,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    HearthSurfaceCard(
        modifier = modifier,
        cornerRadius = XuntingDimens.CardRadius,
        onClick = onClick,
        content = content
    )
}

@Composable
fun SettingsDivider(start: Dp = 15.dp) {
    HorizontalDivider(
        modifier = Modifier.padding(start = start),
        thickness = 1.dp,
        color = LocalHearthColors.current.line
    )
}

/** 语义状态色点（替代一切圆点 Emoji） */
@Composable
fun SettingsStatusDot(
    color: Color,
    modifier: Modifier = Modifier,
    size: Dp = 7.dp
) {
    Box(
        modifier = modifier
            .size(size)
            .clip(CircleShape)
            .background(color)
    )
}

/** 对齐 Demo .s-ic（34×34dp、11dp 圆角） */
@Composable
fun SettingsIconBadge(
    icon: ImageVector,
    tone: SettingsBadgeTone = SettingsBadgeTone.Accent,
    enabled: Boolean = true,
    size: Dp = 34.dp
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (bg, fg) = when (tone) {
        SettingsBadgeTone.Accent -> colors.primaryContainer to (if (extended.isDark) colors.primary else colors.onPrimaryContainer)
        SettingsBadgeTone.Amber -> extended.amberSoft to colors.tertiary
        SettingsBadgeTone.Danger -> extended.dangerSoft to colors.error
        SettingsBadgeTone.Neutral -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Box(
        modifier = Modifier
            .size(size)
            .clip(RoundedCornerShape(11.dp))
            .background(if (enabled) bg else bg.copy(alpha = 0.45f)),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (enabled) fg else fg.copy(alpha = 0.45f),
            modifier = Modifier.size(18.dp)
        )
    }
}

/**
 * 通用设置列表行（对齐 Demo .row）：`[可选图标徽章] 标题（+可选单行副标） ... 右侧值 >`
 */
@Composable
fun SettingsListRow(
    title: String,
    modifier: Modifier = Modifier,
    value: String? = null,
    valueColor: Color? = null,
    valueDotColor: Color? = null,
    desc: String? = null,
    icon: ImageVector? = null,
    iconTone: SettingsBadgeTone = SettingsBadgeTone.Accent,
    enabled: Boolean = true,
    showChevron: Boolean = true,
    isDestructive: Boolean = false,
    onClick: (() -> Unit)? = null,
    infoTitle: String? = null,
    infoBody: String? = null,
    onShowInfo: ((String, String) -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val clickable = if (onClick != null && enabled) Modifier.clickable(onClick = onClick) else Modifier
    val titleColor = when {
        !enabled -> colors.onSurface.copy(alpha = 0.42f)
        isDestructive -> colors.error
        else -> colors.onSurface
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .then(clickable)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        if (icon != null) {
            SettingsIconBadge(icon = icon, tone = iconTone, enabled = enabled)
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = titleColor,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (infoTitle != null && infoBody != null && onShowInfo != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    InfoHelpButton(onClick = { onShowInfo(infoTitle, infoBody) })
                }
            }
            if (!desc.isNullOrBlank()) {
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
        }
        if (!value.isNullOrBlank()) {
            Spacer(modifier = Modifier.width(8.dp))
            Row(
                modifier = Modifier.widthIn(max = 160.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.End
            ) {
                if (valueDotColor != null) {
                    SettingsStatusDot(color = valueDotColor, size = 6.dp)
                    Spacer(modifier = Modifier.width(5.dp))
                }
                Text(
                    text = value,
                    fontSize = 13.5.sp,
                    lineHeight = 18.sp,
                    fontWeight = FontWeight.Normal,
                    color = valueColor ?: colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis,
                    textAlign = TextAlign.End
                )
            }
        }
        if (showChevron && onClick != null) {
            Spacer(modifier = Modifier.width(4.dp))
            Icon(
                imageVector = HearthIcons.ChevronRight,
                contentDescription = null,
                tint = extended.ink3,
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/**
 * 统一「左标题/可选单行副标 + 右侧自定义控件（按钮/复制图标/分段器/开关）」行。
 */
@Composable
fun SettingsActionRow(
    title: String,
    modifier: Modifier = Modifier,
    desc: String? = null,
    leadingDotColor: Color? = null,
    isDestructive: Boolean = false,
    onClick: (() -> Unit)? = null,
    infoTitle: String? = null,
    infoBody: String? = null,
    onShowInfo: ((String, String) -> Unit)? = null,
    trailing: @Composable RowScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val clickable = if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .then(clickable)
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 4.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                if (leadingDotColor != null) {
                    SettingsStatusDot(color = leadingDotColor, size = 7.dp)
                    Spacer(modifier = Modifier.width(6.dp))
                }
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (isDestructive) colors.error else colors.onSurface,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (infoTitle != null && infoBody != null && onShowInfo != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    InfoHelpButton(onClick = { onShowInfo(infoTitle, infoBody) })
                }
            }
            if (!desc.isNullOrBlank()) {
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
        }
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
            content = trailing
        )
    }
}

/** Hearth 开关列表行（desc 可为空，非空严格单行） */
@Composable
fun SettingsSwitchRow(
    title: String,
    desc: String? = null,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    infoTitle: String? = null,
    infoBody: String? = null,
    onShowInfo: ((String, String) -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 54.dp)
            .clickable(enabled = enabled) { onCheckedChange(!checked) }
            .padding(horizontal = 15.dp, vertical = 11.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(
            modifier = Modifier
                .weight(1f)
                .padding(end = 12.dp),
            verticalArrangement = Arrangement.spacedBy(1.dp)
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f, fill = false),
                    fontSize = 15.sp,
                    lineHeight = 21.sp,
                    fontWeight = FontWeight.Medium,
                    color = if (enabled) colors.onSurface else colors.onSurface.copy(alpha = 0.45f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (infoTitle != null && infoBody != null && onShowInfo != null) {
                    Spacer(modifier = Modifier.width(4.dp))
                    InfoHelpButton(onClick = { onShowInfo(infoTitle, infoBody) })
                }
            }
            if (!desc.isNullOrBlank()) {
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
        }
        HearthSwitch(
            checked = checked,
            onCheckedChange = onCheckedChange,
            enabled = enabled
        )
    }
}

/** 行内小复制图标按钮（禁用 M3 48dp 最小热区撑高，严格 36dp） */
@Composable
fun SettingsCopyIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = modifier
                .size(36.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Copy,
                contentDescription = contentDescription,
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(17.dp)
            )
        }
    }
}

/**
 * 全站设置系统一纯图标旋转刷新按钮：
 * - 点击时平滑旋转一圈反馈（即使后台任务瞬间完成也能看到清晰动画）；
 * - 若 refreshing 为 true，则持续线性旋转直至任务结束。
 */
@Composable
fun SettingsRefreshIconButton(
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    refreshing: Boolean = false,
    enabled: Boolean = true,
    size: Dp = 32.dp,
    iconSize: Dp = 15.5.dp
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var spinTrigger by remember { mutableIntStateOf(0) }
    val rotation = remember { Animatable(0f) }

    LaunchedEffect(spinTrigger, refreshing) {
        if (refreshing) {
            while (true) {
                rotation.animateTo(
                    targetValue = rotation.value + 360f,
                    animationSpec = tween(durationMillis = 750, easing = LinearEasing)
                )
                rotation.snapTo(rotation.value % 360f)
            }
        } else if (spinTrigger > 0) {
            val current = rotation.value % 360f
            val target = if (current > 0.1f) current + (360f - current) else 360f
            rotation.snapTo(current)
            rotation.animateTo(
                targetValue = target,
                animationSpec = tween(durationMillis = 520, easing = FastOutSlowInEasing)
            )
            rotation.snapTo(0f)
        } else if (rotation.value != 0f) {
            rotation.snapTo(0f)
        }
    }

    val isSpinning = refreshing || rotation.isRunning
    val interactive = enabled && !refreshing
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = modifier
                .size(size)
                .clip(CircleShape)
                .background(colors.surface)
                .border(1.dp, extended.line, CircleShape)
                .clickable(enabled = interactive) {
                    spinTrigger++
                    onClick()
                },
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Refresh,
                contentDescription = contentDescription,
                tint = when {
                    !enabled -> colors.onSurfaceVariant.copy(alpha = 0.42f)
                    isSpinning -> colors.primary
                    else -> colors.onSurfaceVariant
                },
                modifier = Modifier
                    .size(iconSize)
                    .rotate(rotation.value)
            )
        }
    }
}

@Composable
internal fun SettingsStepperIconButton(
    icon: ImageVector,
    contentDescription: String,
    enabled: Boolean,
    onClick: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = Modifier
                .size(34.dp)
                .clip(CircleShape)
                .clickable(enabled = enabled, onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = icon,
                contentDescription = contentDescription,
                tint = if (enabled) colors.onSurfaceVariant else colors.onSurface.copy(alpha = 0.3f),
                modifier = Modifier.size(16.dp)
            )
        }
    }
}

/** 极简柔绿说明条（严格仅在 Demo 保留的位置使用，对齐 .info.calm） */
@Composable
fun SettingsCalmNote(
    text: String,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val bg = colors.primaryContainer.copy(alpha = if (extended.isDark) 0.42f else 0.65f)
    val fg = if (extended.isDark) colors.onSurfaceVariant else colors.onPrimaryContainer
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .padding(horizontal = 13.dp, vertical = 11.dp),
        horizontalArrangement = Arrangement.spacedBy(9.dp),
        verticalAlignment = Alignment.Top
    ) {
        Icon(
            imageVector = HearthIcons.Info,
            contentDescription = null,
            tint = if (extended.isDark) colors.primary else colors.onPrimaryContainer,
            modifier = Modifier
                .padding(top = 1.dp)
                .size(16.dp)
        )
        Text(
            text = text,
            fontSize = 12.5.sp,
            lineHeight = 18.sp,
            color = fg,
            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
        )
    }
}

/** 统一单字段底部输入弹层（HearthBottomSheet + HearthTextField + imePadding + 全宽保存按钮） */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SettingsEditDialog(
    title: String,
    initialValue: String,
    onDismiss: () -> Unit,
    onSave: (String) -> Unit,
    label: String? = null,
    placeholder: String = "",
    hint: String? = null,
    keyboardType: KeyboardType = KeyboardType.Text,
    maxLength: Int = 256,
    validate: (String) -> String? = { null }
) {
    var draft by remember(initialValue) { mutableStateOf(initialValue) }
    var error by remember { mutableStateOf<String?>(null) }
    val effectiveLabel = label?.trim()?.takeIf { it.isNotEmpty() && it != title.trim() }

    HearthBottomSheet(
        title = title,
        onDismissRequest = onDismiss,
        footer = {
            HearthPillButton(
                text = "保存",
                onClick = {
                    val invalid = validate(draft)
                    if (invalid != null) {
                        error = invalid
                    } else {
                        onSave(draft)
                    }
                },
                variant = HearthButtonVariant.Primary,
                height = 44.dp,
                modifier = Modifier.fillMaxWidth()
            )
        }
    ) {
        HearthTextField(
            value = draft,
            onValueChange = { raw ->
                draft = raw.take(maxLength)
                error = null
            },
            label = effectiveLabel,
            placeholder = placeholder.trim().ifEmpty { null },
            supportingText = error ?: hint,
            isError = error != null,
            singleLine = true,
            keyboardOptions = KeyboardOptions(keyboardType = keyboardType)
        )
    }
}

/** 行内小问号提示按钮（禁用 M3 48dp 最小热区撑高，严格 24dp 不顶开行高） */
@Composable
fun InfoHelpButton(
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val extended = LocalHearthColors.current
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = modifier
                .size(24.dp)
                .clip(CircleShape)
                .clickable(onClick = onClick),
            contentAlignment = Alignment.Center
        ) {
            Icon(
                imageVector = HearthIcons.Info,
                contentDescription = "查看说明",
                tint = extended.ink3,
                modifier = Modifier.size(14.dp)
            )
        }
    }
}
