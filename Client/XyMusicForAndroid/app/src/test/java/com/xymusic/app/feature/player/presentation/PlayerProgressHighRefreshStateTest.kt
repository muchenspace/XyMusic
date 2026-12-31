package com.xymusic.app.feature.player.presentation

import android.os.SystemClock
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.testing.ComposeTestApplication
import java.time.Duration
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSystemClock

class PlayerProgressHighRefreshStateTest {
    @Test
    fun initialClockPositionProjectsAnExistingPlaybackAnchor() {
        val player =
            PlayerState(
                isPlaying = true,
                positionMs = 10_000L,
                positionAnchorElapsedRealtimeMs = 20_000L,
                durationMs = 60_000L,
            )

        assertThat(initialPlaybackPositionMs(player, nowElapsedRealtimeNanos = 20_500_000_000L))
            .isEqualTo(10_500f)
    }

    @Test
    fun anchoredPositionAdvancesMonotonicallyAtHighRefreshIntervals() {
        val player =
            PlayerState(
                currentQueueItemId = "queue-1",
                isPlaying = true,
                positionMs = 1_000L,
                positionAnchorElapsedRealtimeMs = 10_000L,
                durationMs = 10_000L,
                playbackSpeed = 1.25f,
            )

        val positions =
            listOf(10_000L, 10_008L, 10_016L).map { elapsedRealtimeMs ->
                anchoredPlaybackPositionMs(player, elapsedRealtimeMs)
            }

        assertThat(positions).containsExactly(1_000f, 1_010f, 1_020f).inOrder()
    }

    @Test
    fun preciseFrameProjectionPreservesSubMillisecondProgressAt120Hz() {
        val player =
            PlayerState(
                currentQueueItemId = "queue-1",
                isPlaying = true,
                positionMs = 1_000L,
                positionAnchorElapsedRealtimeMs = 10_000L,
                durationMs = 10_000L,
                playbackSpeed = 1.25f,
            )
        val anchorNanos = 10_000L * 1_000_000L

        val positions = listOf(
            anchoredPlaybackPositionMsPrecise(player, anchorNanos),
            anchoredPlaybackPositionMsPrecise(player, anchorNanos + 8_333_333L),
            anchoredPlaybackPositionMsPrecise(player, anchorNanos + 16_666_666L),
        )

        assertThat(positions[0]).isEqualTo(1_000f)
        assertThat(positions[1]).isWithin(0.001f).of(1_010.4166f)
        assertThat(positions[2]).isWithin(0.001f).of(1_020.8333f)
        assertThat(positions[1]).isGreaterThan(1_010f)
        assertThat(positions[2]).isGreaterThan(1_020f)
    }

    @Test
    fun routineAnchorUpdateWaitsForTheNextLoopCorrectionButSeekDoesNot() {
        val current =
            PlayerState(
                currentQueueItemId = "queue-1",
                positionDiscontinuitySequence = 7L,
                isPlaying = true,
                positionMs = 1_000L,
                positionAnchorElapsedRealtimeMs = 10_000L,
            )

        assertThat(
            hasPlaybackSampleDiscontinuity(
                current = current,
                latest = current.copy(positionMs = 2_000L, positionAnchorElapsedRealtimeMs = 11_000L),
            ),
        ).isFalse()
        assertThat(
            hasPlaybackSampleDiscontinuity(
                current = current,
                latest = current.copy(positionMs = 500L, positionDiscontinuitySequence = 8L),
            ),
        ).isTrue()
    }

    @Test
    fun aLargeBackwardCorrectionSnapsWithoutWaitingForASequenceChange() {
        val sample =
            PlaybackPositionClockSample(
                currentQueueItemId = "queue-1",
                discontinuitySequence = 7L,
                isPlaying = true,
            )
        val player =
            PlayerState(
                currentQueueItemId = "queue-1",
                positionDiscontinuitySequence = 7L,
                isPlaying = true,
                positionMs = 1_000L,
                positionAnchorElapsedRealtimeMs = 10_000L,
            )

        assertThat(
            shouldSnapPlaybackPosition(
                previousSample = sample,
                player = player,
                displayedPositionMs = 5_000f,
                nowElapsedRealtimeMs = 10_000L,
            ),
        ).isTrue()
    }

    @Test
    fun aSmallBackwardCorrectionKeepsTheRenderedClockMonotonic() {
        val sample =
            PlaybackPositionClockSample(
                currentQueueItemId = "queue-1",
                discontinuitySequence = 7L,
                isPlaying = true,
            )
        val player =
            PlayerState(
                currentQueueItemId = "queue-1",
                positionDiscontinuitySequence = 7L,
                isPlaying = true,
                positionMs = 1_000L,
                positionAnchorElapsedRealtimeMs = 10_000L,
            )

        assertThat(
            shouldSnapPlaybackPosition(
                previousSample = sample,
                player = player,
                displayedPositionMs = 1_040f,
                nowElapsedRealtimeMs = 10_000L,
            ),
        ).isFalse()
        assertThat(
            renderedPlaybackPosition(
                previousPositionMs = 1_040f,
                candidatePositionMs = 1_000f,
            ),
        ).isEqualTo(1_040f)
    }

    @Test
    fun ordinaryCorrectionSettlesOnceAndKeepsFractionalFramesThroughMetadataChanges() {
        val loop = PlaybackPositionLoopState()
        val start = 10_000_000_000L
        val first = PlayerState(
            currentQueueItemId = "a",
            isPlaying = true,
            positionMs = 1_000L,
            positionAnchorElapsedRealtimeMs = 10_000L,
        )
        assertThat(loop.synchronizePlayerSample(first, 0f, start)).isEqualTo(1_000f)
        val next = first.copy(positionMs = 1_020L, positionAnchorElapsedRealtimeMs = 10_020L)
        val anchor = start + 20_000_000L
        assertThat(loop.synchronizePlayerSample(next, 1_040f, anchor)).isEqualTo(1_040f)
        val partial = loop.renderFrame(next, next, 1_040f, anchor + 60_000_000L)
        assertThat(partial).isGreaterThan(1_080f)
        assertThat(partial).isLessThan(1_100f)
        val updated = next.copy(bufferedPositionMs = 9_000L)
        loop.synchronizePlayerSample(updated, partial, anchor + 60_000_000L)
        val settled = loop.renderFrame(updated, updated, partial, anchor + 120_000_000L)
        assertThat(settled).isEqualTo(1_140f)
        assertThat(loop.renderFrame(updated, updated, settled, anchor + 126_944_444L))
            .isWithin(0.001f).of(1_146.9445f)
    }

    @Test
    fun lowFrequencyRenderUsesItsActualElapsedTimeAfterAQuarterSecondWake() {
        val player = PlayerState(
            currentQueueItemId = "queue-1",
            isPlaying = true,
            positionMs = 1_000L,
            positionAnchorElapsedRealtimeMs = 10_000L,
            durationMs = 10_000L,
        )
        val loop = PlaybackPositionLoopState()
        val anchor = 10_000_000_000L
        loop.synchronizePlayerSample(player, 1_000f, anchor)
        assertThat(loop.renderFrame(player, player, 1_000f, anchor + 250_000_000L))
            .isWithin(0.001f).of(1_250f)
    }

    @Test
    fun seekDuringSuspensionCancelsThePreviousCorrection() {
        val loop = PlaybackPositionLoopState()
        val initial = PlayerState(isPlaying = true, positionMs = 1_000L, positionAnchorElapsedRealtimeMs = 0L)
        val corrected = initial.copy(positionMs = 1_050L)
        loop.synchronizePlayerSample(initial, 0f, 0L)
        loop.synchronizePlayerSample(corrected, 1_000f, 0L)
        val seek = initial.copy(positionMs = 150L, positionDiscontinuitySequence = 1L)
        val snapped = loop.renderFrame(corrected, seek, 1_000f, 8_333_333L)
        assertThat(snapped).isWithin(0.001f).of(158.3333f)
        assertThat(loop.synchronizePlayerSample(seek, snapped, 8_333_333L)).isEqualTo(snapped)
        assertThat(loop.renderFrame(seek, seek, snapped, 16_666_666L)).isWithin(0.001f).of(166.6667f)
    }
}

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class PlaybackClockFrequencyComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun menuFocusKeepsTheExpandedClockOnFramesUntilTheHostPauses() {
        val host = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val focused = mutableStateOf(true)
        val window = object : WindowInfo {
            override val isWindowFocused get() = focused.value
        }
        val source = MutableStateFlow(
            PlayerState(
                isPlaying = true,
                positionMs = 5_000L,
                positionAnchorElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            ),
        )
        lateinit var position: State<Float>
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides host, LocalWindowInfo provides window) {
                position = rememberPlaybackPositionState(source, highFrequency = true)
            }
        }

        fun nextFrame(): Float {
            ShadowSystemClock.advanceBy(Duration.ofMillis(16))
            composeRule.mainClock.advanceTimeByFrame()
            return composeRule.runOnIdle { position.value }
        }

        nextFrame()
        composeRule.runOnIdle {
            focused.value = false
            Snapshot.sendApplyNotifications()
        }
        val menuOpen = nextFrame()
        val first = nextFrame()
        assertThat(first).isGreaterThan(menuOpen)
        assertThat(nextFrame()).isGreaterThan(first)

        composeRule.runOnIdle { host.lifecycle.currentState = Lifecycle.State.STARTED }
        val paused = nextFrame()
        assertThat(nextFrame()).isEqualTo(paused)
        composeRule.runOnIdle { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        val resumed = nextFrame()
        assertThat(resumed).isGreaterThan(paused)
        assertThat(nextFrame()).isGreaterThan(resumed)
    }

    @Test
    fun unanchoredPlaybackUsesTheLatestSampleWithoutWaitingForAMiniBarTick() {
        val source = MutableStateFlow(PlayerState(isPlaying = true, positionMs = 5_000L))
        lateinit var position: State<Float>
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            position = rememberPlaybackPositionState(source, highFrequency = false)
        }
        composeRule.mainClock.advanceTimeByFrame()
        val collapsed = position
        composeRule.runOnIdle {
            source.value = source.value.copy(positionMs = 5_120L)
        }
        composeRule.mainClock.advanceTimeBy(48L)
        composeRule.runOnIdle {
            assertThat(position).isSameInstanceAs(collapsed)
            assertThat(position.value).isEqualTo(5_120f)
            source.value = source.value.copy(isPlaying = false, positionMs = 5_150L)
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.runOnIdle { assertThat(position.value).isEqualTo(5_150f) }
    }

    @Test
    fun expandingInterruptsThePendingMiniBarDelayWithoutReplacingThePositionState() {
        val source = MutableStateFlow(
            PlayerState(
                isPlaying = true,
                positionMs = 5_000L,
                positionAnchorElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            ),
        )
        val expanded = mutableStateOf(false)
        lateinit var position: State<Float>
        var expandedAtComposition = false
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            expandedAtComposition = expanded.value
            position = rememberPlaybackPositionState(source, highFrequency = expandedAtComposition)
        }
        composeRule.mainClock.advanceTimeByFrame()
        val collapsed = position
        composeRule.runOnIdle {
            source.value = source.value.copy(
                positionMs = 8_000L,
                positionAnchorElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
            expanded.value = true
            // With the test clock paused, dispatch writes before counting expansion frames.
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeBy(48L)
        composeRule.runOnIdle {
            assertThat(expandedAtComposition).isTrue()
            assertThat(position).isSameInstanceAs(collapsed)
            assertThat(position.value).isAtLeast(8_000f)
        }
    }
}
