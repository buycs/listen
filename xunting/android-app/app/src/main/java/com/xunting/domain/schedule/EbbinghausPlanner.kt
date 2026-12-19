package com.xunting.domain.schedule

import com.xunting.domain.compiler.ModeParams
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.time.LocalDate
import java.time.temporal.ChronoUnit

/**
 * 艾宾浩斯复习计划（从旧 PlaybackModeStrategies 迁出，脱离旧课表实体）：
 * - 复习曲目按「首次学习日 + 间隔天数」到期
 * - 新曲按每日新增数量从游标推进
 * - 运行历史仍存 strategy_states（以 planId 为键）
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
        windowAdvance: String,
        todayIso: String,
        fallbackNewRepeat: Int = 1,
        dayIndex: Int = 0
    ): EbbinghausResult? {
        if (tracks.isEmpty()) return null
        val today = runCatching { LocalDate.parse(todayIso) }.getOrNull() ?: LocalDate.now()
        val dailyNew = params.dailyNew.coerceAtLeast(1)
        val everyNDays = params.advanceEveryNDays.coerceAtLeast(1)
        val intervals = params.intervals.ifEmpty { listOf(1, 2, 4, 7, 15) }.toSet()
        val reviewRepeat = params.reviewRepeat.coerceAtLeast(1)
        val newRepeat = (params.newRepeat ?: fallbackNewRepeat).coerceAtLeast(1)

        val history: MutableMap<String, String> = historyJson
            ?.takeIf { it.isNotBlank() }
            ?.let { runCatching { json.decodeFromString<Map<String, String>>(it) }.getOrNull() }
            ?.toMutableMap()
            ?: mutableMapOf()

        val dueReview = mutableListOf<TrackEntity>()
        val studiedToday = mutableListOf<TrackEntity>()
        for (track in tracks) {
            val firstDateStr = history[track.id.toString()] ?: continue
            val firstDate = runCatching { LocalDate.parse(firstDateStr) }.getOrNull() ?: continue
            val diffDays = ChronoUnit.DAYS.between(firstDate, today).toInt()
            if (diffDays == 0) studiedToday.add(track)
            else if (diffDays in intervals) dueReview.add(track)
        }

        val shouldPickNew = when {
            windowAdvance == WindowAdvance.MANUAL -> history.isEmpty()
            windowAdvance == WindowAdvance.PER_TRIGGER -> true
            studiedToday.isNotEmpty() -> false
            lastAdvanceDate == null -> true
            else -> shouldAdvanceByDailyInterval(lastAdvanceDate, todayIso, everyNDays)
        }

        var cursor = cursorIndex.coerceIn(0, tracks.size)
        val newToday = mutableListOf<TrackEntity>()
        if (shouldPickNew) {
            var picked = 0
            var scan = cursor
            while (picked < dailyNew && scan < tracks.size) {
                val candidate = tracks[scan]
                if (!history.containsKey(candidate.id.toString())) {
                    newToday.add(candidate)
                    history[candidate.id.toString()] = todayIso
                    picked++
                }
                scan++
            }
            cursor = scan
        } else if (windowAdvance == WindowAdvance.MANUAL) {
            val endExclusive = cursor.coerceIn(1, tracks.size)
            val start = (endExclusive - dailyNew).coerceAtLeast(0)
            for (idx in start until endExclusive) newToday.add(tracks[idx])
        } else if (studiedToday.isNotEmpty()) {
            newToday.addAll(studiedToday)
        } else if (cursor > 0) {
            val endExclusive = cursor.coerceIn(1, tracks.size)
            val start = (endExclusive - dailyNew).coerceAtLeast(0)
            for (idx in start until endExclusive) newToday.add(tracks[idx])
        }

        if (dueReview.isEmpty() && newToday.isEmpty()) {
            tracks.lastOrNull()?.let { dueReview.add(it) }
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

        val nextLastAdvance = when {
            lastAdvanceDate == null -> todayIso
            shouldPickNew -> todayIso
            else -> lastAdvanceDate
        }
        val nextDayIndex = if (!lastAdvanceDate.isNullOrBlank() && lastAdvanceDate < todayIso) {
            dayIndex.coerceAtLeast(0) + 1
        } else {
            dayIndex.coerceAtLeast(0)
        }
        return EbbinghausResult(
            tracks = ordered,
            nextCursorIndex = cursor,
            nextDayIndex = nextDayIndex,
            lastAdvanceDate = nextLastAdvance,
            historyJson = json.encodeToString(history)
        )
    }

    private fun shouldAdvanceByDailyInterval(lastDate: String, todayIso: String, everyNDays: Int): Boolean {
        val last = runCatching { LocalDate.parse(lastDate) }.getOrNull() ?: return true
        val today = runCatching { LocalDate.parse(todayIso) }.getOrNull() ?: return true
        return ChronoUnit.DAYS.between(last, today) >= everyNDays
    }
}
