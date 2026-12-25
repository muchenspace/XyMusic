package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.LongState
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableLongStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.ui.theme.AmbientBackdropPath
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin
import kotlinx.coroutines.flow.collectLatest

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

// A 0.85 speed ratio is exactly 17 turns of the second glow for 20 of the first.
// Wrapping both phases at that common period keeps positions and velocities continuous.
internal class AmbientDriftClock {
    var elapsedNanos = 0L
        private set

    // Allow for nanosecond rounding at exact multiples of the display period.
    private var pendingNanos = 1_000L

    fun advanceBy(deltaNanos: Long): Boolean {
        if (deltaNanos <= 0L) return false
        elapsedNanos = (elapsedNanos + deltaNanos % AMBIENT_REPEAT_NANOS) % AMBIENT_REPEAT_NANOS
        pendingNanos += deltaNanos
        if (pendingNanos < AMBIENT_DRIFT_FRAME_INTERVAL_NANOS) return false
        pendingNanos %= AMBIENT_DRIFT_FRAME_INTERVAL_NANOS
        return true
    }
}

internal fun primaryDriftAngle(elapsedNanos: Long): Float =
    ((elapsedNanos % AMBIENT_DRIFT_CYCLE_NANOS) * (2.0 * PI / AMBIENT_DRIFT_CYCLE_NANOS)).toFloat()

internal fun secondaryDriftAngle(elapsedNanos: Long): Float =
    ((elapsedNanos * 17L % AMBIENT_REPEAT_NANOS) * (2.0 * PI / AMBIENT_REPEAT_NANOS)).toFloat()

@Composable
private fun rememberAmbientDriftTime(active: Boolean): LongState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val window = LocalWindowInfo.current
    val clock = remember { AmbientDriftClock() }
    val elapsed = remember { mutableLongStateOf(0L) }
    LaunchedEffect(active, lifecycle, window) {
        if (!active) return@LaunchedEffect
        lifecycle.repeatOnLifecycle(Lifecycle.State.STARTED) {
            // The editor shares this draw function. Keep the gradient and its phase while it has focus.
            snapshotFlow { window.isWindowFocused }.collectLatest { focused ->
                if (!focused) return@collectLatest
                var lastFrame = withFrameNanos { it }
                val advance: (Long) -> Unit = { frame ->
                    if (clock.advanceBy(frame - lastFrame)) elapsed.longValue = clock.elapsedNanos
                    lastFrame = frame
                }
                while (true) withFrameNanos(advance)
            }
        }
    }
    return elapsed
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
    val driftTime = rememberAmbientDriftTime(active = isPlaying || drifting)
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
        driftTime,
        renderer,
        drawState,
        orbAlpha,
    ) {
        {
            val backdropColors = colors.value
            val elapsedNanos = driftTime.longValue
            val angle = primaryDriftAngle(elapsedNanos)
            val secondAngle = secondaryDriftAngle(elapsedNanos)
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
            drawState.orb2X = size.width * (animatedOrb2X.value + 0.06f * amplitude * sin(secondAngle))
            drawState.orb2Y = size.height * (animatedOrb2Y.value + 0.05f * amplitude * cos(secondAngle))
            drawState.orb2Radius = orbBaseRadius * 0.94f
            drawState.orbAlpha = orbAlpha
            renderer.draw(this, drawState)
        }
    }
}

private const val AMBIENT_DRIFT_CYCLE_NANOS = 22_000_000_000L
private const val AMBIENT_REPEAT_NANOS = 20L * AMBIENT_DRIFT_CYCLE_NANOS
private const val AMBIENT_DRIFT_FRAME_INTERVAL_NANOS = 33_333_333L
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
