package com.xunting.media

import androidx.media3.common.PlaybackException
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlaybackException
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(UnstableApi::class)
class TrackErrorClassifierTest {

    @Test
    fun `runtime error inside playback kernel does not blame the track file`() {
        // 复现真机上的 Sonic 变速处理数组越界：Unexpected runtime error / ERROR_CODE_UNSPECIFIED
        assertFalse(
            isTrackFileError(
                ExoPlaybackException.TYPE_UNEXPECTED,
                PlaybackException.ERROR_CODE_UNSPECIFIED
            )
        )
    }

    @Test
    fun `remote error does not blame the track file`() {
        assertFalse(
            isTrackFileError(
                ExoPlaybackException.TYPE_REMOTE,
                PlaybackException.ERROR_CODE_REMOTE_ERROR
            )
        )
    }

    @Test
    fun `decoder failure blames the track file`() {
        assertTrue(
            isTrackFileError(
                ExoPlaybackException.TYPE_RENDERER,
                PlaybackException.ERROR_CODE_DECODER_INIT_FAILED
            )
        )
        assertTrue(
            isTrackFileError(
                ExoPlaybackException.TYPE_RENDERER,
                PlaybackException.ERROR_CODE_DECODING_FAILED
            )
        )
    }

    @Test
    fun `missing or unreadable local file blames the track file`() {
        assertTrue(
            isTrackFileError(
                ExoPlaybackException.TYPE_SOURCE,
                PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND
            )
        )
        assertTrue(
            isTrackFileError(
                ExoPlaybackException.TYPE_SOURCE,
                PlaybackException.ERROR_CODE_PARSING_CONTAINER_MALFORMED
            )
        )
    }

    @Test
    fun `network transport failure does not blame the track file`() {
        val networkCodes = listOf(
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED,
            PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT,
            PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS,
            PlaybackException.ERROR_CODE_IO_INVALID_HTTP_CONTENT_TYPE,
            PlaybackException.ERROR_CODE_TIMEOUT
        )
        networkCodes.forEach { code ->
            assertFalse("code $code should not mark the track", isTrackFileError(ExoPlaybackException.TYPE_SOURCE, code))
        }
    }

    @Test
    fun `non-exo exception keeps flagging the track`() {
        assertTrue(isTrackFileError(null, PlaybackException.ERROR_CODE_IO_FILE_NOT_FOUND))
    }
}
