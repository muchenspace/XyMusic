package com.xymusic.app.core.ui.component

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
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
    fun editorPreservesBackdropContrastInBothThemes() = checkBackdrop(fillWindow = true)

    @Test
    fun choicePanelPreservesBackdropContrastInBothThemes() = checkBackdrop(fillWindow = false)

    private fun checkBackdrop(fillWindow: Boolean) {
        var dark by mutableStateOf(false)
        var showBackdrop by mutableStateOf(true)
        var solid = Color.Unspecified
        lateinit var view: View
        val gradient = Brush.horizontalGradient(listOf(Color.Red, Color.Blue))
        val draw: DrawScope.() -> Unit = { drawRect(gradient) }
        rule.setContent {
            XyMusicTheme(darkTheme = dark) {
                solid = MaterialTheme.xyColors.glass.panel.copy(alpha = 1f)
                GlassDialog({}, "Title", fillWindow = fillWindow, drawBackdrop = draw.takeIf { showBackdrop }) {
                    view = LocalView.current
                    Spacer(Modifier.fillMaxWidth().height(48.dp).testTag("sample"))
                }
            }
        }

        fun sample(): Pair<Color, Color> {
            val bounds = rule.onNodeWithTag("sample").fetchSemanticsNode().boundsInRoot
            return rule.runOnIdle {
                val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(bitmap))
                    val y = bounds.center.y.toInt()
                    val left = Color(bitmap.getPixel(bounds.left.toInt(), y))
                    val right = Color(bitmap.getPixel(bounds.right.toInt() - 1, y))
                    left to right
                } finally {
                    bitmap.recycle()
                }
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
}
