package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.domain.onboarding.HomeOnboardingBannerSpec
import com.xunting.domain.onboarding.HomeOnboardingStep
import com.xunting.ui.theme.LocalHearthColors
import com.xunting.ui.theme.XuntingDimens

/**
 * 首页顶部「单条接力」3 步上手引导横幅（独立文件，控制 HomeScreen 寄存器压力）。
 * 严格沿用 Hearth 暖黄提醒条视觉（amberSoft 底色 + tertiary 语义色 + 单行防折行胶囊）。
 */
@Composable
internal fun HomeOnboardingGuideBanner(
    banner: HomeOnboardingBannerSpec?,
    onAction: (HomeOnboardingStep) -> Unit,
    modifier: Modifier = Modifier
) {
    if (banner == null) return
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val bg = extended.amberSoft
    val fg = colors.tertiary

    Row(
        modifier = modifier
            .fillMaxWidth()
            .padding(horizontal = XuntingDimens.PageHorizontal)
            .padding(top = 6.dp)
            .clip(RoundedCornerShape(14.dp))
            .background(bg)
            .clickable { onAction(banner.step) }
            .padding(start = 12.dp, end = 10.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        Icon(
            imageVector = HearthIcons.Info,
            contentDescription = null,
            tint = fg,
            modifier = Modifier.size(16.dp)
        )
        Text(
            text = banner.text,
            modifier = Modifier.weight(1f),
            fontSize = 12.5.sp,
            lineHeight = 17.sp,
            fontWeight = FontWeight.Medium,
            color = fg,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis
        )
        Box(
            modifier = Modifier
                .clip(RoundedCornerShape(999.dp))
                .background(fg.copy(alpha = 0.12f))
                .clickable { onAction(banner.step) }
                .padding(horizontal = 10.dp, vertical = 5.dp)
        ) {
            Text(
                text = banner.actionLabel,
                fontSize = 11.5.sp,
                lineHeight = 14.sp,
                fontWeight = FontWeight.SemiBold,
                color = fg,
                maxLines = 1,
                softWrap = false
            )
        }
    }
}
