package com.xymusic.app.feature.player.domain

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.feature.player.domain.model.PlaybackStartAction
import com.xymusic.app.feature.player.domain.model.PlaybackState
import org.junit.Test

class PlaybackStatePolicyTest {
    @Test
    fun resolvesStartActionAcrossPlaybackStates() {
        assertThat(PlaybackState.IDLE.resolveStartAction(hasCurrentItem = true))
            .isEqualTo(PlaybackStartAction.PREPARE_AND_PLAY)
        assertThat(PlaybackState.IDLE.resolveStartAction(hasCurrentItem = false))
            .isEqualTo(PlaybackStartAction.PLAY)
        assertThat(PlaybackState.ENDED.resolveStartAction(hasCurrentItem = true))
            .isEqualTo(PlaybackStartAction.REPLAY_FROM_START)
        assertThat(PlaybackState.ENDED.resolveStartAction(hasCurrentItem = false))
            .isEqualTo(PlaybackStartAction.PLAY)
        assertThat(PlaybackState.READY.resolveStartAction(hasCurrentItem = true))
            .isEqualTo(PlaybackStartAction.PLAY)
        assertThat(PlaybackState.BUFFERING.resolveStartAction(hasCurrentItem = true))
            .isEqualTo(PlaybackStartAction.PLAY)
    }
}
