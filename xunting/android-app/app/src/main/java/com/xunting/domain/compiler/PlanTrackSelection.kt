package com.xunting.domain.compiler

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.TargetType
import com.xunting.data.db.TrackEntity
import kotlinx.serialization.json.Json

/**
 * 计划播放内容选择：
 * - FOLDER：目录内全部可播曲目
 * - TRACK_RANGE：按 1 起序号范围（含首尾）
 * - SPECIFIC_TRACKS：勾选的曲目 id，按保存顺序
 */
object PlanTrackSelection {
    private val json = Json { ignoreUnknownKeys = true }

    private val leadingNumber = Regex("^\\s*第?\\s*(\\d{1,4})")

    /**
     * 可播曲目：有序号的按序号排序（1、2、10…），没有序号的保持原有默认顺序排在后面。
     */
    fun playable(tracks: List<TrackEntity>): List<TrackEntity> {
        val filtered = tracks.filter {
            it.isCorrupted == 0 && (!it.localPath.isNullOrBlank() || !it.remotePath.isNullOrBlank())
        }
        if (filtered.isEmpty()) return filtered
        val numbered = ArrayList<Pair<Int, TrackEntity>>()
        val rest = ArrayList<TrackEntity>()
        filtered.forEach { track ->
            val number = leadingNumber.find(track.title)?.groupValues?.getOrNull(1)?.toIntOrNull()
            if (number != null) numbered += number to track else rest += track
        }
        if (numbered.isEmpty()) return filtered
        val ordered = numbered
            .sortedWith(
                compareBy<Pair<Int, TrackEntity>> { it.first }
                    .thenBy { it.second.sortOrder }
                    .thenBy { it.second.id }
            )
            .map { it.second }
        return ordered + rest
    }

    fun apply(plan: ListeningPlanEntity, tracks: List<TrackEntity>): List<TrackEntity> {
        // 计划来源强制隔离：LOCAL 计划绝不允许混入 NETDISK 曲目，反之亦然
        val planSource = com.xunting.data.model.LibrarySource.normalize(plan.source)
        val sameSourceTracks = tracks.filter {
            com.xunting.data.model.LibrarySource.normalize(it.source) == planSource
        }
        val available = playable(sameSourceTracks)
        if (available.isEmpty()) return emptyList()
        return when (plan.targetType) {
            TargetType.SPECIFIC_TRACKS -> {
                val ids = parseIds(plan.trackIdsJson)
                if (ids.isEmpty()) emptyList()
                else {
                    val byId = available.associateBy { it.id }
                    ids.mapNotNull { byId[it] }
                }
            }

            TargetType.TRACK_RANGE -> {
                val start = ((plan.rangeStart ?: 1) - 1).coerceIn(0, available.lastIndex)
                val end = ((plan.rangeEnd ?: available.size) - 1).coerceIn(start, available.lastIndex)
                available.subList(start, end + 1)
            }

            else -> available
        }
    }

    fun parseIds(raw: String?): List<Long> {
        if (raw.isNullOrBlank()) return emptyList()
        return runCatching { json.decodeFromString<List<Long>>(raw) }.getOrDefault(emptyList())
    }

    fun encodeIds(ids: List<Long>): String = ids.joinToString(",", prefix = "[", postfix = "]")
}
