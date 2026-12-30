package com.xunting.domain.compiler

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class PlanModeParamsTest {

    @Test
    fun `invalid intervals fall back to the default five values`() {
        assertEquals(listOf(1, 2, 4, 7, 15), PlanModeParams.parseIntervals(""))
        assertEquals(listOf(1, 2, 4, 7, 15), PlanModeParams.parseIntervals("abc"))
        assertEquals(listOf(1, 2, 4, 7, 15), PlanModeParams.parseIntervals("0, -1"))
    }

    @Test
    fun `intervals accept commas spaces chinese commas and json arrays`() {
        assertEquals(listOf(1, 3, 7), PlanModeParams.parseIntervals("1, 3，7 3"))
        assertEquals(listOf(2, 5), PlanModeParams.parseIntervals("[2,5]"))
    }

    @Test
    fun `ebbinghaus values are clamped and invalid values never escape`() {
        val params = PlanModeParams.merge(
            existingRaw = """{"dailyNew":3,"intervals":[2,4],"reviewRepeat":2,"newRepeat":3,"gapMs":1200}""",
            dailyNew = 0,
            intervalsRaw = "0, 5, 5, -2",
            reviewRepeat = 0,
            newRepeat = 0
        )
        assertEquals(1, params.dailyNew)
        assertEquals(listOf(5), params.intervals)
        assertEquals(1, params.reviewRepeat)
        assertEquals(1, params.newRepeat)
        assertEquals(1200L, params.gapMs)
    }

    @Test
    fun `repeat values are clamped to one through ten`() {
        assertEquals(1, PlanModeParams.repeat(0))
        assertEquals(10, PlanModeParams.repeat(99))
        assertEquals(4, PlanModeParams.repeat(4))
        assertEquals(2, PlanModeParams.repeat(null, 2))
    }

    @Test
    fun `encoded params round trip through parse`() {
        val params = PlanModeParams.merge(
            existingRaw = null,
            dailyNew = 2,
            intervalsRaw = "1,2,7",
            reviewRepeat = 3,
            newRepeat = 2
        )
        val decoded = PlanModeParams.parse(PlanModeParams.encode(params))
        assertEquals(2, decoded.dailyNew)
        assertEquals(listOf(1, 2, 7), decoded.intervals)
        assertEquals(3, decoded.reviewRepeat)
        assertEquals(2, decoded.newRepeat)
        assertTrue(decoded.gapMs >= 0L)
    }

    @Test
    fun `loopAtEnd and resumeEnabled merge cleanly and default safely for legacy json`() {
        // 旧 JSON 缺省 loopAtEnd 为 true
        assertTrue(PlanModeParams.loopAtEnd("""{"resumeRewindSec":30}"""))
        assertTrue(PlanModeParams.loopAtEnd(null))
        assertEquals(
            false,
            PlanModeParams.isSeqResumeEnabled(com.xunting.data.db.PlaybackMode.ALL, null)
        )
        assertEquals(
            true,
            PlanModeParams.isSeqResumeEnabled(com.xunting.data.db.PlaybackMode.SEQ_RESUME, null)
        )
        val merged = PlanModeParams.merge(
            existingRaw = """{"targetRounds":4,"resumeRewindSec":120}""",
            loopAtEnd = false,
            resumeEnabled = true
        )
        assertEquals(4, merged.targetRounds)
        assertEquals(120, merged.resumeRewindSec)
        assertEquals(false, merged.loopAtEnd)
        assertEquals(true, merged.resumeEnabled)
        assertEquals(
            true,
            PlanModeParams.isSeqResumeEnabled(
                com.xunting.data.db.PlaybackMode.ALL,
                PlanModeParams.encode(merged)
            )
        )
    }

    @Test
    fun `isSlidingResumeEnabled defaults to true and respects explicit false`() {
        assertTrue(PlanModeParams.isSlidingResumeEnabled(null))
        assertTrue(PlanModeParams.isSlidingResumeEnabled(""))
        assertTrue(PlanModeParams.isSlidingResumeEnabled("""{"targetRounds":3}"""))
        assertTrue(PlanModeParams.isSlidingResumeEnabled("invalid-json"))
        assertTrue(PlanModeParams.isSlidingResumeEnabled("""{"resumeEnabled":true}"""))
        assertEquals(false, PlanModeParams.isSlidingResumeEnabled("""{"resumeEnabled":false}"""))

        val turnedOff = PlanModeParams.merge(
            existingRaw = """{"targetRounds":5,"resumeRewindSec":180}""",
            resumeEnabled = false
        )
        assertEquals(5, turnedOff.targetRounds)
        assertEquals(180, turnedOff.resumeRewindSec)
        assertEquals(false, turnedOff.resumeEnabled)
        assertEquals(false, PlanModeParams.isSlidingResumeEnabled(PlanModeParams.encode(turnedOff)))
    }
}
