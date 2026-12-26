package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.withInfiniteAnimationFrameNanos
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
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.repeatOnLifecycle
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.ui.theme.AmbientBackdropPath
import com.xymusic.app.ui.theme.AmbientBackdropStops
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/** One artwork request per current cover, shared by the mini bar, navigation and expanded player. */
internal class PlaybackArtwork(
    val palette: ArtworkAmbientPalette?,
    val mainBackdrop: (DrawScope.() -> Unit)?,
    val playerBackdrop: (DrawScope.() -> Unit)?,
)

@Composable
internal fun rememberPlaybackArtwork(
    uiState: PlayerUiState,
    mainBackdropEnabled: Boolean,
    playerVisible: Boolean,
): PlaybackArtwork {
    val current = uiState.player.currentItem
    val palette = rememberArtworkAmbientPalette(current?.artworkUrl, current?.artworkCacheKey)
        .takeUnless { current?.artworkUrl.isNullOrBlank() }
    val showMain = mainBackdropEnabled && palette != null
    val showPlayer = current != null && uiState.backdropMode != PlayerBackdropMode.THEME
    if (!showMain && !showPlayer) return remember(palette) { PlaybackArtwork(palette, null, null) }

    val movingHome = showMain && !playerVisible && uiState.player.shouldPauseOnToggle
    val dynamic = showPlayer && uiState.backdropMode == PlayerBackdropMode.DYNAMIC
    val scene = rememberBackdropScene(
        ambientPalette = palette ?: PlayerFallbackAmbientPalette,
        backdropPath = uiState.backdropPath,
        active = movingHome || dynamic,
    )
    val main = if (showMain) {
        scene.rememberDraw(if (movingHome) BackdropMotion.Home else BackdropMotion.Static)
    } else {
        null
    }
    val player = if (showPlayer) {
        scene.rememberDraw(if (dynamic) BackdropMotion.Dynamic else BackdropMotion.Static)
    } else {
        null
    }
    return remember(palette, main, player) { PlaybackArtwork(palette, main, player) }
}

@Composable
private fun rememberBackdropColors(ambientPalette: ArtworkAmbientPalette): State<AmbientBackdropStops> {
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
internal class AmbientDriftClock(
    private val frameIntervalNanos: Long = AMBIENT_DRIFT_FRAME_INTERVAL_NANOS,
) {
    var elapsedNanos = 0L
        private set

    // Allow for nanosecond rounding at exact multiples of the display period.
    private var pendingNanos = 1_000L

    fun advanceBy(deltaNanos: Long): Boolean {
        if (deltaNanos <= 0L) return false
        elapsedNanos = (elapsedNanos + deltaNanos % AMBIENT_REPEAT_NANOS) % AMBIENT_REPEAT_NANOS
        pendingNanos += deltaNanos
        if (pendingNanos < frameIntervalNanos) return false
        pendingNanos %= frameIntervalNanos
        return true
    }
}

internal fun primaryDriftAngle(elapsedNanos: Long): Float =
    ((elapsedNanos % AMBIENT_DRIFT_CYCLE_NANOS) * (2.0 * PI / AMBIENT_DRIFT_CYCLE_NANOS)).toFloat()

internal fun secondaryDriftAngle(elapsedNanos: Long): Float =
    ((elapsedNanos * 17L % AMBIENT_REPEAT_NANOS) * (2.0 * PI / AMBIENT_REPEAT_NANOS)).toFloat()

@Composable
private fun rememberAmbientDriftTime(active: Boolean, frameIntervalNanos: Long): LongState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val clock = remember(frameIntervalNanos) { AmbientDriftClock(frameIntervalNanos) }
    val elapsed = remember { mutableLongStateOf(0L) }
    LaunchedEffect(active, lifecycle, clock) {
        if (!active) return@LaunchedEffect
        // A dialog takes window focus while its host activity remains resumed.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            var lastFrame = withInfiniteAnimationFrameNanos { it }
            val advance: (Long) -> Unit = { frame ->
                if (clock.advanceBy(frame - lastFrame)) elapsed.longValue = clock.elapsedNanos
                lastFrame = frame
            }
            while (true) withInfiniteAnimationFrameNanos(advance)
        }
    }
    return elapsed
}

@Composable
internal fun rememberBackdropScene(
    ambientPalette: ArtworkAmbientPalette,
    backdropPath: AmbientBackdropPath,
    active: Boolean,
): BackdropScene {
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
    val path = remember(animatedAngleDeg, animatedOrb1X, animatedOrb1Y, animatedOrb2X, animatedOrb2Y) {
        derivedStateOf {
            AmbientBackdropPath(
                animatedAngleDeg.value,
                animatedOrb1X.value,
                animatedOrb1Y.value,
                animatedOrb2X.value,
                animatedOrb2Y.value,
            )
        }
    }
    val elapsed = rememberAmbientDriftTime(
        active = active,
        frameIntervalNanos = if (active) AMBIENT_FLOW_FRAME_INTERVAL_NANOS else AMBIENT_DRIFT_FRAME_INTERVAL_NANOS,
    )
    val orbAlpha = if (MaterialTheme.xyColors.isLight) 0.86f else 0.84f
    val renderer = remember { createAmbientBackdropRenderer() }
    return remember(colors, path, elapsed, orbAlpha, renderer) {
        BackdropScene(colors, path, elapsed, orbAlpha, renderer)
    }
}

internal enum class BackdropMotion { Static, Home, Dynamic }

/** A single clock, GPU renderer, and animated palette drive the page, dialogs, and mini bar. */
internal class BackdropScene(
    private val colors: State<AmbientBackdropStops>,
    private val path: State<AmbientBackdropPath>,
    private val elapsed: LongState,
    private val orbAlpha: Float,
    private val renderer: AmbientBackdropRenderer,
) {
    @Composable
    fun rememberDraw(motion: BackdropMotion): DrawScope.() -> Unit {
        val state = remember { AmbientBackdropDrawState() }
        return remember(this, motion, state) {
            {
                val stops = colors.value
                val layout = path.value
                if (motion == BackdropMotion.Dynamic) {
                    state.updateFlowDimensions(size.width, size.height, layout.angleDeg)
                    state.flowEnabled = true
                    state.timeSeconds = elapsed.longValue / 1_000_000_000f
                    state.baseStartColor = stops.start
                    state.baseEndColor = stops.center
                    state.primaryColor = stops.movingPrimary
                    state.accentColor = stops.movingAccent
                    state.highlightColor = stops.movingHighlight
                } else {
                    state.flowEnabled = false
                    state.updateLinearEndpoints(size.width, size.height, layout.angleDeg)
                    state.startColor = stops.start
                    state.centerColor = stops.center
                    state.endColor = stops.end
                    val time = if (motion == BackdropMotion.Home) elapsed.longValue else 0L
                    state.placeAmbientLights(layout, stops, time)
                }
                renderer.draw(this, state)
            }
        }
    }

    private fun AmbientBackdropDrawState.placeAmbientLights(
        layout: AmbientBackdropPath,
        stops: AmbientBackdropStops,
        time: Long,
    ) {
        val amplitude = if (time == 0L) 0f else MAIN_DRIFT_RADIUS
        val primary = primaryDriftAngle(time)
        val accent = secondaryDriftAngle(time)
        val radius = min(width, height) * 1.02f
        orb1X = width * (layout.orb1XFraction + amplitude * cos(primary))
        orb1Y = height * (layout.orb1YFraction + amplitude * VERTICAL_DRIFT_RATIO * sin(primary))
        orb2X = width * (layout.orb2XFraction + amplitude * sin(accent))
        orb2Y = height * (layout.orb2YFraction + amplitude * VERTICAL_DRIFT_RATIO * cos(accent))
        orb1Radius = Size(radius, radius)
        orb2Radius = orb1Radius * 0.94f
        primaryColor = stops.start
        highlightColor = stops.highlight
        orbAlpha = this@BackdropScene.orbAlpha
    }
}

private const val MAIN_DRIFT_RADIUS = 0.06f
private const val VERTICAL_DRIFT_RATIO = 5f / 6f
private const val AMBIENT_DRIFT_CYCLE_NANOS = 22_000_000_000L
private const val AMBIENT_REPEAT_NANOS = 20L * AMBIENT_DRIFT_CYCLE_NANOS
private const val AMBIENT_DRIFT_FRAME_INTERVAL_NANOS = 33_333_333L
private const val AMBIENT_FLOW_FRAME_INTERVAL_NANOS = 16_666_667L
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
