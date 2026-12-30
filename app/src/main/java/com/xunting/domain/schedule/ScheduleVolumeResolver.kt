package com.xunting.domain.schedule

import com.xunting.data.db.ScheduleSlotEntity

data class ResolvedSlotVolumes(val speakerVol: Int, val headsetMaxVol: Int)

/**
 * 排课起播音量解析：时间槽覆写优先，否则跟随全局排课音量；
 * 耳机通道无论如何都不超过设置里的安全上限。
 */
object ScheduleVolumeResolver {
    fun resolve(
        slot: ScheduleSlotEntity?,
        globalSpeakerVol: Int,
        globalHeadsetVol: Int,
        headsetSafetyCap: Int
    ): ResolvedSlotVolumes {
        val speaker = (slot?.speakerVolOverride ?: globalSpeakerVol).coerceIn(0, 100)
        val headsetRaw = (slot?.headsetVolOverride ?: globalHeadsetVol).coerceIn(0, 100)
        val headset = minOf(headsetRaw, headsetSafetyCap.coerceIn(0, 100))
        return ResolvedSlotVolumes(speakerVol = speaker, headsetMaxVol = headset)
    }
}
