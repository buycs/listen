package com.xunting.media

import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlaybackException

/** 与音频文件无关的网络 / 服务端传输类错误码（含长暂停 TCP 断流 EOF / 302 过期 403 等，文件本身可能是好的） */
private val NETWORK_ERROR_CODES = setOf(
    PlaybackException.ERROR_CODE_IO_UNSPECIFIED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
    PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
    PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
    PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
    PlaybackException.ERROR_CODE_IO_READ_POSITION_OUT_OF_RANGE,
    PlaybackException.ERROR_CODE_IO_CLEARTEXT_NOT_PERMITTED,
    PlaybackException.ERROR_CODE_TIMEOUT
)

/**
 * 判断播放错误是否由音频文件本身引起（文件缺失 / 容器解析失败 / 解码失败）。
 * 只有这类错误才把曲目标记为「疑似损坏」并从后续课表中剔除；
 * 播放内核自身的瞬时运行时错误（如变速音频处理 Sonic 在曲目末尾的数组越界）和
 * 网络 / 服务端传输错误与文件无关，重试即可恢复，不应连累曲目。
 *
 * @param exoType [ExoPlaybackException.getType]；非 ExoPlayer 抛出的错误传 null（按文件问题保守处理）
 */
internal fun isTrackFileError(exoType: Int?, errorCode: Int): Boolean {
    if (exoType == null) return true
    return when (exoType) {
        ExoPlaybackException.TYPE_UNEXPECTED, ExoPlaybackException.TYPE_REMOTE -> false
        ExoPlaybackException.TYPE_SOURCE -> errorCode !in NETWORK_ERROR_CODES
        else -> true
    }
}

internal fun isTrackFileError(error: PlaybackException): Boolean =
    isTrackFileError((error as? ExoPlaybackException)?.type, error.errorCode)
