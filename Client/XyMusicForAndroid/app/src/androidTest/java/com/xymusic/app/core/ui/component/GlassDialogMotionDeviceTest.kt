package com.xymusic.app.core.ui.component

import android.view.View
import androidx.compose.material3.Text
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionOnScreen
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.test.espresso.Espresso.pressBack
import androidx.test.ext.junit.runners.AndroidJUnit4
import com.xymusic.app.core.ui.server.ServerConfigTestTags
import com.xymusic.app.core.ui.server.ServerEndpointDialog
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.ui.theme.XyMusicTheme
import kotlin.math.abs
import kotlin.math.roundToInt
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class GlassDialogMotionDeviceTest {
    @get:Rule
    val rule = createComposeRule()

    @Test
    fun choiceDialogUsesTheHostHeightFromItsFirstLayout() {
        val heights = mutableListOf<Int>()
        val positions = mutableListOf<Int>()
        var hostHeight = 0
        rule.setContent {
            hostHeight = LocalWindowInfo.current.containerSize.height
            XyMusicTheme {
                GlassDialog(
                    onDismissRequest = {},
                    title = "Playback",
                    modifier = Modifier.onGloballyPositioned { heights.add(it.size.height) },
                ) {
                    Text(
                        text = "Choice",
                        modifier = Modifier.onGloballyPositioned {
                            positions.add(it.positionOnScreen().y.roundToInt())
                        },
                    )
                }
            }
        }
        rule.runOnIdle {
            assertTrue("No dialog layout", heights.isNotEmpty() && positions.isNotEmpty())
            // Compose can probe a full-screen dialog with one extra pixel during the first measure.
            assertTrue("Dialog heights: $heights", heights.all { abs(it - hostHeight) <= 1 })
            assertTrue("Content moved on open: $positions", positions.max() - positions.min() <= 1)
        }
    }

    @Test
    fun portFollowsKeyboardWithoutReversingOrMovingItsWindow() {
        val endpoint = checkNotNull(ServerEndpoint.parse("127.0.0.1", "3000"))
        rule.setContent {
            XyMusicTheme(darkTheme = true) {
                ServerEndpointDialog(currentEndpoint = endpoint, onDismiss = {}, onSave = {})
            }
        }
        val port = rule.onNodeWithTag(ServerConfigTestTags.Port)
        val node = port.fetchSemanticsNode()
        val opening = recordMotion(node, imeVisible = true) { port.performTouchInput { click() } }
        val closing = recordMotion(node, imeVisible = false) { pressBack() }

        assertTrue("Port did not move above keyboard: $opening", opening.last().top < opening.first().top)
        assertTrue("Downward jump on show: $opening", opening.zipWithNext().all { (a, b) -> b.top <= a.top + 1 })
        assertTrue("Upward jump on hide: $closing", closing.zipWithNext().all { (a, b) -> b.top >= a.top - 1 })
        assertEquals(opening.first().top, closing.last().top)
        val windowHeights = (opening + closing).map { it.windowHeight }.distinct()
        assertEquals("Window resized: $windowHeights", 1, windowHeights.size)
    }

    private fun recordMotion(node: SemanticsNode, imeVisible: Boolean, action: () -> Unit): List<Frame> {
        val view = checkNotNull(node.root as? ViewRootForTest).view
        val recorder = FrameRecorder(view, node, imeVisible)
        rule.runOnUiThread { recorder.run() }
        try {
            action()
            // Advance Compose's clock as well as platform frames while the focused
            // editor scrolls into view on short displays.
            rule.waitUntil(timeoutMillis = 8_000) { recorder.settled }
            rule.waitForIdle()
        } finally {
            rule.runOnUiThread { view.removeCallbacks(recorder) }
        }
        return rule.runOnUiThread { recorder.frames.toList() }
    }

    private data class Frame(val top: Int, val windowHeight: Int, val ime: Int)

    private class FrameRecorder(
        private val view: View,
        private val field: SemanticsNode,
        private val imeVisible: Boolean,
    ) : Runnable {
        val frames = mutableListOf<Frame>()

        @Volatile
        var settled = false
            private set
        private var stableFrames = 0

        override fun run() {
            val insets = checkNotNull(ViewCompat.getRootWindowInsets(view))
            val height = insets.getInsets(WindowInsetsCompat.Type.ime()).bottom
            val frame = Frame(field.positionOnScreen.y.roundToInt(), view.rootView.height, height)
            if (frame != frames.lastOrNull()) {
                frames.add(frame)
                stableFrames = 0
            } else if ((height > 0) == imeVisible) {
                stableFrames++
            }
            settled = stableFrames >= SETTLE_FRAMES
            view.postOnAnimation(this)
        }
    }

    private companion object {
        const val SETTLE_FRAMES = 12
    }
}
