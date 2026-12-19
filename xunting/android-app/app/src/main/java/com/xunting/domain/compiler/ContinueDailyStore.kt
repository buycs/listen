package com.xunting.domain.compiler

import com.xunting.data.db.ContinueDailySnapshotEntity
import com.xunting.data.db.XuntingDatabase
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** 当日接力快照的读写（按 planId，跨步骤共享） */
class ContinueDailyStore(private val db: XuntingDatabase) {

    suspend fun load(planId: Long, today: String): List<CompiledPlayUnit>? = withContext(Dispatchers.IO) {
        val snapshot = db.continueDailySnapshotDao().getByPlan(planId) ?: return@withContext null
        if (!ContinueDailyPolicy.isFresh(snapshot.snapshotDate, today)) {
            db.continueDailySnapshotDao().deleteByPlan(planId)
            return@withContext null
        }
        ContinueDailyCodec.decode(snapshot.unitsJson)
    }

    suspend fun save(planId: Long, today: String, units: List<CompiledPlayUnit>) = withContext(Dispatchers.IO) {
        if (units.isEmpty()) {
            db.continueDailySnapshotDao().deleteByPlan(planId)
        } else {
            db.continueDailySnapshotDao().upsert(
                ContinueDailySnapshotEntity(
                    planId = planId,
                    snapshotDate = today,
                    unitsJson = ContinueDailyCodec.encode(units),
                    updatedAt = System.currentTimeMillis()
                )
            )
        }
    }

    suspend fun clear(planId: Long) = withContext(Dispatchers.IO) {
        db.continueDailySnapshotDao().deleteByPlan(planId)
    }
}
