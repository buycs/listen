package com.xunting.ui

import java.time.Duration
import java.time.LocalDateTime
import java.time.format.DateTimeFormatter
import java.time.temporal.ChronoUnit

/**
 * 下一场预告与播放计划 Hero 共用倒计时格式化器（100% 对齐 Web v230 app.js 口径）。
 */
object ScheduleCountdownFormatter {
    private val clockFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("HH:mm")
    private val dateFormatter: DateTimeFormatter = DateTimeFormatter.ofPattern("MM-dd")
    private val offlineBadgeRegex = Regex("^(\\d+)/(\\d+)$")

    /** 按本地日历计算目标与当前日期天数差（0=当天，1=明天，2=后天，>=3=多天后） */
    fun dayOffset(target: LocalDateTime, now: LocalDateTime): Long =
        ChronoUnit.DAYS.between(now.toLocalDate(), target.toLocalDate())

    /** 共用跨天日期前缀：明天 / 后天 / MM-dd；当天返回空串 */
    fun dayPrefix(target: LocalDateTime, now: LocalDateTime): String = when (val diff = dayOffset(target, now)) {
        1L -> "明天"
        2L -> "后天"
        in 3L..Long.MAX_VALUE -> target.format(dateFormatter)
        else -> ""
    }

    /** 共用精确到分钟的时长格式化 helper（双端口径一致） */
    fun formatCountdownDuration(diffSec: Long): String {
        if (diffSec <= 0L) return ""
        if (diffSec < 60L) return "即将开始"
        val totalMin = diffSec / 60L
        if (totalMin < 60L) return "${totalMin}分钟"
        val totalHours = totalMin / 60L
        val remMin = totalMin % 60L
        if (totalHours >= 24L) {
            val days = totalHours / 24L
            val remHours = totalHours % 24L
            return if (remHours > 0L) "${days}天${remHours}小时" else "${days}天"
        }
        return if (remMin > 0L) "${totalHours}小时${remMin}分" else "${totalHours}小时"
    }

    /** 相对倒计时文本（统一纯粹「还有 X」，<60s 为「即将开始」） */
    fun countdownText(target: LocalDateTime, now: LocalDateTime): String {
        val diffSec = Duration.between(now, target).seconds
        val dur = formatCountdownDuration(diffSec)
        if (dur.isEmpty() || dur == "即将开始") return dur
        return "还有 $dur"
    }

    /** 播控页单行「下一场预告」时间文字（当天 HH:mm，跨天 明天/后天/MM-dd HH:mm） */
    fun playerNextTimeText(target: LocalDateTime, now: LocalDateTime): String {
        val hhmm = target.format(clockFormatter)
        val prefix = dayPrefix(target, now)
        return if (prefix.isNotEmpty()) "$prefix $hhmm" else hhmm
    }

    /** 播控页单行「下一场预告」右侧摘要（时段名 · 还有 X小时Y分） */
    fun playerNextSummaryText(
        slotLabel: String?,
        target: LocalDateTime,
        now: LocalDateTime
    ): String {
        val parts = buildList {
            val clean = slotLabel?.trim().orEmpty()
            if (clean.isNotEmpty()) add(clean)
            val cd = countdownText(target, now)
            if (cd.isNotEmpty()) add(cd)
        }
        return parts.joinToString(" · ")
    }

    /** 计划页 Hero 第 3 行左侧倒计时文案（跨天前置日期并以 · 分隔） */
    fun scheduleHeroSubText(
        isPaused: Boolean,
        target: LocalDateTime?,
        now: LocalDateTime
    ): String {
        if (isPaused) return "手动点播不受影响"
        if (target == null) return "暂无下一场排期"
        val cd = countdownText(target, now).ifEmpty { "即将开始" }
        val prefix = dayPrefix(target, now)
        return if (prefix.isNotEmpty()) "$prefix · $cd" else cd
    }

    /** 真实离线统计字段校验（仅 cachedReady 为有效 X/Y 且分母 > 0 时返回） */
    fun validOfflineBadge(raw: String?): String? {
        val clean = raw?.trim().orEmpty()
        val match = offlineBadgeRegex.matchEntire(clean) ?: return null
        val total = match.groupValues[2].toIntOrNull() ?: return null
        return if (total > 0) clean else null
    }
}
