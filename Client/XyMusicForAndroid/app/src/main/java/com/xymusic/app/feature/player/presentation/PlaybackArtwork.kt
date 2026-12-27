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
import androidx.compose.runtime.produceState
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
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkPaletteResult
import com.xymusic.app.domain.artwork.ArtworkPaletteUseCases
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
    val palette: ArtworkPalette?,
    val mainBackdrop: (DrawScope.() -> Unit)?,
    val playerBackdrop: (DrawScope.() -> Unit)?,
    val miniBarBackdrop: (DrawScope.() -> Unit)?,
)

@Composable
internal fun rememberPlaybackArtwork(
    uiState: PlayerUiState,
    palettes: ArtworkPaletteUseCases,
    mainBackdropEnabled: Boolean,
    playerVisible: Boolean,
    isMiniBarVisible: () -> Boolean,
): PlaybackArtwork {
    val current = uiState.player.currentItem
    val palette = rememberArtworkPalette(palettes, current?.artworkUrl, current?.artworkCacheKey)
    if (palette == null || uiState.backdropMode == PlayerBackdropMode.THEME) {
        return remember(palette) { PlaybackArtwork(palette, null, null, null) }
    }
    val showBar = uiState.playerBarBackdropEnabled

    val dynamic = uiState.backdropMode == PlayerBackdropMode.DYNAMIC
    val motion = if (dynamic) BackdropMotion.Dynamic else BackdropMotion.Static
    val surfaceVisible = remember(mainBackdropEnabled, playerVisible, showBar, isMiniBarVisible) {
        { mainBackdropEnabled || playerVisible || (showBar && isMiniBarVisible()) }
    }
    val scene = rememberBackdropScene(
        ambientPalette = palette,
        backdropPath = uiState.backdropPath,
        active = dynamic,
        hasVisibleSurface = surfaceVisible,
    )
    val main = if (mainBackdropEnabled) scene.rememberDraw(motion) else null
    val player = scene.rememberDraw(motion)
    return remember(palette, main, player, showBar) {
        PlaybackArtwork(palette, main, player, miniBarBackdrop = player.takeIf { showBar })
    }
}

@Composable
internal fun rememberArtworkPalette(
    palettes: ArtworkPaletteUseCases,
    artworkUrl: String?,
    cacheKey: String?,
): ArtworkPalette? {
    if (artworkUrl.isNullOrBlank()) return null
    // The previous scene remains mounted only during the transition to another valid source.
    val result by produceState<ArtworkPaletteResult>(ArtworkPaletteResult.Empty, palettes, artworkUrl, cacheKey) {
        value = palettes.load(artworkUrl, cacheKey)
    }
    return when (val current = result) {
        is ArtworkPaletteResult.Ready -> current.palette
        is ArtworkPaletteResult.Failed, ArtworkPaletteResult.Empty, ArtworkPaletteResult.Cancelled -> null
    }
}

@Composable
private fun rememberBackdropColors(ambientPalette: ArtworkPalette): State<AmbientBackdropStops> {
    val theme = MaterialTheme.xyColors
    // Convert to display colors once per target. Only the finished stops are animated.
    val target = remember(theme.isLight, ambientPalette) { resolvePlayerBackdropColors(theme, ambientPalette) }
    val start = animateColorAsState(target.start, PlayerAmbientColorAnimationSpec, label = "start")
    val center = animateColorAsState(target.center, PlayerAmbientColorAnimationSpec, label = "center")
    val highlight = animateColorAsState(target.highlight, PlayerAmbientColorAnimationSpec, label = "highlight")
    val end = animateColorAsState(target.end, PlayerAmbientColorAnimationSpec, label = "end")
    val glow = animateColorAsState(target.glow, PlayerAmbientColorAnimationSpec, label = "glow")
    val primary = animateColorAsState(target.movingPrimary, PlayerAmbientColorAnimationSpec, label = "primary")
    val secondary = animateColorAsState(target.movingAccent, PlayerAmbientColorAnimationSpec, label = "secondary")
    val accent = animateColorAsState(target.movingHighlight, PlayerAmbientColorAnimationSpec, label = "accent")
    val secondaryGain = animateFloatAsState(target.secondaryGain, PlayerAmbientGainSpec, label = "secondaryGain")
    val accentGain = animateFloatAsState(target.accentGain, PlayerAmbientGainSpec, label = "accentGain")
    return remember(target) {
        derivedStateOf {
            AmbientBackdropStops(
                start = start.value,
                center = center.value,
                highlight = highlight.value,
                end = end.value,
                glow = glow.value,
                movingPrimary = primary.value,
                movingAccent = secondary.value,
                movingHighlight = accent.value,
                secondaryGain = secondaryGain.value,
                accentGain = accentGain.value,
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
internal class AmbientDriftClock(private var frameIntervalNanos: Long = AMBIENT_FLOW_FRAME_INTERVAL_NANOS) {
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
    ambientPalette: ArtworkPalette,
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
                    state.secondaryGain = stops.secondaryGain
                    state.accentGain = stops.accentGain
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

    private fun AmbientBackdropDrawState.placeStaticLights(layout: AmbientBackdropPath, stops: AmbientBackdropStops) {
        val radius = min(width, height) * 1.02f
        orb1X = width * layout.orb1XFraction
        orb1Y = height * layout.orb1YFraction
        orb2X = width * layout.orb2XFraction
        orb2Y = height * layout.orb2YFraction
        orb1Radius = Size(radius, radius)
        orb2Radius = orb1Radius * 0.94f
        primaryColor = stops.glow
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

private val PlayerAmbientGainSpec = tween<Float>(
    durationMillis = XyMotion.Emphasized,
    easing = XyMotion.EaseOutQuart,
)
