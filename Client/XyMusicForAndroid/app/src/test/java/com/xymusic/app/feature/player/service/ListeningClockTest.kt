package com.xymusic.app.feature.player.service

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class ListeningClockTest {
    @Test
    fun pauseBufferingAndRepeatedCallbacksDoNotInflateTheSession() {
        var time = 100L
        val clock = ListeningClock { time }
        clock.reset(true)
        time += 10_000L
        clock.setPlaying(true)
        clock.setPlaying(false)
        time += 60_000L
        assertThat(clock.elapsedMs()).isEqualTo(10_000L)
        clock.setPlaying(true)
        time += 2_000L
        assertThat(clock.elapsedMs()).isEqualTo(12_000L)
        clock.reset(true)
        assertThat(clock.elapsedMs()).isEqualTo(0L)
    }
}
