package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.domain.compiler.EbbinghausAdvanceCommitter
import com.xunting.domain.compiler.PendingEbbinghausAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class CrossDayPreviewAndCommitTest {

    private fun ebbinghausPlan(
        dayIndex: Int = 0,
        lastPlayedDate: String? = null
    ) = ListeningPlanEntity(
        id = 10L,
        name = "艾宾浩斯测试",
        sourceUri = "english/test",
        playMode = PlaybackMode.EBBINGHAUS,
        ebbinghausDayIndex = dayIndex,
        lastPlayedDate = lastPlayedDate
    )

    @Test
    fun `brand new ebbinghaus plan never shows pending cross day`() {
        val plan = ebbinghausPlan(dayIndex = 0, lastPlayedDate = null)
        assertFalse(CrossDayPreview.pendingForPlan(plan, lastAdvanceDate = null, today = "2026-12-22"))
        val preview = CrossDayPreview.ebbinghaus(plan, lastAdvanceDate = null, today = "2026-12-22")
        assertFalse(preview.pending)
        assertEquals(0, preview.plan.ebbinghausDayIndex)
    }

    @Test
    fun `cross day preview aligns across plan lastPlayedDate and state lastAdvanceDate`() {
        // 仅 state 有值
        val p1 = ebbinghausPlan(dayIndex = 1, lastPlayedDate = null)
        assertTrue(CrossDayPreview.pendingForPlan(p1, lastAdvanceDate = "2026-12-20", today = "2026-12-22"))
        assertEquals(2, CrossDayPreview.ebbinghaus(p1, "2026-12-20", "2026-12-22").plan.ebbinghausDayIndex)

        // 仅 plan 有值
        val p2 = ebbinghausPlan(dayIndex = 2, lastPlayedDate = "2026-12-21")
        assertTrue(CrossDayPreview.pendingForPlan(p2, lastAdvanceDate = null, today = "2026-12-22"))
        assertEquals(3, CrossDayPreview.ebbinghaus(p2, null, "2026-12-22").plan.ebbinghausDayIndex)

        // 两者并存取较新者（今天） -> 不重复待跨日
        val p3 = ebbinghausPlan(dayIndex = 3, lastPlayedDate = "2026-12-21")
        assertFalse(CrossDayPreview.pendingForPlan(p3, lastAdvanceDate = "2026-12-22", today = "2026-12-22"))

        // 时钟回拨 -> 严格为 false
        val p4 = ebbinghausPlan(dayIndex = 4, lastPlayedDate = "2026-12-25")
        assertFalse(CrossDayPreview.pendingForPlan(p4, lastAdvanceDate = "2026-12-20", today = "2026-12-22"))
    }

    @Test
    fun `committer prevents duplicate same-day advance and stale snapshot overwrite`() {
        val pendingDay1 = PendingEbbinghausAdvance(
            planId = 10L,
            targetCursorIndex = 4,
            targetDayIndex = 1,
            targetLastAdvanceDate = "2026-12-22",
            targetHistoryJson = """{"0":"0","1":"0","2":"1","3":"1"}""",
            compiledTodayIso = "2026-12-22"
        )
        // 首次从未写盘 -> 允许提交
        assertTrue(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pendingDay1
            )
        )
        // 同日早槽已完成结算 -> 并发/晚槽旧快照必须跳过，绝不重复推进或覆盖
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-22",
                dbStateLastAdvanceDate = "2026-12-22",
                dbDayIndex = 1,
                dbHasHistory = true,
                pending = pendingDay1
            )
        )
        // 库内已是更晚学习日（如时钟回拨场景） -> 绝不倒写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 3,
                dbHasHistory = true,
                pending = pendingDay1
            )
        )
        // 真正进入下一个学习日 -> 允许提交
        val pendingDay2 = pendingDay1.copy(
            targetCursorIndex = 6,
            targetDayIndex = 2,
            targetLastAdvanceDate = "2026-12-23",
            compiledTodayIso = "2026-12-23"
        )
        assertTrue(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-22",
                dbStateLastAdvanceDate = "2026-12-22",
                dbDayIndex = 1,
                dbHasHistory = true,
                pending = pendingDay2
            )
        )
    }

    @Test
    fun `committer enforces needsCommit playMode fingerprint and baseline optimistic lock`() {
        val basePlan = ebbinghausPlan(dayIndex = 2, lastPlayedDate = "2026-12-25")
        val fp = EbbinghausCommitPolicy.computeConfigFingerprint(basePlan)
        val pending = PendingEbbinghausAdvance(
            planId = 10L,
            targetCursorIndex = 6,
            targetDayIndex = 3,
            targetLastAdvanceDate = "2026-12-26",
            targetHistoryJson = """{"0":"0","1":"1","2":"2","3":"3"}""",
            compiledTodayIso = "2026-12-26",
            sourceUri = "english/test",
            source = "LOCAL",
            configFingerprint = fp,
            baseDayIndex = 2,
            baseCursorIndex = 4,
            baseLastAdvanceDate = "2026-12-25",
            baseHasHistory = true,
            needsCommit = true
        )

        // 基线完全一致 -> 放行（含跨零点后仍按编译日 2026-12-26 推进）
        assertTrue(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 2,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = EbbinghausCommitPolicy.computeConfigFingerprint(basePlan.copy(name = "仅改名称")),
                dbCursorIndex = 4
            )
        )

        // 同日第二场 needsCommit=false -> 短路跳过
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 2,
                dbHasHistory = true,
                pending = pending.copy(needsCommit = false),
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 4
            )
        )

        // 切换 playMode -> 拦截反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 2,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.SEQ_RESUME,
                dbConfigFingerprint = fp,
                dbCursorIndex = 4
            )
        )

        // 修改选曲/艾宾浩斯参数导致指纹变化 -> 拦截反写
        val changedFp = EbbinghausCommitPolicy.computeConfigFingerprint(
            basePlan.copy(modeParamsJson = """{"dailyNew":3}""")
        )
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 2,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = changedFp,
                dbCursorIndex = 4
            )
        )

        // 播放中途重置进度（day=0, history=false, date=null） -> 拦截反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 0,
                dbHasHistory = false,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 0
            )
        )

        // 播放中途手调学习日 -> 拦截反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = null,
                dbStateLastAdvanceDate = null,
                dbDayIndex = 5,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 4
            )
        )

        // 播放中途手调游标（baseCursorIndex 不一致） -> 拦截反写
        assertFalse(
            EbbinghausAdvanceCommitter.shouldCommit(
                dbPlanLastPlayedDate = "2026-12-25",
                dbStateLastAdvanceDate = "2026-12-25",
                dbDayIndex = 2,
                dbHasHistory = true,
                pending = pending,
                dbPlanSourceUri = "english/test",
                dbPlanSource = "LOCAL",
                dbPlanPlayMode = PlaybackMode.EBBINGHAUS,
                dbConfigFingerprint = fp,
                dbCursorIndex = 7
            )
        )
    }
}
