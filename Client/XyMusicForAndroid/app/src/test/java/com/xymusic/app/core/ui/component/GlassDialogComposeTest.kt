package com.xymusic.app.core.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import com.xymusic.app.ui.theme.xyColors
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class, qualifiers = "w390dp-h820dp-port")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GlassDialogComposeTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun editorPreservesBackdropContrastInBothThemes() = checkBackdrop(editor = true)

    @Test
    fun choicePanelPreservesBackdropContrastInBothThemes() = checkBackdrop(editor = false)

    private fun checkBackdrop(editor: Boolean) {
        var dark by mutableStateOf(false)
        var showBackdrop by mutableStateOf(true)
        var solid = Color.Unspecified
        lateinit var view: View
        val gradient = Brush.horizontalGradient(listOf(Color.Red, Color.Blue))
        val draw: DrawScope.() -> Unit = { drawRect(gradient) }
        rule.setContent {
            XyMusicTheme(darkTheme = dark) {
                solid = MaterialTheme.xyColors.glass.panel.copy(alpha = 1f)
                GlassDialog({}, "Title", drawBackdrop = draw.takeIf { showBackdrop }) {
                    view = LocalView.current
                    Spacer(Modifier.fillMaxWidth().height(48.dp).testTag("sample"))
                    if (editor) {
                        GlassTextField("Draft", {}, "Name")
                    } else {
                        Text("Choice")
                    }
                }
            }
        }

        fun sample(): Pair<Color, Color> {
            val bounds = rule.onNodeWithTag("sample").fetchSemanticsNode().boundsInRoot
            return samplePixels(view) { bitmap ->
                val y = bounds.center.y.toInt()
                val left = Color(bitmap.getPixel(bounds.left.toInt(), y))
                val right = Color(bitmap.getPixel(bounds.right.toInt() - 1, y))
                left to right
            }
        }

        for (darkTheme in listOf(false, true)) {
            rule.runOnIdle {
                dark = darkTheme
                showBackdrop = true
            }
            val (left, right) = sample()
            assertThat(left.red - right.red).isGreaterThan(0.5f)
            assertThat(right.blue - left.blue).isGreaterThan(0.5f)

            rule.runOnIdle { showBackdrop = false }
            val (plainLeft, plainRight) = sample()
            assertThat(plainLeft.toArgb()).isEqualTo(solid.toArgb())
            assertThat(plainRight).isEqualTo(plainLeft)
        }
    }

    @Test
    fun floatingLabelCutsOnlyTheBorderInBothThemes() {
        var dark by mutableStateOf(false)
        lateinit var view: View
        var gap = 0
        rule.setContent {
            XyMusicTheme(darkTheme = dark) {
                GlassDialog({}, "Server") {
                    view = LocalView.current
                    gap = with(LocalDensity.current) { 2.dp.roundToPx() }
                    GlassTextField("3000", {}, "Port", Modifier.testTag("field"), supportingText = "Hint")
                }
            }
        }
        val field = rule.onNodeWithTag("field")
        for (focused in listOf(false, true)) {
            if (focused) field.performClick()
            for (night in listOf(false, true)) {
                rule.runOnIdle { dark = night }
                val label = rule.onNodeWithText("Port", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                val bounds = field.fetchSemanticsNode().boundsInRoot
                val hint = rule.onNodeWithText("Hint", useUnmergedTree = true).fetchSemanticsNode().boundsInRoot
                samplePixels(view) { bitmap ->
                    // Sample inside the floating label's margin, away from the glyphs and stroke.
                    val x = label.left.toInt() - gap
                    val y = label.bottom.toInt() - gap
                    val fill = bitmap.getPixel(bounds.center.x.toInt(), y)
                    val panel = bitmap.getPixel(bounds.center.x.toInt(), hint.center.y.toInt())
                    assertThat(fill).isNotEqualTo(panel)
                    assertThat(bitmap.getPixel(x, y)).isEqualTo(fill)
                }
            }
        }
    }

    @Test
    fun onlyTapsOutsideThePanelDismissIt() {
        var dismissals = 0
        rule.setContent {
            XyMusicTheme {
                GlassDialog({ dismissals++ }, "Title", Modifier.testTag("window")) {
                    Spacer(Modifier.fillMaxWidth().height(48.dp).testTag("blank"))
                }
            }
        }
        rule.onNodeWithTag("blank").performTouchInput { click() }
        rule.runOnIdle { assertThat(dismissals).isEqualTo(0) }
        rule.onNodeWithTag("window").performTouchInput { click(topLeft) }
        rule.runOnIdle { assertThat(dismissals).isEqualTo(1) }
    }

    private fun <T> samplePixels(view: View, sample: (Bitmap) -> T): T = rule.runOnIdle {
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        try {
            view.draw(Canvas(bitmap))
            sample(bitmap)
        } finally {
            bitmap.recycle()
        }
    }
}
