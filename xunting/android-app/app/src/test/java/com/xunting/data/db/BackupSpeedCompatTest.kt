package com.xunting.data.db

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class BackupSpeedCompatTest {

    private fun step(speed: Float?) = ScheduleStepEntity(
        slotId = 1L,
        orderIndex = 0,
        planId = 1L,
        speed = speed
    )

    @Test
    fun `v2 1x becomes follow folder`() {
        assertNull(BackupSpeedCompat.normalizeV2(listOf(step(1.0f))).single().speed)
    }

    @Test
    fun `v2 explicit other speed is preserved`() {
        val speed = BackupSpeedCompat.normalizeV2(listOf(step(0.85f))).single().speed
        assertEquals(0.85f, speed!!, 0.001f)
    }

    @Test
    fun `v2 null stays null`() {
        assertNull(BackupSpeedCompat.normalizeV2(listOf(step(null))).single().speed)
    }
}
