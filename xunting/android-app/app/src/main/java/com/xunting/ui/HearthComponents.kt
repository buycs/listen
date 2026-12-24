package com.xunting.ui

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalMinimumInteractiveComponentSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.SheetState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.toggleableState
import androidx.compose.ui.state.ToggleableState
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens

/** Hearth 胶囊视觉变体 */
enum class HearthChipTone {
    Surface,
    SurfaceVariant,
    AccentSoft,
    AmberSoft,
    DangerSoft
}

/** Hearth 饱满实心按钮变体 */
enum class HearthButtonVariant {
    Primary,
    Secondary,
    Tonal,
    Danger,
    DangerSoft
}

/** 底部 4-Tab 项定义 */
private data class HearthNavTabItem(
    val index: Int,
    val label: String,
    val icon: ImageVector
)

private val hearthNavTabs = listOf(
    HearthNavTabItem(0, "播控", HearthIcons.Radio),
    HearthNavTabItem(1, "计划", HearthIcons.Calendar),
    HearthNavTabItem(2, "资源", HearthIcons.Library),
    HearthNavTabItem(3, "设置", HearthIcons.Settings)
)

/**
 * 统一轻浮卡容器：暖白/暖暗 surface + 1dp 发丝线描边 + 轻阴影。
 */
@Composable
fun HearthSurfaceCard(
    modifier: Modifier = Modifier,
    cornerRadius: Dp = XuntingDimens.CardRadius,
    containerColor: Color = MaterialTheme.colorScheme.surface,
    borderColor: Color = LocalHearthColors.current.line,
    elevation: Dp = 2.dp,
    onClick: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val shape = RoundedCornerShape(cornerRadius)
    val baseModifier = modifier
        .fillMaxWidth()
        .shadow(
            elevation = elevation,
            shape = shape,
            clip = false,
            ambientColor = Color.Black.copy(alpha = if (LocalHearthColors.current.isDark) 0.28f else 0.05f),
            spotColor = Color.Black.copy(alpha = if (LocalHearthColors.current.isDark) 0.28f else 0.05f)
        )
    if (onClick != null) {
        Surface(
            onClick = onClick,
            modifier = baseModifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    } else {
        Surface(
            modifier = baseModifier,
            shape = shape,
            color = containerColor,
            border = BorderStroke(1.dp, borderColor)
        ) {
            Column(modifier = Modifier.fillMaxWidth(), content = content)
        }
    }
}

/**
 * 统一顶栏容器：可选品牌徽标、单行标题/副标、右侧状态胶囊与日夜切换按钮。
 * 内置不透明底色与 statusBarsPadding()，确保滚动区不会穿帮进入状态栏或挖孔区。
 */
@Composable
fun HearthTopBar(
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    subtitleDotColor: Color? = null,
    showBrandMark: Boolean = false,
    onBack: (() -> Unit)? = null,
    trailing: (@Composable RowScope.() -> Unit)? = null,
    isDarkTheme: Boolean = false,
    onToggleTheme: (() -> Unit)? = null,
    containerColor: Color = MaterialTheme.colorScheme.background,
    includeStatusBarsPadding: Boolean = true
) {
    val extended = LocalHearthColors.current
    val colors = MaterialTheme.colorScheme
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(containerColor)
            .then(if (includeStatusBarsPadding) Modifier.statusBarsPadding() else Modifier)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .heightIn(min = 56.dp)
                .padding(horizontal = XuntingDimens.PageHorizontal, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            if (onBack != null) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, extended.line, CircleShape)
                        .clickable(onClick = onBack),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.ArrowBack,
                        contentDescription = "返回",
                        tint = colors.onSurface,
                        modifier = Modifier.size(18.dp)
                    )
                }
            } else if (showBrandMark) {
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(RoundedCornerShape(10.dp))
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
                        modifier = Modifier.size(18.dp)
                    )
                }
            }

            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = title,
                    fontSize = if (showBrandMark) 16.sp else 22.sp,
                    lineHeight = if (showBrandMark) 20.sp else 28.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (!subtitle.isNullOrBlank()) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(5.dp)
                    ) {
                        if (subtitleDotColor != null) {
                            Box(
                                modifier = Modifier
                                    .size(6.dp)
                                    .clip(CircleShape)
                                    .background(subtitleDotColor)
                            )
                        }
                        Text(
                            text = subtitle,
                            fontSize = 11.5.sp,
                            lineHeight = 15.sp,
                            color = colors.onSurfaceVariant,
                            maxLines = 1,
                            softWrap = false,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                }
            }

            if (trailing != null) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    content = trailing
                )
            }

            if (onToggleTheme != null) {
                Box(
                    modifier = Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(colors.surface)
                        .border(1.dp, extended.line, CircleShape)
                        .clickable(onClick = onToggleTheme),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (isDarkTheme) HearthIcons.Sun else HearthIcons.Moon,
                        contentDescription = if (isDarkTheme) "切换日间暖纸" else "切换夜间暖暗",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(17.dp)
                    )
                }
            }
        }
    }
}

/**
 * 悬浮磨砂 4-Tab 底部导航栏（播控 / 计划 / 资源 / 设置）。
 */
@Composable
fun HearthFloatingBottomNav(
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val shellShape = RoundedCornerShape(XuntingDimens.FloatingNavRadius)
    Box(
        modifier = modifier
            .fillMaxWidth()
            .background(
                Brush.verticalGradient(
                    colors = listOf(
                        colors.background.copy(alpha = 0f),
                        colors.background.copy(alpha = 0.88f),
                        colors.background
                    )
                )
            )
            .navigationBarsPadding()
            .padding(horizontal = 14.dp)
            .padding(top = 6.dp, bottom = 12.dp)
    ) {
        Surface(
            modifier = Modifier
                .fillMaxWidth()
                .shadow(
                    elevation = if (extended.isDark) 10.dp else 8.dp,
                    shape = shellShape,
                    clip = false,
                    ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.45f else 0.12f),
                    spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.45f else 0.12f)
                ),
            shape = shellShape,
            color = extended.glassNav,
            border = BorderStroke(1.dp, extended.lineStrong)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(5.dp),
                horizontalArrangement = Arrangement.spacedBy(2.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                hearthNavTabs.forEach { tab ->
                    val isSelected = selectedIndex == tab.index
                    val bg = if (isSelected) colors.primaryContainer else Color.Transparent
                    val fg = when {
                        isSelected && extended.isDark -> colors.primary
                        isSelected -> colors.onPrimaryContainer
                        else -> colors.onSurfaceVariant
                    }
                    Column(
                        modifier = Modifier
                            .weight(1f)
                            .height(52.dp)
                            .clip(RoundedCornerShape(19.dp))
                            .background(bg)
                            .clickable { onSelect(tab.index) },
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Icon(
                            imageVector = tab.icon,
                            contentDescription = tab.label,
                            tint = fg,
                            modifier = Modifier.size(20.dp)
                        )
                        Spacer(modifier = Modifier.height(2.dp))
                        Text(
                            text = tab.label,
                            fontSize = 11.5.sp,
                            lineHeight = 14.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Medium,
                            color = fg,
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/**
 * 单行横向提示/告警条：左侧图标 + 单行省略文字（weight(1f) + maxLines = 1）+ 右侧动作或关闭键。
 */
@Composable
fun HearthNoticeBanner(
    text: String,
    modifier: Modifier = Modifier,
    tone: HearthChipTone = HearthChipTone.DangerSoft,
    icon: ImageVector = HearthIcons.AlertCircle,
    actionLabel: String? = null,
    onAction: (() -> Unit)? = null,
    onDismiss: (() -> Unit)? = null,
    onClick: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (bg, fg) = when (tone) {
        HearthChipTone.AmberSoft -> extended.amberSoft to colors.tertiary
        HearthChipTone.AccentSoft -> colors.primaryContainer to colors.onPrimaryContainer
        HearthChipTone.DangerSoft -> extended.dangerSoft to colors.error
        else -> colors.surfaceVariant to colors.onSurfaceVariant
    }
    Row(
        modifier = modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .then(if (onClick != null) Modifier.clickable(onClick = onClick) else Modifier)
            .padding(start = 12.dp, end = if (onDismiss != null) 4.dp else 10.dp, top = 8.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = text,
            modifier = Modifier.weight(1f),
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (!actionLabel.isNullOrBlank() && onAction != null) {
            Box(
                modifier = Modifier
                    .clip(RoundedCornerShape(999.dp))
                    .background(fg.copy(alpha = 0.12f))
                    .clickable(onClick = onAction)
                    .padding(horizontal = 10.dp, vertical = 4.dp)
            ) {
                Text(
                    text = actionLabel,
                    fontSize = 11.5.sp,
                    lineHeight = 14.sp,
                    fontWeight = FontWeight.SemiBold,
                    color = fg,
                    maxLines = 1,
                    softWrap = false
                )
            }
        }
        if (onDismiss != null) {
            Box(
                modifier = Modifier
                    .size(28.dp)
                    .clip(CircleShape)
                    .clickable(onClick = onDismiss),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Close,
                    contentDescription = "关闭提示",
                    tint = fg.copy(alpha = 0.8f),
                    modifier = Modifier.size(15.dp)
                )
            }
        }
    }
}

/**
 * 紧凑胶囊容器：显式禁用 Material 3 的 48dp 最小热区撑高，严格按指定 height/shape 渲染。
 */
@Composable
fun HearthCompactPill(
    modifier: Modifier = Modifier,
    height: Dp = 30.dp,
    shape: Shape = CircleShape,
    containerColor: Color = MaterialTheme.colorScheme.surfaceVariant,
    borderColor: Color = Color.Transparent,
    horizontalPadding: Dp = 10.dp,
    contentGap: Dp = 4.dp,
    enabled: Boolean = true,
    onClick: (() -> Unit)? = null,
    content: @Composable RowScope.() -> Unit
) {
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = modifier
                .height(height)
                .clip(shape)
                .background(containerColor)
                .then(
                    if (borderColor != Color.Transparent) {
                        Modifier.border(1.dp, borderColor, shape)
                    } else {
                        Modifier
                    }
                )
                .then(
                    if (onClick != null) {
                        Modifier.clickable(enabled = enabled, onClick = onClick)
                    } else {
                        Modifier
                    }
                )
                .padding(horizontal = horizontalPadding),
            contentAlignment = Alignment.Center
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(contentGap, Alignment.CenterHorizontally),
                content = content
            )
        }
    }
}

/**
 * 统一饱满实心按钮（无细线描边扁框）：默认 44dp 高、CircleShape，文字严格水平垂直居中。
 */
@Composable
fun HearthPillButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    variant: HearthButtonVariant = HearthButtonVariant.Secondary,
    height: Dp = 44.dp,
    shape: Shape = CircleShape,
    icon: ImageVector? = null,
    enabled: Boolean = true,
    fontSize: Float = 14f,
    horizontalPadding: Dp = 14.dp
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (baseBg, baseFg) = when (variant) {
        HearthButtonVariant.Primary -> colors.primary to colors.onPrimary
        HearthButtonVariant.Secondary -> colors.surfaceVariant to colors.onSurface
        HearthButtonVariant.Tonal -> colors.primaryContainer to colors.onPrimaryContainer
        HearthButtonVariant.Danger -> colors.error to colors.onError
        HearthButtonVariant.DangerSoft -> extended.dangerSoft to colors.error
    }
    val bg = if (enabled) baseBg else baseBg.copy(alpha = 0.42f)
    val fg = if (enabled) baseFg else baseFg.copy(alpha = 0.55f)
    HearthCompactPill(
        modifier = modifier,
        height = height,
        shape = shape,
        containerColor = bg,
        horizontalPadding = horizontalPadding,
        contentGap = 6.dp,
        enabled = enabled,
        onClick = onClick
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(16.dp)
            )
        }
        Text(
            text = text,
            fontSize = fontSize.sp,
            lineHeight = (fontSize + 3f).sp,
            fontWeight = FontWeight.SemiBold,
            color = fg,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
    }
}

/**
 * 统一 Hearth 底部弹层容器：
 * - 暖白/暖暗 surface 底色 + 顶部 24dp 圆角
 * - 柔和浅色拖条（36×4dp surface3，上 10dp / 下 6dp）
 * - 统一顶栏：左 18sp 粗体标题 + 可选右侧操作槽 + 最右侧 32dp 轻触关闭按钮
 * - 内置 imePadding() + navigationBarsPadding() + 20dp 底部安全区
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun HearthBottomSheet(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    sheetState: SheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true),
    trailingAction: (@Composable RowScope.() -> Unit)? = null,
    footer: (@Composable RowScope.() -> Unit)? = null,
    contentPadding: PaddingValues = PaddingValues(horizontal = XuntingDimens.PageHorizontal),
    sheetHeightFraction: Float? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    ModalBottomSheet(
        onDismissRequest = onDismissRequest,
        sheetState = sheetState,
        modifier = modifier,
        containerColor = colors.surface,
        contentColor = colors.onSurface,
        scrimColor = colors.scrim,
        shape = RoundedCornerShape(topStart = 24.dp, topEnd = 24.dp),
        contentWindowInsets = { WindowInsets(0, 0, 0, 0) },
        dragHandle = {
            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 10.dp, bottom = 6.dp),
                contentAlignment = Alignment.Center
            ) {
                Box(
                    modifier = Modifier
                        .size(width = 36.dp, height = 4.dp)
                        .clip(CircleShape)
                        .background(extended.surface3)
                )
            }
        }
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(
                    if (sheetHeightFraction != null) {
                        Modifier.fillMaxHeight(sheetHeightFraction.coerceIn(0.3f, 0.96f))
                    } else {
                        Modifier
                    }
                )
                .imePadding()
                .navigationBarsPadding()
                .padding(bottom = 20.dp)
        ) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(start = XuntingDimens.PageHorizontal, end = 14.dp, top = 4.dp, bottom = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
                if (trailingAction != null) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        content = trailingAction
                    )
                }
                Box(
                    modifier = Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = onDismissRequest),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = HearthIcons.Close,
                        contentDescription = "关闭",
                        tint = colors.onSurfaceVariant,
                        modifier = Modifier.size(18.dp)
                    )
                }
            }
            if (!subtitle.isNullOrBlank()) {
                Text(
                    text = subtitle,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = XuntingDimens.PageHorizontal)
                        .padding(bottom = 8.dp),
                    fontSize = 12.5.sp,
                    lineHeight = 18.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
            }
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f, fill = sheetHeightFraction != null)
                    .padding(contentPadding),
                content = content
            )
            if (footer != null) {
                HorizontalDivider(
                    modifier = Modifier.padding(top = 12.dp),
                    thickness = 1.dp,
                    color = extended.line
                )
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(start = XuntingDimens.PageHorizontal, end = XuntingDimens.PageHorizontal, top = 12.dp),
                    horizontalArrangement = Arrangement.spacedBy(10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    content = footer
                )
            }
        }
    }
}

/**
 * 统一 Hearth 开关控件（替代原生 M3 粗边 Switch）：
 * 48×28dp 胶囊轨道（开 accent / 关 surface3）+ 22dp 暖白圆球滑块配轻阴影。
 */
@Composable
fun HearthSwitch(
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    width: Dp = 48.dp,
    height: Dp = 28.dp
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val trackPadding = 3.dp
    val thumbSize = (height - trackPadding * 2).coerceAtLeast(16.dp)
    val thumbTravel = (width - thumbSize - trackPadding * 2).coerceAtLeast(0.dp)
    val targetTrack = if (checked) colors.primary else extended.surface3
    val trackColor by animateColorAsState(
        targetValue = if (enabled) targetTrack else targetTrack.copy(alpha = 0.5f),
        animationSpec = tween(durationMillis = 160),
        label = "hearthSwitchTrack"
    )
    val thumbOffset by animateDpAsState(
        targetValue = if (checked) thumbTravel else 0.dp,
        animationSpec = tween(durationMillis = 160),
        label = "hearthSwitchThumb"
    )
    val thumbColor = if (enabled) Color(0xFFFFFDF9) else Color(0xFFFFFDF9).copy(alpha = 0.85f)
    val interactionSource = remember { MutableInteractionSource() }
    CompositionLocalProvider(LocalMinimumInteractiveComponentSize provides Dp.Unspecified) {
        Box(
            modifier = modifier
                .size(width = width, height = height)
                .clip(CircleShape)
                .background(trackColor)
                .semantics { toggleableState = ToggleableState(checked) }
                .clickable(
                    enabled = enabled,
                    role = Role.Switch,
                    interactionSource = interactionSource,
                    indication = null
                ) { onCheckedChange(!checked) }
                .padding(trackPadding),
            contentAlignment = Alignment.CenterStart
        ) {
            Box(
                modifier = Modifier
                    .offset(x = thumbOffset)
                    .size(thumbSize)
                    .shadow(
                        elevation = 2.dp,
                        shape = CircleShape,
                        clip = false,
                        ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.40f else 0.18f),
                        spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.40f else 0.18f)
                    )
                    .clip(CircleShape)
                    .background(thumbColor)
            )
        }
    }
}

/**
 * 统一 Hearth 暖底输入框：surface2 底色、14dp 圆角、聚焦 1.5dp accent 描边。
 */
@Composable
fun HearthTextField(
    value: String,
    onValueChange: (String) -> Unit,
    modifier: Modifier = Modifier,
    label: String? = null,
    placeholder: String? = null,
    supportingText: String? = null,
    isError: Boolean = false,
    enabled: Boolean = true,
    singleLine: Boolean = true,
    keyboardOptions: KeyboardOptions = KeyboardOptions.Default,
    keyboardActions: KeyboardActions = KeyboardActions.Default,
    trailingContent: (@Composable () -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    var focused by remember { mutableStateOf(false) }
    val borderColor = when {
        isError -> colors.error
        focused -> colors.primary
        else -> extended.line
    }
    val borderWidth = if (focused || isError) 1.5.dp else 1.dp
    val shape = RoundedCornerShape(14.dp)

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(5.dp)
    ) {
        if (!label.isNullOrBlank()) {
            Text(
                text = label,
                fontSize = 12.sp,
                lineHeight = 16.sp,
                fontWeight = FontWeight.SemiBold,
                color = if (isError) colors.error else extended.ink3
            )
        }
        BasicTextField(
            value = value,
            onValueChange = onValueChange,
            enabled = enabled,
            singleLine = singleLine,
            keyboardOptions = keyboardOptions,
            keyboardActions = keyboardActions,
            textStyle = TextStyle(
                color = colors.onSurface,
                fontSize = 15.sp,
                lineHeight = 20.sp,
                fontWeight = FontWeight.Medium,
                fontFeatureSettings = "tnum"
            ),
            cursorBrush = SolidColor(colors.primary),
            modifier = Modifier
                .fillMaxWidth()
                .onFocusChanged { focused = it.isFocused },
            decorationBox = { innerTextField ->
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 46.dp)
                        .clip(shape)
                        .background(colors.surfaceVariant)
                        .border(borderWidth, borderColor, shape)
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp)
                ) {
                    Box(modifier = Modifier.weight(1f), contentAlignment = Alignment.CenterStart) {
                        if (value.isEmpty() && !placeholder.isNullOrBlank()) {
                            Text(
                                text = placeholder,
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                color = extended.ink3,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                        innerTextField()
                    }
                    if (trailingContent != null) {
                        trailingContent()
                    }
                }
            }
        )
        if (!supportingText.isNullOrBlank()) {
            Text(
                text = supportingText,
                fontSize = 11.5.sp,
                lineHeight = 16.sp,
                color = if (isError) colors.error else extended.ink3
            )
        }
    }
}

/**
 * 防折行单行胶囊（maxLines = 1, softWrap = false），内部禁用 M3 48dp 隐形撑高。
 */
@Composable
fun HearthChip(
    text: String,
    modifier: Modifier = Modifier,
    icon: ImageVector? = null,
    trailingIcon: ImageVector? = null,
    tone: HearthChipTone = HearthChipTone.SurfaceVariant,
    height: Dp = 30.dp,
    horizontalPadding: Dp = 10.dp,
    fontSize: Float = 12f,
    onClick: (() -> Unit)? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val (bg, fg, border) = when (tone) {
        HearthChipTone.Surface -> Triple(colors.surface, colors.onSurface, extended.line)
        HearthChipTone.SurfaceVariant -> Triple(colors.surfaceVariant, colors.onSurfaceVariant, Color.Transparent)
        HearthChipTone.AccentSoft -> Triple(colors.primaryContainer, colors.onPrimaryContainer, Color.Transparent)
        HearthChipTone.AmberSoft -> Triple(extended.amberSoft, colors.tertiary, Color.Transparent)
        HearthChipTone.DangerSoft -> Triple(extended.dangerSoft, colors.error, Color.Transparent)
    }
    HearthCompactPill(
        modifier = modifier,
        height = height,
        shape = CircleShape,
        containerColor = bg,
        borderColor = border,
        horizontalPadding = horizontalPadding,
        contentGap = 4.dp,
        onClick = onClick
    ) {
        if (icon != null) {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
        }
        Text(
            text = text,
            fontSize = fontSize.sp,
            lineHeight = (fontSize + 3f).sp,
            fontWeight = if (tone == HearthChipTone.AccentSoft || tone == HearthChipTone.AmberSoft) {
                FontWeight.SemiBold
            } else {
                FontWeight.Medium
            },
            color = fg,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
        )
        if (trailingIcon != null) {
            Icon(
                imageVector = trailingIcon,
                contentDescription = null,
                tint = fg.copy(alpha = 0.72f),
                modifier = Modifier.size(13.dp)
            )
        }
    }
}

/**
 * 无框分组小标题行。
 */
@Composable
fun HearthSectionHeader(
    title: String,
    modifier: Modifier = Modifier,
    trailing: (@Composable RowScope.() -> Unit)? = null
) {
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .heightIn(min = 24.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(
            text = title,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            fontWeight = FontWeight.SemiBold,
            letterSpacing = 0.8.sp,
            color = extended.ink3,
            maxLines = 1,
            softWrap = false,
            overflow = TextOverflow.Ellipsis
        )
        if (trailing != null) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                content = trailing
            )
        }
    }
}

/**
 * 统一 Hearth 居中弹窗：surface 底色、22dp 圆角、底部 44dp 饱满实心胶囊按钮。
 */
@Composable
fun HearthDialog(
    title: String,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    confirmLabel: String = "保存",
    dismissLabel: String? = "取消",
    confirmVariant: HearthButtonVariant = HearthButtonVariant.Primary,
    confirmEnabled: Boolean = true,
    onConfirm: (() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false)
    ) {
        Surface(
            modifier = modifier
                .fillMaxWidth()
                .padding(horizontal = 24.dp)
                .widthIn(max = 400.dp)
                .imePadding(),
            shape = RoundedCornerShape(22.dp),
            color = colors.surface,
            contentColor = colors.onSurface,
            border = BorderStroke(1.dp, extended.line),
            shadowElevation = if (extended.isDark) 12.dp else 8.dp
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)
            ) {
                Text(
                    text = title,
                    fontSize = 18.sp,
                    lineHeight = 24.sp,
                    fontWeight = FontWeight.Bold,
                    color = colors.onSurface,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis
                )
                Column(
                    modifier = Modifier.fillMaxWidth(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    content = content
                )
                if (dismissLabel != null || onConfirm != null) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(top = 2.dp),
                        horizontalArrangement = Arrangement.spacedBy(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        if (dismissLabel != null) {
                            HearthPillButton(
                                text = dismissLabel,
                                onClick = onDismissRequest,
                                variant = HearthButtonVariant.Secondary,
                                height = 44.dp,
                                modifier = Modifier.weight(1f)
                            )
                        }
                        if (onConfirm != null) {
                            HearthPillButton(
                                text = confirmLabel,
                                onClick = onConfirm,
                                variant = confirmVariant,
                                height = 44.dp,
                                enabled = confirmEnabled,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        }
    }
}

/**
 * 统一 Hearth 居中确认弹窗（用于清空队列、删除等不可逆操作）。
 */
@Composable
fun HearthConfirmDialog(
    title: String,
    message: String,
    confirmLabel: String = "确认",
    dismissLabel: String = "取消",
    isDestructive: Boolean = false,
    onConfirm: () -> Unit,
    onDismiss: () -> Unit
) {
    val colors = MaterialTheme.colorScheme
    HearthDialog(
        title = title,
        onDismissRequest = onDismiss,
        confirmLabel = confirmLabel,
        dismissLabel = dismissLabel,
        confirmVariant = if (isDestructive) HearthButtonVariant.Danger else HearthButtonVariant.Primary,
        onConfirm = onConfirm
    ) {
        Text(
            text = message,
            style = MaterialTheme.typography.bodyMedium,
            color = colors.onSurfaceVariant
        )
    }
}

/**
 * Hearth 胶囊分段切换器：支持 1×2（日程时间线/计划库、本地/网盘）与 1×4（顺序/滑窗/随机/艾宾浩斯）。
 */
@Composable
fun HearthSegmentedControl(
    options: List<String>,
    selectedIndex: Int,
    onSelect: (Int) -> Unit,
    modifier: Modifier = Modifier,
    height: Dp = 38.dp,
    fontSize: Float = 13.5f
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    Row(
        modifier = modifier
            .fillMaxWidth()
            .height(height)
            .clip(CircleShape)
            .background(colors.surfaceVariant)
            .padding(3.dp),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        options.forEachIndexed { index, label ->
            val selected = index == selectedIndex
            Box(
                modifier = Modifier
                    .weight(1f)
                    .fillMaxHeight()
                    .then(
                        if (selected) {
                            Modifier
                                .shadow(
                                    elevation = if (extended.isDark) 2.dp else 1.5.dp,
                                    shape = CircleShape,
                                    clip = false,
                                    ambientColor = Color.Black.copy(alpha = if (extended.isDark) 0.35f else 0.08f),
                                    spotColor = Color.Black.copy(alpha = if (extended.isDark) 0.35f else 0.08f)
                                )
                                .clip(CircleShape)
                                .background(colors.surface)
                        } else {
                            Modifier.clip(CircleShape)
                        }
                    )
                    .clickable { onSelect(index) }
                    .padding(horizontal = 4.dp),
                contentAlignment = Alignment.Center
            ) {
                Text(
                    text = label,
                    fontSize = fontSize.sp,
                    lineHeight = (fontSize + 3f).sp,
                    fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                    color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                    style = MaterialTheme.typography.labelLarge.copy(fontFeatureSettings = "tnum"),
                    maxLines = 1,
                    softWrap = false,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

/**
 * 零位移原地旋转刷新按钮（供资源库路径栏右上角后台同步使用，绝不顶开列表）。
 */
@Composable
fun HearthRotatingRefreshButton(
    refreshing: Boolean,
    contentDescription: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val rotationAngle = if (refreshing) {
        val transition = rememberInfiniteTransition(label = "hearthRefreshSpin")
        val animated by transition.animateFloat(
            initialValue = 0f,
            targetValue = 360f,
            animationSpec = infiniteRepeatable(
                animation = tween(durationMillis = 900, easing = LinearEasing),
                repeatMode = RepeatMode.Restart
            ),
            label = "hearthRefreshAngle"
        )
        animated
    } else {
        0f
    }
    Box(
        modifier = modifier
            .size(34.dp)
            .clip(CircleShape)
            .background(colors.surface)
            .border(1.dp, extended.line, CircleShape)
            .clickable(enabled = !refreshing, onClick = onClick),
        contentAlignment = Alignment.Center
    ) {
        Icon(
            imageVector = HearthIcons.Refresh,
            contentDescription = contentDescription,
            tint = if (refreshing) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier
                .size(17.dp)
                .rotate(rotationAngle)
        )
    }
}
