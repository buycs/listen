package com.xunting.remote

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import com.xunting.domain.schedule.IncomingSlotBundle
import com.xunting.domain.schedule.SCHEDULE_SCHEMA_VERSION_V2
import com.xunting.domain.schedule.ScheduleBatchWriteResult
import com.xunting.domain.schedule.ScheduleDaysOfWeek
import com.xunting.domain.schedule.ScheduleMergeConflictPolicy
import com.xunting.domain.schedule.ScheduleSlotConflictException
import com.xunting.domain.schedule.ScheduleSlotTemplatePolicy
import com.xunting.domain.schedule.ScheduleTable
import com.xunting.domain.schedule.ScheduleWriteStrategy
import com.xunting.domain.schedule.SlotConflictDetail
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.intOrNull
import kotlinx.serialization.json.longOrNull
import kotlinx.serialization.json.put

/**
 * 排课 v2 跨版本防脏写护栏：
 * - 所有排课写入命令必须携带 `scheduleSchemaVersion >= 2`（顶层或 payload 内）；
 * - 旧版周映射写命令 `SET_WEEKDAYS` 彻底废弃并拦截；
 * - 播控、音量、进度、AB 复读、查询、网盘/文件操作等非排课命令 100% 放行。
 */
object ScheduleRemoteVersionGuard {

    val SCHEDULE_WRITE_ACTIONS: Set<String> = setOf(
        "SET_HOLIDAY_MODE",
        "SET_LONG_HOLIDAY",
        "SET_WEEKDAYS",
        "SET_CUSTOM_MODE_NAME",
        "UPSERT_SLOT",
        "SET_SLOT_ENABLED",
        "DELETE_SLOT",
        "UPSERT_STEP",
        "DELETE_STEP",
        "MOVE_STEP",
        "COPY_SLOT",
        "COPY_MODE",
        "COPY_SCHEDULE_SLOTS",
        "BATCH_DELETE_SLOTS",
        "CLEAR_MODE",
        "CLEAR_SCHEDULE_TABLE",
        "APPLY_SCHEDULE_TEMPLATE"
    )

    fun extractScheduleSchemaVersion(req: RemoteCommandRequest): Int? =
        req.scheduleSchemaVersion
            ?: (req.payload?.get("scheduleSchemaVersion") as? JsonPrimitive)?.intOrNull

    fun check(req: RemoteCommandRequest): RemoteCommandResponse? {
        val action = req.action.trim().uppercase()
        if (action !in SCHEDULE_WRITE_ACTIONS) return null

        // 旧版按星期绑定模式映射写入已彻底废弃
        if (action == "SET_WEEKDAYS") {
            return mismatchResponse(req)
        }

        val version = extractScheduleSchemaVersion(req)
        if (version == null || version < SCHEDULE_SCHEMA_VERSION_V2) {
            return mismatchResponse(req)
        }
        return null
    }

    private fun mismatchResponse(req: RemoteCommandRequest): RemoteCommandResponse =
        RemoteCommandResponse(
            reqId = req.reqId,
            ok = false,
            action = req.action,
            error = ScheduleRemoteErrorCodes.SCHEDULE_SCHEMA_MISMATCH_MESSAGE,
            errorCode = ScheduleRemoteErrorCodes.SCHEDULE_SCHEMA_MISMATCH
        )
}

/** 严格解析双课表枚举（仅允许 REGULAR / HOLIDAY，拒绝旧四模式） */
fun parseDualScheduleTable(raw: String?, fieldName: String = "table"): ScheduleTable {
    val clean = raw?.trim().orEmpty()
    require(clean.isNotEmpty()) { "缺少 $fieldName" }
    return when (clean.uppercase()) {
        ScheduleTable.REGULAR.name -> ScheduleTable.REGULAR
        ScheduleTable.HOLIDAY.name -> ScheduleTable.HOLIDAY
        else -> throw IllegalArgumentException("仅支持 REGULAR 或 HOLIDAY 课表：$raw")
    }
}

/** 严格解析非空 ISO 星期数组（1..7） */
fun parseStrictDaysOfWeekArray(payload: JsonObject?): List<Int> {
    val raw = payload?.get("daysOfWeek") ?: throw IllegalArgumentException("缺少 daysOfWeek")
    if (raw is JsonNull || raw !is JsonArray) {
        throw IllegalArgumentException("daysOfWeek 必须为非空整数数组")
    }
    val values = raw.map { element ->
        val primitive = element as? JsonPrimitive
            ?: throw IllegalArgumentException("daysOfWeek 必须为 1..7 整数数组")
        if (primitive.isString) throw IllegalArgumentException("daysOfWeek 必须为 1..7 整数数组")
        primitive.intOrNull ?: throw IllegalArgumentException("daysOfWeek 必须为 1..7 整数数组")
    }
    return ScheduleDaysOfWeek.normalizeStrict(values)
}

/** 解析 v2 批量写入策略（支持 OVERWRITE_TARGET / OVERWRITE / MERGE，默认 MERGE） */
fun parseV2WriteStrategy(payload: JsonObject?, default: ScheduleWriteStrategy): ScheduleWriteStrategy {
    val raw = payload?.get("strategy") ?: return default
    if (raw is JsonNull) return default
    val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.uppercase()
        ?: throw IllegalArgumentException("strategy 必须为字符串")
    return when (text) {
        "OVERWRITE_TARGET", "OVERWRITE" -> ScheduleWriteStrategy.OVERWRITE_TARGET
        "MERGE" -> ScheduleWriteStrategy.MERGE
        else -> throw IllegalArgumentException("未知写入策略：$text")
    }
}

/** 解析 v2 冲突策略（仅允许 SKIP / REPLACE，默认 SKIP） */
fun parseV2ConflictPolicy(payload: JsonObject?): ScheduleMergeConflictPolicy {
    val raw = payload?.get("conflictPolicy") ?: return ScheduleMergeConflictPolicy.SKIP
    if (raw is JsonNull) return ScheduleMergeConflictPolicy.SKIP
    val text = (raw as? JsonPrimitive)?.takeIf { it.isString }?.content?.trim()?.uppercase()
        ?: throw IllegalArgumentException("conflictPolicy 必须为字符串")
    return when (text) {
        "SKIP" -> ScheduleMergeConflictPolicy.SKIP
        "REPLACE" -> ScheduleMergeConflictPolicy.REPLACE
        else -> throw IllegalArgumentException("未知冲突策略：$text")
    }
}

/** 解析可选 slotIds 整数数组 */
fun parseOptionalV2SlotIds(payload: JsonObject?): List<Long>? {
    if (payload == null || !payload.containsKey("slotIds")) return null
    val raw = payload["slotIds"]
    if (raw == null || raw is JsonNull) return null
    val array = raw as? JsonArray ?: throw IllegalArgumentException("slotIds 必须为整数数组")
    return array.map { element ->
        val primitive = element as? JsonPrimitive ?: throw IllegalArgumentException("slotIds 必须为整数数组")
        if (primitive.isString) throw IllegalArgumentException("slotIds 必须为整数数组")
        primitive.longOrNull ?: throw IllegalArgumentException("slotIds 必须为整数数组")
    }
}

/** 构造结构化冲突明细 JSON */
fun buildSlotConflictJson(conflict: SlotConflictDetail): JsonObject = buildJsonObject {
    put("sourceSlotId", conflict.sourceSlotId)
    put("sourceLabel", conflict.sourceLabel)
    put("startTime", conflict.normalizedStartTime)
    put("sourceDays", buildJsonArray { conflict.sourceDays.forEach { add(JsonPrimitive(it)) } })
    put("overlapDays", buildJsonArray { conflict.allOverlapDays.forEach { add(JsonPrimitive(it)) } })
    put("overlaps", buildJsonArray {
        conflict.overlaps.forEach { overlap ->
            add(buildJsonObject {
                put("targetSlotId", overlap.targetSlotId)
                put("targetLabel", overlap.targetLabel)
                put("targetEnabled", overlap.targetEnabled)
                put("targetDays", buildJsonArray { overlap.targetDays.forEach { add(JsonPrimitive(it)) } })
                put("overlapDays", buildJsonArray { overlap.overlapDays.forEach { add(JsonPrimitive(it)) } })
            })
        }
    })
}

/** 构造单条时段冲突错误响应（含 SCHEDULE_SLOT_CONFLICT + 精确 overlapDays + 友好中文提示） */
fun buildSlotConflictErrorResponse(
    reqId: String,
    action: String,
    conflict: SlotConflictDetail
): RemoteCommandResponse {
    val badge = ScheduleDaysOfWeek.formatBadge(conflict.allOverlapDays)
    val friendly = "${conflict.normalizedStartTime} 在${badge}已有排课"
    return RemoteCommandResponse(
        reqId = reqId,
        ok = false,
        action = action,
        error = friendly,
        errorCode = ScheduleRemoteErrorCodes.SCHEDULE_SLOT_CONFLICT,
        data = buildSlotConflictJson(conflict)
    )
}

/** 构造批量写入/复制/导入结构化返回载荷 */
fun buildBatchWriteResultJson(
    result: ScheduleBatchWriteResult,
    strategy: ScheduleWriteStrategy,
    conflictPolicy: ScheduleMergeConflictPolicy
): JsonObject = buildJsonObject {
    val written = result.insertedSlots + result.replacedSourceSlots
    put("written", written)
    put("skipped", result.skippedSlots)
    put("shrunkExistingSlots", result.shrunkExistingSlots)
    put("deletedExistingSlots", result.deletedExistingSlots)
    put("insertedSteps", result.insertedSteps)
    put("targetSlotIds", buildJsonArray { result.targetSlotIds.forEach { add(JsonPrimitive(it)) } })
    put("slotIds", result.targetSlotIds.joinToString(","))
    put("copiedSlots", result.insertedSlots)
    put("skippedSlots", result.skippedSlots)
    put("replacedSlots", result.replacedSourceSlots)
    put("copiedSteps", result.insertedSteps)
    put("strategy", strategy.name)
    put("conflictPolicy", conflictPolicy.name)
    put("conflicts", buildJsonArray {
        result.conflicts.forEach { add(buildSlotConflictJson(it)) }
    })
}

/**
 * 排课 v2 远控执行端口（纯接口，便于 JVM 端到端测试注入内存实现）。
 */
interface ScheduleV2RemotePort {
    suspend fun setHolidayMode(enabled: Boolean)
    suspend fun getSlotById(slotId: Long): ScheduleSlotEntity?
    suspend fun upsertSlot(
        slotId: Long,
        table: ScheduleTable,
        startTime: String,
        daysOfWeek: List<Int>,
        label: String,
        enabled: Boolean,
        speakerVolOverride: Int?,
        headsetVolOverride: Int?
    ): Long

    suspend fun copyTable(
        sourceTable: ScheduleTable,
        targetTable: ScheduleTable,
        slotIds: List<Long>?,
        strategy: ScheduleWriteStrategy,
        conflictPolicy: ScheduleMergeConflictPolicy
    ): ScheduleBatchWriteResult

    suspend fun writeSlots(
        targetTable: ScheduleTable,
        bundles: List<IncomingSlotBundle>,
        strategy: ScheduleWriteStrategy,
        conflictPolicy: ScheduleMergeConflictPolicy
    ): ScheduleBatchWriteResult

    suspend fun deleteSlots(table: ScheduleTable, slotIds: List<Long>): Int
    suspend fun clearTable(table: ScheduleTable): Int
    suspend fun onScheduleChanged(recalculateAlarm: Boolean, precacheSlotIds: List<Long> = emptyList(), backupReason: String? = null)
}

/**
 * 排课 v2 远控命令统一分发器（由 RemoteCommandRouter 委派调用，零 Android 依赖）。
 */
class ScheduleV2RemoteDispatcher(private val port: ScheduleV2RemotePort) {

    fun handles(action: String): Boolean = action.trim().uppercase() in HANDLED_ACTIONS

    suspend fun dispatch(req: RemoteCommandRequest): RemoteCommandResponse {
        val action = req.action.trim().uppercase()
        val p = req.payload
        return try {
            val data: JsonElement = when (action) {
                "SET_HOLIDAY_MODE", "SET_LONG_HOLIDAY" -> {
                    val enabled = p?.boolArg("isHolidayMode") ?: p?.boolArg("enabled") ?: false
                    port.setHolidayMode(enabled)
                    port.onScheduleChanged(recalculateAlarm = true, backupReason = "holiday_mode")
                    val activeTable = if (enabled) ScheduleTable.HOLIDAY else ScheduleTable.REGULAR
                    buildJsonObject {
                        put("scheduleSchemaVersion", SCHEDULE_SCHEMA_VERSION_V2)
                        put("isHolidayMode", enabled)
                        put("activeScheduleTable", activeTable.name)
                    }
                }

                "UPSERT_SLOT" -> {
                    val id = p?.longArg("id") ?: 0L
                    val rawTable = p?.strArg("table") ?: p?.strArg("mode")
                    val table = parseDualScheduleTable(rawTable, "mode")
                    val startTime = ScheduleDaysOfWeek.normalizeTimeStrict(
                        p?.strArg("startTime") ?: error("缺少 startTime")
                    )
                    val daysOfWeek = parseStrictDaysOfWeekArray(p)
                    val label = p?.strArg("label") ?: ""
                    val enabled = p?.boolArg("enabled") ?: true
                    val speakerOverride = (p?.get("speakerVolOverride") as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100)
                    val headsetOverride = (p?.get("headsetVolOverride") as? JsonPrimitive)?.intOrNull?.coerceIn(0, 100)
                    val savedId = port.upsertSlot(
                        slotId = id,
                        table = table,
                        startTime = startTime,
                        daysOfWeek = daysOfWeek,
                        label = label,
                        enabled = enabled,
                        speakerVolOverride = speakerOverride,
                        headsetVolOverride = headsetOverride
                    )
                    port.onScheduleChanged(recalculateAlarm = true, precacheSlotIds = listOf(savedId))
                    buildJsonObject {
                        put("slotId", savedId)
                        put("table", table.name)
                        put("startTime", startTime)
                        put("daysOfWeek", buildJsonArray { daysOfWeek.forEach { add(JsonPrimitive(it)) } })
                    }
                }

                "COPY_SCHEDULE_SLOTS", "COPY_MODE" -> {
                    val srcRaw = p?.strArg("sourceTable") ?: p?.strArg("sourceMode") ?: p?.strArg("from")
                    val dstRaw = p?.strArg("targetTable") ?: p?.strArg("targetMode") ?: p?.strArg("to")
                    val sourceTable = parseDualScheduleTable(srcRaw, "sourceMode")
                    val targetTable = parseDualScheduleTable(dstRaw, "targetMode")
                    require(sourceTable != targetTable) { "源课表与目标课表不能相同" }
                    val slotIds = parseOptionalV2SlotIds(p)
                    val defaultStrategy = if (action == "COPY_MODE") {
                        ScheduleWriteStrategy.OVERWRITE_TARGET
                    } else {
                        ScheduleWriteStrategy.MERGE
                    }
                    val strategy = parseV2WriteStrategy(p, default = defaultStrategy)
                    val conflictPolicy = parseV2ConflictPolicy(p)
                    val result = port.copyTable(
                        sourceTable = sourceTable,
                        targetTable = targetTable,
                        slotIds = slotIds,
                        strategy = strategy,
                        conflictPolicy = conflictPolicy
                    )
                    port.onScheduleChanged(
                        recalculateAlarm = true,
                        precacheSlotIds = result.targetSlotIds,
                        backupReason = "copy_slots"
                    )
                    buildBatchWriteResultJson(result, strategy, conflictPolicy)
                }

                "COPY_SLOT" -> {
                    val slotId = p?.longArg("slotId") ?: error("缺少 slotId")
                    val targetRaw = p?.strArg("targetTable") ?: p?.strArg("targetMode")
                    val targetTable = parseDualScheduleTable(targetRaw, "targetMode")
                    val overwrite = p?.boolArg("overwrite") ?: false
                    val sourceSlot = port.getSlotById(slotId) ?: error("时段不存在")
                    val sourceTable = sourceSlot.mode.toScheduleTableOrNull()
                        ?: error("不支持从旧版模式直接复制，请先完成迁移")
                    require(sourceTable != targetTable) { "不能复制到当前课表" }
                    val policy = if (overwrite) ScheduleMergeConflictPolicy.REPLACE else ScheduleMergeConflictPolicy.SKIP
                    val result = port.copyTable(
                        sourceTable = sourceTable,
                        targetTable = targetTable,
                        slotIds = listOf(slotId),
                        strategy = ScheduleWriteStrategy.MERGE,
                        conflictPolicy = policy
                    )
                    if (!overwrite && result.skippedSlots > 0 && result.conflicts.isNotEmpty()) {
                        return buildSlotConflictErrorResponse(req.reqId, req.action, result.conflicts.first())
                    }
                    port.onScheduleChanged(
                        recalculateAlarm = true,
                        precacheSlotIds = result.targetSlotIds,
                        backupReason = "copy_slot"
                    )
                    buildBatchWriteResultJson(result, ScheduleWriteStrategy.MERGE, policy)
                }

                "BATCH_DELETE_SLOTS" -> {
                    val tableRaw = p?.strArg("table") ?: p?.strArg("mode")
                    val table = parseDualScheduleTable(tableRaw, "mode")
                    val slotIds = parseOptionalV2SlotIds(p)
                    require(!slotIds.isNullOrEmpty()) { "slotIds 必须为非空整数数组" }
                    val deleted = port.deleteSlots(table, slotIds)
                    port.onScheduleChanged(
                        recalculateAlarm = true,
                        backupReason = if (deleted > 0) "batch_delete_slots" else null
                    )
                    buildJsonObject {
                        put("mode", table.name)
                        put("table", table.name)
                        put("deletedSlots", deleted)
                    }
                }

                "CLEAR_SCHEDULE_TABLE", "CLEAR_MODE" -> {
                    val tableRaw = p?.strArg("table") ?: p?.strArg("mode")
                    val table = parseDualScheduleTable(tableRaw, "mode")
                    val deleted = port.clearTable(table)
                    port.onScheduleChanged(
                        recalculateAlarm = true,
                        backupReason = if (deleted > 0) "clear_table" else null
                    )
                    buildJsonObject {
                        put("mode", table.name)
                        put("table", table.name)
                        put("deletedSlots", deleted)
                    }
                }

                "APPLY_SCHEDULE_TEMPLATE" -> {
                    val tableRaw = p?.strArg("table") ?: p?.strArg("mode")
                    val table = parseDualScheduleTable(tableRaw, "table")
                    val presets = ScheduleSlotTemplatePolicy.presetsFor(table)
                    val requestedIds = (p?.get("templateIds") as? JsonArray)
                        ?.mapNotNull { (it as? JsonPrimitive)?.contentOrNull?.trim() }
                        ?.filter { it.isNotEmpty() }
                        ?.toSet()
                    val selected = if (requestedIds.isNullOrEmpty()) {
                        presets
                    } else {
                        presets.filter { it.id in requestedIds }
                    }
                    require(selected.isNotEmpty()) { "未匹配到可用排课模板" }
                    val strategy = parseV2WriteStrategy(p, default = ScheduleWriteStrategy.MERGE)
                    val conflictPolicy = parseV2ConflictPolicy(p)
                    val bundles = selected.map { tpl ->
                        IncomingSlotBundle(
                            slot = ScheduleSlotEntity(
                                mode = table.toScheduleMode(),
                                startTime = tpl.startTime,
                                label = tpl.name,
                                enabled = true,
                                daysOfWeek = tpl.daysOfWeek
                            ),
                            steps = emptyList()
                        )
                    }
                    val result = port.writeSlots(table, bundles, strategy, conflictPolicy)
                    port.onScheduleChanged(
                        recalculateAlarm = true,
                        backupReason = if (result.insertedSlots + result.replacedSourceSlots > 0) "apply_template" else null
                    )
                    buildBatchWriteResultJson(result, strategy, conflictPolicy)
                }

                else -> error("未知排课 v2 指令: ${req.action}")
            }
            RemoteCommandResponse(
                reqId = req.reqId,
                ok = true,
                action = req.action,
                data = data
            )
        } catch (conflict: ScheduleSlotConflictException) {
            buildSlotConflictErrorResponse(req.reqId, req.action, conflict.conflict)
        } catch (t: Throwable) {
            RemoteCommandResponse(
                reqId = req.reqId,
                ok = false,
                action = req.action,
                error = t.message ?: "执行失败"
            )
        }
    }

    companion object {
        val HANDLED_ACTIONS: Set<String> = setOf(
            "SET_HOLIDAY_MODE",
            "SET_LONG_HOLIDAY",
            "UPSERT_SLOT",
            "COPY_SCHEDULE_SLOTS",
            "COPY_MODE",
            "COPY_SLOT",
            "BATCH_DELETE_SLOTS",
            "CLEAR_SCHEDULE_TABLE",
            "CLEAR_MODE",
            "APPLY_SCHEDULE_TEMPLATE"
        )
    }

    private fun JsonObject.strArg(key: String): String? =
        (get(key) as? JsonPrimitive)?.contentOrNull

    private fun JsonObject.boolArg(key: String): Boolean? =
        (get(key) as? JsonPrimitive)?.booleanOrNull

    private fun JsonObject.longArg(key: String): Long? =
        (get(key) as? JsonPrimitive)?.longOrNull
}
