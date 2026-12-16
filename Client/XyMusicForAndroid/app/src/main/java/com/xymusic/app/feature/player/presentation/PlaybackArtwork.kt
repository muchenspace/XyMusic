package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.ui.theme.AmbientBackdropPath
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One artwork request per current cover, shared by the mini bar, navigation and expanded player. */
internal class PlaybackArtwork(val palette: ArtworkAmbientPalette?, val mainBackdrop: (DrawScope.() -> Unit)?)

@Composable
internal fun rememberPlaybackArtwork(uiState: PlayerUiState, mainBackdropEnabled: Boolean): PlaybackArtwork {
    val current = uiState.player.currentItem
    val palette = rememberArtworkAmbientPalette(current?.artworkUrl, current?.artworkCacheKey)
        .takeUnless { current?.artworkUrl.isNullOrBlank() }
    val mainBackdrop =
        if (mainBackdropEnabled && palette != null) {
            rememberPlayerBackdrop(palette, uiState.backdropPath, uiState.player.shouldPauseOnToggle)
        } else {
            null
        }
    return remember(palette, mainBackdrop) { PlaybackArtwork(palette, mainBackdrop) }
}

@Composable
private fun rememberBackdropColors(ambientPalette: ArtworkAmbientPalette): State<PlayerBackdropColors> {
    val themeColors = MaterialTheme.xyColors
    val animatedPrimary = animateColorAsState(
        targetValue = ambientPalette.primary,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientPrimary",
    )
    val animatedSecondary = animateColorAsState(
        targetValue = ambientPalette.secondary,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientSecondary",
    )
    val animatedHighlight = animateColorAsState(
        targetValue = ambientPalette.highlight,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientHighlight",
    )
    // Recalculate color stops only when the animated palette or theme changes.
    return remember(themeColors, animatedPrimary, animatedSecondary, animatedHighlight) {
        derivedStateOf {
            resolvePlayerBackdropColors(
                themeColors = themeColors,
                ambientPalette = ArtworkAmbientPalette(
                    primary = animatedPrimary.value,
                    secondary = animatedSecondary.value,
                    highlight = animatedHighlight.value,
                ),
            )
        }
    }
}

@Composable
private fun rememberBackdropAngle(angleDeg: Float): State<Float> {
    var targetAngleDeg by remember { mutableFloatStateOf(angleDeg) }
    LaunchedEffect(angleDeg) {
        val delta = shortestBackdropAngleDelta(targetAngleDeg, angleDeg)
        if (delta != 0f) {
            targetAngleDeg += delta
        }
    }
    return animateFloatAsState(
        targetValue = targetAngleDeg,
        animationSpec = PlayerAmbientPathAnimationSpec,
        label = "playerAmbientAngle",
    )
}

@Composable
private fun rememberAmbientDriftProgress(active: Boolean): State<Float> {
    val driftProgress = remember { mutableFloatStateOf(0f) }
    LaunchedEffect(active) {
        if (!active) return@LaunchedEffect
        var lastStepNanos = withFrameNanos { it }
        while (true) {
            withFrameNanos { frameNanos ->
                val deltaNanos = frameNanos - lastStepNanos
                if (deltaNanos >= AMBIENT_DRIFT_FRAME_INTERVAL_NANOS) {
                    lastStepNanos = frameNanos
                    val advance = (deltaNanos / NANOS_PER_MILLISECOND) / AMBIENT_DRIFT_CYCLE_MS
                    driftProgress.floatValue = (driftProgress.floatValue + advance) % 1f
                }
            }
        }
    }
    return driftProgress
}

@Composable
internal fun rememberPlayerBackdrop(
    ambientPalette: ArtworkAmbientPalette,
    backdropPath: AmbientBackdropPath,
    isPlaying: Boolean,
): DrawScope.() -> Unit {
    val themeColors = MaterialTheme.xyColors
    val colors = rememberBackdropColors(ambientPalette)
    val animatedAngleDeg = rememberBackdropAngle(backdropPath.angleDeg)
    val animatedOrb1X =
        animateFloatAsState(
            targetValue = backdropPath.orb1XFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb1X",
        )
    val animatedOrb1Y =
        animateFloatAsState(
            targetValue = backdropPath.orb1YFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb1Y",
        )
    val animatedOrb2X =
        animateFloatAsState(
            targetValue = backdropPath.orb2XFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb2X",
        )
    val animatedOrb2Y =
        animateFloatAsState(
            targetValue = backdropPath.orb2YFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb2Y",
        )
    val driftAmplitude =
        animateFloatAsState(
            targetValue = if (isPlaying) 1f else 0f,
            animationSpec = tween(durationMillis = XyMotion.Slow, easing = XyMotion.EaseOutQuart),
            label = "playerAmbientDriftAmplitude",
        )
    // Stop the throttled drift coroutine once the pause decay settles to zero.
    val drifting by remember { derivedStateOf { driftAmplitude.value > 0f } }
    val driftProgress = rememberAmbientDriftProgress(active = isPlaying || drifting)
    val renderer = remember { createAmbientBackdropRenderer() }
    val drawState = remember { AmbientBackdropDrawState() }
    val orbAlpha = if (themeColors.isLight) 0.86f else 0.84f

    // Each surface draws the same animation at its own size without per-frame Brush allocations.
    return remember(
        colors,
        animatedAngleDeg,
        animatedOrb1X,
        animatedOrb1Y,
        animatedOrb2X,
        animatedOrb2Y,
        driftAmplitude,
        driftProgress,
        renderer,
        drawState,
        orbAlpha,
    ) {
        {
            val backdropColors = colors.value
            val angle = (driftProgress.value * 2.0 * PI).toFloat()
            val amplitude = driftAmplitude.value
            val orbBaseRadius = min(size.width, size.height) * 1.02f
            drawState.updateLinearEndpoints(
                width = size.width,
                height = size.height,
                angleDeg = animatedAngleDeg.value,
            )
            drawState.startColor = backdropColors.start
            drawState.centerColor = backdropColors.center
            drawState.endColor = backdropColors.end
            drawState.highlightColor = backdropColors.highlight
            drawState.orb1X = size.width * (animatedOrb1X.value + 0.06f * amplitude * cos(angle))
            drawState.orb1Y = size.height * (animatedOrb1Y.value + 0.05f * amplitude * sin(angle))
            drawState.orb1Radius = orbBaseRadius
            drawState.orb2X = size.width * (animatedOrb2X.value + 0.06f * amplitude * sin(angle * 0.85f))
            drawState.orb2Y = size.height * (animatedOrb2Y.value + 0.05f * amplitude * cos(angle * 0.85f))
            drawState.orb2Radius = orbBaseRadius * 0.94f
            drawState.orbAlpha = orbAlpha
            renderer.draw(this, drawState)
        }
    }
}

private const val AMBIENT_DRIFT_CYCLE_MS = 22_000f
private const val AMBIENT_DRIFT_FRAME_INTERVAL_NANOS = 33_333_333L
private const val NANOS_PER_MILLISECOND = 1_000_000f
private const val AMBIENT_PATH_TRANSITION_MS = 680

internal val PlayerAmbientColorAnimationSpec = tween<Color>(
    durationMillis = XyMotion.Emphasized,
    easing = XyMotion.EaseOutQuart,
)

private val PlayerAmbientPathAnimationSpec = tween<Float>(
    durationMillis = AMBIENT_PATH_TRANSITION_MS,
    easing = XyMotion.EaseOutQuart,
)

internal val PlayerFallbackAmbientPalette = ArtworkAmbientPalette(
    primary = Color(0xFF684032),
    secondary = Color(0xFF344B50),
    highlight = Color(0xFF563950),
)
