package com.xymusic.app.feature.player.service

import android.os.SystemClock
import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player

/** One retry after transport failure when the default network returns. All callbacks run on the player thread. */
internal class PlaybackNetworkRecoveryController(
    private val player: Player,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
) : Player.Listener {
    private var failure: PlaybackException? = null
    private var failedAtMs = 0L
    private var usedRetry = false

    override fun onPlayerError(error: PlaybackException) {
        failure = null
        if (usedRetry || !player.playWhenReady || player.currentMediaItem == null) return
        if (error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED ||
            error.errorCode == PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_TIMEOUT
        ) {
            failure = error
            failedAtMs = nowMs()
        }
    }

    fun onNetworkAvailable() {
        val pending = failure ?: return
        failure = null
        if (player.playerError !== pending || !player.playWhenReady || player.playbackState != Player.STATE_IDLE) return
        if (nowMs() - failedAtMs !in 0L..RECOVERY_WINDOW_MS) return
        usedRetry = true
        // Re-prepare the existing queue and position. Never issue a new play command.
        player.prepare()
    }

    override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
        if (!playWhenReady) reset()
    }

    override fun onIsPlayingChanged(isPlaying: Boolean) {
        if (isPlaying) reset()
    }

    override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) = reset()

    fun reset() {
        failure = null
        usedRetry = false
    }

    private companion object {
        const val RECOVERY_WINDOW_MS = 30_000L
    }
}
