package com.xymusic.app.feature.player.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Canvas
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.DefaultAmbientBackdropPath
import com.xymusic.app.ui.theme.XyMusicTheme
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
    fun changingTracksAnimatesTheGradientAndPausingStopsTheGlows() {
        var palette by mutableStateOf(ArtworkAmbientPalette(Color.Red, Color.Magenta, Color.Yellow))
        var path by mutableStateOf(DefaultAmbientBackdropPath)
        var playing by mutableStateOf(true)
        lateinit var draw: DrawScope.() -> Unit
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            XyMusicTheme {
                draw = rememberPlayerBackdrop(palette, path, playing)
            }
        }

        fun frameAfter(millis: Long): IntArray {
            // Drain pending snapshot changes even when the paused scene has no active frame clock.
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

        composeRule.runOnIdle { playing = false }
        val paused = frameAfter(900)
        assertThat(frameAfter(500)).isEqualTo(paused)
        composeRule.runOnIdle { playing = true }
        assertThat(frameAfter(1_200)).isNotEqualTo(paused)
    }

    @Test
    fun shaderMatrixRendererReusesShadersAcrossDriftAndUpdatesOnColorChange() {
        val renderer = ShaderMatrixAmbientBackdropRenderer()
        val state =
            AmbientBackdropDrawState().apply {
                updateLinearEndpoints(width = SAMPLE_WIDTH.toFloat(), height = SAMPLE_HEIGHT.toFloat(), angleDeg = 145f)
                startColor = Color(0xFF42192A)
                centerColor = Color(0xFF28182E)
                endColor = Color(0xFF141822)
                highlightColor = Color(0xFF8C364A)
                orb1X = 12f
                orb1Y = 20f
                orb1Radius = 40f
                orb2X = 32f
                orb2Y = 56f
                orb2Radius = 36f
                orbAlpha = 0.84f
            }

        val first = renderPixels { renderer.draw(this, state) }
        assertThat(renderer.shaderBuildCount).isEqualTo(3)

        state.orb1X = 24f
        state.orb2Y = 30f
        val drifted = renderPixels { renderer.draw(this, state) }
        assertThat(drifted).isNotEqualTo(first)
        assertThat(renderer.shaderBuildCount).isEqualTo(3)

        state.startColor = Color(0xFF12384C)
        state.highlightColor = Color(0xFF2E7C8A)
        val recolored = renderPixels { renderer.draw(this, state) }
        assertThat(recolored).isNotEqualTo(drifted)
        assertThat(renderer.shaderBuildCount).isGreaterThan(3)
    }

    private fun renderPixels(draw: DrawScope.() -> Unit): IntArray {
        val bitmap = ImageBitmap(SAMPLE_WIDTH, SAMPLE_HEIGHT)
        val canvas = Canvas(bitmap)
        CanvasDrawScope().draw(
            density = Density(1f),
            layoutDirection = LayoutDirection.Ltr,
            canvas = canvas,
            size = Size(SAMPLE_WIDTH.toFloat(), SAMPLE_HEIGHT.toFloat()),
            block = draw,
        )
        return IntArray(SAMPLE_WIDTH * SAMPLE_HEIGHT).also { pixels ->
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
