package com.xymusic.app.feature.player.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.testing.ComposeTestApplication
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class, qualifiers = "w360dp-h640dp-port-mdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlayerExpansionMotionTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun draggingInBothDirectionsDrawsOneCoverBetweenItsAnchorsOutsideThePagerClip() {
        val amount = mutableFloatStateOf(0f)
        val owner = mutableStateOf(PlayerExpansionMotion { amount.floatValue })
        lateinit var view: View
        rule.setContent {
            view = LocalView.current
            val motion = owner.value
            Box(Modifier.size(300.dp, 500.dp).background(Color.Black)) {
                Box(Modifier.offset(10.dp, 440.dp).size(40.dp).then(motion.miniBar)) {
                    Box(with(motion) { Modifier.fillMaxSize().miniCover() }.background(Color.Red))
                }
                Box(with(motion) { Modifier.fillMaxSize().surface() }) {
                    Box(
                        Modifier.fillMaxSize().graphicsLayer { translationY = (1f - motion.progress) * size.height },
                    ) {
                        Box(Modifier.offset(50.dp, 60.dp).size(200.dp).graphicsLayer { clip = true }) {
                            Box(with(motion) { Modifier.fillMaxSize().fullCover() }.background(Color.Red))
                        }
                    }
                }
            }
        }

        fun checkCover(progress: Float, centerX: Int, centerY: Int, width: Int) {
            rule.runOnIdle { amount.floatValue = progress }
            rule.runOnIdle {
                val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(pixels))
                    val red = Color.Red.toArgb()
                    val row = (0 until 300).filter { pixels.getPixel(it, centerY) == red }
                    val column = (0 until 500).filter { pixels.getPixel(centerX, it) == red }
                    assertThat(row).hasSize(width)
                    assertThat(column).hasSize(width)
                    assertThat(row.first()).isEqualTo(centerX - width / 2)
                    assertThat(column.first()).isEqualTo(centerY - width / 2)
                    if (progress > 0f) assertThat(pixels.getPixel(30, 460)).isNotEqualTo(red)
                } finally {
                    pixels.recycle()
                }
            }
        }

        checkCover(0f, 30, 460, 40)
        checkCover(0.25f, 60, 385, 80)
        checkCover(0.5f, 90, 310, 120)
        checkCover(0.75f, 120, 235, 160)
        checkCover(1f, 150, 160, 200)
        checkCover(0.5f, 90, 310, 120)
        // The layout modifiers stay identical when the animation owner changes mid-flight.
        rule.runOnIdle { owner.value = PlayerExpansionMotion { amount.floatValue } }
        checkCover(0.5f, 90, 310, 120)
        checkCover(0f, 30, 460, 40)
    }
}
