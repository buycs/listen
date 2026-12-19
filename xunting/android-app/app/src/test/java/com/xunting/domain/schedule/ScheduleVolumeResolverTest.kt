package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleMode
import com.xunting.data.db.ScheduleSlotEntity
import org.junit.Assert.assertEquals
import org.junit.Test

class ScheduleVolumeResolverTest {

    private fun slot(speaker: Int? = null, headset: Int? = null) = ScheduleSlotEntity(
        id = 1,
        mode = ScheduleMode.SCHOOL_DAY,
        startTime = "08:00",
        speakerVolOverride = speaker,
        headsetVolOverride = headset
    )

    @Test
    fun `null override follows global schedule volumes`() {
        val resolved = ScheduleVolumeResolver.resolve(
            slot = slot(),
            globalSpeakerVol = 60,
            globalHeadsetVol = 45,
            headsetSafetyCap = 50
        )
        assertEquals(60, resolved.speakerVol)
        assertEquals(45, resolved.headsetMaxVol)
    }

    @Test
    fun `slot override wins over global`() {
        val resolved = ScheduleVolumeResolver.resolve(
            slot = slot(speaker = 25, headset = 40),
            globalSpeakerVol = 60,
            globalHeadsetVol = 45,
            headsetSafetyCap = 80
        )
        assertEquals(25, resolved.speakerVol)
        assertEquals(40, resolved.headsetMaxVol)
    }

    @Test
    fun `headset override is still capped by safety limit`() {
        val resolved = ScheduleVolumeResolver.resolve(
            slot = slot(speaker = 30, headset = 90),
            globalSpeakerVol = 60,
            globalHeadsetVol = 45,
            headsetSafetyCap = 60
        )
        assertEquals(30, resolved.speakerVol)
        assertEquals(60, resolved.headsetMaxVol)
    }
}
