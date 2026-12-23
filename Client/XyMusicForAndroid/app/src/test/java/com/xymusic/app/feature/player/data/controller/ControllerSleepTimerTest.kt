package com.xymusic.app.feature.player.data.controller

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ControllerSleepTimerTest {
    @Test
    fun rescheduleAndCancelDoNotLeaveOldTickers() = runTest {
        val values = mutableListOf<Long?>()
        val timer = ControllerSleepTimer(this, { currentTime }, values::add)
        timer.update(65_000L)
        advanceTimeBy(5_001)
        assertThat(values).containsExactly(120_000L, 60_000L).inOrder()
        timer.update(185_001L)
        runCurrent()
        timer.clear()
        advanceUntilIdle()
        assertThat(values).containsExactly(120_000L, 60_000L, 180_000L, null).inOrder()
    }

    @Test
    fun oneHourProducesSixtyMinuteLabelsAndOneExpiry() = runTest {
        val values = mutableListOf<Long?>()
        val timer = ControllerSleepTimer(this, { currentTime }, values::add)
        timer.update(3_600_000L)
        advanceUntilIdle()
        assertThat(values).hasSize(61)
        assertThat(values.last()).isNull()
        assertThat(currentTime).isEqualTo(3_600_000L)
    }
}
