package com.xymusic.app.feature.player.presentation

import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.FrameMetrics
import android.view.Window
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.runComposeUiTest
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.settings.ActiveSecondaryLyricsTrack
import com.xymusic.app.ui.theme.XyMusicTheme
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlinx.coroutines.delay
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PlayerLyricsMotionDeviceTest {
    // Sample real pixels with a controlled clock. Never read the user's queue or play audio.
    @OptIn(ExperimentalTestApi::class)
    @Test
    fun lineBrightnessTracksItsPosition() = runComposeUiTest {
        val position = mutableFloatStateOf(0f)
        setContent { TestLyrics(position) }
        for (index in 1..3) {
            val target = onNodeWithTag(PlayerTestTags.lyricLine(index))
            waitForIdle()
            val start = target.sample()
            mainClock.autoAdvance = false
            runOnIdle { position.floatValue = (index * LINE_MS).toFloat() }
            val samples = List(12) {
                repeat(2) { mainClock.advanceTimeByFrame() }
                waitForIdle()
                target.sample()
            }
            mainClock.autoAdvance = true
            waitForIdle()
            verifyMotion(index, start, samples, target.sample())
        }
    }

    private fun SemanticsNodeInteraction.sample(): Sample {
        val y = fetchSemanticsNode().boundsInRoot.center.y
        val bitmap = captureToImage().asAndroidBitmap()
        val pixels = IntArray(bitmap.width * bitmap.height)
        bitmap.getPixels(pixels, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
        return Sample(y, pixels.maxOf { android.graphics.Color.green(it) })
    }

    private fun verifyMotion(index: Int, start: Sample, samples: List<Sample>, end: Sample) {
        assertThat(start.y).isGreaterThan(end.y)
        assertThat(end.green).isGreaterThan(start.green)
        val errors = samples.map { frame ->
            val travel = (start.y - frame.y) / (start.y - end.y)
            val highlight = (frame.green - start.green).toFloat() / (end.green - start.green)
            abs(travel - highlight)
        }
        val maxError = errors.max()
        val trace = (listOf(start) + samples + end).joinToString { "${it.y}/${it.green}" }
        report("positions", "line=$index y/green=$trace maxError=$maxError")
        assertThat(samples.count { it.y < start.y - 1 && it.y > end.y + 1 }).isAtLeast(5)
        // Allow a pixel of placement rounding and color quantization on low-density devices.
        assertThat(maxError).isLessThan(0.05f)
    }

    // Separate run under the actual display clock. Pixel capture would perturb these timings.
    @SdkSuppress(minSdkVersion = Build.VERSION_CODES.S)
    @Test
    fun automaticLineChangesRenderWithTheSystemFrameClock() {
        val finished = CountDownLatch(1)
        val timestamps = mutableListOf<Long>()
        var missed = 0
        var lostReports = 0
        val listener = Window.OnFrameMetricsAvailableListener { _, frame, dropped ->
            timestamps.add(frame.getMetric(FrameMetrics.INTENDED_VSYNC_TIMESTAMP))
            lostReports += dropped
            if (frame.getMetric(FrameMetrics.TOTAL_DURATION) > frame.getMetric(FrameMetrics.DEADLINE)) missed++
        }
        ActivityScenario.launch(ComponentActivity::class.java).use { scenario ->
            scenario.onActivity { activity ->
                val position = mutableFloatStateOf(0f)
                activity.setContent {
                    TestLyrics(position)
                    LaunchedEffect(Unit) {
                        delay(WARMUP_MS)
                        activity.window.addOnFrameMetricsAvailableListener(listener, Handler(Looper.getMainLooper()))
                        try {
                            for (line in 1 until LINE_COUNT) {
                                position.floatValue = (line * LINE_MS).toFloat()
                                delay(LINE_MS)
                            }
                        } finally {
                            activity.window.removeOnFrameMetricsAvailableListener(listener)
                            finished.countDown()
                        }
                    }
                }
            }
            assertThat(finished.await(15, TimeUnit.SECONDS)).isTrue()
            scenario.onActivity {
                val intervals = timestamps.zipWithNext { a, b -> ((b - a) / 1_000_000f).roundToInt() }
                val histogram = intervals.groupingBy { it }.eachCount().toSortedMap()
                report(
                    "timing",
                    "frames=${timestamps.size} missed=$missed lostReports=$lostReports intervalsMs=$histogram",
                )
                assertThat(timestamps).isNotEmpty()
            }
        }
    }

    @Composable
    private fun TestLyrics(position: State<Float>) {
        val state = PlayerUiState(
            lyrics = List(LINE_COUNT) { index ->
                val time = index * LINE_MS
                when (index) {
                    2 -> PlayerLyricLineUi(time, "双语测试", translation = "Translation")
                    3 -> PlayerLyricLineUi(time, "第一行\n第二行")
                    else -> PlayerLyricLineUi(time, "测试行 $index")
                }
            },
            synchronizedLyrics = true,
            hasLyricsTranslation = true,
            showLyricsTranslationButton = false,
            activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.TRANSLATION,
        )
        XyMusicTheme(darkTheme = true) {
            Box(Modifier.fillMaxSize().background(Color.Black), contentAlignment = Alignment.Center) {
                LyricsContent(
                    uiState = state,
                    onSeek = { error("No seek during automatic follow") },
                    paneWidth = 300.dp,
                    paneHeight = 280.dp,
                    modifier = Modifier.size(300.dp, 280.dp),
                    playbackPosition = position,
                    centerActiveLine = true,
                )
            }
        }
    }

    private data class Sample(val y: Float, val green: Int)

    private fun report(name: String, value: String) {
        InstrumentationRegistry.getInstrumentation().sendStatus(2, Bundle().apply { putString(name, value) })
    }

    private companion object {
        const val LINE_COUNT = 7
        const val LINE_MS = 600L
        const val WARMUP_MS = 800L
    }
}
