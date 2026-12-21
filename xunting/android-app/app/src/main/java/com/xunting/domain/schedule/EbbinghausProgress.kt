package com.xunting.domain.schedule

import java.time.LocalDate

/**
 * 艾宾浩斯按「实际播放日」推进（SPEC 2.4）：
 * - 同日多场不重复推进
 * - 暂停多天恢复仅 +1 个实际学习日
 * - 系统时钟回拨（today < lastPlayedDate）时不推进、不倒写打卡日期
 */
object EbbinghausProgress {

    /** 严格解析 yyyy-MM-dd 日期，失败返回 null */
    fun parseIsoDateOrNull(raw: String?): LocalDate? {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return null
        return runCatching { LocalDate.parse(text) }.getOrNull()
    }

    /** 判断是否严格跨入新的自然日（防时钟回拨与脏字符串误判） */
    fun isNewDay(lastDate: String?, today: String): Boolean {
        val last = parseIsoDateOrNull(lastDate) ?: return false
        val current = parseIsoDateOrNull(today) ?: return false
        return current.isAfter(last)
    }

    /** 取有效的最新打卡日期，防止时钟回拨把较新的打卡日期倒写为旧日期 */
    fun effectiveStampDate(lastDate: String?, today: String): String {
        val last = parseIsoDateOrNull(lastDate)
        val current = parseIsoDateOrNull(today)
        return when {
            last != null && current != null -> if (current.isBefore(last)) last.toString() else current.toString()
            current != null -> current.toString()
            last != null -> last.toString()
            else -> today
        }
    }

    /** 某天首次实际启动播放时调用；返回推进后的学习日序号 */
    fun advanceIfNewDay(dayIndex: Int, lastPlayedDate: String?, today: String): Int {
        val current = dayIndex.coerceAtLeast(0)
        if (lastPlayedDate.isNullOrBlank()) return current
        return if (isNewDay(lastPlayedDate, today)) current + 1 else current
    }

    /** 是否需要在本次播放后把打卡日期更新为今天（时钟回拨时不倒写） */
    fun shouldStampToday(lastPlayedDate: String?, today: String): Boolean {
        val last = parseIsoDateOrNull(lastPlayedDate) ?: return true
        val current = parseIsoDateOrNull(today) ?: return false
        return current.isAfter(last)
    }

    /** 手动修改学习日后：清空打卡日期，避免下一场被跨日逻辑再推一步 */
    fun resetForManualChange(dayIndex: Int): Pair<Int, String?> =
        dayIndex.coerceAtLeast(0) to null
}
