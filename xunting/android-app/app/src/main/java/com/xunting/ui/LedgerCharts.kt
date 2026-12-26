package com.xunting.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xunting.remote.AlbumStatDto
import com.xunting.remote.DailyStatDto
import com.xunting.remote.MonthlyStatDto
import com.xunting.remote.ScheduleHealthDto
import com.xunting.remote.SubjectStatDto
import com.xunting.remote.TimeOfDayStatDto
import com.xunting.remote.TopTrackDto
import com.xunting.ui.theme.LocalHearthColors
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit
import java.util.Locale
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * 熏听账本纯计算模型与原生 Compose 图表 / 5 级热力图组件（对齐 Web v230 口径与日夜双主题）。
 */

internal data class LedgerStreakInfo(val current: Int, val longest: Int)

internal data class LedgerWeekDay(
    val date: String,
    val label: String,
    val minutes: Int,
    val isToday: Boolean
)

internal data class LedgerMonthCell(
    val key: String,
    val blank: Boolean,
    val date: String = "",
    val day: Int = 0,
    val minutes: Int = 0,
    val level: Int = 0,
    val isToday: Boolean = false,
    val isFuture: Boolean = false
)

internal data class LedgerTrendPoint(val label: String, val minutes: Int)

internal data class LedgerMilestoneInfo(
    val achieved: Boolean,
    val progressPercent: Int,
    val label: String,
    val caption: String,
    val scaleMarks: List<String>,
    val badges: List<Triple<Int, String, String>> // target, label, state: done / cur / todo
)

internal data class LedgerSubjectSlice(
    val name: String,
    val minutes: Int,
    val percent: Int,
    val color: Color
)

internal data class LedgerTodRow(
    val key: String,
    val label: String,
    val minutes: Int,
    val percent: Int
)

private val ledgerDateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("yyyy-MM-dd")

/** 计算当前连续达标天数（今日未达标从昨日起倒推）与历史最长连续天数 */
internal fun computeLedgerStreak(
    daily: List<DailyStatDto>,
    todayMinutes: Int,
    goalMinutes: Int
): LedgerStreakInfo {
    val goal = goalMinutes.coerceAtLeast(1)
    if (daily.isEmpty()) {
        val hit = if (todayMinutes >= goal) 1 else 0
        return LedgerStreakInfo(hit, hit)
    }
    val today = LocalDate.now()
    val todayKey = today.format(ledgerDateFormatter)
    val byDate = linkedMapOf<String, Int>()
    daily.forEach { d -> byDate[d.date] = d.minutes.coerceAtLeast(0) }
    byDate[todayKey] = max(byDate[todayKey] ?: 0, todayMinutes.coerceAtLeast(0))

    val sortedKeys = byDate.keys.sorted()
    var longest = 0
    var run = 0
    var prevDate: LocalDate? = null
    for (dk in sortedKeys) {
        val dt = runCatching { LocalDate.parse(dk, ledgerDateFormatter) }.getOrNull() ?: continue
        val mins = byDate[dk] ?: 0
        val consecutive = prevDate != null && ChronoUnit.DAYS.between(prevDate, dt) == 1L
        if (mins >= goal) {
            run = if (consecutive) run + 1 else 1
            if (run > longest) longest = run
        } else {
            run = 0
        }
        prevDate = dt
    }

    var cursor = today
    if ((byDate[todayKey] ?: 0) < goal) {
        cursor = cursor.minusDays(1)
    }
    var current = 0
    while (true) {
        val key = cursor.format(ledgerDateFormatter)
        val mins = byDate[key] ?: break
        if (mins < goal) break
        current++
        cursor = cursor.minusDays(1)
    }
    return LedgerStreakInfo(current = current, longest = max(longest, current))
}

/** 构建近 7 天列表（含星期标签与 isToday） */
internal fun buildLedgerWeekDays(daily: List<DailyStatDto>): List<LedgerWeekDay> {
    val byDate = daily.associateBy { it.date }
    val today = LocalDate.now()
    val weekLabels = arrayOf("一", "二", "三", "四", "五", "六", "日")
    return (0..6).map { idx ->
        val dt = today.minusDays((6 - idx).toLong())
        val key = dt.format(ledgerDateFormatter)
        LedgerWeekDay(
            date = key,
            label = weekLabels[(dt.dayOfWeek.value - 1).coerceIn(0, 6)],
            minutes = byDate[key]?.minutes?.coerceAtLeast(0) ?: 0,
            isToday = idx == 6
        )
    }
}

/** 计算前 7 天总分钟，用于「较前 7 天 ±X%」 */
internal fun computePreviousWeekMinutes(daily: List<DailyStatDto>): Int? {
    if (daily.isEmpty()) return null
    val byDate = daily.associateBy { it.date }
    val today = LocalDate.now()
    var total = 0
    for (i in 13 downTo 7) {
        val key = today.minusDays(i.toLong()).format(ledgerDateFormatter)
        total += byDate[key]?.minutes?.coerceAtLeast(0) ?: 0
    }
    return total
}

/** 构建当月 7 列日历网格，按目标比例分 0~4 级热力等级 */
internal fun buildLedgerMonthCells(
    daily: List<DailyStatDto>,
    goalMinutes: Int
): List<LedgerMonthCell> {
    val today = LocalDate.now()
    val todayKey = today.format(ledgerDateFormatter)
    val firstDay = today.withDayOfMonth(1)
    val daysInMonth = today.lengthOfMonth()
    val offset = (firstDay.dayOfWeek.value - 1).coerceIn(0, 6) // 周一=0 .. 周日=6
    val byDate = daily.associateBy { it.date }
    val goal = goalMinutes.coerceAtLeast(1)

    val cells = mutableListOf<LedgerMonthCell>()
    for (i in 0 until offset) {
        cells.add(LedgerMonthCell(key = "blank_$i", blank = true))
    }
    for (day in 1..daysInMonth) {
        val dt = firstDay.withDayOfMonth(day)
        val key = dt.format(ledgerDateFormatter)
        val mins = byDate[key]?.minutes?.coerceAtLeast(0) ?: 0
        val level = when {
            mins <= 0 -> 0
            mins < goal * 0.5 -> 1
            mins < goal -> 2
            mins < goal * 1.5 -> 3
            else -> 4
        }
        cells.add(
            LedgerMonthCell(
                key = key,
                blank = false,
                date = key,
                day = day,
                minutes = mins,
                level = level,
                isToday = key == todayKey,
                isFuture = dt.isAfter(today)
            )
        )
    }
    while (cells.size % 7 != 0) {
        cells.add(LedgerMonthCell(key = "tail_${cells.size}", blank = true))
    }
    return cells
}

/** 近 5 周按周汇总趋势点 */
internal fun buildLedgerWeeklyTrend(daily: List<DailyStatDto>): List<LedgerTrendPoint> {
    if (daily.isEmpty()) return emptyList()
    val byDate = daily.associateBy { it.date }
    val today = LocalDate.now()
    return (4 downTo 0).map { i ->
        val end = today.minusDays((i * 7).toLong())
        val start = end.minusDays(6)
        var minutes = 0
        var cur = start
        while (!cur.isAfter(end)) {
            minutes += byDate[cur.format(ledgerDateFormatter)]?.minutes?.coerceAtLeast(0) ?: 0
            cur = cur.plusDays(1)
        }
        LedgerTrendPoint(label = "${start.monthValue}/${start.dayOfMonth}", minutes = minutes)
    }
}

/** 千小时里程碑进度与徽章状态（50h / 100h / 300h / 500h / 1000h） */
internal fun computeLedgerMilestone(totalMinutes: Int): LedgerMilestoneInfo {
    val totalH = totalMinutes.coerceAtLeast(0) / 60.0
    val tiers = listOf(50, 100, 300, 500, 1000)
    val next = tiers.firstOrNull { totalH < it }
    return if (next == null) {
        LedgerMilestoneInfo(
            achieved = true,
            progressPercent = 100,
            label = "已达成 1000 小时",
            caption = String.format(Locale.US, "累计 %.1f 小时", totalH),
            scaleMarks = listOf("0h", "500h", "1000h"),
            badges = tiers.map { Triple(it, "${it}h", "done") }
        )
    } else {
        val progress = ((totalH / next) * 100.0).roundToInt().coerceIn(0, 100)
        LedgerMilestoneInfo(
            achieved = false,
            progressPercent = progress,
            label = "下一目标 $next 小时",
            caption = String.format(
                Locale.US,
                "累计 %.1f 小时 · 还差 %.1f 小时",
                totalH,
                (next - totalH).coerceAtLeast(0.0)
            ),
            scaleMarks = listOf("0h", "${next / 2}h", "${next}h"),
            badges = tiers.map { t ->
                val state = when {
                    totalH >= t -> "done"
                    t == next -> "cur"
                    else -> "todo"
                }
                Triple(t, "${t}h", state)
            }
        )
    }
}

internal fun formatLedgerCompactDuration(minutes: Int): String {
    val m = minutes.coerceAtLeast(0)
    if (m < 60) return "${m}分"
    val h = m / 60.0
    val text = String.format(Locale.US, "%.1f", h).removeSuffix(".0")
    return "${text}h"
}

internal fun formatLedgerFullDuration(minutes: Int): String {
    val m = minutes.coerceAtLeast(0)
    if (m < 60) return "$m 分钟"
    val h = m / 60
    val r = m % 60
    return if (r > 0) "$h 小时 $r 分钟" else "$h 小时"
}

/** 近 7 天每日熏听柱状图（Canvas 绘制 + 琥珀虚线目标线 + 点击柱子高亮下钻） */
@Composable
internal fun LedgerWeeklyBarChart(
    days: List<LedgerWeekDay>,
    goalMinutes: Int,
    selectedDate: String?,
    onSelectDate: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val hasData = days.any { it.minutes > 0 }

    HearthSurfaceCard(cornerRadius = 18.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (!hasData) {
                Text(
                    text = "近 7 天还没有有效熏听记录，播放满 30 秒自动计入。",
                    fontSize = 12.5.sp,
                    color = extended.ink3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 22.dp)
                )
            } else {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.End,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Canvas(modifier = Modifier.size(width = 16.dp, height = 4.dp)) {
                        drawLine(
                            color = colors.tertiary,
                            start = Offset(0f, size.height / 2f),
                            end = Offset(size.width, size.height / 2f),
                            strokeWidth = 1.5.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(6f, 5f), 0f)
                        )
                    }
                    Spacer(modifier = Modifier.width(6.dp))
                    Text(
                        text = "目标 $goalMinutes 分",
                        fontSize = 11.5.sp,
                        color = colors.tertiary,
                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                    )
                }

                val maxVal = max(goalMinutes * 1.25f, max(days.maxOf { it.minutes }.toFloat(), 30f))
                val accent = colors.primary
                val accentSoft = colors.primaryContainer
                val amber = colors.tertiary
                val axisColor = extended.lineStrong
                val selectedRing = colors.onSurface

                Column(modifier = Modifier.fillMaxWidth()) {
                    Row(modifier = Modifier.fillMaxWidth()) {
                        days.forEach { d ->
                            val isSelected = selectedDate == d.date
                            Text(
                                text = if (d.minutes > 0) "${d.minutes}" else "",
                                modifier = Modifier.weight(1f),
                                textAlign = TextAlign.Center,
                                fontSize = 10.5.sp,
                                fontWeight = if (isSelected || d.minutes >= goalMinutes) FontWeight.SemiBold else FontWeight.Medium,
                                color = if (isSelected) colors.onSurface else colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }

                    Spacer(modifier = Modifier.height(4.dp))

                    Canvas(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(112.dp)
                            .pointerInput(days) {
                                detectTapGestures { offset ->
                                    if (days.isNotEmpty() && size.width > 0) {
                                        val idx = ((offset.x / size.width) * days.size).toInt().coerceIn(0, days.lastIndex)
                                        onSelectDate(days[idx].date)
                                    }
                                }
                            }
                    ) {
                        val baseline = size.height - 2.dp.toPx()
                        val chartH = (baseline - 4.dp.toPx()).coerceAtLeast(10f)
                        val slotW = size.width / days.size.coerceAtLeast(1)
                        val barW = (slotW * 0.56f).coerceAtMost(32.dp.toPx())
                        val cornerPx = 7.dp.toPx()

                        drawLine(
                            color = axisColor,
                            start = Offset(0f, baseline),
                            end = Offset(size.width, baseline),
                            strokeWidth = 1.dp.toPx()
                        )

                        val targetY = baseline - (min(goalMinutes.toFloat(), maxVal) / maxVal) * chartH
                        drawLine(
                            color = amber,
                            start = Offset(0f, targetY),
                            end = Offset(size.width, targetY),
                            strokeWidth = 1.2.dp.toPx(),
                            pathEffect = PathEffect.dashPathEffect(floatArrayOf(10f, 8f), 0f)
                        )

                        days.forEachIndexed { idx, d ->
                            val ratio = (min(d.minutes.toFloat(), maxVal) / maxVal).coerceIn(0f, 1f)
                            val barH = max(4.dp.toPx(), ratio * chartH)
                            val x = idx * slotW + (slotW - barW) / 2f
                            val y = baseline - barH
                            val reached = d.minutes >= goalMinutes
                            val isSelected = selectedDate == d.date

                            if (reached) {
                                drawRoundRect(
                                    brush = Brush.verticalGradient(
                                        colors = listOf(accent, accent.copy(alpha = 0.72f)),
                                        startY = y,
                                        endY = baseline
                                    ),
                                    topLeft = Offset(x, y),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(cornerPx, cornerPx)
                                )
                            } else {
                                drawRoundRect(
                                    color = accentSoft,
                                    topLeft = Offset(x, y),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(cornerPx, cornerPx)
                                )
                            }

                            if (isSelected) {
                                drawRoundRect(
                                    color = selectedRing,
                                    topLeft = Offset(x, y),
                                    size = Size(barW, barH),
                                    cornerRadius = CornerRadius(cornerPx, cornerPx),
                                    style = Stroke(width = 1.8.dp.toPx())
                                )
                            }
                        }
                    }

                    Spacer(modifier = Modifier.height(6.dp))

                    Row(modifier = Modifier.fillMaxWidth()) {
                        days.forEach { d ->
                            val isSelected = selectedDate == d.date
                            Text(
                                text = if (d.isToday) "今" else d.label,
                                modifier = Modifier
                                    .weight(1f)
                                    .clickable { onSelectDate(d.date) },
                                textAlign = TextAlign.Center,
                                fontSize = 11.5.sp,
                                fontWeight = if (isSelected || d.isToday) FontWeight.SemiBold else FontWeight.Normal,
                                color = when {
                                    isSelected -> colors.primary
                                    d.isToday -> colors.onSurface
                                    else -> extended.ink3
                                },
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 5 级打卡热力图（对齐 Hearth 森林绿日夜 5 级色阶，支持点击日期下钻） */
@Composable
internal fun LedgerMonthlyHeatmap(
    cells: List<LedgerMonthCell>,
    selectedDate: String?,
    onSelectDate: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val palette = extended.heatmap
    val weekHeaders = listOf("一", "二", "三", "四", "五", "六", "日")
    val rows = remember(cells) { cells.chunked(7) }

    HearthSurfaceCard(cornerRadius = 18.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                weekHeaders.forEach { h ->
                    Text(
                        text = h,
                        modifier = Modifier.weight(1f),
                        textAlign = TextAlign.Center,
                        fontSize = 11.5.sp,
                        color = extended.ink3
                    )
                }
            }

            rows.forEach { rowCells ->
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    rowCells.forEach { cell ->
                        if (cell.blank) {
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                            )
                        } else {
                            val lvl = cell.level.coerceIn(0, palette.lastIndex)
                            val bg = palette[lvl]
                            val fg = when (lvl) {
                                0 -> colors.onSurfaceVariant
                                1, 2 -> colors.onPrimaryContainer
                                else -> colors.onPrimary
                            }
                            val isSelected = selectedDate == cell.date
                            val borderMod = when {
                                isSelected -> Modifier.border(2.dp, colors.onSurface, RoundedCornerShape(9.dp))
                                cell.isToday -> Modifier.border(2.dp, colors.tertiary, RoundedCornerShape(9.dp))
                                else -> Modifier
                            }
                            Box(
                                modifier = Modifier
                                    .weight(1f)
                                    .aspectRatio(1f)
                                    .clip(RoundedCornerShape(9.dp))
                                    .background(if (cell.isFuture) bg.copy(alpha = 0.35f) else bg)
                                    .then(borderMod)
                                    .clickable(enabled = !cell.isFuture) { onSelectDate(cell.date) },
                                contentAlignment = Alignment.Center
                            ) {
                                Text(
                                    text = "${cell.day}",
                                    fontSize = 12.sp,
                                    fontWeight = if (lvl >= 4 || isSelected) FontWeight.SemiBold else FontWeight.Medium,
                                    color = if (cell.isFuture) fg.copy(alpha = 0.38f) else fg,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    softWrap = false
                                )
                            }
                        }
                    }
                }
            }

            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                horizontalArrangement = Arrangement.spacedBy(5.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(text = "少", fontSize = 11.sp, color = extended.ink3)
                palette.forEach { c ->
                    Box(
                        modifier = Modifier
                            .size(11.dp)
                            .clip(RoundedCornerShape(3.dp))
                            .background(c)
                    )
                }
                Text(text = "多", fontSize = 11.sp, color = extended.ink3)
            }
        }
    }
}

/** 近 5 周熏听趋势折线面积图 */
@Composable
internal fun LedgerWeeklyTrendChart(points: List<LedgerTrendPoint>) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val hasData = points.any { it.minutes > 0 }

    HearthSurfaceCard(cornerRadius = 18.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            if (!hasData) {
                Text(
                    text = "近 5 周还没有足够的数据。",
                    fontSize = 12.5.sp,
                    color = extended.ink3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp)
                )
            } else {
                val accent = colors.primary
                val surface = colors.surface
                val maxVal = max(1f, points.maxOf { it.minutes }.toFloat())

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(84.dp)
                ) {
                    val leftPad = 14.dp.toPx()
                    val rightPad = 14.dp.toPx()
                    val topPad = 8.dp.toPx()
                    val bottomPad = 6.dp.toPx()
                    val chartW = (size.width - leftPad - rightPad).coerceAtLeast(1f)
                    val chartH = (size.height - topPad - bottomPad).coerceAtLeast(1f)
                    val baseline = topPad + chartH

                    val coords = points.mapIndexed { idx, p ->
                        val x = leftPad + chartW * idx / max(1, points.lastIndex)
                        val y = topPad + chartH - (p.minutes / maxVal) * chartH
                        Offset(x, y)
                    }

                    val areaPath = Path().apply {
                        moveTo(coords.first().x, baseline)
                        coords.forEach { lineTo(it.x, it.y) }
                        lineTo(coords.last().x, baseline)
                        close()
                    }
                    drawPath(
                        path = areaPath,
                        brush = Brush.verticalGradient(
                            colors = listOf(accent.copy(alpha = 0.28f), accent.copy(alpha = 0f)),
                            startY = topPad,
                            endY = baseline
                        )
                    )

                    val linePath = Path().apply {
                        coords.forEachIndexed { idx, pt ->
                            if (idx == 0) moveTo(pt.x, pt.y) else lineTo(pt.x, pt.y)
                        }
                    }
                    drawPath(
                        path = linePath,
                        color = accent,
                        style = Stroke(width = 2.2.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
                    )

                    coords.forEach { pt ->
                        drawCircle(color = surface, radius = 4.dp.toPx(), center = pt)
                        drawCircle(
                            color = accent,
                            radius = 4.dp.toPx(),
                            center = pt,
                            style = Stroke(width = 2.dp.toPx())
                        )
                    }
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    points.forEach { p ->
                        Column(
                            modifier = Modifier.weight(1f),
                            horizontalAlignment = Alignment.CenterHorizontally
                        ) {
                            Text(
                                text = p.label,
                                fontSize = 11.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                softWrap = false
                            )
                            Text(
                                text = formatLedgerCompactDuration(p.minutes),
                                fontSize = 10.5.sp,
                                color = colors.onSurfaceVariant,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                maxLines = 1,
                                softWrap = false
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 近 6 个月累计柱状图（点击月份高亮查看） */
@Composable
internal fun LedgerMonthlyBarChart(
    monthly: List<MonthlyStatDto>,
    selectedMonth: String?,
    onSelectMonth: (String) -> Unit
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current

    HearthSurfaceCard(cornerRadius = 18.dp) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 14.dp, vertical = 14.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            if (monthly.isEmpty()) {
                Text(
                    text = "还没有足够的月度熏听数据。",
                    fontSize = 12.5.sp,
                    color = extended.ink3,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(vertical = 18.dp)
                )
            } else {
                val accent = colors.primary
                val axisColor = extended.lineStrong
                val selectedRing = colors.onSurface
                val maxVal = max(1f, monthly.maxOf { it.minutes }.toFloat())

                Row(modifier = Modifier.fillMaxWidth()) {
                    monthly.forEach { item ->
                        val hText = if (item.minutes > 0) {
                            val h = item.minutes / 60.0
                            if (item.minutes >= 60) "${h.roundToInt()}h" else String.format(Locale.US, "%.1fh", h)
                        } else ""
                        Text(
                            text = hText,
                            modifier = Modifier.weight(1f),
                            textAlign = TextAlign.Center,
                            fontSize = 10.5.sp,
                            color = colors.onSurfaceVariant,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }

                Canvas(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp)
                        .pointerInput(monthly) {
                            detectTapGestures { offset ->
                                if (monthly.isNotEmpty() && size.width > 0) {
                                    val idx = ((offset.x / size.width) * monthly.size).toInt().coerceIn(0, monthly.lastIndex)
                                    onSelectMonth(monthly[idx].month)
                                }
                            }
                        }
                ) {
                    val baseline = size.height - 2.dp.toPx()
                    val chartH = (baseline - 4.dp.toPx()).coerceAtLeast(10f)
                    val slotW = size.width / monthly.size.coerceAtLeast(1)
                    val barW = (slotW * 0.58f).coerceAtMost(42.dp.toPx())
                    val cornerPx = 7.dp.toPx()

                    drawLine(
                        color = axisColor,
                        start = Offset(0f, baseline),
                        end = Offset(size.width, baseline),
                        strokeWidth = 1.dp.toPx()
                    )

                    monthly.forEachIndexed { idx, item ->
                        val h = max(4.dp.toPx(), (item.minutes / maxVal) * chartH)
                        val x = idx * slotW + (slotW - barW) / 2f
                        val y = baseline - h
                        val alpha = 0.62f + (idx.toFloat() / max(1, monthly.lastIndex)) * 0.38f
                        drawRoundRect(
                            brush = Brush.verticalGradient(
                                colors = listOf(accent.copy(alpha = alpha), accent.copy(alpha = alpha * 0.62f)),
                                startY = y,
                                endY = baseline
                            ),
                            topLeft = Offset(x, y),
                            size = Size(barW, h),
                            cornerRadius = CornerRadius(cornerPx, cornerPx)
                        )
                        if (selectedMonth == item.month) {
                            drawRoundRect(
                                color = selectedRing,
                                topLeft = Offset(x, y),
                                size = Size(barW, h),
                                cornerRadius = CornerRadius(cornerPx, cornerPx),
                                style = Stroke(width = 1.8.dp.toPx())
                            )
                        }
                    }
                }

                Row(modifier = Modifier.fillMaxWidth()) {
                    monthly.forEach { item ->
                        val monthLabel = item.month.takeLast(2).trimStart('0').ifEmpty { item.month } + "月"
                        val isSelected = selectedMonth == item.month
                        Text(
                            text = monthLabel,
                            modifier = Modifier
                                .weight(1f)
                                .clickable { onSelectMonth(item.month) },
                            textAlign = TextAlign.Center,
                            fontSize = 11.5.sp,
                            fontWeight = if (isSelected) FontWeight.SemiBold else FontWeight.Normal,
                            color = if (isSelected) colors.primary else extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                            maxLines = 1,
                            softWrap = false
                        )
                    }
                }
            }
        }
    }
}

/** 课表执行体检卡（近 7 天自动课表 vs 手动点播 + 各时段命中胶囊） */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LedgerScheduleHealthCard(health: ScheduleHealthDto) {
    val autoMin = health.autoMinutes.coerceAtLeast(0)
    val manualMin = health.manualMinutes.coerceAtLeast(0)
    val total = autoMin + manualMin
    if (total == 0 && health.slotHits.isEmpty()) return

    val colors = MaterialTheme.colorScheme
    val autoPct = if (total > 0) ((autoMin.toFloat() / total) * 100f).roundToInt().coerceIn(0, 100) else 0
    val manualPct = if (total > 0) (100 - autoPct).coerceAtLeast(0) else 0
    val modeShort = mapOf("SCHOOL_DAY" to "学", "REST_DAY" to "休", "CUSTOM" to "自", "LONG_HOLIDAY" to "假")
    val baseLabels = health.slotHits.map { hit ->
        val name = hit.slotName.trim()
        val time = hit.startTime.trim()
        if (time.isNotEmpty() && name.isNotEmpty() && name != time) "$time $name" else name.ifEmpty { time.ifEmpty { "时段" } }
    }
    val counts = baseLabels.groupingBy { it }.eachCount()

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "课表执行体检",
            trailing = {
                Text(text = "近 7 天", fontSize = 12.sp, color = LocalHearthColors.current.ink3)
            }
        )
        HearthSurfaceCard(cornerRadius = 18.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 13.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    Text(
                        text = "自动课表 $autoPct%",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.primary,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                    )
                    Text(
                        text = "手动点播 $manualPct%",
                        fontSize = 12.5.sp,
                        fontWeight = FontWeight.Medium,
                        color = colors.tertiary,
                        style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum")
                    )
                }
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(9.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceVariant),
                    horizontalArrangement = Arrangement.spacedBy(2.dp)
                ) {
                    if (autoPct > 0) {
                        Box(
                            modifier = Modifier
                                .weight(autoPct.toFloat())
                                .fillMaxHeight()
                                .background(colors.primary)
                        )
                    }
                    if (manualPct > 0) {
                        Box(
                            modifier = Modifier
                                .weight(manualPct.toFloat())
                                .fillMaxHeight()
                                .background(colors.tertiary)
                        )
                    }
                }
                if (health.slotHits.isNotEmpty()) {
                    FlowRow(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        health.slotHits.forEachIndexed { idx, hit ->
                            val base = baseLabels[idx]
                            val tag = modeShort[hit.mode.uppercase()]
                            val label = if ((counts[base] ?: 0) > 1 && tag != null) "$base($tag)" else base
                            val expected = if (hit.expectedDays > 0) hit.expectedDays else 7
                            HearthChip(
                                text = "$label ${hit.hitDays}/$expected",
                                tone = if (hit.hitDays == 0) HearthChipTone.AmberSoft else HearthChipTone.AccentSoft,
                                height = 26.dp,
                                horizontalPadding = 9.dp,
                                fontSize = 11.5f
                            )
                        }
                    }
                }
            }
        }
    }
}

/** 千小时里程碑卡 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun LedgerMilestoneCard(totalMinutes: Int) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val info = remember(totalMinutes) { computeLedgerMilestone(totalMinutes) }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "千小时里程碑",
            trailing = {
                Text(
                    text = info.label,
                    fontSize = 12.sp,
                    color = extended.ink3,
                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                )
            }
        )
        HearthSurfaceCard(cornerRadius = 18.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(
                    text = info.caption,
                    fontSize = 13.sp,
                    color = colors.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall.copy(fontFeatureSettings = "tnum")
                )
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(8.dp)
                        .clip(CircleShape)
                        .background(colors.surfaceVariant)
                ) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth((info.progressPercent / 100f).coerceIn(0f, 1f))
                            .fillMaxHeight()
                            .clip(CircleShape)
                            .background(Brush.horizontalGradient(listOf(colors.primaryContainer, colors.primary)))
                    )
                }
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween
                ) {
                    info.scaleMarks.forEach { mk ->
                        Text(
                            text = mk,
                            fontSize = 11.sp,
                            color = extended.ink3,
                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                        )
                    }
                }
                FlowRow(
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    info.badges.forEach { (_, label, state) ->
                        val tone = when (state) {
                            "done" -> HearthChipTone.AccentSoft
                            "cur" -> HearthChipTone.AmberSoft
                            else -> HearthChipTone.SurfaceVariant
                        }
                        HearthChip(
                            text = label,
                            tone = tone,
                            height = 26.dp,
                            horizontalPadding = 10.dp,
                            fontSize = 11.5f
                        )
                    }
                }
            }
        }
    }
}

/** 目录分类分布卡 */
@Composable
internal fun LedgerSubjectBreakdownCard(
    periodLabel: String,
    subjects: List<SubjectStatDto>
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val palette = listOf(colors.primary) + extended.children
    val slices = remember(subjects, palette) {
        val positive = subjects.filter { it.minutes > 0 }
        val total = positive.sumOf { it.minutes }
        if (total <= 0) {
            emptyList()
        } else {
            val trimmed = positive.take(5).toMutableList()
            if (positive.size > 5) {
                val rest = positive.drop(5).sumOf { it.minutes }
                if (rest > 0) trimmed.add(SubjectStatDto("其他", rest))
            }
            var used = 0
            trimmed.mapIndexed { idx, s ->
                val pct = if (idx == trimmed.lastIndex) (100 - used).coerceAtLeast(0)
                else ((s.minutes.toFloat() / total) * 100f).roundToInt().coerceIn(0, 100 - used)
                used += pct
                LedgerSubjectSlice(
                    name = s.subject,
                    minutes = s.minutes,
                    percent = pct,
                    color = palette[idx % palette.size]
                )
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "目录分类分布",
            trailing = {
                Text(text = periodLabel, fontSize = 12.sp, color = extended.ink3)
            }
        )
        HearthSurfaceCard(cornerRadius = 18.dp) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 15.dp, vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                if (slices.isEmpty()) {
                    Text(text = "暂无目录分类数据", fontSize = 12.5.sp, color = extended.ink3)
                } else {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(9.dp)
                            .clip(CircleShape)
                            .background(colors.surfaceVariant),
                        horizontalArrangement = Arrangement.spacedBy(2.dp)
                    ) {
                        slices.filter { it.percent > 0 }.forEach { item ->
                            Box(
                                modifier = Modifier
                                    .weight(item.percent.toFloat())
                                    .fillMaxHeight()
                                    .background(item.color)
                            )
                        }
                    }
                    slices.chunked(2).forEach { pair ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            pair.forEach { item ->
                                Row(
                                    modifier = Modifier.weight(1f),
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    SettingsStatusDot(color = item.color, size = 8.dp)
                                    Text(
                                        text = item.name,
                                        modifier = Modifier.weight(1f),
                                        fontSize = 13.sp,
                                        color = colors.onSurface,
                                        maxLines = 1,
                                        overflow = TextOverflow.Ellipsis
                                    )
                                    Text(
                                        text = "${item.percent}%",
                                        fontSize = 12.sp,
                                        color = extended.ink3,
                                        style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                }
                            }
                            if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                        }
                    }
                }
            }
        }
    }
}

/** 2×2 时段分布网格 */
@Composable
internal fun LedgerTimeOfDayGrid(
    periodLabel: String,
    timeOfDay: List<TimeOfDayStatDto>
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val labels = mapOf(
        "morning" to "清晨 05–09",
        "noon" to "午间 10–14",
        "evening" to "晚间 15–19",
        "bedtime" to "睡前 20–04"
    )
    val rows = remember(timeOfDay) {
        val total = timeOfDay.sumOf { it.minutes.coerceAtLeast(0) }
        if (total <= 0) emptyList()
        else {
            var used = 0
            timeOfDay.mapIndexed { idx, r ->
                val mins = r.minutes.coerceAtLeast(0)
                val pct = if (idx == timeOfDay.lastIndex) (100 - used).coerceAtLeast(0)
                else ((mins.toFloat() / total) * 100f).roundToInt().coerceIn(0, 100 - used)
                used += pct
                LedgerTodRow(r.bucket, labels[r.bucket] ?: r.bucket, mins, pct)
            }
        }
    }

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "时段分布",
            trailing = { Text(text = periodLabel, fontSize = 12.sp, color = extended.ink3) }
        )
        if (rows.isEmpty()) {
            HearthSurfaceCard(cornerRadius = 18.dp) {
                Text(
                    text = "暂无时段分布数据",
                    fontSize = 12.5.sp,
                    color = extended.ink3,
                    modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)
                )
            }
        } else {
            Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                rows.chunked(2).forEach { pair ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(10.dp)
                    ) {
                        pair.forEach { row ->
                            HearthSurfaceCard(
                                cornerRadius = 15.dp,
                                modifier = Modifier.weight(1f)
                            ) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .padding(horizontal = 14.dp, vertical = 12.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    Text(
                                        text = row.label,
                                        fontSize = 12.sp,
                                        color = extended.ink3,
                                        maxLines = 1,
                                        softWrap = false
                                    )
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        verticalAlignment = Alignment.Bottom
                                    ) {
                                        Text(
                                            text = "${row.percent}%",
                                            fontSize = 19.sp,
                                            fontWeight = FontWeight.SemiBold,
                                            color = colors.onSurface,
                                            style = MaterialTheme.typography.titleMedium.copy(fontFeatureSettings = "tnum")
                                        )
                                        Text(
                                            text = "${row.minutes}分",
                                            fontSize = 12.sp,
                                            color = extended.ink3,
                                            style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                                        )
                                    }
                                }
                            }
                        }
                        if (pair.size == 1) Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

/** 听熟度排行卡（按专辑 / 按单曲 1×2 切换） */
@Composable
internal fun LedgerMasteryRankCard(
    rankMode: Int,
    onSelectRankMode: (Int) -> Unit,
    albums: List<AlbumStatDto>,
    topTracks: List<TopTrackDto>,
    activeRoleName: String? = null
) {
    val colors = MaterialTheme.colorScheme
    val extended = LocalHearthColors.current
    val nowMs = remember { System.currentTimeMillis() }
    val idleMs = 14L * 24L * 60L * 60L * 1000L

    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        HearthSectionHeader(
            title = "听熟度排行",
            trailing = {
                HearthSegmentedControl(
                    options = listOf("按专辑", "按单曲"),
                    selectedIndex = rankMode,
                    onSelect = onSelectRankMode,
                    modifier = Modifier.width(136.dp),
                    height = 30.dp,
                    fontSize = 12f
                )
            }
        )
        HearthSurfaceCard(cornerRadius = 18.dp) {
            if (rankMode == 0) {
                if (albums.isEmpty()) {
                    Text(
                        text = if (!activeRoleName.isNullOrBlank()) "「${activeRoleName}」暂无专辑听熟记录" else "暂无专辑/目录听熟数据",
                        fontSize = 12.5.sp,
                        color = extended.ink3,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)
                    )
                } else {
                    albums.take(12).forEachIndexed { idx, album ->
                        if (idx > 0) HorizontalDivider(thickness = 1.dp, color = extended.line)
                        val pct = if (album.trackCount > 0) {
                            ((album.listenedCount.toFloat() / album.trackCount) * 100f).roundToInt().coerceIn(0, 100)
                        } else 0
                        val mastered = album.avgPlays >= 10f && pct >= 80
                        val idle = !mastered && (album.lastPlayedAt ?: 0L) > 0L && (nowMs - (album.lastPlayedAt ?: 0L)) > idleMs
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 15.dp, vertical = 11.dp),
                            verticalArrangement = Arrangement.spacedBy(7.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Text(
                                    text = album.name,
                                    modifier = Modifier.weight(1f),
                                    fontSize = 14.5.sp,
                                    fontWeight = FontWeight.Medium,
                                    color = colors.onSurface,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                                if (mastered) {
                                    HearthChip(text = "已听透", tone = HearthChipTone.AccentSoft, height = 22.dp, horizontalPadding = 7.dp, fontSize = 10.5f)
                                } else if (idle) {
                                    HearthChip(text = "已搁置", tone = HearthChipTone.AmberSoft, height = 22.dp, horizontalPadding = 7.dp, fontSize = 10.5f)
                                }
                                Text(
                                    text = String.format(Locale.US, "均 %.1f 遍", album.avgPlays),
                                    fontSize = 12.sp,
                                    color = colors.onSurfaceVariant,
                                    style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum"),
                                    maxLines = 1,
                                    softWrap = false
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
                                        .fillMaxWidth((pct / 100f).coerceIn(0f, 1f))
                                        .fillMaxHeight()
                                        .clip(CircleShape)
                                        .background(colors.primary)
                                )
                            }
                        }
                    }
                }
            } else {
                val visibleTracks = topTracks.take(8)
                if (visibleTracks.isEmpty()) {
                    Text(
                        text = if (!activeRoleName.isNullOrBlank()) "「${activeRoleName}」暂无单曲听熟记录" else "还没有单曲听熟数据",
                        fontSize = 12.5.sp,
                        color = extended.ink3,
                        modifier = Modifier.padding(horizontal = 15.dp, vertical = 14.dp)
                    )
                } else {
                    visibleTracks.forEachIndexed { idx, tr ->
                        if (idx > 0) HorizontalDivider(thickness = 1.dp, color = extended.line)
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(horizontal = 15.dp, vertical = 11.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Text(
                                text = "${idx + 1}.",
                                modifier = Modifier.width(20.dp),
                                fontSize = 12.5.sp,
                                color = extended.ink3,
                                style = MaterialTheme.typography.labelSmall.copy(fontFeatureSettings = "tnum")
                            )
                            Text(
                                text = tr.title,
                                modifier = Modifier.weight(1f),
                                fontSize = 14.5.sp,
                                fontWeight = FontWeight.Medium,
                                color = colors.onSurface,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            HearthChip(
                                text = "${tr.playCount} 遍",
                                tone = HearthChipTone.AccentSoft,
                                height = 24.dp,
                                horizontalPadding = 8.dp,
                                fontSize = 11.5f
                            )
                        }
                    }
                }
            }
        }
    }
}
