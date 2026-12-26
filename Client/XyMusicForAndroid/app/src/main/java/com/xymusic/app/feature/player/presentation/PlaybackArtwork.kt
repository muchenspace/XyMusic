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
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalView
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
import kotlin.math.ceil
import kotlin.math.min
import kotlin.math.roundToLong
import kotlinx.coroutines.flow.collectLatest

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
    hasVisibleDynamicSurface: () -> Boolean,
): PlaybackArtwork {
    val current = uiState.player.currentItem
    val palette = rememberArtworkAmbientPalette(current?.artworkUrl, current?.artworkCacheKey)
        .takeUnless { current?.artworkUrl.isNullOrBlank() }
    val showPlayer = current != null && uiState.backdropMode != PlayerBackdropMode.THEME
    val showMain = mainBackdropEnabled && palette != null && uiState.backdropMode != PlayerBackdropMode.THEME
    if (!showMain && !showPlayer) return remember(palette) { PlaybackArtwork(palette, null, null) }

    val dynamic = uiState.backdropMode == PlayerBackdropMode.DYNAMIC
    val motion = if (dynamic) BackdropMotion.Dynamic else BackdropMotion.Static
    val surfaceVisible = remember(showMain, playerVisible, hasVisibleDynamicSurface) {
        { showMain || playerVisible || hasVisibleDynamicSurface() }
    }
    val scene = rememberBackdropScene(
        ambientPalette = palette ?: PlayerFallbackAmbientPalette,
        backdropPath = uiState.backdropPath,
        active = dynamic,
        hasVisibleSurface = surfaceVisible,
    )
    val main = if (showMain) scene.rememberDraw(motion) else null
    val player = if (showPlayer) scene.rememberDraw(motion) else null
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

// Wraps on the exact 60s aurora shader cycle while preserving sub-frame remainders across refresh rates.
internal class AmbientDriftClock(
    private var frameIntervalNanos: Long = AMBIENT_FLOW_FRAME_INTERVAL_NANOS,
) {
    var elapsedNanos = 0L
        private set

    // Allow for nanosecond rounding at exact multiples of the display period.
    private var pendingNanos = 1_000L

    fun updateFrameInterval(intervalNanos: Long) {
        if (intervalNanos <= 0L || intervalNanos == frameIntervalNanos) return
        frameIntervalNanos = intervalNanos
        pendingNanos = pendingNanos.coerceAtMost(intervalNanos)
    }

    fun advanceBy(deltaNanos: Long): Boolean {
        if (deltaNanos <= 0L) return false
        elapsedNanos = (elapsedNanos + deltaNanos % AMBIENT_FLOW_CYCLE_NANOS) % AMBIENT_FLOW_CYCLE_NANOS
        pendingNanos += deltaNanos
        if (pendingNanos < frameIntervalNanos) return false
        pendingNanos %= frameIntervalNanos
        return true
    }
}

/** Pick an integer display-period divisor targeting <=60fps so 90Hz panels tick evenly every 2 frames (45fps). */
internal fun ambientFlowFrameIntervalNanos(refreshRateHz: Float?): Long {
    if (refreshRateHz == null || !refreshRateHz.isFinite() || refreshRateHz < 30f) {
        return AMBIENT_FLOW_FRAME_INTERVAL_NANOS
    }
    val divisor = ceil(refreshRateHz / 60.5f).toInt().coerceAtLeast(1)
    return (divisor * 1_000_000_000.0 / refreshRateHz).roundToLong()
}

@Composable
private fun rememberAmbientDriftTime(active: Boolean, hasVisibleSurface: () -> Boolean): LongState {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val view = LocalView.current
    val clock = remember { AmbientDriftClock() }
    val elapsed = remember { mutableLongStateOf(0L) }
    LaunchedEffect(active, lifecycle, view, clock, hasVisibleSurface) {
        if (!active) return@LaunchedEffect
        // A dialog takes window focus while its host activity remains resumed.
        lifecycle.repeatOnLifecycle(Lifecycle.State.RESUMED) {
            clock.updateFrameInterval(ambientFlowFrameIntervalNanos(view.display?.refreshRate))
            snapshotFlow(hasVisibleSurface).collectLatest { visible ->
                if (!visible) return@collectLatest
                var lastFrame = withInfiniteAnimationFrameNanos { it }
                val advance: (Long) -> Unit = { frame ->
                    if (clock.advanceBy(frame - lastFrame)) elapsed.longValue = clock.elapsedNanos
                    lastFrame = frame
                }
                while (true) withInfiniteAnimationFrameNanos(advance)
            }
        }
    }
    return elapsed
}

@Composable
internal fun rememberBackdropScene(
    ambientPalette: ArtworkAmbientPalette,
    backdropPath: AmbientBackdropPath,
    active: Boolean,
    hasVisibleSurface: () -> Boolean = { true },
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
    val elapsed = rememberAmbientDriftTime(active = active, hasVisibleSurface = hasVisibleSurface)
    val orbAlpha = if (MaterialTheme.xyColors.isLight) 0.86f else 0.84f
    val renderer = remember { createAmbientBackdropRenderer() }
    return remember(colors, path, elapsed, orbAlpha, renderer) {
        BackdropScene(colors, path, elapsed, orbAlpha, renderer)
    }
}

internal enum class BackdropMotion { Static, Dynamic }

/** A single clock, GPU renderer, and animated palette drive the page, main window, dialogs, and mini bar. */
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
                    state.placeStaticLights(layout, stops)
                }
                renderer.draw(this, state)
            }
        }
    }

    private fun AmbientBackdropDrawState.placeStaticLights(
        layout: AmbientBackdropPath,
        stops: AmbientBackdropStops,
    ) {
        val radius = min(width, height) * 1.02f
        orb1X = width * layout.orb1XFraction
        orb1Y = height * layout.orb1YFraction
        orb2X = width * layout.orb2XFraction
        orb2Y = height * layout.orb2YFraction
        orb1Radius = Size(radius, radius)
        orb2Radius = orb1Radius * 0.94f
        primaryColor = stops.start
        highlightColor = stops.highlight
        orbAlpha = this@BackdropScene.orbAlpha
    }
}

private const val AMBIENT_FLOW_CYCLE_NANOS = 60_000_000_000L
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
