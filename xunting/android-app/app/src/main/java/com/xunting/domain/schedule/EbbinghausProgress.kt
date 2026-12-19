package com.xunting.domain.schedule

/**
 * 艾宾浩斯按「实际播放日」推进（SPEC 2.4）：同日多场不重复推进，暂停多天恢复仅 +1。
 */
object EbbinghausProgress {

    /** 某天首次实际启动播放时调用；返回推进后的学习日序号 */
    fun advanceIfNewDay(dayIndex: Int, lastPlayedDate: String?, today: String): Int {
        val current = dayIndex.coerceAtLeast(0)
        if (lastPlayedDate.isNullOrBlank()) return current
        return if (lastPlayedDate < today) current + 1 else current
    }

    /** 是否需要在本次播放后把打卡日期更新为今天 */
    fun shouldStampToday(lastPlayedDate: String?, today: String): Boolean =
        lastPlayedDate != today

    /** 手动修改学习日后：清空打卡日期，避免下一场被跨日逻辑再推一步 */
    fun resetForManualChange(dayIndex: Int): Pair<Int, String?> =
        dayIndex.coerceAtLeast(0) to null
}
