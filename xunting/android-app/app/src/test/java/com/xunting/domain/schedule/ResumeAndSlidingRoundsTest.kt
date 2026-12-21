package com.xunting.domain.schedule

import com.xunting.data.db.ListeningPlanEntity
import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.TrackEntity
import com.xunting.data.db.WindowAdvance
import com.xunting.data.db.XuntingBackupPayload
import com.xunting.domain.compiler.ModeParams
import com.xunting.domain.compiler.PlanModeParams
import com.xunting.domain.compiler.PlanTrackComposer
import com.xunting.media.TempPauseController
import kotlinx.serialization.json.Json
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * 覆盖本轮三模块核心边界：
 * 1. SEQ_RESUME 非 0 下标切片与计划级 3~600 秒回退；
 * 2. 高水位防倒退（10 分钟回退短听不倒退 + 手动 seek/切歌重置）；
 * 3. 临时暂停到期固定回退 3 秒，不受计划 10 分钟回退影响；
 * 4. 滑窗「遍数（BY_ROUNDS）」跨场跨天不清零、满遍推进并无缝接下一组、10 秒手动试听不改进度；
 * 5. modeParamsJson 局部合并不断丢字段 + 老版 v3 备份反序列化自动回落默认值。
 */
class ResumeAndSlidingRoundsTest {

    private fun track(id: Long, durationMs: Long = 180_000L) = TrackEntity(
        id = id,
        folderId = 1,
        title = "第${id + 1}集",
        fileName = "t$id.mp3",
        localPath = "/sdcard/Xunting/t$id.mp3",
        sortOrder = id.toInt(),
        durationMs = durationMs
    )

    private val tracks = (0 until 10).map { track(it.toLong()) }

    @Test
    fun `seq resume non-zero cursor slices correctly with custom 10min rewind and clamps at zero`() {
        val paramsJson = PlanModeParams.encode(ModeParams(resumeRewindSec = 600))
        val plan = ListeningPlanEntity(
            id = 1,
            name = "章节书",
            sourceUri = "book",
            playMode = PlaybackMode.SEQ_RESUME,
            cursorIndex = 4,
            positionMs = 1_200_000L, // 20:00
            modeParamsJson = paramsJson
        )
        val step = ScheduleStepEntity(id = 10, slotId = 1, orderIndex = 0, planId = 1, stopType = StepStopType.BY_DURATION, durationLimitMin = 30)

        val composed = PlanTrackComposer.compose(plan, step, tracks)!!
        assertEquals(4, composed.startIndex)
        // 20:00 - 10:00 = 10:00 (600_000ms)
        assertEquals(600_000L, composed.startPositionMs)
        assertEquals(1_200_000L, composed.originPositionMs)

        // 模拟 SlotSessionCompiler 切片起播与 trackIndexOffset 偏移换算
        val sliced = composed.tracks.drop(composed.startIndex)
        assertEquals(6, sliced.size)
        assertEquals(4L, sliced.first().id)
        val queueIndex = 0
        val absoluteIndex = queueIndex + composed.startIndex
        assertEquals(4, absoluteIndex)

        // 断点小于回退时长时安全钳制到 0ms，绝不跨曲退回第 3 集
        val nearStart = SeqResumeState.resolveStartState(cursorIndex = 4, positionMs = 180_000L, totalTracks = 10, rewindMs = 600_000L)
        assertEquals(4 to 0L, nearStart)
    }

    @Test
    fun `high water mark prevents regression after 10min rewind and resets on manual seek or track switch`() {
        val tracker = ResumeHighWaterTracker()
        val key = "step10#0"
        // 早场播到 20:00（1_200_000ms），晚场回退 10 分钟从 10:00 起播
        tracker.init(key, 1_200_000L)

        // 心跳 10:15、听了 6 分钟停在 16:00：落库必须保持 20:00 绝不倒退
        assertEquals(1_200_000L, tracker.resolvePositionToSave(key, 615_000L))
        assertEquals(1_200_000L, tracker.resolvePositionToSave(key, 960_000L))

        // 播过 20:00 来到 22:00：高水位正常抬升
        assertEquals(1_320_000L, tracker.resolvePositionToSave(key, 1_320_000L))

        // 用户显式拖动进度条回到 05:00：高水位重置，尊重主动回拖
        tracker.resetOnManualSeek(key, 300_000L)
        assertEquals(300_000L, tracker.resolvePositionToSave(key, 300_000L))

        // 自然切到下一首：高水位切换到新曲目
        val nextKey = "step10#1"
        assertEquals(15_000L, tracker.resolvePositionToSave(nextKey, 15_000L))
    }

    @Test
    fun `temp pause resume always rewinds fixed 3 seconds regardless of plan 10min rewind`() {
        // 即使计划配置了 600 秒回退，临时暂停到期恢复依然固定回退 3 秒
        assertEquals(597_000L, TempPauseController.computeResumePositionMs(600_000L))
        assertEquals(0L, TempPauseController.computeResumePositionMs(1_500L))
        assertEquals(3_000L, TempPauseController.RESUME_REWIND_MS)
    }

    @Test
    fun `sliding window BY_ROUNDS resumes across sessions and seamlessly advances to next window after target rounds`() {
        // 窗口大小 2、步进 1、目标 2 遍、回退 30 秒
        val plan = ListeningPlanEntity(
            id = 5,
            name = "精听滑窗",
            sourceUri = "audio",
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowSize = 2,
            stepSize = 1,
            windowAdvance = WindowAdvance.BY_ROUNDS,
            cursorIndex = 0,
            positionMs = 60_000L,
            modeParamsJson = PlanModeParams.encode(ModeParams(targetRounds = 2, resumeRewindSec = 30))
        )
        // 假设上次跨天停在第 2 遍（currentRound = 1）的第 2 首（trackIndexInWindow = 1，即 t1）的 01:00 处
        val runtime = SlidingRoundsRuntime(currentRound = 1, trackIndexInWindow = 1)
        val step = ScheduleStepEntity(
            id = 20,
            slotId = 1,
            orderIndex = 0,
            planId = 5,
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 4
        )

        val comp = SlidingRoundsEngine.compose(plan, step, tracks, runtime)!!

        // 首曲应严格接力上次的 t1，且按 30 秒回退：60s -> 30s，原始高水位 60s
        assertEquals(30_000L, comp.startPositionMs)
        assertEquals(60_000L, comp.originPositionMs)
        // t1 播完即满第 2 遍 -> 自动推进到窗口 [1, 2] 第 1 遍(t1, t2) -> 第 2 遍(t1)
        assertEquals(listOf(1L, 1L, 2L, 1L), comp.tracks.map { it.id })

        // 验证第 0 个单元（旧窗末曲）的锚点：当前 (cursor=0, round=1, idx=1) -> 播完推进 (cursor=1, round=0, idx=0)
        val m0 = comp.marks[0]
        assertEquals(0, m0.cursorIndex)
        assertEquals(1, m0.currentRound)
        assertEquals(1, m0.trackIndexInWindow)
        assertEquals(1, m0.nextCursorIndex)
        assertEquals(0, m0.nextRound)
        assertEquals(0, m0.nextTrackIndexInWindow)

        // 验证第 1 个单元已无缝进入新窗口 [1, 2] 第 1 遍第 0 首
        val m1 = comp.marks[1]
        assertEquals(1, m1.cursorIndex)
        assertEquals(0, m1.currentRound)
        assertEquals(0, m1.trackIndexInWindow)
        assertEquals(1, m1.nextCursorIndex)
        assertEquals(0, m1.nextRound)
        assertEquals(1, m1.nextTrackIndexInWindow)

        // 验证 10 秒手动试听（effective = false）不推进遍数也不覆写断点
        assertNull(
            ManualReplayProgressPolicy.settleSlidingByRounds(
                activeSlotId = 1L,
                isManualSession = true,
                effective = false,
                mark = m0,
                positionMs = 10_000L,
                durationMs = 180_000L,
                completedUnit = false
            )
        )
        // 达到有效门槛（effective = true）且播完当前单元 -> 准确落盘推进到新窗口 (1, 0, 0)
        val settled = ManualReplayProgressPolicy.settleSlidingByRounds(
            activeSlotId = 1L,
            isManualSession = true,
            effective = true,
            mark = m0,
            positionMs = 180_000L,
            durationMs = 180_000L,
            completedUnit = true
        )!!
        assertEquals(1, settled.cursorIndex)
        assertEquals(0L, settled.positionMs)
        assertEquals(0, settled.runtime.currentRound)
        assertEquals(0, settled.runtime.trackIndexInWindow)
    }

    @Test
    fun `modeParamsJson partial merge preserves unrelated fields and v3 backup falls back to defaults`() {
        val initial = PlanModeParams.encode(
            ModeParams(
                targetRounds = 5,
                resumeRewindSec = 180,
                dailyNew = 2,
                intervals = listOf(1, 3, 7),
                reviewRepeat = 2,
                newRepeat = 4
            )
        )
        // 仅局部更新 resumeRewindSec，艾宾浩斯参数和 targetRounds 绝不丢失
        val afterPartialJson = PlanModeParams.mergeJson(initial, """{"resumeRewindSec":300}""")
        assertEquals(5, afterPartialJson.targetRounds)
        assertEquals(300, afterPartialJson.resumeRewindSec)
        assertEquals(2, afterPartialJson.dailyNew)
        assertEquals(listOf(1, 3, 7), afterPartialJson.intervals)
        assertEquals(4, afterPartialJson.newRepeat)

        // 老版 v3 备份（modeParamsJson 不含 targetRounds / resumeRewindSec）自动回落默认值，且 schemaVersion 保持 3
        assertEquals(3, XuntingBackupPayload.CURRENT_SCHEMA_VERSION)
        val legacyBackupJson = """
            {
              "schemaVersion": 3,
              "plans": [
                {
                  "id": 1,
                  "name": "老计划",
                  "sourceUri": "root",
                  "playMode": "SLIDING_WINDOW",
                  "modeParamsJson": "{\"dailyNew\":2}"
                }
              ]
            }
        """.trimIndent()
        val parsed = Json { ignoreUnknownKeys = true }.decodeFromString<XuntingBackupPayload>(legacyBackupJson)
        val restoredParams = PlanModeParams.parse(parsed.plans.single().modeParamsJson)
        assertEquals(1, restoredParams.targetRounds)
        assertEquals(3, restoredParams.resumeRewindSec)
        assertEquals(2, restoredParams.dailyNew)
        assertTrue(PlanBinding.applyPlanEdit(parsed.plans.single(), parsed.plans.single().copy(windowSize = 4)).positionMs == 0L)
    }

    @Test
    fun `unified sliding window runtime v2 resumes mid-window across all non-rounds modes and resets on window shift`() {
        val eighteenTracks = (0 until 18).map { track(it.toLong(), durationMs = 60_000L) }
        val step = ScheduleStepEntity(
            id = 30,
            slotId = 2,
            orderIndex = 1,
            planId = 9,
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 4
        )
        listOf(WindowAdvance.DAILY, WindowAdvance.PER_TRIGGER, WindowAdvance.MANUAL).forEach { adv ->
            val plan = ListeningPlanEntity(
                id = 9,
                name = "18首大窗",
                sourceUri = "big",
                playMode = PlaybackMode.SLIDING_WINDOW,
                windowSize = 18,
                stepSize = 1,
                windowAdvance = adv,
                cursorIndex = 0,
                positionMs = 45_000L,
                modeParamsJson = PlanModeParams.encode(ModeParams(resumeRewindSec = 10))
            )
            // 早场播完 15 首停在第 16 首（下标 15）45s -> 下午从第 16 首回退 10s（35s）续播，播完 17 后同窗折返 0、1
            val rt = SlidingRoundsRuntime(v = 2, currentRound = 0, trackIndexInWindow = 15, windowCursorIndex = 0)
            val comp = SlidingRoundsEngine.compose(plan, step, eighteenTracks, rt)!!
            assertEquals(listOf(15L, 16L, 17L, 0L), comp.tracks.map { it.id })
            assertEquals(35_000L, comp.startPositionMs)
            assertEquals(45_000L, comp.originPositionMs)
            // 同窗循环，不提前推进 cursorIndex
            assertTrue(comp.marks.all { it.cursorIndex == 0 && it.nextCursorIndex == 0 })

            // 当窗口推进到 cursorIndex = 1，windowCursorIndex = 0 与之不匹配 -> 自动归零从新窗第 0 首 00:00 开播
            val shifted = SlidingRoundsEngine.compose(plan.copy(cursorIndex = 1), step, eighteenTracks, rt)!!
            assertEquals(1L, shifted.tracks.first().id)
            assertEquals(0L, shifted.startPositionMs)
            assertEquals(0L, shifted.originPositionMs)
        }
    }

    @Test
    fun `sliding rounds v1 legacy json decodes cleanly and BY_PER_TRACK repeats each track consecutively`() {
        val legacyV1 = SlidingRoundsCodec.decode("""{"v":1,"currentRound":1,"trackIndexInWindow":2}""")
        assertEquals(1, legacyV1.currentRound)
        assertEquals(2, legacyV1.trackIndexInWindow)
        assertNull(legacyV1.windowCursorIndex)

        val plan = ListeningPlanEntity(
            id = 12,
            name = "每首连播",
            sourceUri = "per",
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowSize = 2,
            stepSize = 1,
            windowAdvance = WindowAdvance.DAILY,
            cursorIndex = 0
        )
        val step = ScheduleStepEntity(
            id = 40,
            slotId = 1,
            orderIndex = 0,
            planId = 12,
            stopType = StepStopType.BY_PER_TRACK,
            repeatCount = 2
        )
        val comp = SlidingRoundsEngine.compose(plan, step, tracks, SlidingRoundsRuntime())!!
        assertEquals(listOf(0L, 0L, 1L, 1L), comp.tracks.map { it.id })
        // 第 0 首的第 1 遍播完仍停留在下标 0，第 2 遍播完才推进到下标 1
        assertEquals(0, comp.marks[0].nextTrackIndexInWindow)
        assertEquals(1, comp.marks[1].nextTrackIndexInWindow)
    }

    @Test
    fun `sliding window resumeEnabled false starts from window head while preserving BY_ROUNDS full-round counting`() {
        val plan = ListeningPlanEntity(
            id = 15,
            name = "滑窗关续播",
            sourceUri = "no-resume",
            playMode = PlaybackMode.SLIDING_WINDOW,
            windowSize = 2,
            stepSize = 1,
            windowAdvance = WindowAdvance.BY_ROUNDS,
            cursorIndex = 0,
            positionMs = 90_000L,
            modeParamsJson = PlanModeParams.encode(
                ModeParams(targetRounds = 2, resumeRewindSec = 30, resumeEnabled = false)
            )
        )
        // 已有第 1 遍完成（currentRound = 1），并残留窗内第 2 首（trackIndexInWindow = 1）与 90s 断点
        val runtime = SlidingRoundsRuntime(v = 2, currentRound = 1, trackIndexInWindow = 1, windowCursorIndex = 0)
        val step = ScheduleStepEntity(
            id = 50,
            slotId = 1,
            orderIndex = 0,
            planId = 15,
            stopType = StepStopType.BY_TOTAL_PLAYS,
            repeatCount = 2
        )

        val comp = SlidingRoundsEngine.compose(plan, step, tracks, runtime)!!
        // 关闭续播：忽略 trackIndexInWindow=1 与 positionMs=90s，固定从窗首 t0 的 00:00 起播，且保留 currentRound=1
        assertEquals(0L, comp.startPositionMs)
        assertEquals(0L, comp.originPositionMs)
        assertEquals(listOf(0L, 1L), comp.tracks.map { it.id })
        assertEquals(1, comp.marks[0].currentRound)
        assertEquals(0, comp.marks[0].trackIndexInWindow)

        // 中途停在半遍（第 0 首播完但未满整遍） -> 不结算、不记断点
        assertEquals(false, SlidingRoundsEngine.isFullRoundCompletion(comp.marks[0]))
        assertNull(
            ManualReplayProgressPolicy.settleSlidingByRounds(
                activeSlotId = 1L,
                isManualSession = true,
                effective = true,
                mark = comp.marks[0],
                positionMs = 45_000L,
                durationMs = 180_000L,
                completedUnit = false,
                resumeEnabled = false
            )
        )
        assertNull(
            ManualReplayProgressPolicy.settleSlidingByRounds(
                activeSlotId = 1L,
                isManualSession = true,
                effective = true,
                mark = comp.marks[0],
                positionMs = 180_000L,
                durationMs = 180_000L,
                completedUnit = true,
                resumeEnabled = false
            )
        )

        // 完整播完第 2 遍末曲（t1） -> 满足 isFullRoundCompletion，推进到下一窗口 cursor=1 并归零窗内进度
        assertTrue(SlidingRoundsEngine.isFullRoundCompletion(comp.marks[1]))
        val settled = ManualReplayProgressPolicy.settleSlidingByRounds(
            activeSlotId = 1L,
            isManualSession = true,
            effective = true,
            mark = comp.marks[1],
            positionMs = 180_000L,
            durationMs = 180_000L,
            completedUnit = true,
            resumeEnabled = false
        )!!
        assertEquals(1, settled.cursorIndex)
        assertEquals(0L, settled.positionMs)
        assertEquals(0, settled.runtime.currentRound)
        assertEquals(0, settled.runtime.trackIndexInWindow)
        assertEquals(1, settled.runtime.windowCursorIndex)
    }
}
