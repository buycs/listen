package com.xunting.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp

/**
 * 拾级伴听 · 炉边 Hearth Material 3 配色（与 tokens.md 及 Web v230 style.css 100% 数值对齐）
 */
val HearthLightColors = lightColorScheme(
    primary = Color(0xFF265E4D),              // 松烟绿
    onPrimary = Color(0xFFFFFDF9),
    primaryContainer = Color(0xFFDCEAE3),
    onPrimaryContainer = Color(0xFF153C30),
    secondary = Color(0xFF565149),
    onSecondary = Color(0xFFFFFDF9),
    secondaryContainer = Color(0xFFEAE4D9),
    onSecondaryContainer = Color(0xFF1D1B18),
    tertiary = Color(0xFF946010),             // 琥珀：暂停 / 留意
    onTertiary = Color(0xFFFFFDF9),
    tertiaryContainer = Color(0xFFF5E7CE),
    onTertiaryContainer = Color(0xFF4A3006),
    error = Color(0xFFAA3E2A),
    onError = Color(0xFFFFFDF9),
    errorContainer = Color(0xFFF7E1DA),
    onErrorContainer = Color(0xFF5A1D11),
    background = Color(0xFFF4F0E8),           // 暖米纸白
    onBackground = Color(0xFF1D1B18),
    surface = Color(0xFFFFFDF9),
    onSurface = Color(0xFF1D1B18),
    surfaceVariant = Color(0xFFEAE4D9),
    onSurfaceVariant = Color(0xFF565149),
    surfaceContainerLowest = Color(0xFFFFFDF9),
    surfaceContainerLow = Color(0xFFFAF6F0),
    surfaceContainer = Color(0xFFF4F0E8),
    surfaceContainerHigh = Color(0xFFEAE4D9),
    surfaceContainerHighest = Color(0xFFE1DACD),
    outline = Color(0xFF726B61),
    outlineVariant = Color(0x141E1C19),       // rgba(30,28,25,.08)
    scrim = Color(0x6B181511),                // rgba(24,21,17,.42)
    inverseSurface = Color(0xFF2A261F),
    inverseOnSurface = Color(0xFFF0E9DC),
    inversePrimary = Color(0xFF82C2A9)
)

val HearthDarkColors = darkColorScheme(
    primary = Color(0xFF82C2A9),
    onPrimary = Color(0xFF10251E),
    primaryContainer = Color(0xFF22362E),
    onPrimaryContainer = Color(0xFFC2E5D5),
    secondary = Color(0xFFBEB5A6),
    onSecondary = Color(0xFF14120E),
    secondaryContainer = Color(0xFF2A261F),
    onSecondaryContainer = Color(0xFFF0E9DC),
    tertiary = Color(0xFFE4AB52),
    onTertiary = Color(0xFF231704),
    tertiaryContainer = Color(0xFF392D19),
    onTertiaryContainer = Color(0xFFF5E7CE),
    error = Color(0xFFEE9178),
    onError = Color(0xFF2A120C),
    errorContainer = Color(0xFF3C241E),
    onErrorContainer = Color(0xFFF7D0C4),
    background = Color(0xFF14120E),
    onBackground = Color(0xFFF0E9DC),
    surface = Color(0xFF1E1B16),
    onSurface = Color(0xFFF0E9DC),
    surfaceVariant = Color(0xFF2A261F),
    onSurfaceVariant = Color(0xFFBEB5A6),
    surfaceContainerLowest = Color(0xFF0B0A08),
    surfaceContainerLow = Color(0xFF191612),
    surfaceContainer = Color(0xFF1E1B16),
    surfaceContainerHigh = Color(0xFF2A261F),
    surfaceContainerHighest = Color(0xFF353028),
    outline = Color(0xFF9A9183),
    outlineVariant = Color(0x14F0E9DC),       // rgba(240,233,220,.08)
    scrim = Color(0x99000000),
    inverseSurface = Color(0xFFF0E9DC),
    inverseOnSurface = Color(0xFF1E1B16),
    inversePrimary = Color(0xFF265E4D)
)

@Immutable
data class HearthExtendedColors(
    val isDark: Boolean,
    val bgGlowTop: Color,
    val surface3: Color,
    val accentDeep: Color,
    val ink3: Color,
    val line: Color,
    val lineStrong: Color,
    val offline: Color,
    val amberSoft: Color,
    val dangerSoft: Color,
    val glassNav: Color,
    val playEmblemStart: Color,
    val playEmblemEnd: Color,
    val playEmblemTint: Color,
    val children: List<Color>,
    val heatmap: List<Color>
)

val HearthExtendedLight = HearthExtendedColors(
    isDark = false,
    bgGlowTop = Color(0xEBFFFDF9),            // rgba(255,253,249,.92)
    surface3 = Color(0xFFE1DACD),
    accentDeep = Color(0xFF1C483A),
    ink3 = Color(0xFF726B61),
    line = Color(0x141E1C19),                 // rgba(30,28,25,.08)
    lineStrong = Color(0x211E1C19),           // rgba(30,28,25,.13)
    offline = Color(0xFF8D867C),
    amberSoft = Color(0xFFF5E7CE),
    dangerSoft = Color(0xFFF7E1DA),
    glassNav = Color(0xE0FFFDF9),             // rgba(255,253,249,.88)
    playEmblemStart = Color(0xFF265E4D),
    playEmblemEnd = Color(0xFF1C483A),
    playEmblemTint = Color(0xFFFFFDF9),
    children = listOf(
        Color(0xFFB45F3E),
        Color(0xFF3C779F),
        Color(0xFF9A7A18),
        Color(0xFF86619A),
        Color(0xFF5D7F3B),
        Color(0xFFC1544E)
    ),
    heatmap = listOf(
        Color(0xFFEAE4D9),
        Color(0xFFCFE2D8),
        Color(0xFF95C0AE),
        Color(0xFF56927B),
        Color(0xFF265E4D)
    )
)

val HearthExtendedDark = HearthExtendedColors(
    isDark = true,
    bgGlowTop = Color(0xA62C271F),            // rgba(44,39,31,.65)
    surface3 = Color(0xFF353028),
    accentDeep = Color(0xFF6AAF95),
    ink3 = Color(0xFF9A9183),
    line = Color(0x14F0E9DC),                 // rgba(240,233,220,.08)
    lineStrong = Color(0x24F0E9DC),           // rgba(240,233,220,.14)
    offline = Color(0xFF7C756A),
    amberSoft = Color(0xFF392D19),
    dangerSoft = Color(0xFF3C241E),
    glassNav = Color(0xE61E1B16),             // rgba(30,27,22,.90)
    playEmblemStart = Color(0xFF2C4A3F),
    playEmblemEnd = Color(0xFF1E332B),
    playEmblemTint = Color(0xFF82C2A9),
    children = listOf(
        Color(0xFFDA8B69),
        Color(0xFF7EB0D5),
        Color(0xFFD8B753),
        Color(0xFFBD9BD1),
        Color(0xFF9FC37A),
        Color(0xFFE9908A)
    ),
    heatmap = listOf(
        Color(0xFF2A261F),
        Color(0xFF1F382F),
        Color(0xFF2F5848),
        Color(0xFF518A74),
        Color(0xFF82C2A9)
    )
)

val LocalHearthColors = staticCompositionLocalOf { HearthExtendedLight }

/**
 * 全站字号阶梯（对齐 tokens.md 5 级体系 + 全站等宽数字 tnum）
 */
private val HearthTypography = Typography(
    displaySmall = TextStyle(
        fontSize = 40.sp,
        lineHeight = 44.sp,
        fontWeight = FontWeight.Light,
        fontFeatureSettings = "tnum"
    ),
    headlineSmall = TextStyle(
        fontSize = 23.sp,
        lineHeight = 30.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    ),
    titleLarge = TextStyle(
        fontSize = 20.sp,
        lineHeight = 27.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    ),
    titleMedium = TextStyle(
        fontSize = 17.sp,
        lineHeight = 24.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    ),
    titleSmall = TextStyle(
        fontSize = 15.sp,
        lineHeight = 21.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    ),
    bodyLarge = TextStyle(
        fontSize = 15.5.sp,
        lineHeight = 23.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum"
    ),
    bodyMedium = TextStyle(
        fontSize = 14.sp,
        lineHeight = 20.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum"
    ),
    bodySmall = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 18.sp,
        fontWeight = FontWeight.Normal,
        fontFeatureSettings = "tnum"
    ),
    labelLarge = TextStyle(
        fontSize = 14.sp,
        lineHeight = 19.sp,
        fontWeight = FontWeight.SemiBold,
        fontFeatureSettings = "tnum"
    ),
    labelMedium = TextStyle(
        fontSize = 12.5.sp,
        lineHeight = 17.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum"
    ),
    labelSmall = TextStyle(
        fontSize = 11.5.sp,
        lineHeight = 15.sp,
        fontWeight = FontWeight.Medium,
        fontFeatureSettings = "tnum"
    )
)

@Composable
fun XuntingTheme(
    darkTheme: Boolean = false,
    content: @Composable () -> Unit
) {
    val colorScheme = if (darkTheme) HearthDarkColors else HearthLightColors
    val extended = if (darkTheme) HearthExtendedDark else HearthExtendedLight
    CompositionLocalProvider(LocalHearthColors provides extended) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = HearthTypography,
            content = content
        )
    }
}
