package com.xunting.domain.compiler

import com.xunting.data.db.PlaybackMode
import com.xunting.data.db.ScheduleStepEntity
import com.xunting.data.db.StepStopType
import com.xunting.data.db.StopType
import com.xunting.data.db.WindowAdvance
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ContinueDailyPolicyTest {

    @Test
    fun `same day snapshot is fresh`() {
        assertTrue(ContinueDailyPolicy.isFresh("2026-12-13", "2026-12-13"))
    }

    @Test
    fun `cross day snapshot is stale`() {
        assertFalse(ContinueDailyPolicy.isFresh("2026-12-12", "2026-12-13"))
    }

    @Test
    fun `missing snapshot date is stale`() {
        assertFalse(ContinueDailyPolicy.isFresh(null, "2026-12-13"))
    }

    @Test
    fun `continue daily is eligible only for sliding window daily mode`() {
        assertTrue(ContinueDailyPolicy.eligible(true, PlaybackMode.SLIDING_WINDOW, WindowAdvance.DAILY))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.SLIDING_WINDOW, WindowAdvance.PER_TRIGGER))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.SLIDING_WINDOW, WindowAdvance.BY_ROUNDS))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.SLIDING_WINDOW, WindowAdvance.MANUAL))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.ALL, WindowAdvance.DAILY))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.SHUFFLE, WindowAdvance.DAILY))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.EBBINGHAUS, WindowAdvance.DAILY))
        assertFalse(ContinueDailyPolicy.eligible(true, PlaybackMode.SEQ_RESUME, WindowAdvance.DAILY))
    }

    @Test
    fun `disabled continue daily is not eligible`() {
        assertFalse(ContinueDailyPolicy.eligible(false, PlaybackMode.SLIDING_WINDOW, WindowAdvance.DAILY))
    }

    @Test
    fun `should restore only fresh eligible non empty snapshot`() {
        assertTrue(
            ContinueDailyPolicy.shouldRestore(
                true, PlaybackMode.SLIDING_WINDOW, "2026-12-13", "2026-12-13", 3, WindowAdvance.DAILY
            )
        )
        assertFalse(
            ContinueDailyPolicy.shouldRestore(
                true, PlaybackMode.SLIDING_WINDOW, "2026-12-12", "2026-12-13", 3, WindowAdvance.DAILY
            )
        )
        assertFalse(
            ContinueDailyPolicy.shouldRestore(
                true, PlaybackMode.SLIDING_WINDOW, "2026-12-13", "2026-12-13", 3, WindowAdvance.PER_TRIGGER
            )
        )
        assertFalse(
            ContinueDailyPolicy.shouldRestore(
                true, PlaybackMode.ALL, "2026-12-13", "2026-12-13", 3, WindowAdvance.DAILY
            )
        )
        assertFalse(
            ContinueDailyPolicy.shouldRestore(
                true, PlaybackMode.SLIDING_WINDOW, "2026-12-13", "2026-12-13", 0, WindowAdvance.DAILY
            )
        )
    }

    @Test
    fun `remapAndAppend remaps evening step params rewinds first breakpoint and appends evening queue`() {
        val morningTail = listOf(
            CompiledPlayUnit(
                trackId = 2L,
                folderId = 10L,
                title = "早场尾巴1",
                folderName = "英文",
                durationMs = 300_000L,
                speed = 1.0f,
                gapAfterMs = 0L,
                startPositionMs = 120_000L,
                stepOrder = 0,
                sourceStepId = 101L,
                stopType = StopType.BY_DURATION_SOFT,
                stopValue = 15
            ),
            CompiledPlayUnit(
                trackId = 3L,
                folderId = 10L,
                title = "早场尾巴2",
                folderName = "英文",
                durationMs = 300_000L,
                speed = 1.0f,
                gapAfterMs = 0L,
                startPositionMs = 0L,
                stepOrder = 0,
                sourceStepId = 101L,
                stopType = StopType.BY_DURATION_SOFT,
                stopValue = 15
            )
        )
        val eveningLoop = listOf(
            CompiledPlayUnit(
                trackId = 1L,
                folderId = 10L,
                title = "晚场循环1",
                folderName = "英文",
                durationMs = 300_000L,
                speed = 1.25f,
                stepOrder = 2,
                sourceStepId = 202L,
                stopType = StopType.BY_DURATION_HARD,
                stopValue = 30
            ),
            CompiledPlayUnit(
                trackId = 2L,
                folderId = 10L,
                title = "晚场循环2",
                folderName = "英文",
                durationMs = 300_000L,
                speed = 1.25f,
                stepOrder = 2,
                sourceStepId = 202L,
                stopType = StopType.BY_DURATION_HARD,
                stopValue = 30
            )
        )
        val eveningStep = ScheduleStepEntity(
            id = 202L,
            slotId = 2L,
            orderIndex = 2,
            planId = 1L,
            stopType = StepStopType.BY_DURATION_HARD,
            durationLimitMin = 30,
            speed = 1.25f
        )

        val merged = ContinueDailyComposer.remapAndAppend(
            restoredUnits = morningTail,
            tailUnits = eveningLoop,
            step = eveningStep,
            folderDefaultSpeed = 1.0f,
            stepParams = ModeParams(gapMs = 1_000L),
            resumeRewindMs = 30_000L
        )

        // 先播完早场 2 首尾巴，再无缝续接晚场 2 首循环
        assertEquals(listOf(2L, 3L, 1L, 2L), merged.units.map { it.trackId })
        // 全部重映射为晚场 stepId / stopType / stopValue / speed / gapAfterMs
        assertTrue(merged.units.all { it.sourceStepId == 202L })
        assertTrue(merged.units.all { it.stopType == StopType.BY_DURATION_HARD && it.stopValue == 30 })
        assertEquals(1.25f, merged.units[0].speed, 0.001f)
        assertEquals(1_000L, merged.units[0].gapAfterMs)
        // 首单元按 30 秒回退：120s -> 90s，并保留 120s 原始高水位
        assertEquals(90_000L, merged.units[0].startPositionMs)
        assertEquals(120_000L, merged.originFirstPositionMs)
        assertEquals(0L, merged.units[1].startPositionMs)
        assertEquals(0L, merged.units[2].startPositionMs)
    }

    @Test
    fun `remapAndAppend remaps roleIdsJson from morning step to evening step`() {
        val morningTail = listOf(
            CompiledPlayUnit(
                trackId = 10L,
                folderId = 1L,
                title = "早场残留1",
                folderName = "英文",
                durationMs = 180_000L,
                startPositionMs = 40_000L,
                stepOrder = 0,
                sourceStepId = 101L,
                roleIdsJson = """["r_kid_a"]"""
            ),
            CompiledPlayUnit(
                trackId = 11L,
                folderId = 1L,
                title = "早场残留2",
                folderName = "英文",
                durationMs = 180_000L,
                stepOrder = 0,
                sourceStepId = 101L,
                roleIdsJson = """["r_kid_a"]"""
            )
        )
        val eveningLoop = listOf(
            CompiledPlayUnit(
                trackId = 12L,
                folderId = 1L,
                title = "晚场循环1",
                folderName = "英文",
                durationMs = 180_000L,
                stepOrder = 1,
                sourceStepId = 202L,
                roleIdsJson = """["r_kid_b"]"""
            )
        )
        val eveningStep = ScheduleStepEntity(
            id = 202L,
            slotId = 2L,
            orderIndex = 1,
            planId = 1L,
            stopType = StepStopType.BY_DURATION,
            durationLimitMin = 20,
            roleIdsJson = """["r_kid_b"]"""
        )

        val merged = ContinueDailyComposer.remapAndAppend(
            restoredUnits = morningTail,
            tailUnits = eveningLoop,
            step = eveningStep,
            folderDefaultSpeed = 1.0f,
            stepParams = ModeParams(),
            resumeRewindMs = 3_000L
        )

        assertEquals(3, merged.units.size)
        // 早场接力尾巴与晚场循环队列必须全部归属晚场角色 r_kid_b，不再残留早场 r_kid_a
        assertTrue(merged.units.all { it.roleIdsJson == """["r_kid_b"]""" })
    }
}

class ContinueDailyCodecTest {

    private fun unit(id: Long) = CompiledPlayUnit(
        trackId = id,
        folderId = 7L,
        title = "曲目$id",
        folderName = "测试目录",
        localPath = "/sdcard/Xunting/$id.mp3",
        durationMs = 60_000L,
        speed = 1.25f,
        gapAfterMs = 1_500L,
        startPositionMs = 2_000L,
        stepOrder = 3,
        sourceStepId = 9L,
        stopType = StopType.BY_DURATION_HARD,
        stopValue = 20,
        maxDurationMin = null
    )

    @Test
    fun `snapshot units survive encode and decode`() {
        val units = listOf(unit(1L), unit(2L))
        val decoded = ContinueDailyCodec.decode(ContinueDailyCodec.encode(units))!!
        assertEquals(units, decoded)
        assertEquals(1_500L, decoded[0].gapAfterMs)
        assertEquals(1.25f, decoded[1].speed)
        assertEquals(StopType.BY_DURATION_HARD, decoded[0].stopType)
    }

    @Test
    fun `invalid snapshot json decodes to null`() {
        assertNull(ContinueDailyCodec.decode("{not-json"))
    }

    @Test
    fun `empty snapshot decodes to null`() {
        assertNull(ContinueDailyCodec.decode("[]"))
    }
}
