package com.xunting.domain.schedule

/**
 * 续播断点高水位追踪器（High-Water Mark）：
 * - 解决「计划级续播回退（如回退 10 分钟）后，本场只听了 6 分钟就停播，导致落库断点被覆盖倒退」问题；
 * - 同一曲目单元内，心跳/暂停/失焦/停播/服务销毁落库时始终取 maxOf(currentPosMs, highWaterPositionMs)；
 * - 当自然切到下一曲目，或用户显式拖动进度条（seekToMs）、手动切歌、手动修改起始集数时重置高水位。
 */
class ResumeHighWaterTracker {

    private var trackedKey: String? = null
    private var highWaterPositionMs: Long = 0L

    /**
     * 会话起播时以回退前数据库里的原始断点初始化高水位。
     */
    @Synchronized
    fun init(key: String, originPositionMs: Long) {
        trackedKey = key
        highWaterPositionMs = originPositionMs.coerceAtLeast(0L)
    }

    /**
     * 计算应落盘的毫秒位置：
     * - 命中当前追踪的同一曲目：返回并抬升 maxOf(currentPosMs, highWaterPositionMs)；
     * - 已切换到新曲目：切换到新 key 并以 currentPosMs 作为新水位。
     */
    @Synchronized
    fun resolvePositionToSave(key: String, currentPosMs: Long): Long {
        val safePos = currentPosMs.coerceAtLeast(0L)
        if (trackedKey == key) {
            if (safePos > highWaterPositionMs) {
                highWaterPositionMs = safePos
            }
            return highWaterPositionMs
        }
        trackedKey = key
        highWaterPositionMs = safePos
        return safePos
    }

    /**
     * 用户显式拖动进度条（seekToMs）或手动切歌时显式重置高水位，允许用户主动往回拖。
     */
    @Synchronized
    fun resetOnManualSeek(key: String, newPositionMs: Long) {
        trackedKey = key
        highWaterPositionMs = newPositionMs.coerceAtLeast(0L)
    }

    /** 清空高水位状态（换队列/停播/切步骤） */
    @Synchronized
    fun clear() {
        trackedKey = null
        highWaterPositionMs = 0L
    }

    @Synchronized
    fun currentHighWaterMs(key: String): Long? =
        if (trackedKey == key) highWaterPositionMs else null
}
