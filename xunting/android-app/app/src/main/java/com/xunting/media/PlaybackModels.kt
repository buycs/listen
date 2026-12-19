package com.xunting.media

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

enum class AudioOutputType {
    SPEAKER,
    BT_SPEAKER,
    BT_HEADSET,
    WIRED_HEADSET
}

data class AudioOutputState(
    val outputType: AudioOutputType = AudioOutputType.SPEAKER,
    val deviceName: String = "手机外放",
    val currentVolumePercent: Int = 50,
    val loudnessNormActive: Boolean = false,
    /** 用户保存在 DataStore 的外放扩音档位记忆 */
    val speakerBoostLevel: AudioBoostLevel = AudioBoostLevel.OFF,
    /** 当前实际生效档位（外设连接时旁路为 OFF，不改写用户记忆档位） */
    val speakerBoostEffectiveLevel: AudioBoostLevel = AudioBoostLevel.OFF,
    /** 是否因接入蓝牙/有线/USB 等外设而被自动旁路暂停 */
    val speakerBoostBypassedByExternalDevice: Boolean = false
)

data class AbLoopState(
    val active: Boolean = false,
    val aMs: Long = 0L,
    val bMs: Long = 0L
)

data class ActiveTrackUi(
    val id: Long = 0L,
    val folderId: Long = 0L,
    val title: String = "",
    val folderPath: String = "",
    val positionMs: Long = 0L,
    val durationMs: Long = 0L
)

/**
 * 播放列表条目：当前播放队列中的一首（按播放顺序，含重复遍数）
 */
data class QueueItemUi(
    val trackId: Long = 0L,
    val title: String = "",
    val speed: Float = 1.0f,
    val stepOrder: Int = 1,
    val durationMs: Long = 0L
)

data class PlaybackUiState(
    val playing: Boolean = false,
    val activeTrack: ActiveTrackUi? = null,
    val speed: Float = 1.0f,
    val hasManualSpeedOverride: Boolean = false,
    val abLoop: AbLoopState = AbLoopState(),
    val audioOutput: AudioOutputState = AudioOutputState(),
    val activeScheduleName: String? = null,
    val queueIndex: Int = 0,
    val queueTotal: Int = 0,
    val queue: List<QueueItemUi> = emptyList(),
    /** 定时停止：倒计时截止的毫秒时间戳（0 表示未设置） */
    val sleepTimerEndAtMs: Long = 0L,
    /** 定时停止：播完当前这首后停止 */
    val sleepTimerStopAfterTrack: Boolean = false,
    /** 临时暂停（5/10 分钟）：精确恢复的毫秒时间戳（null 表示未处于临时暂停） */
    val tempPauseResumeAtMs: Long? = null,
    /** 临时暂停当前激活的档位分钟数（5 / 10，0 表示未激活） */
    val tempPauseMinutes: Int = 0,
    val softStopPendingFinish: Boolean = false,
    val inGapPause: Boolean = false,
    /** 是否存在活动播放任务（播放中 / 临时暂停 / 普通手动暂停但队列未停止） */
    val hasActiveSession: Boolean = false,
    /** 冷启动历史播放现场恢复中门禁：为 true 时禁止任何空状态或 position==0 覆写持久化快照 */
    val isRestoringSession: Boolean = false,
    /** 是否已完成来自播放服务的首次状态同步（供锁屏页防止首帧默认态误判空待机） */
    val stateSynced: Boolean = false,
    val lastAlertMessage: String? = null
)

/**
 * 供 UI 与远程模块发往 XuntingPlaybackService 的统一命令通道与状态中心
 */
object PlaybackHub {
    private val _state = MutableStateFlow(PlaybackUiState())
    val state: StateFlow<PlaybackUiState> = _state.asStateFlow()

    /** 当前声音输出通道（仅用于只读遥测上报，独立于播控用 AudioOutputState） */
    val audioOutputChannel: StateFlow<ReportedAudioOutputState>
        get() = AudioOutputChannelHub.state

    @Volatile
    var activeService: XuntingPlaybackService? = null

    fun publishState(newState: PlaybackUiState) {
        _state.value = newState
    }

    fun updateState(transform: (PlaybackUiState) -> PlaybackUiState) {
        _state.value = transform(_state.value)
    }

    /** 关闭当前告警条：告警只保存在状态中心，本地播放器与网页控制台共用同一份 */
    fun clearAlert() {
        updateState { it.copy(lastAlertMessage = null) }
    }
}
