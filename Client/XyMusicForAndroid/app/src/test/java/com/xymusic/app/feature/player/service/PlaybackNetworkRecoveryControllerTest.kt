package com.xymusic.app.feature.player.service

import androidx.media3.common.MediaItem
import androidx.media3.common.PlaybackException
import androidx.media3.common.Player
import com.google.common.truth.Truth.assertThat
import java.lang.reflect.Proxy
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PlaybackNetworkRecoveryControllerTest {
    private var now = 0L
    private var prepares = 0
    private var playWhenReady = true
    private var error = transportError()
    private val item = MediaItem.Builder().setMediaId("item").build()
    private val player = Proxy.newProxyInstance(
        Player::class.java.classLoader,
        arrayOf(Player::class.java),
    ) { _, method, _ ->
        when (method.name) {
            "getCurrentMediaItem" -> item
            "getPlayWhenReady" -> playWhenReady
            "getPlayerError" -> error
            "getPlaybackState" -> Player.STATE_IDLE
            "prepare" -> prepares++
            else -> error("Unexpected command ${method.name}")
        }
    } as Player
    private val recovery = PlaybackNetworkRecoveryController(player) { now }

    @Test
    fun retriesOnceWithoutSeekingOrPlayingUntilPlaybackSucceeds() {
        recovery.onPlayerError(error)
        now = 2_000L
        recovery.onNetworkAvailable()
        recovery.onNetworkAvailable()
        recovery.onPlayerError(error)
        recovery.onNetworkAvailable()
        assertThat(prepares).isEqualTo(1)
        recovery.onIsPlayingChanged(true)
        recovery.onPlayerError(error)
        recovery.onNetworkAvailable()
        assertThat(prepares).isEqualTo(2)
    }

    @Test
    fun pauseTrackChangeAndAccountResetCancelPendingRecovery() {
        recovery.onPlayerError(error)
        playWhenReady = false
        recovery.onPlayWhenReadyChanged(false, Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST)
        playWhenReady = true
        recovery.onNetworkAvailable()
        recovery.onPlayerError(error)
        recovery.onMediaItemTransition(null, Player.MEDIA_ITEM_TRANSITION_REASON_PLAYLIST_CHANGED)
        recovery.onNetworkAvailable()
        recovery.onPlayerError(error)
        recovery.reset()
        recovery.onNetworkAvailable()
        assertThat(prepares).isEqualTo(0)
    }

    @Test
    fun ignoresExpiredReplacedAndNonTransportFailures() {
        recovery.onPlayerError(error)
        now = 30_001L
        recovery.onNetworkAvailable()
        recovery.onPlayerError(error)
        error = transportError()
        recovery.onNetworkAvailable()
        error = PlaybackException("HTTP", null, PlaybackException.ERROR_CODE_IO_BAD_HTTP_STATUS)
        recovery.onPlayerError(error)
        recovery.onNetworkAvailable()
        assertThat(prepares).isEqualTo(0)
    }

    private fun transportError() =
        PlaybackException("Network", null, PlaybackException.ERROR_CODE_IO_NETWORK_CONNECTION_FAILED)
}
