package com.xunting.domain.schedule

import com.xunting.data.db.TrackEntity
import com.xunting.domain.compiler.ModeParams
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate

/**
 * 艾宾浩斯复习计划（脱离自然日精确匹配，按实际学习日序号推进）：
 * - 新格式 historyJson：Map<trackId, 学习日序号字符串(0-based)>，如 {"101":"0","102":"1"}
 * - 老格式兼容：若条目值为 ISO 日期（如 "2026-12-12"），自动按去重升序折算为学习日序号，
 *   并在本次输出中自然固化为新格式（零数据库迁移）
 * - 复习判定：activeDayIndex - learnedDay in intervals（停听多日或时钟跳变绝不丢失复习点）
 * - 同日多槽：diff == 0 巩固同一批曲目，不抽第二批新曲、不重复加学习日
 * - 时钟回拨防护：today < lastAdvanceDate 时不推进、不倒写日期，复习池绝不清空
 * - 彻底隔离 windowAdvance / advanceEveryNDays，不受滑窗残留参数影响
 */
data class EbbinghausResult(
    val tracks: List<TrackEntity>,
    val nextCursorIndex: Int,
    val nextDayIndex: Int,
    val lastAdvanceDate: String,
    val historyJson: String
)

object EbbinghausPlanner {

    const val MAX_UNITS = 400
    private val json = Json { ignoreUnknownKeys = true; encodeDefaults = true }

    fun plan(
        tracks: List<TrackEntity>,
        historyJson: String?,
        cursorIndex: Int,
        lastAdvanceDate: String?,
        params: ModeParams,
        todayIso: String,
        fallbackNewRepeat: Int = 1,
        dayIndex: Int = 0
    ): EbbinghausResult? {
        if (tracks.isEmpty()) return null
        val parsedToday = EbbinghausProgress.parseIsoDateOrNull(todayIso) ?: LocalDate.now()
        val normalizedToday = parsedToday.toString()
        val parsedLast = EbbinghausProgress.parseIsoDateOrNull(lastAdvanceDate)
        val isNewPlayDay = parsedLast != null && parsedToday.isAfter(parsedLast)
        val isClockRollback = parsedLast != null && parsedToday.isBefore(parsedLast)

        val dailyNew = params.dailyNew.coerceAtLeast(1)
        val intervals = params.intervals.ifEmpty { listOf(1, 2, 4, 7, 15) }
            .filter { it > 0 }
            .toSet()
            .ifEmpty { setOf(1, 2, 4, 7, 15) }
        val reviewRepeat = params.reviewRepeat.coerceAtLeast(1)
        val newRepeat = (params.newRepeat ?: fallbackNewRepeat).coerceAtLeast(1)

        // 1. 解析并无损折算新/老格式 historyJson（新格式为 0-based 学习日整数，老格式为 ISO 日期）
        val rawHistory: Map<String, String> = historyJson
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
            ?: emptyMap()

        val dayHistory = LinkedHashMap<String, Int>()
        val legacyDateEntries = LinkedHashMap<String, LocalDate>()
        for ((trackIdKey, rawVal) in rawHistory) {
            val trimmed = rawVal.trim()
            val asDay = trimmed.toIntOrNull()
            if (asDay != null && asDay >= 0) {
                dayHistory[trackIdKey] = asDay
            } else {
                val asDate = EbbinghausProgress.parseIsoDateOrNull(trimmed)
                if (asDate != null) {
                    legacyDateEntries[trackIdKey] = asDate
                }
            }
        }

        val effectiveBaseDay = if (legacyDateEntries.isNotEmpty()) {
            val orderedDates = buildSet {
                addAll(legacyDateEntries.values)
                if (parsedLast != null) add(parsedLast)
            }.sorted()
            val lastIdx = orderedDates.lastIndex
            val anchorBaseDay = maxOf(dayIndex.coerceAtLeast(0), lastIdx)
            val dateToIdx = orderedDates.withIndex().associate { (i, d) -> d to i }
            for ((trackIdKey, date) in legacyDateEntries) {
                val idx = dateToIdx[date] ?: lastIdx
                val mappedDay = (anchorBaseDay - (lastIdx - idx)).coerceAtLeast(0)
                dayHistory[trackIdKey] = mappedDay
            }
            anchorBaseDay
        } else {
            dayIndex.coerceAtLeast(0)
        }

        // 2. 按实际学习日推进（停听数日或时钟大幅前跳仍只推进 +1；时钟回拨保持原学习日）
        val activeDayIndex = if (isNewPlayDay) effectiveBaseDay + 1 else effectiveBaseDay

        // 3. 纯基于学习日序号差值判定当日复习池与当日已学新曲
        val dueReview = mutableListOf<TrackEntity>()
        val studiedToday = mutableListOf<TrackEntity>()
        for (track in tracks) {
            val learnedDay = dayHistory[track.id.toString()] ?: continue
            val diff = activeDayIndex - learnedDay
            when {
                diff == 0 -> studiedToday.add(track)
                diff > 0 && diff in intervals -> dueReview.add(track)
            }
        }

        // 4. 仅由「是否首次 / 是否跨到新学习日 / 当日是否已学」决定是否抽取新曲
        val shouldPickNew = when {
            parsedLast == null && studiedToday.isEmpty() -> true
            isNewPlayDay && studiedToday.isEmpty() -> true
            else -> false
        }

        var cursor = cursorIndex.coerceIn(0, tracks.size)
        val newToday = mutableListOf<TrackEntity>()
        if (shouldPickNew) {
            var picked = 0
            var scan = cursor
            while (picked < dailyNew && scan < tracks.size) {
                val candidate = tracks[scan]
                if (!dayHistory.containsKey(candidate.id.toString())) {
                    newToday.add(candidate)
                    dayHistory[candidate.id.toString()] = activeDayIndex
                    picked++
                }
                scan++
            }
            cursor = scan
        } else if (studiedToday.isNotEmpty()) {
            newToday.addAll(studiedToday)
        }

        // 5. 全曲目学完且今日无到期复习时，优先回退到最近一批已学曲目，再兜底末曲
        if (dueReview.isEmpty() && newToday.isEmpty()) {
            if (cursor > 0) {
                val endExclusive = cursor.coerceIn(1, tracks.size)
                val start = (endExclusive - dailyNew).coerceAtLeast(0)
                for (idx in start until endExclusive) newToday.add(tracks[idx])
            } else {
                tracks.lastOrNull()?.let { dueReview.add(it) }
            }
        }

        val ordered = ArrayList<TrackEntity>(minOf(MAX_UNITS, (dueReview.size + newToday.size) * 4))
        for (track in dueReview) {
            repeat(reviewRepeat) {
                if (ordered.size < MAX_UNITS) ordered.add(track)
            }
        }
        for (track in newToday) {
            repeat(newRepeat) {
                if (ordered.size < MAX_UNITS) ordered.add(track)
            }
        }
        if (ordered.isEmpty()) return null

        val nextLastAdvance = if (isClockRollback) parsedLast!!.toString() else normalizedToday
        val encodedHistory = json.encodeToString(dayHistory.mapValues { it.value.toString() })
        return EbbinghausResult(
            tracks = ordered,
            nextCursorIndex = cursor,
            nextDayIndex = activeDayIndex,
            lastAdvanceDate = nextLastAdvance,
            historyJson = encodedHistory
        )
    }
}
