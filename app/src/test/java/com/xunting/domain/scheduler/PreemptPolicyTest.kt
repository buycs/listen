package com.xunting.domain.scheduler

import org.junit.Assert.assertEquals
import org.junit.Test

class PreemptPolicyTest {

    @Test
    fun `track with 15 seconds left waits for natural end`() {
        assertEquals(PreemptAction.WAIT_FOR_TRACK_END, PreemptPolicy.decide(15_000L))
    }

    @Test
    fun `exactly 30 seconds left still waits`() {
        assertEquals(PreemptAction.WAIT_FOR_TRACK_END, PreemptPolicy.decide(30_000L))
    }

    @Test
    fun `31 seconds left fades and takes over`() {
        assertEquals(PreemptAction.FADE_AND_TAKE_OVER, PreemptPolicy.decide(30_001L))
    }

    @Test
    fun `60 seconds left fades and takes over`() {
        assertEquals(PreemptAction.FADE_AND_TAKE_OVER, PreemptPolicy.decide(60_000L))
    }

    @Test
    fun `zero remaining fades and takes over`() {
        assertEquals(PreemptAction.FADE_AND_TAKE_OVER, PreemptPolicy.decide(0L))
    }

    @Test
    fun `unknown remaining fades and takes over`() {
        assertEquals(PreemptAction.FADE_AND_TAKE_OVER, PreemptPolicy.decide(null))
    }
}
