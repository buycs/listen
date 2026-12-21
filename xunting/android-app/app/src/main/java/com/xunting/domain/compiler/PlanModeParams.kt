package com.xunting.domain.compiler

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.jsonObject

/**
 * 计划级 modeParamsJson 的安全读写与局部合并：
 * - 非法/空输入回落到默认值，绝不抛未捕获异常
 * - 艾宾浩斯间隔默认 1,2,4,7,15 天
 * - 滑窗满遍目标遍数 1..99（老数据默认 1，UI 新选默认 3）
 * - 续播衔接回退秒数 3..600（默认 3 秒）
 * - mergeJson 仅覆盖传入 JSON 中显式出现的字段，避免跨模式或老版客户端保存时冲掉其他参数
 */
object PlanModeParams {

    val DEFAULT_INTERVALS = listOf(1, 2, 4, 7, 15)
    const val MIN_TARGET_ROUNDS = 1
    const val MAX_TARGET_ROUNDS = 99
    const val DEFAULT_UI_TARGET_ROUNDS = 3
    const val MIN_RESUME_REWIND_SEC = 3
    const val MAX_RESUME_REWIND_SEC = 600
    const val DEFAULT_RESUME_REWIND_SEC = 3

    private val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = false
    }

    fun parse(raw: String?): ModeParams {
        if (raw.isNullOrBlank()) return defaultParams()
        return runCatching { json.decodeFromString<ModeParams>(raw) }
            .getOrNull()
            ?.let(::normalize)
            ?: defaultParams()
    }

    fun defaultParams(): ModeParams = normalize(ModeParams(intervals = DEFAULT_INTERVALS))

    fun normalize(params: ModeParams): ModeParams = params.copy(
        targetRounds = params.targetRounds.coerceIn(MIN_TARGET_ROUNDS, MAX_TARGET_ROUNDS),
        resumeRewindSec = params.resumeRewindSec.coerceIn(MIN_RESUME_REWIND_SEC, MAX_RESUME_REWIND_SEC),
        dailyNew = params.dailyNew.coerceAtLeast(1),
        intervals = params.intervals
            .filter { it > 0 }
            .distinct()
            .sorted()
            .ifEmpty { DEFAULT_INTERVALS },
        reviewRepeat = params.reviewRepeat.coerceAtLeast(1),
        newRepeat = params.newRepeat?.coerceAtLeast(1),
        stepSpeeds = params.stepSpeeds
            .filter { it.isFinite() && it in 0.5f..2.0f }
            .distinct(),
        gapMs = params.gapMs.coerceAtLeast(0L)
    )

    /** 解析逗号/空格/JSON 数组形式的间隔天数；非法时回落默认值 */
    fun parseIntervals(raw: String?): List<Int> {
        val text = raw?.trim().orEmpty()
        if (text.isEmpty()) return DEFAULT_INTERVALS
        val fromJson = runCatching {
            json.decodeFromString<List<Int>>(text)
        }.getOrNull()
        val values = fromJson ?: text
            .split(Regex("[,，\\s]+"))
            .mapNotNull { it.trim().toIntOrNull() }
        return values
            .filter { it > 0 }
            .distinct()
            .sorted()
            .ifEmpty { DEFAULT_INTERVALS }
    }

    /**
     * 基于现有 modeParamsJson 做局部字段合并，只更新显式传入的非空参数，
     * 绝不因编辑某一模式而冲掉其他模式的参数（如 targetRounds / resumeRewindSec / 艾宾浩斯参数）。
     */
    fun merge(
        existingRaw: String?,
        dailyNew: Int? = null,
        intervalsRaw: String? = null,
        reviewRepeat: Int? = null,
        newRepeat: Int? = null,
        targetRounds: Int? = null,
        resumeRewindSec: Int? = null,
        loopAtEnd: Boolean? = null,
        resumeEnabled: Boolean? = null
    ): ModeParams {
        val base = parse(existingRaw)
        return normalize(
            base.copy(
                dailyNew = dailyNew ?: base.dailyNew,
                intervals = intervalsRaw?.let(::parseIntervals) ?: base.intervals,
                reviewRepeat = reviewRepeat ?: base.reviewRepeat,
                newRepeat = newRepeat ?: base.newRepeat,
                targetRounds = targetRounds ?: base.targetRounds,
                resumeRewindSec = resumeRewindSec ?: base.resumeRewindSec,
                loopAtEnd = loopAtEnd ?: base.loopAtEnd,
                resumeEnabled = resumeEnabled ?: base.resumeEnabled
            )
        )
    }

    /**
     * 将客户端传来的局部 modeParamsJson 合并到已有 JSON 上：
     * 只覆盖 incomingRaw 中实际存在的键，未出现的键完整保留 existingRaw 的原值。
     */
    fun mergeJson(existingRaw: String?, incomingRaw: String?): ModeParams {
        if (incomingRaw.isNullOrBlank() || incomingRaw == "null") {
            return parse(existingRaw)
        }
        val baseObj = existingRaw
            ?.takeIf { it.isNotBlank() && it != "null" }
            ?.let { runCatching { json.parseToJsonElement(it).jsonObject }.getOrNull() }
            ?: JsonObject(emptyMap())
        val incObj = runCatching { json.parseToJsonElement(incomingRaw).jsonObject }.getOrNull()
            ?: return parse(existingRaw)
        val mergedMap = LinkedHashMap(baseObj)
        incObj.forEach { (k, v) -> mergedMap[k] = v }
        val mergedJson = JsonObject(mergedMap).toString()
        return parse(mergedJson)
    }

    fun encode(params: ModeParams): String = json.encodeToString(normalize(params))

    /** 滑动窗口旧/新曲遍数：默认 1，范围 1..10 */
    fun repeat(value: Int?, fallback: Int = 1): Int =
        (value ?: fallback).coerceIn(1, 10)

    /** 续播衔接回退秒数转换为毫秒（钳制在 3..600 秒） */
    fun resumeRewindMs(raw: String?): Long =
        parse(raw).resumeRewindSec.coerceIn(MIN_RESUME_REWIND_SEC, MAX_RESUME_REWIND_SEC) * 1_000L

    /** 滑窗满遍模式目标遍数（钳制在 1..99） */
    fun targetRounds(raw: String?): Int =
        parse(raw).targetRounds.coerceIn(MIN_TARGET_ROUNDS, MAX_TARGET_ROUNDS)

    /** 顺序播放到尾是否折返循环（默认 true，兼容老数据） */
    fun loopAtEnd(raw: String?): Boolean = parse(raw).loopAtEnd

    /** 顺序播放是否启用断点续播（方案 B 下以 playMode == SEQ_RESUME 为主，兼顾显式 resumeEnabled） */
    fun isSeqResumeEnabled(playMode: String, raw: String?): Boolean =
        playMode == com.xunting.data.db.PlaybackMode.SEQ_RESUME ||
            (playMode == com.xunting.data.db.PlaybackMode.ALL && parse(raw).resumeEnabled == true)

    /** 滑动窗口是否启用断点续播（缺省为 true，100% 兼容现有滑窗计划与旧备份） */
    fun isSlidingResumeEnabled(raw: String?): Boolean = parse(raw).resumeEnabled ?: true
}
