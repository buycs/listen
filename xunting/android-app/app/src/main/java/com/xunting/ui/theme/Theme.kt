package com.xunting.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

private val XuntingLightColorScheme = lightColorScheme(
    primary = Color(0xFF2E7D32),
    onPrimary = Color.White,
    primaryContainer = Color(0xFFC8E6C9),
    onPrimaryContainer = Color(0xFF0A360D),
    secondary = Color(0xFF558B2F),
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFDCEDC8),
    onSecondaryContainer = Color(0xFF1A3306),
    tertiary = Color(0xFF00695C),
    background = Color(0xFFF6F9F6),
    onBackground = Color(0xFF1A1F1B),
    surface = Color(0xFFFFFFFF),
    onSurface = Color(0xFF1A1F1B),
    surfaceVariant = Color(0xFFEAF0EA),
    onSurfaceVariant = Color(0xFF424C43),
    error = Color(0xFFC62828),
    errorContainer = Color(0xFFFFCDD2),
    onErrorContainer = Color(0xFF690005)
)

/**
 * 全站字号阶梯：
 * - 弹窗标题 17sp，适配 360dp 窄屏；
 * - 页面/卡片 14–18sp，正文与按钮 13–14sp，辅助说明 11–12sp；
 * - 不再使用 16sp 以上的普通标签或按钮。
 */
private val XuntingTypography = Typography(
    headlineSmall = TextStyle(
        fontSize = 17.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleLarge = TextStyle(
        fontSize = 18.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold
    ),
    titleMedium = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.Medium
    ),
    titleSmall = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Medium
    ),
    bodyLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 21.sp
    ),
    bodyMedium = TextStyle(
        fontSize = 13.sp,
        lineHeight = 19.sp
    ),
    bodySmall = TextStyle(
        fontSize = 12.sp,
        lineHeight = 17.sp
    ),
    labelLarge = TextStyle(
        fontSize = 13.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Medium
    ),
    labelMedium = TextStyle(
        fontSize = 12.sp,
        lineHeight = 16.sp,
        fontWeight = FontWeight.Medium
    ),
    labelSmall = TextStyle(
        fontSize = 11.sp,
        lineHeight = 15.sp
    )
)

@Composable
fun XuntingTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = XuntingLightColorScheme,
        typography = XuntingTypography,
        content = content
    )
}
