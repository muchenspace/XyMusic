package com.xymusic.app.feature.player.presentation

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.drawscope.CanvasDrawScope
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.DrawStyle
import androidx.compose.ui.test.junit4.createComposeRule
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.DefaultAmbientBackdropPath
import com.xymusic.app.ui.theme.XyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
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

        fun frameAfter(millis: Long): List<Brush> {
            // Drain pending snapshot changes even when the paused scene has no active frame clock.
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            composeRule.mainClock.advanceTimeBy(millis)
            return composeRule.runOnIdle { BackdropRecorder().apply(draw).brushes }
        }

        val initial = frameAfter(100)
        val moving = frameAfter(500)
        assertThat(initial).hasSize(3)
        assertThat(moving.first()).isEqualTo(initial.first())
        assertThat(moving.drop(1)).isNotEqualTo(initial.drop(1))

        composeRule.runOnIdle {
            palette = ArtworkAmbientPalette(Color.Blue, Color.Green, Color.Cyan)
            path = path.copy(angleDeg = 300f)
        }
        val transition = frameAfter(150)
        val settled = frameAfter(900)
        assertThat(transition.first()).isNotEqualTo(moving.first())
        assertThat(transition.first()).isNotEqualTo(settled.first())

        composeRule.runOnIdle { playing = false }
        val paused = frameAfter(900)
        assertThat(frameAfter(500)).isEqualTo(paused)
        composeRule.runOnIdle { playing = true }
        assertThat(frameAfter(900).drop(1)).isNotEqualTo(paused.drop(1))
    }

    private class BackdropRecorder : DrawScope by CanvasDrawScope() {
        override val size = Size(360f, 740f)
        val brushes = mutableListOf<Brush>()

        override fun drawRect(
            color: Color,
            topLeft: Offset,
            size: Size,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode,
        ) = Unit

        override fun drawRect(
            brush: Brush,
            topLeft: Offset,
            size: Size,
            alpha: Float,
            style: DrawStyle,
            colorFilter: ColorFilter?,
            blendMode: BlendMode,
        ) {
            brushes += brush
        }
    }
}
