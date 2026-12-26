package com.xymusic.app.feature.player.presentation

import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.WindowInfo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.cacheArtworkAmbientPaletteForTest
import com.xymusic.app.core.ui.component.clearArtworkAmbientPaletteCacheForTest
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.DefaultAmbientBackdropPath
import com.xymusic.app.ui.theme.XyMusicTheme
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaybackArtworkComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun changingTracksAnimatesTheGradientAndStaticModeStopsTheGlows() {
        var palette by mutableStateOf(ArtworkAmbientPalette(Color.Red, Color.Magenta, Color.Yellow))
        var path by mutableStateOf(DefaultAmbientBackdropPath)
        var dynamic by mutableStateOf(true)
        lateinit var draw: DrawScope.() -> Unit
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            XyMusicTheme {
                val scene = rememberBackdropScene(palette, path, active = dynamic)
                draw = scene.rememberDraw(if (dynamic) BackdropMotion.Dynamic else BackdropMotion.Static)
            }
        }

        fun frameAfter(millis: Long): IntArray {
            // Drain pending snapshot changes even when the static scene has no active frame clock.
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(millis)
            return composeRule.runOnIdle { renderPixels(draw) }
        }

        val initial = frameAfter(100)
        val moving = frameAfter(1_200)
        assertThat(moving).isNotEqualTo(initial)

        composeRule.runOnIdle {
            palette = ArtworkAmbientPalette(Color.Blue, Color.Green, Color.Cyan)
            path = path.copy(angleDeg = 300f)
        }
        val transition = frameAfter(150)
        val settled = frameAfter(900)
        assertThat(transition).isNotEqualTo(moving)
        assertThat(transition).isNotEqualTo(settled)

        composeRule.runOnIdle { dynamic = false }
        val still = frameAfter(900)
        assertThat(frameAfter(500)).isEqualTo(still)
        composeRule.runOnIdle { dynamic = true }
        assertThat(frameAfter(1_200)).isNotEqualTo(still)
    }

    @Test
    fun playerModesControlRenderedFramesEvenWithTheMainBackdropEnabled() {
        val track = PlayerQueueItem(
            queueItemId = "item",
            trackId = "track",
            title = "Track",
            artistNames = listOf("Artist"),
            albumTitle = "Album",
            artworkUrl = "https://media.example.test/cover",
            artworkCacheKey = "cover",
            durationMs = 120_000,
        )
        val playing = PlayerState(
            playbackState = PlaybackState.READY,
            queue = listOf(track),
            currentQueueItemId = track.queueItemId,
            isPlaying = true,
            playWhenReady = true,
        )
        var state by mutableStateOf(PlayerUiState(player = playing))
        var expanded by mutableStateOf(true)
        lateinit var artwork: PlaybackArtwork
        composeRule.mainClock.autoAdvance = false
        fun select(mode: PlayerBackdropMode) {
            composeRule.runOnIdle { state = state.copy(backdropMode = mode) }
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }

        fun frame(): IntArray {
            composeRule.mainClock.advanceTimeBy(1_200)
            return composeRule.runOnIdle { renderPixels(checkNotNull(artwork.playerBackdrop)) }
        }

        cacheArtworkAmbientPaletteForTest("cover", ArtworkAmbientPalette(Color.Red, Color.Magenta, Color.Yellow))
        try {
            composeRule.setContent {
                XyMusicTheme(darkTheme = true) {
                    artwork = rememberPlaybackArtwork(state, mainBackdropEnabled = true, playerVisible = expanded)
                }
            }
            val initial = frame()
            val home = renderPixels(checkNotNull(artwork.mainBackdrop))
            assertThat(meanChannelChange(initial, frame())).isGreaterThan(10.0)
            composeRule.runOnIdle {
                state = state.copy(player = playing.copy(isPlaying = false, playWhenReady = false))
            }
            val paused = frame()
            assertThat(meanChannelChange(paused, frame())).isGreaterThan(10.0)
            composeRule.runOnIdle { expanded = false }
            val collapsed = frame()
            assertThat(meanChannelChange(collapsed, frame())).isGreaterThan(10.0)
            select(PlayerBackdropMode.STATIC)
            val still = frame()
            assertThat(frame().contentEquals(still)).isTrue()
            assertThat(still).isEqualTo(home)
            select(PlayerBackdropMode.THEME)
            assertThat(artwork.playerBackdrop).isNull()
            assertThat(renderPixels(checkNotNull(artwork.mainBackdrop))).isEqualTo(home)
            select(PlayerBackdropMode.DYNAMIC)
            val restarted = frame()
            assertThat(frame().contentEquals(restarted)).isFalse()
        } finally {
            clearArtworkAmbientPaletteCacheForTest()
        }
    }

    @Test
    fun flowingColorsChangeFromTheFirstSecondAcrossPortraitAndNarrowPanels() {
        var dark by mutableStateOf(false)
        var palette by mutableStateOf(ArtworkAmbientPalette(Color(0xFF496879), Color(0xFF1D3551), Color(0xFFBC6655)))
        lateinit var draw: DrawScope.() -> Unit
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            XyMusicTheme(darkTheme = dark) {
                draw = rememberBackdropScene(palette, DefaultAmbientBackdropPath, true)
                    .rememberDraw(BackdropMotion.Dynamic)
            }
        }

        fun sample() = composeRule.runOnIdle {
            listOf(renderPixels(draw), renderPixels(draw, 96, 40), renderPixels(draw, 120, 20))
        }

        fun verifySeconds(count: Int, minimumDelta: Double) {
            var previous = sample()
            repeat(count) {
                composeRule.mainClock.advanceTimeBy(1_000)
                val next = sample()
                for (i in previous.indices) {
                    assertThat(meanChannelChange(previous[i], next[i])).isGreaterThan(minimumDelta)
                }
                previous = next
            }
        }

        verifySeconds(10, 10.0)
        composeRule.runOnIdle { dark = true }
        composeRule.mainClock.advanceTimeBy(800)
        verifySeconds(10, 8.0)
        composeRule.runOnIdle { palette = ArtworkAmbientPalette(Color.Gray, Color.Gray, Color.Gray) }
        composeRule.mainClock.advanceTimeBy(800)
        verifySeconds(10, 3.5)
    }

    private fun meanChannelChange(before: IntArray, after: IntArray): Double {
        fun delta(a: Int, b: Int, shift: Int) = abs(((a shr shift) and 255) - ((b shr shift) and 255))
        val sum = before.indices.sumOf { index ->
            val a = before[index]
            val b = after[index]
            maxOf(delta(a, b, 16), delta(a, b, 8), delta(a, b, 0))
        }
        return sum.toDouble() / before.size
    }

    @Test
    fun dialogFocusKeepsTheDriftRunningOnlyWhileTheActivityIsResumed() {
        val host = object : LifecycleOwner {
            override val lifecycle = LifecycleRegistry(this)
        }
        val unfocusedWindow = object : WindowInfo {
            override val isWindowFocused = false
        }
        lateinit var draw: DrawScope.() -> Unit
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnUiThread { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        composeRule.setContent {
            CompositionLocalProvider(LocalLifecycleOwner provides host, LocalWindowInfo provides unfocusedWindow) {
                XyMusicTheme {
                    draw = rememberBackdropScene(PlayerFallbackAmbientPalette, DefaultAmbientBackdropPath, true)
                        .rememberDraw(BackdropMotion.Dynamic)
                }
            }
        }

        fun frame(): IntArray {
            composeRule.mainClock.advanceTimeBy(1_200)
            return composeRule.runOnIdle { renderPixels(draw) }
        }

        val first = frame()
        val moving = frame()
        assertThat(moving.contentEquals(first)).isFalse()
        composeRule.runOnIdle { host.lifecycle.currentState = Lifecycle.State.STARTED }
        assertThat(frame().contentEquals(moving)).isTrue()
        composeRule.runOnIdle { host.lifecycle.currentState = Lifecycle.State.RESUMED }
        assertThat(frame().contentEquals(moving)).isFalse()
        composeRule.runOnIdle { host.lifecycle.currentState = Lifecycle.State.DESTROYED }
    }

    @Test
    fun alternatingPlayerAndDialogSizesReuseTheirShaders() {
        val renderer = ShaderMatrixAmbientBackdropRenderer()
        val state = AmbientBackdropDrawState()
        fun drawAt(width: Float, height: Float) = renderPixels(draw = {
            state.updateLinearEndpoints(width, height, 145f)
            state.orb1Radius = Size(width, height)
            state.orb2Radius = Size(width * 0.9f, height * 0.9f)
            state.orb1X += 1f
            renderer.draw(this, state)
        })
        drawAt(48f, 96f)
        drawAt(40f, 24f)
        val builds = renderer.shaderBuildCount
        repeat(5) {
            drawAt(48f, 96f)
            drawAt(40f, 24f)
        }
        assertThat(renderer.shaderBuildCount).isEqualTo(builds)
    }

    @Test
    fun shaderMatrixFlowMovesVividOrbsReusesShadersAndLoopsContinuously() {
        val renderer = ShaderMatrixAmbientBackdropRenderer()
        val colors = resolvePlayerBackdropColors(
            com.xymusic.app.ui.theme.LightXyColors,
            ArtworkAmbientPalette(Color(0xFF1A3CC4), Color(0xFFFF66B2), Color(0xFF6CE08C)),
        )
        val state = AmbientBackdropDrawState().apply {
            flowEnabled = true
            angleDeg = 65f
            baseStartColor = colors.start
            baseEndColor = colors.center
            primaryColor = colors.movingPrimary
            accentColor = colors.movingAccent
            highlightColor = colors.movingHighlight
        }
        fun frame(seconds: Float, width: Float = SAMPLE_WIDTH.toFloat(), height: Float = SAMPLE_HEIGHT.toFloat()): IntArray {
            state.width = width
            state.height = height
            state.timeSeconds = seconds
            return renderPixels(draw = { renderer.draw(this, state) }, width = width.toInt(), height = height.toInt())
        }

        val start = frame(0f)
        val buildsAfterFirst = renderer.shaderBuildCount
        assertThat(buildsAfterFirst).isEqualTo(4)
        val later = frame(1.0f)
        // Alternating panel sizes and animated timestamps must reuse the cached GPU shaders.
        frame(2.0f, 96f, 40f)
        frame(2.5f)
        assertThat(renderer.shaderBuildCount).isEqualTo(buildsAfterFirst)
        assertThat(meanChannelChange(start, later)).isGreaterThan(10.0)

        val looped = frame(AMBIENT_FLOW_CYCLE_SECONDS)
        assertThat(meanChannelChange(start, looped)).isEqualTo(0.0)
        val m0 = computeAmbientFlowMotion(0f)
        val mLoop = computeAmbientFlowMotion(AMBIENT_FLOW_CYCLE_SECONDS)
        assertThat(mLoop.orb0X).isWithin(1e-4f).of(m0.orb0X)
        assertThat(mLoop.orb1Y).isWithin(1e-4f).of(m0.orb1Y)
        assertThat(mLoop.orb2Radius).isWithin(1e-4f).of(m0.orb2Radius)
    }

    @Test
    fun shaderMatrixRendererReusesShadersAcrossDriftAndUpdatesOnColorChange() {
        val renderer = ShaderMatrixAmbientBackdropRenderer()
        val state =
            AmbientBackdropDrawState().apply {
                updateLinearEndpoints(width = SAMPLE_WIDTH.toFloat(), height = SAMPLE_HEIGHT.toFloat(), angleDeg = 145f)
                startColor = Color(0xFF42192A)
                primaryColor = Color(0xFF8C364A)
                centerColor = Color(0xFF28182E)
                endColor = Color(0xFF141822)
                highlightColor = Color(0xFF8C364A)
                orb1X = 12f
                orb1Y = 20f
                orb1Radius = Size(40f, 40f)
                orb2X = 32f
                orb2Y = 56f
                orb2Radius = Size(36f, 36f)
                orbAlpha = 0.84f
            }

        val first = renderPixels(draw = { renderer.draw(this, state) })
        assertThat(renderer.shaderBuildCount).isEqualTo(3)

        state.orb1X = 24f
        state.orb2Y = 30f
        val drifted = renderPixels(draw = { renderer.draw(this, state) })
        assertThat(drifted).isNotEqualTo(first)
        assertThat(renderer.shaderBuildCount).isEqualTo(3)

        state.startColor = Color(0xFF12384C)
        state.highlightColor = Color(0xFF2E7C8A)
        val recolored = renderPixels(draw = { renderer.draw(this, state) })
        assertThat(recolored).isNotEqualTo(drifted)
        assertThat(renderer.shaderBuildCount).isGreaterThan(3)
    }

    private fun renderPixels(
        draw: DrawScope.() -> Unit,
        width: Int = SAMPLE_WIDTH,
        height: Int = SAMPLE_HEIGHT,
    ): IntArray {
        val bitmap = ImageBitmap(width, height)
        val canvas = Canvas(bitmap)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(width.toFloat(), height.toFloat()),
            block = draw,
        )
        return IntArray(width * height).also { pixels ->
            bitmap.readPixels(pixels)
        }
    }

    private companion object {
        const val SAMPLE_WIDTH = 48
        const val SAMPLE_HEIGHT = 96
    }
}

class AmbientDriftClockTest {
    @Test
    fun bothGlowsStayContinuousAtEveryPrimaryLoopBoundary() {
        val clock = AmbientDriftClock()
        repeat(20) {
            clock.advanceBy(21_999_000_000L)
            val before = clock.elapsedNanos
            clock.advanceBy(1_000_000L)
            val after = clock.elapsedNanos
            for (angle in listOf(::primaryDriftAngle, ::secondaryDriftAngle)) {
                assertThat(sin(angle(before))).isWithin(0.0004f).of(sin(angle(after)))
                assertThat(cos(angle(before))).isWithin(0.0004f).of(cos(angle(after)))
            }
        }
        assertThat(clock.elapsedNanos).isEqualTo(0L)
    }

    @Test
    fun driftKeepsTheFrameRemainderAcrossDisplayRatesAndAStoppedClock() {
        for (refreshRate in listOf(60, 90, 120, 144)) {
            val clock = AmbientDriftClock()
            var last = 0L
            var updates = 0
            for (frame in 1..refreshRate) {
                val elapsed = frame * 1_000_000_000L / refreshRate
                if (clock.advanceBy(elapsed - last)) updates++
                last = elapsed
            }
            assertThat(updates).isEqualTo(30)
            assertThat(clock.advanceBy(0L)).isFalse()
            assertThat(clock.elapsedNanos).isEqualTo(1_000_000_000L)
            assertThat(clock.advanceBy(34_000_000L)).isTrue()
            assertThat(clock.elapsedNanos).isEqualTo(1_034_000_000L)
        }
    }
}
