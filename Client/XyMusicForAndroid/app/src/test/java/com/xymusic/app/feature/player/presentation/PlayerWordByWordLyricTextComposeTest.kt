package com.xymusic.app.feature.player.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = ComposeTestApplication::class,
)
class PlayerWordByWordLyricTextComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun highlightOverlayDoesNotDuplicateSemanticsOrRecomposeForPositionUpdates() {
        lateinit var playbackPosition: MutableFloatState
        var compositionCount = 0
        val text = "逐字歌词"

        composeRule.setContent {
            XyMusicTheme {
                playbackPosition = remember { mutableFloatStateOf(1_000f) }
                SideEffect { compositionCount++ }
                WordByWordLyricText(
                    text = text,
                    words = listOf(
                        PlayerLyricWordUi(1_000, "逐"),
                        PlayerLyricWordUi(1_500, "字"),
                        PlayerLyricWordUi(2_000, "歌"),
                        PlayerLyricWordUi(2_500, "词"),
                    ),
                    playbackPosition = playbackPosition,
                    baseColor = Color.Gray,
                    highlightColor = Color.White,
                    style = TextStyle(fontSize = 24.sp, lineHeight = 32.sp),
                )
            }
        }
        composeRule.waitForIdle()

        composeRule
            .onAllNodesWithText(text, useUnmergedTree = true)
            .assertCountEquals(1)
        composeRule.runOnIdle {
            assertThat(compositionCount).isEqualTo(1)
            playbackPosition.floatValue = 1_750f
        }
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            assertThat(compositionCount).isEqualTo(1)
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun incrementalHighlightRewindsAndRebuildsAfterWrapping() {
        val position = mutableFloatStateOf(0f)
        val width = mutableFloatStateOf(220f)
        lateinit var view: View
        val words = listOf(
            PlayerLyricWordUi(0, "AB ", endTimeMs = 1_000),
            PlayerLyricWordUi(1_000, "CD ", endTimeMs = 2_000),
            PlayerLyricWordUi(2_000, "EF", endTimeMs = 3_000),
        )
        composeRule.setContent {
            XyMusicTheme {
                view = LocalView.current
                WordByWordLyricText(
                    text = "AB CD EF",
                    words = words,
                    playbackPosition = position,
                    modifier = Modifier.width(width.floatValue.dp),
                    baseColor = Color.Gray,
                    highlightColor = Color.White,
                    style = TextStyle(fontSize = 24.sp, lineHeight = 32.sp),
                )
            }
        }
        composeRule.waitForIdle()
        fun render(time: Float): IntArray {
            composeRule.runOnIdle { position.floatValue = time }
            return composeRule.runOnIdle {
                // Wrapping changes the root view height. Capture all rows on every layout.
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(bitmap))
                    IntArray(bitmap.width * bitmap.height).also {
                        bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
                    }
                } finally {
                    bitmap.recycle()
                }
            }
        }

        val first = render(1_400f)
        assertThat(render(2_400f)).isNotEqualTo(first)
        assertThat(render(1_400f)).isEqualTo(first)
        composeRule.runOnIdle { width.floatValue = 54f }
        val wrapped = render(1_400f)
        assertThat(wrapped).isNotEqualTo(first)
        assertThat(render(2_400f)).isNotEqualTo(wrapped)
        assertThat(render(1_400f)).isEqualTo(wrapped)
        composeRule.runOnIdle { width.floatValue = 220f }
        assertThat(render(1_400f)).isEqualTo(first)
    }

    @Test
    fun rightToLeftTextCanWrapAcrossMultipleLines() {
        val text = "שלום עולם ארוך מאוד"

        composeRule.setContent {
            XyMusicTheme {
                WordByWordLyricText(
                    text = text,
                    words = text.mapIndexed { index, character ->
                        PlayerLyricWordUi(1_000L + index * 100, character.toString())
                    },
                    playbackPosition = remember { mutableFloatStateOf(2_000f) },
                    modifier = Modifier.width(64.dp),
                    baseColor = Color.Gray,
                    highlightColor = Color.White,
                    style = TextStyle(fontSize = 24.sp, lineHeight = 30.sp),
                )
            }
        }
        composeRule.waitForIdle()

        val bounds = composeRule.onNodeWithText(text).fetchSemanticsNode().boundsInRoot
        assertThat(bounds.height).isGreaterThan(bounds.width)
    }
}
