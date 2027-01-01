package com.xunting.media

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.domain.compiler.PendingDailyAdvance
import com.xunting.domain.compiler.SlidingBreakpointWrite
import com.xunting.domain.compiler.SlidingProgressCommitter
import com.xunting.domain.schedule.SeqResumeState
import com.xunting.domain.schedule.SlidingRoundsEngine
import com.xunting.domain.schedule.SlidingRoundsRuntime
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * 排课手动触发（整段/单步）与闹钟自动推进链路一致性专项单测：
 * - 源码契约：startSlotNow / startStepNow 统一传 manual = false，且保留冷启动防误扣护栏与核心隔离；
 * - 源码契约：自动链路下同步等待落盘、PER_TRIGGER 软/硬停推进不丢失、BY_ROUNDS 单曲完播无 5s 拦截；
 * - 纯逻辑：BY_ROUNDS 短音频（< 5s）完播不漏计、DAILY 跨日幂等提交、SEQ_RESUME 按断点回退续播。
 */
class ManualSlotTriggerAlignmentTest {

    private fun readServiceSource(): String {
        val candidates = listOf(
            File("src/main/java/com/xunting/media/XuntingPlaybackService.kt"),
            File("app/src/main/java/com/xunting/media/XuntingPlaybackService.kt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("找不到 XuntingPlaybackService.kt", file)
        return file!!.readText(Charsets.UTF_8)
    }

    private fun readCompilerSource(): String {
        val candidates = listOf(
            File("src/main/java/com/xunting/domain/compiler/SlotSessionCompiler.kt"),
            File("app/src/main/java/com/xunting/domain/compiler/SlotSessionCompiler.kt")
        )
        val file = candidates.firstOrNull { it.exists() }
        assertNotNull("找不到 SlotSessionCompiler.kt", file)
        return file!!.readText(Charsets.UTF_8)
    }

    private fun extractBlock(src: String, startMarker: String, maxChars: Int = 2000): String {
        val start = src.indexOf(startMarker)
        assertTrue("未找到源码片段：$startMarker", start >= 0)
        return src.substring(start, (start + maxChars).coerceAtMost(src.length))
    }

    @Test
    fun `scheduled alarm and manual slot or step entries all pass manual false`() {
        val serviceSrc = readServiceSource()
        val compilerSrc = readCompilerSource()

        val alarmBlock = extractBlock(serviceSrc, "ACTION_START_SLOT -> {", maxChars = 900)
        assertTrue(
            "闹钟触发分支必须传 manual = false",
            alarmBlock.contains("launchSession(slotId, stepId = null, manual = false)")
        )

        val startSlotBlock = extractBlock(serviceSrc, "fun startSlotNow(slotId: Long)", maxChars = 220)
        assertTrue(
            "startSlotNow 必须传 manual = false",
            startSlotBlock.contains("launchSession(slotId, stepId = null, manual = false)")
        )
        assertFalse(
            "startSlotNow 不得再传 manual = true",
            startSlotBlock.contains("manual = true")
        )

        val startStepBlock = extractBlock(serviceSrc, "fun startStepNow(slotId: Long, stepId: Long)", maxChars = 220)
        assertTrue(
            "startStepNow 必须传 manual = false 且保留 stepId",
            startStepBlock.contains("launchSession(slotId, stepId, manual = false)")
        )
        assertFalse(
            "startStepNow 不得再传 manual = true",
            startStepBlock.contains("manual = true")
        )

        val internalBlock = extractBlock(serviceSrc, "private suspend fun startSlotNowInternal(", maxChars = 700)
        assertTrue(
            "startSlotNowInternal 必须向编译器传递 onlyStepId = stepId",
            internalBlock.contains("onlyStepId = stepId")
        )
        assertTrue(
            "SlotSessionCompiler 必须保留 onlyStepId 单步过滤",
            compilerSrc.contains(".filter { onlyStepId == null || it.id == onlyStepId }")
        )
    }

    @Test
    fun `cold start guard ebbinghaus commit and library isolation stay intact`() {
        val serviceSrc = readServiceSource()

        val restoreBlock = extractBlock(serviceSrc, "if (staleSnapshot && freshSession != null)", maxChars = 800)
        assertTrue(
            "冷启动过期快照重编必须保留 restoredManual = true 防误扣护栏",
            restoreBlock.contains("restoredManual = true")
        )
        assertTrue(
            "冷启动恢复必须保留 activeSlotManual = restoredManual",
            serviceSrc.contains("activeSlotManual = restoredManual")
        )

        assertTrue(
            "艾宾浩斯必须保留 35s 播放累计达标判定",
            serviceSrc.contains("EbbinghausCommitPolicy.shouldCommitOnProgress(")
        )
        assertTrue(
            "艾宾浩斯必须保留整步自然播完达标判定",
            serviceSrc.contains("EbbinghausCommitPolicy.shouldCommitOnNaturalStepEnd(")
        )

        val playFolderBlock = extractBlock(serviceSrc, "fun playFolder(folderId: Long", maxChars = 3900)
        assertTrue(
            "资源库 playFolder 必须调用 clearSlotSession() 隔离时间槽进度",
            playFolderBlock.contains("clearSlotSession()")
        )
        assertTrue(
            "资源库 playFolder 必须清空 activePlan",
            playFolderBlock.contains("activePlan = null")
        )
    }

    @Test
    fun `automatic path awaits db write keeps per trigger completion and skips daily gate`() {
        val serviceSrc = readServiceSource()

        val awaitBlock = extractBlock(serviceSrc, "private suspend fun persistActiveSlotProgressAwait(", maxChars = 1400)
        assertTrue(
            "自动链路下 persistActiveSlotProgressAwait 必须挂起等待 writeActiveSlotProgressToDb",
            awaitBlock.contains("withContext(Dispatchers.IO)") &&
                awaitBlock.contains("writeActiveSlotProgressToDb(")
        )

        val softStopBlock = extractBlock(serviceSrc, "if (softStopWaitingTrackEnd)", maxChars = 500)
        assertTrue(
            "软停止到点必须调用 persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)",
            softStopBlock.contains("persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)")
        )

        val fadeOutBlock = extractBlock(serviceSrc, "private fun triggerStepFadeOutAndAdvance()", maxChars = 600)
        assertTrue(
            "硬停止/防拖堂/安全上限必须调用 persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)",
            fadeOutBlock.contains("persistActiveSlotProgress(naturalEnd = false, stepCompleted = true)")
        )

        val writeBlock = extractBlock(serviceSrc, "WindowAdvance.PER_TRIGGER -> {", maxChars = 2000)
        assertTrue(
            "PER_TRIGGER 必须在 stepCompleted 分支内乐观锁推进 cursorIndex",
            writeBlock.contains("if (stepCompleted)") &&
                writeBlock.contains("cursorIndex = nextCursor")
        )

        val trackEndedBlock = extractBlock(serviceSrc, "if (binding != null && isSlidingByRounds(binding))", maxChars = 900)
        assertTrue(
            "自动链路下单曲完播必须直接进入 persistSlidingByRoundsProgress(..., completedUnit = true)",
            trackEndedBlock.contains("if (!activeSlotManual || finishedUnit.sourceStepId in manualEffectiveStepIds)") &&
                trackEndedBlock.contains("completedUnit = true")
        )

        val dailyBlock = extractBlock(serviceSrc, "private fun commitPendingDailyAdvanceIfNeeded(", maxChars = 350)
        assertTrue(
            "自动链路下 commitPendingDailyAdvanceIfNeeded 仅拦截 activeSlotManual",
            dailyBlock.contains("if (binding == null || activeSlotManual) return")
        )
    }

    @Test
    fun `by rounds short tracks below 5s still count every completed round and advance window`() {
        val tracks = listOf(
            TrackEntity(id = 1L, folderId = 10L, title = "S1", fileName = "s1.mp3", durationMs = 2_000L),
            TrackEntity(id = 2L, folderId = 10L, title = "S2", fileName = "s2.mp3", durationMs = 2_000L),
            TrackEntity(id = 3L, folderId = 10L, title = "S3", fileName = "s3.mp3", durationMs = 2_000L)
        )
        val plan = ListeningPlanEntity(
            id = 7L,
            name = "短音频遍数测试",
            sourceUri = "phonics/short",
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowSize = 1,
            stepSize = 1,
            windowAdvance = WindowAdvance.BY_ROUNDS,
            cursorIndex = 0,
            positionMs = 0L,
            modeParamsJson = """{"targetRounds":2,"slidingResumeEnabled":true}"""
        )
        val step = ScheduleStepEntity(
            slotId = 1L,
            orderIndex = 0,
            planId = plan.id,
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 2
        )

        val comp = SlidingRoundsEngine.compose(
            plan = plan,
            step = step,
            tracks = tracks,
            runtime = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 0, windowCursorIndex = 0)
        )
        assertNotNull(comp)
        assertEquals(2, comp!!.marks.size)

        // 第 1 遍短音频（2s < 5s）自然播完：必须递增 currentRound 到 1，不提前滑窗
        val firstDecision = SlidingProgressCommitter.shouldWrite(
            dbPlan = plan,
            pending = null,
            breakpoint = SlidingBreakpointWrite(
                mark = comp.marks[0],
                positionMs = 2_000L,
                durationMs = 2_000L,
                completedUnit = true
            ),
            expectedWindowAdvance = WindowAdvance.BY_ROUNDS,
            expectedWindowSize = 1,
            expectedStepSize = 1,
            existingRuntime = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 0, windowCursorIndex = 0),
            totalTracks = tracks.size,
            allowRoundSettlement = true
        )
        assertNotNull(firstDecision)
        assertEquals(0, firstDecision!!.cursorIndex)
        assertEquals(1, firstDecision.runtime?.currentRound)
        assertEquals(0L, firstDecision.positionMs)
        assertTrue(firstDecision.settledWindowLastTrack)

        // 第 2 遍短音频（2s < 5s）自然播完：满 2 遍推进 cursorIndex 到 1，并归零 currentRound
        val secondDecision = SlidingProgressCommitter.shouldWrite(
            dbPlan = plan.copy(cursorIndex = firstDecision.cursorIndex, positionMs = firstDecision.positionMs),
            pending = null,
            breakpoint = SlidingBreakpointWrite(
                mark = comp.marks[1],
                positionMs = 2_000L,
                durationMs = 2_000L,
                completedUnit = true
            ),
            expectedWindowAdvance = WindowAdvance.BY_ROUNDS,
            expectedWindowSize = 1,
            expectedStepSize = 1,
            existingRuntime = firstDecision.runtime,
            totalTracks = tracks.size,
            allowRoundSettlement = true
        )
        assertNotNull(secondDecision)
        assertEquals(1, secondDecision!!.cursorIndex)
        assertEquals(0, secondDecision.runtime?.currentRound)
        assertEquals(1, secondDecision.runtime?.windowCursorIndex)
        assertTrue(secondDecision.settledWindowLastTrack)
    }

    @Test
    fun `daily advance is idempotent and seq resume keeps rewound breakpoint`() {
        val dbPlan = ListeningPlanEntity(
            id = 9L,
            name = "按日滑窗幂等测试",
            sourceUri = "stories/daily",
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowSize = 2,
            stepSize = 1,
            windowAdvance = WindowAdvance.DAILY,
            windowPlayedDays = 1,
            advanceEveryNDays = 1,
            cursorIndex = 1,
            lastPlayedDate = "2026-12-31"
        )
        val pending = PendingDailyAdvance(
            planId = dbPlan.id,
            targetCursorIndex = 2,
            targetWindowPlayedDays = 1,
            targetLastPlayedDate = "2027-01-01",
            windowChanged = true,
            baseCursorIndex = 1,
            baseLastPlayedDate = "2026-12-31",
            baseWindowPlayedDays = 1
        )

        val first = SlidingProgressCommitter.shouldWrite(
            dbPlan = dbPlan,
            pending = pending,
            breakpoint = null
        )
        assertNotNull(first)
        assertEquals(2, first!!.cursorIndex)
        assertEquals("2027-01-01", first.lastPlayedDate)

        // 同日再次提交必须幂等跳过
        val second = SlidingProgressCommitter.shouldWrite(
            dbPlan = dbPlan.copy(
                cursorIndex = first.cursorIndex,
                positionMs = first.positionMs,
                windowPlayedDays = first.windowPlayedDays,
                lastPlayedDate = first.lastPlayedDate
            ),
            pending = pending,
            breakpoint = null
        )
        assertNull(second)

        // SEQ_RESUME 断点续播：按回退秒数从当前集断点续播，不重置回第 1 首
        val (startIdx, startPosMs) = SeqResumeState.resolveStartState(
            cursorIndex = 3,
            positionMs = 45_000L,
            totalTracks = 10,
            rewindMs = 3_000L
        )
        assertEquals(3, startIdx)
        assertEquals(42_000L, startPosMs)
    }
}
