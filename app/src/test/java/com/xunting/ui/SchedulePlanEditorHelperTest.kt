package com.xunting.ui

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.TargetType
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.PlanModeParams
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 批次二第 3 弹：共享计划编辑弹层纯函数单元测试
 */
class SchedulePlanEditorHelperTest {

    private fun basePlan(
        playMode: String = PlaybackMode.ALL,
        windowAdvance: String = WindowAdvance.DAILY,
        modeParamsJson: String? = null
    ) = ListeningPlanEntity(
        id = 7L,
        name = "英语启蒙三阶",
        sourceUri = "english/level-3",
        playMode = playMode,
        windowSize = 4,
        stepSize = 1,
        windowAdvance = windowAdvance,
        cursorIndex = 2,
        ebbinghausDayIndex = 1,
        modeParamsJson = modeParamsJson
    )

    @Test
    fun `动态标题在有名称时拼接计划前缀，空白时兜底计划设置`() {
        assertEquals("计划 · 英语启蒙三阶", planEditorSheetTitle("英语启蒙三阶"))
        assertEquals("计划 · 睡前故事", planEditorSheetTitle("  睡前故事  "))
        assertEquals("计划设置", planEditorSheetTitle(""))
        assertEquals("计划设置", planEditorSheetTitle("   "))
    }

    @Test
    fun `四种播放模式说明文案完整且不含时间槽术语`() {
        listOf(
            PlaybackMode.ALL,
            PlaybackMode.SEQ_RESUME,
            PlaybackMode.SLIDING_WINDOW,
            PlaybackMode.SHUFFLE,
            PlaybackMode.EBBINGHAUS
        ).forEach { mode ->
            val desc = planEditorModeDescription(mode)
            assertTrue("模式 $mode 缺少说明", desc.isNotBlank())
            assertFalse("模式 $mode 说明不应出现「时间槽」", desc.contains("时间槽"))
        }
    }

    @Test
    fun `滑动窗口预览正确区分旧曲新曲与总遍数`() {
        assertNull(computeSlidingWindowPreview(0, 3, 1, "1", 1, 1))
        val preview = computeSlidingWindowPreview(
            totalTracks = 10,
            windowSize = 4,
            stepSize = 1,
            cursorInput = "3",
            oldRepeat = 2,
            newRepeat = 3
        )
        assertNotNull(preview)
        assertEquals(3, preview!!.oldCount)
        assertEquals(1, preview.newCount)
        assertEquals(9, preview.totalPlays)
    }

    @Test
    fun `顺序模式开关断点续播与回退秒数夹紧生效`() {
        val plan = basePlan(playMode = PlaybackMode.ALL)
        val params = PlanModeParams.parse(plan.modeParamsJson)

        val resumed = buildUpdatedPlanFromEditor(
            plan = plan,
            initialPlanParams = params,
            name = "  ",
            targetType = TargetType.FOLDER,
            rangeStart = "1",
            rangeEnd = "10",
            trackIdsInOrder = listOf(1L, 2L, 3L),
            selectedTrackIds = setOf(2L),
            mode = PlaybackMode.ALL,
            resumeEnabled = true,
            slidingResumeEnabled = true,
            windowSize = "4",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "1",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "999",
            cursor = "5",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4,7,15",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1"
        )
        assertEquals("英语启蒙三阶", resumed.name)
        assertEquals(PlaybackMode.SEQ_RESUME, resumed.playMode)
        // 顺序模式编辑保存不改写原有真实 cursorIndex（plan.cursorIndex = 2）
        assertEquals(2, resumed.cursorIndex)
        assertFalse(resumed.continueDaily)
        val parsed = PlanModeParams.parse(resumed.modeParamsJson)
        assertEquals(PlanModeParams.MAX_RESUME_REWIND_SEC, parsed.resumeRewindSec)
        assertEquals(true, parsed.resumeEnabled)

        val notResumed = buildUpdatedPlanFromEditor(
            plan = resumed,
            initialPlanParams = parsed,
            name = "新名称",
            targetType = TargetType.FOLDER,
            rangeStart = "1",
            rangeEnd = "10",
            trackIdsInOrder = emptyList(),
            selectedTrackIds = emptySet(),
            mode = PlaybackMode.ALL,
            resumeEnabled = false,
            slidingResumeEnabled = true,
            windowSize = "4",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "1",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "0",
            cursor = "5",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4,7,15",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1"
        )
        assertEquals("新名称", notResumed.name)
        assertEquals(PlaybackMode.ALL, notResumed.playMode)
        assertEquals(PlanModeParams.MIN_RESUME_REWIND_SEC, PlanModeParams.parse(notResumed.modeParamsJson).resumeRewindSec)
        assertEquals(false, PlanModeParams.parse(notResumed.modeParamsJson).resumeEnabled)
    }

    @Test
    fun `内容范围区间与点选音频以及滑窗遍数参数正确落库`() {
        val plan = basePlan(playMode = PlaybackMode.SLIDING_WINDOW, windowAdvance = WindowAdvance.BY_ROUNDS)
        val params = PlanModeParams.parse(plan.modeParamsJson)

        val ranged = buildUpdatedPlanFromEditor(
            plan = plan,
            initialPlanParams = params,
            name = "区间滑窗",
            targetType = TargetType.TRACK_RANGE,
            rangeStart = "2",
            rangeEnd = "8",
            trackIdsInOrder = listOf(10L, 20L, 30L),
            selectedTrackIds = setOf(30L, 10L),
            mode = PlaybackMode.SLIDING_WINDOW,
            resumeEnabled = false,
            slidingResumeEnabled = false,
            windowSize = "3",
            stepSize = "2",
            advance = WindowAdvance.BY_ROUNDS,
            advanceEveryDays = "1",
            oldTrackRepeat = "12",
            newTrackRepeat = "0",
            targetRounds = "150",
            resumeRewindSec = "60",
            cursor = "3",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1"
        )
        assertEquals(TargetType.TRACK_RANGE, ranged.targetType)
        assertEquals(2, ranged.rangeStart)
        assertEquals(8, ranged.rangeEnd)
        assertNull(ranged.trackIdsJson)
        assertEquals(10, ranged.oldTrackRepeat)
        assertEquals(1, ranged.newTrackRepeat)
        val rangedParams = PlanModeParams.parse(ranged.modeParamsJson)
        assertEquals(99, rangedParams.targetRounds)
        assertEquals(60, rangedParams.resumeRewindSec)
        assertEquals(false, rangedParams.resumeEnabled)

        val picked = buildUpdatedPlanFromEditor(
            plan = ranged,
            initialPlanParams = rangedParams,
            name = "点选艾宾浩斯",
            targetType = TargetType.SPECIFIC_TRACKS,
            rangeStart = "1",
            rangeEnd = "5",
            trackIdsInOrder = listOf(10L, 20L, 30L),
            selectedTrackIds = setOf(30L, 10L),
            mode = PlaybackMode.EBBINGHAUS,
            resumeEnabled = false,
            slidingResumeEnabled = true,
            windowSize = "3",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "1",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "30",
            cursor = "1",
            dayIndex = "4",
            ebbinghausDailyNew = "2",
            ebbinghausIntervals = "1, 3, 7, 14",
            ebbinghausReviewRepeat = "2",
            ebbinghausNewRepeat = "3"
        )
        assertEquals(TargetType.SPECIFIC_TRACKS, picked.targetType)
        assertNull(picked.rangeStart)
        assertNull(picked.rangeEnd)
        assertEquals("[10,30]", picked.trackIdsJson)
        assertEquals(PlaybackMode.EBBINGHAUS, picked.playMode)
        assertEquals(3, picked.ebbinghausDayIndex)
        val ebParams = PlanModeParams.parse(picked.modeParamsJson)
        assertEquals(2, ebParams.dailyNew)
        assertEquals(listOf(1, 3, 7, 14), ebParams.intervals)
        assertEquals(2, ebParams.reviewRepeat)
        assertEquals(3, ebParams.newRepeat)
    }

    @Test
    fun `两段式来源路径拆分确保末级目录名保底`() {
        assertEquals(
            "来源：baidu/english/小灶计划" to "/第一辑",
            splitSourcePathForEllipsis("baidu/english/小灶计划/第一辑")
        )
        assertEquals(
            "来源：baidu/english" to "/第一辑",
            splitSourcePathForEllipsis("baidu/english/第一辑/")
        )
        assertEquals("来源：" to "single-dir", splitSourcePathForEllipsis("single-dir"))
        assertEquals("来源：" to "", splitSourcePathForEllipsis("   "))
    }

    @Test
    fun `来源路径中间省略保留首段与末尾目录名`() {
        assertEquals("english/oxford", formatMiddleEllipsisPath("english/oxford"))
        val longPath = "baidu/english/graded-reading/小灶计划/第一辑"
        val shortened = formatMiddleEllipsisPath(longPath, maxLength = 22)
        assertTrue("应包含首段: $shortened", shortened.startsWith("baidu/…/"))
        assertTrue("应保留末尾目录: $shortened", shortened.endsWith("第一辑"))
        assertTrue("长度应收敛: $shortened", shortened.length < longPath.length)
    }

    @Test
    fun `步进器边界夹紧与编辑器保留只读已播天数并钳制游标上界`() {
        assertEquals(1, clampStepNumber("0", fallback = 3, min = 1, max = 99))
        assertEquals(99, clampStepNumber("999", fallback = 3, min = 1, max = 99))
        assertEquals(3, clampStepNumber("abc", fallback = 3, min = 1, max = 99))
        assertEquals(0, clampStepNumber("-5", fallback = 2, min = 0, max = 99))

        val plan = basePlan(playMode = PlaybackMode.SLIDING_WINDOW, windowAdvance = WindowAdvance.DAILY)
            .copy(windowPlayedDays = 2, advanceEveryNDays = 3)
        val params = PlanModeParams.parse(plan.modeParamsJson)
        val updated = buildUpdatedPlanFromEditor(
            plan = plan,
            initialPlanParams = params,
            name = "滑窗已播天数只读测试",
            targetType = TargetType.FOLDER,
            rangeStart = "1",
            rangeEnd = "10",
            trackIdsInOrder = emptyList(),
            selectedTrackIds = emptySet(),
            mode = PlaybackMode.SLIDING_WINDOW,
            resumeEnabled = false,
            slidingResumeEnabled = true,
            windowSize = "4",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "3",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "30",
            cursor = "99",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1",
            totalTracks = 10
        )
        assertEquals(3, updated.advanceEveryNDays)
        // 只读字段始终沿用库内值
        assertEquals(2, updated.windowPlayedDays)
        // 游标按可播总数 10 钳制到下标 9（第 10 集）
        assertEquals(9, updated.cursorIndex)

        val emptyTracks = buildUpdatedPlanFromEditor(
            plan = updated,
            initialPlanParams = PlanModeParams.parse(updated.modeParamsJson),
            name = "空目录钳制",
            targetType = TargetType.FOLDER,
            rangeStart = "1",
            rangeEnd = "10",
            trackIdsInOrder = emptyList(),
            selectedTrackIds = emptySet(),
            mode = PlaybackMode.SLIDING_WINDOW,
            resumeEnabled = false,
            slidingResumeEnabled = true,
            windowSize = "4",
            stepSize = "1",
            advance = WindowAdvance.DAILY,
            advanceEveryDays = "3",
            oldTrackRepeat = "1",
            newTrackRepeat = "1",
            targetRounds = "3",
            resumeRewindSec = "30",
            cursor = "5",
            dayIndex = "1",
            ebbinghausDailyNew = "1",
            ebbinghausIntervals = "1,2,4",
            ebbinghausReviewRepeat = "1",
            ebbinghausNewRepeat = "1",
            totalTracks = 0
        )
        assertEquals(4, emptyTracks.cursorIndex)
    }

    @Test
    fun `计划库副标包含关联时段数与未排程状态且四种模式对应独立矢量图标`() {
        assertEquals("顺序 · 未排程", planLibrarySubtitle(basePlan(playMode = PlaybackMode.ALL), slotCount = 0))
        assertEquals("顺序 · 续播 · 2处时段", planLibrarySubtitle(basePlan(playMode = PlaybackMode.SEQ_RESUME), slotCount = 2))
        assertEquals("随机 · 1处时段", planLibrarySubtitle(basePlan(playMode = PlaybackMode.SHUFFLE), slotCount = 1))
        assertEquals(
            "滑窗 · 续播 · 3处时段",
            planLibrarySubtitle(
                basePlan(
                    playMode = PlaybackMode.SLIDING_WINDOW,
                    modeParamsJson = """{"resumeEnabled":true}"""
                ),
                slotCount = 3
            )
        )
        assertEquals(
            "滑窗 · 未排程",
            planLibrarySubtitle(
                basePlan(
                    playMode = PlaybackMode.SLIDING_WINDOW,
                    modeParamsJson = """{"resumeEnabled":false}"""
                ),
                slotCount = 0
            )
        )
        val ebSub = planLibrarySubtitle(basePlan(playMode = PlaybackMode.EBBINGHAUS), slotCount = 1)
        assertTrue("艾宾浩斯副标应含学习日与时段数: $ebSub", ebSub.startsWith("艾宾浩斯 · 学习日 ") && ebSub.endsWith(" · 1处时段"))
        val ebUnscheduled = planLibrarySubtitle(basePlan(playMode = PlaybackMode.EBBINGHAUS), slotCount = 0)
        assertTrue("艾宾浩斯未排程应含未排程: $ebUnscheduled", ebUnscheduled.endsWith(" · 未排程"))

        val icons = listOf(
            planModeIcon(PlaybackMode.ALL),
            planModeIcon(PlaybackMode.SLIDING_WINDOW),
            planModeIcon(PlaybackMode.SHUFFLE),
            planModeIcon(PlaybackMode.EBBINGHAUS)
        )
        assertEquals(4, icons.toSet().size)
        assertTrue(icons.none { it == HearthIcons.Book })
    }

    @Test
    fun `换目录或来源即使 id 与 updatedAt 不变也生成不同 versionKey`() {
        val original = basePlan().copy(
            sourceUri = "english/oxford-3",
            source = "LOCAL",
            updatedAt = 123456L
        )
        val samePlan = original.copy()
        val uriChanged = original.copy(sourceUri = "english/oxford-4")
        val sourceChanged = original.copy(source = "NETDISK")

        assertEquals(planEditorVersionKey(original), planEditorVersionKey(samePlan))
        assertFalse(planEditorVersionKey(original) == planEditorVersionKey(uriChanged))
        assertFalse(planEditorVersionKey(original) == planEditorVersionKey(sourceChanged))
    }
}
