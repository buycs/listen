package com.xunting.domain.compiler

import com.xunting.data.db.StepStopType
import com.xunting.data.db.StopType
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class StepStopMappingTest {

    @Test
    fun `soft duration maps to soft stop and uses duration value`() {
        assertEquals(
            StopType.BY_DURATION_SOFT,
            StepStopMapping.toStopType(StepStopType.BY_DURATION)
        )
        assertEquals(
            20,
            StepStopMapping.stopValue(StepStopType.BY_DURATION, repeatCount = 3, durationLimitMin = 20)
        )
        assertEquals(
            20,
            StepStopMapping.maxDurationMin(
                StepStopType.BY_DURATION, durationLimitMin = 20, maxDurationMin = 45
            )
        )
    }

    @Test
    fun `hard duration maps to hard stop without fallback cap`() {
        assertEquals(
            StopType.BY_DURATION_HARD,
            StepStopMapping.toStopType(StepStopType.BY_DURATION_HARD)
        )
        assertEquals(
            15,
            StepStopMapping.stopValue(
                StepStopType.BY_DURATION_HARD, repeatCount = 3, durationLimitMin = 15
            )
        )
        assertNull(
            StepStopMapping.maxDurationMin(
                StepStopType.BY_DURATION_HARD, durationLimitMin = 15, maxDurationMin = 45
            )
        )
    }

    @Test
    fun `total plays keeps repeat count and optional fallback cap`() {
        assertEquals(
            StopType.BY_TOTAL_PLAYS,
            StepStopMapping.toStopType(StepStopType.BY_TOTAL_PLAYS)
        )
        assertEquals(
            12,
            StepStopMapping.stopValue(
                StepStopType.BY_TOTAL_PLAYS, repeatCount = 12, durationLimitMin = 20
            )
        )
        assertEquals(
            45,
            StepStopMapping.maxDurationMin(
                StepStopType.BY_TOTAL_PLAYS, durationLimitMin = 20, maxDurationMin = 45
            )
        )
    }

    @Test
    fun `rounds and per track stop by finite queue`() {
        assertEquals(StopType.BY_ROUNDS, StepStopMapping.toStopType(StepStopType.BY_ROUNDS))
        assertEquals(StopType.BY_ROUNDS, StepStopMapping.toStopType(StepStopType.BY_PER_TRACK))
        assertEquals(
            1,
            StepStopMapping.stopValue(StepStopType.BY_ROUNDS, repeatCount = 4, durationLimitMin = 0)
        )
    }
}
