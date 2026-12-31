package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.Easing
import kotlin.math.abs
import kotlin.math.roundToInt

/** One easing drives both list displacement and the transition between highlighted lines. */
internal class PlayerLyricMotion(
    private val startLinePosition: Float,
    targetLineIndex: Int,
    scrollDistancePx: Float,
    density: Float,
    initialVelocityPxPerSecond: Float,
) : Easing {
    private val lineDistance = targetLineIndex - startLinePosition
    private val distanceDp = maxOf(abs(lineDistance) * SINGLE_LINE_DP, abs(scrollDistancePx) / density)

    val durationMillis = (BASE_DURATION_MS + distanceDp * MILLIS_PER_DP)
        .roundToInt()
        .coerceAtMost(MAX_DURATION_MS)

    // Convert the preceding row's physical velocity to the new curve's initial tangent.
    // A cubic ending at rest is monotone for tangents in [0, 3]. Reversals start at rest.
    private val initialSlope = if (abs(scrollDistancePx) > HALF_PIXEL) {
        (initialVelocityPxPerSecond * durationMillis / (MILLIS_PER_SECOND * scrollDistancePx))
            .coerceIn(0f, MAX_MONOTONE_SLOPE)
    } else {
        0f
    }

    override fun transform(fraction: Float): Float {
        val remaining = 1f - fraction
        // Front-load a little movement without changing either endpoint velocity.
        val lift = EARLY_LIFT * (1f - initialSlope / MAX_MONOTONE_SLOPE)
        return fraction.smoothLyricEmphasis() + (initialSlope + lift * fraction) * fraction * remaining * remaining
    }

    fun linePosition(progress: Float): Float = startLinePosition + lineDistance * progress

    private companion object {
        const val SINGLE_LINE_DP = 56f
        const val BASE_DURATION_MS = 280
        const val MILLIS_PER_DP = 0.75f
        const val MAX_DURATION_MS = 520
        const val MILLIS_PER_SECOND = 1_000f
        const val HALF_PIXEL = 0.5f
        const val MAX_MONOTONE_SLOPE = 3f
        const val EARLY_LIFT = 0.9f
    }
}
