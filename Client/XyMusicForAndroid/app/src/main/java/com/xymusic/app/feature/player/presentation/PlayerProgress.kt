package com.xymusic.app.feature.player.presentation

import android.os.SystemClock
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.withFrameNanos
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.xymusic.app.feature.player.domain.model.PlayerState
import kotlin.math.abs
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

@Composable
internal fun rememberPlaybackPositionSnapshotState(player: PlayerState): State<Float> {
    val displayedPosition = remember { mutableFloatStateOf(player.positionMs.toFloat()) }
    LaunchedEffect(player.currentQueueItemId, player.positionDiscontinuitySequence, player.positionMs) {
        displayedPosition.floatValue = player.positionMs.toFloat()
    }
    return displayedPosition
}

/**
 * Projects the frame-rate position into the coarse value used by composition
 * state such as slider semantics and elapsed-time labels.
 */
@Composable
internal fun rememberPlaybackInteractionPositionState(playbackPosition: State<Float>): State<Float> =
    remember(playbackPosition) {
        derivedStateOf { playbackInteractionPositionMs(playbackPosition.value) }
    }

/**
 * Creates the single playback clock used by the navigation tree.
 *
 * The flow collector only updates the latest player sample. A ticker is
 * launched while playback is active, so paused screens do not keep a frame
 * coroutine alive and multiple consumers do not create independent tickers.
 *
 * [highFrequency] selects the tick source. The expanded player and the lyrics
 * view need VSync, but the collapsed mini bar only draws a thin progress line,
 * so it is served by a coarse timer instead of waking the process every frame.
 */
@Composable
internal fun rememberPlaybackPositionState(
    playerFlow: StateFlow<PlayerState>,
    highFrequency: Boolean = true,
): State<Float> {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val position = remember(playerFlow) {
        mutableFloatStateOf(initialPlaybackPositionMs(playerFlow.value, SystemClock.elapsedRealtimeNanos()))
    }
    // A mode change must interrupt a pending mini-bar delay before the first expanded frame.
    LaunchedEffect(playerFlow, lifecycle, highFrequency) {
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            var latest = playerFlow.value
            var ticker: Job? = null
            playerFlow.collect { player ->
                val discontinuity = hasPlaybackSampleDiscontinuity(latest, player)
                latest = player
                // Without a time anchor only the next player sample can advance the clock.
                if (!player.isPlaying || player.positionAnchorElapsedRealtimeMs == null) {
                    ticker?.cancel()
                    ticker = null
                    position.floatValue = player.positionMs.toFloat()
                } else if (ticker == null) {
                    ticker = launch(start = CoroutineStart.UNDISPATCHED) {
                        // Menus take window focus while the host remains resumed and lyrics stay visible.
                        lifecycle.currentStateFlow
                            .map { highFrequency && it.isAtLeast(Lifecycle.State.RESUMED) }
                            .distinctUntilChanged()
                            .collectLatest { perFrame ->
                                tickPlaybackPosition(position, perFrame) { latest }
                            }
                    }
                } else if (discontinuity) {
                    position.floatValue = anchoredPlaybackPositionMsPrecise(player, SystemClock.elapsedRealtimeNanos())
                }
            }
        }
    }
    return position
}

private suspend fun CoroutineScope.tickPlaybackPosition(
    position: MutableFloatState,
    highFrequency: Boolean,
    latest: () -> PlayerState,
) {
    val loop = PlaybackPositionLoopState()
    var sampled = latest()
    position.floatValue = loop.synchronizePlayerSample(sampled, position.floatValue, SystemClock.elapsedRealtimeNanos())
    fun render() {
        val now = SystemClock.elapsedRealtimeNanos()
        val current = latest()
        val rendered = loop.renderFrame(sampled, current, position.floatValue, now)
        position.floatValue = if (sampled !== current) {
            sampled = current
            loop.synchronizePlayerSample(current, rendered, now)
        } else {
            rendered
        }
    }
    if (highFrequency) {
        val onFrame: (Long) -> Unit = { render() }
        while (isActive) withFrameNanos(onFrame)
    } else {
        while (isActive) {
            delay(LOW_FREQUENCY_TICK_MS)
            render()
        }
    }
}

private fun PlayerState.hasSameClockAs(other: PlayerState): Boolean = !hasPlaybackSampleDiscontinuity(this, other) &&
    positionAnchorElapsedRealtimeMs == other.positionAnchorElapsedRealtimeMs &&
    positionMs == other.positionMs &&
    playbackSpeed == other.playbackSpeed &&
    durationMs == other.durationMs

internal class PlaybackPositionLoopState {
    private var previousPlayer: PlayerState? = null
    private var correctionOffsetMs = 0f
    private var correctionStartNanos = 0L

    fun synchronizePlayerSample(player: PlayerState, displayedPositionMs: Float, nowNanos: Long): Float {
        val previous = previousPlayer
        previousPlayer = player
        if (previous?.hasSameClockAs(player) == true) return displayedPositionMs
        val target = anchoredPlaybackPositionMsPrecise(player, nowNanos)
        val snap = shouldSnapPlaybackPosition(
            previousSample = previous?.let { PlaybackPositionClockSample.from(it) },
            player = player,
            displayedPositionMs = displayedPositionMs,
            nowElapsedRealtimeMs = nowNanos / NANOS_PER_MILLISECOND,
        )
        val error = displayedPositionMs - target
        correctionOffsetMs = if (snap || abs(error) <= PLAYBACK_POSITION_CORRECTION_EPSILON_MS) 0f else error
        correctionStartNanos = nowNanos
        return if (snap) target else displayedPositionMs.clampPlaybackPosition(player.durationMs)
    }

    fun renderFrame(
        sampledPlayer: PlayerState,
        latestPlayer: PlayerState,
        displayedPositionMs: Float,
        nowNanos: Long,
    ): Float {
        if (hasPlaybackSampleDiscontinuity(sampledPlayer, latestPlayer)) {
            correctionOffsetMs = 0f
            return anchoredPlaybackPositionMsPrecise(latestPlayer, nowNanos)
        }

        val basePosition = anchoredPlaybackPositionMsPrecise(sampledPlayer, nowNanos)
        var offset = 0f
        if (correctionOffsetMs != 0f) {
            val elapsed = (nowNanos - correctionStartNanos).coerceAtLeast(0L)
            if (elapsed >= PLAYBACK_POSITION_CORRECTION_NANOS) {
                correctionOffsetMs = 0f
            } else {
                val fraction = elapsed.toFloat() / PLAYBACK_POSITION_CORRECTION_NANOS
                offset = correctionOffsetMs * (1f - FastOutSlowInEasing.transform(fraction))
            }
        }
        return renderedPlaybackPosition(displayedPositionMs, basePosition + offset)
            .clampPlaybackPosition(sampledPlayer.durationMs)
    }
}

internal fun initialPlaybackPositionMs(player: PlayerState, nowElapsedRealtimeNanos: Long): Float =
    anchoredPlaybackPositionMsPrecise(player, nowElapsedRealtimeNanos)

internal fun anchoredPlaybackPositionMsPrecise(player: PlayerState, nowElapsedRealtimeNanos: Long): Float {
    val anchorElapsedRealtimeMs = player.positionAnchorElapsedRealtimeMs
    if (!player.isPlaying || anchorElapsedRealtimeMs == null) return player.positionMs.toFloat()
    val anchorElapsedRealtimeNanos = anchorElapsedRealtimeMs * NANOS_PER_MILLISECOND
    val elapsedMs =
        ((nowElapsedRealtimeNanos - anchorElapsedRealtimeNanos).coerceAtLeast(0L)).toDouble() /
            NANOS_PER_MILLISECOND.toDouble()
    return (player.positionMs.toDouble() + elapsedMs * player.playbackSpeed.coerceAtLeast(0f))
        .toFloat()
        .clampPlaybackPosition(player.durationMs)
}

internal fun normalizedPlaybackProgress(positionMs: Float, durationMs: Long): Float = if (durationMs > 0L) {
    (positionMs / durationMs).coerceIn(0f, 1f)
} else {
    0f
}

internal fun anchoredPlaybackPositionMs(player: PlayerState, nowElapsedRealtimeMs: Long): Float {
    val anchorElapsedRealtimeMs = player.positionAnchorElapsedRealtimeMs ?: nowElapsedRealtimeMs
    val elapsedMs = (nowElapsedRealtimeMs - anchorElapsedRealtimeMs).coerceAtLeast(0L)
    val advancedPosition =
        if (player.isPlaying) {
            player.positionMs + elapsedMs * player.playbackSpeed.coerceAtLeast(0f)
        } else {
            player.positionMs.toFloat()
        }
    return advancedPosition.clampPlaybackPosition(durationMs = player.durationMs)
}

internal data class PlaybackPositionClockSample(
    val currentQueueItemId: String?,
    val discontinuitySequence: Long,
    val isPlaying: Boolean,
) {
    companion object {
        fun from(player: PlayerState) = PlaybackPositionClockSample(
            currentQueueItemId = player.currentQueueItemId,
            discontinuitySequence = player.positionDiscontinuitySequence,
            isPlaying = player.isPlaying,
        )
    }
}

internal fun hasPlaybackSampleDiscontinuity(current: PlayerState, latest: PlayerState): Boolean = current !== latest &&
    (
        current.currentQueueItemId != latest.currentQueueItemId ||
            current.positionDiscontinuitySequence != latest.positionDiscontinuitySequence ||
            current.isPlaying != latest.isPlaying
        )

internal fun shouldSnapPlaybackPosition(
    previousSample: PlaybackPositionClockSample?,
    player: PlayerState,
    displayedPositionMs: Float,
    nowElapsedRealtimeMs: Long,
): Boolean {
    if (previousSample == null || !player.isPlaying) return true
    if (previousSample.currentQueueItemId != player.currentQueueItemId) return true
    if (previousSample.discontinuitySequence != player.positionDiscontinuitySequence) return true
    if (previousSample.isPlaying != player.isPlaying) return true
    val targetPosition = anchoredPlaybackPositionMs(player, nowElapsedRealtimeMs)
    return abs(targetPosition - displayedPositionMs) > PLAYBACK_POSITION_SNAP_THRESHOLD_MS
}

internal fun monotonicPlaybackPosition(previousPositionMs: Float, candidatePositionMs: Float): Float =
    maxOf(previousPositionMs, candidatePositionMs)

/**
 * Keeps the visual clock monotonic. Explicit seeks are applied before the
 * frame update when the player reports a discontinuity.
 */
internal fun renderedPlaybackPosition(previousPositionMs: Float, candidatePositionMs: Float): Float =
    monotonicPlaybackPosition(previousPositionMs, candidatePositionMs)

internal fun playbackLyricIndex(lines: List<PlayerLyricLineUi>, positionMs: Long, previousIndex: Int = -1): Int {
    // Almost every display frame lies inside the same lyric interval. The upper
    // bound is exclusive so duplicate timestamps still resolve to the last line.
    val start = lines.getOrNull(previousIndex)?.timeMs
    if (start != null &&
        positionMs >= start &&
        (previousIndex == lines.lastIndex || positionMs < (lines[previousIndex + 1].timeMs ?: return -1))
    ) {
        return previousIndex
    }
    var low = 0
    var high = lines.lastIndex
    var result = -1
    while (low <= high) {
        val middle = (low + high).ushr(1)
        val timeMs = lines[middle].timeMs ?: return -1
        if (timeMs <= positionMs) {
            result = middle
            low = middle + 1
        } else {
            high = middle - 1
        }
    }
    return result
}

private fun Float.clampPlaybackPosition(durationMs: Long): Float =
    coerceIn(0f, if (durationMs > 0) durationMs.toFloat() else Float.MAX_VALUE)

private const val PLAYBACK_POSITION_CORRECTION_NANOS = 120_000_000L
private const val PLAYBACK_POSITION_CORRECTION_EPSILON_MS = 0.5f
private const val PLAYBACK_POSITION_SNAP_THRESHOLD_MS = 250f
private const val NANOS_PER_MILLISECOND = 1_000_000L
private const val LOW_FREQUENCY_TICK_MS = 250L
