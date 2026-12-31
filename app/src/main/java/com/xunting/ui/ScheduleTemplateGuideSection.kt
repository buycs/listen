package com.xunting.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.domain.schedule.ScheduleSlotTemplate
import com.xunting.ui.theme.LocalHearthColors

/**
 * 全空态（全部模式均无时段）排课样板引导区块（独立 Composable，控制 ScheduleScreen 寄存器压力）：
 * - 隐藏无意义的「从其他模式复制排课」按钮；
 * - 以 Hearth 轻浮卡片展示 3 条家庭熏听常用样板，点击「套用」仅预填新建时段弹层，绝不自动写库。
 */
@Composable
internal fun ScheduleEmptyTemplateGuide(
    templates: List<ScheduleSlotTemplate>,
    onApplyTemplate: (ScheduleSlotTemplate) -> Unit,
    importFromOtherLabel: String? = null,
    onImportFromOther: (() -> Unit)? = null,
    modifier: Modifier = Modifier
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    Column(
        modifier = modifier.fillMaxWidth(),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 14.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Box(
                modifier = Modifier
                    .size(48.dp)
                    .clip(CircleShape)
                    .background(colors.surfaceVariant),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = HearthIcons.Calendar,
                    contentDescription = null,
                    tint = colors.onSurfaceVariant,
                    modifier = Modifier.size(22.dp)
                )
            }
            Text(
                text = "当前课表暂无时段",
                fontSize = 15.5.sp,
                fontWeight = FontWeight.SemiBold,
                color = colors.onSurface
            )
            Text(
                text = "点「+ 加时段」新建，或一键套用常用排课样板",
                fontSize = 12.5.sp,
                lineHeight = 18.sp,
                color = extended.ink3,
                textAlign = TextAlign.Center
            )
            if (!importFromOtherLabel.isNullOrBlank() && onImportFromOther != null) {
                HearthPillButton(
                    text = importFromOtherLabel,
                    onClick = onImportFromOther,
                    variant = HearthButtonVariant.Tonal,
                    height = 34.dp,
                    fontSize = 12.5f,
                    horizontalPadding = 14.dp,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }
        }

        HearthSectionHeader(title = "常用排课样板")

        HearthSurfaceCard {
            templates.forEachIndexed { idx, template ->
                if (idx > 0) SettingsDivider(start = 15.dp)
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .heightIn(min = 62.dp)
                        .padding(horizontal = 15.dp, vertical = 11.dp),
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(10.dp)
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
                                text = template.name,
                                modifier = Modifier.weight(1f, fill = false),
                                fontSize = 15.sp,
                                lineHeight = 20.sp,
                                fontWeight = FontWeight.SemiBold,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = template.timeRangeText,
                                fontSize = 12.sp,
                                lineHeight = 16.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.primary,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                        Text(
                            text = "${template.daysBadgeText} · ${template.subtitle}",
                            fontSize = 12.5.sp,
                            lineHeight = 17.sp,
                            color = extended.ink3,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    HearthPillButton(
                        text = "套用",
                        onClick = { onApplyTemplate(template) },
                        variant = HearthButtonVariant.Tonal,
                        height = 34.dp,
                        fontSize = 12.5f,
                        horizontalPadding = 12.dp
                    )
                }
            }
        }
    }
}
