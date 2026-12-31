package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.MutableFloatState
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeUp
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.domain.settings.ActiveSecondaryLyricsTrack
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = ComposeTestApplication::class,
    qualifiers = "w740dp-h320dp-land",
)
class PlayerLyricsComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    @Config(qualifiers = "w354dp-h792dp-port")
    fun changingFontSizeResizesTimedWordsAndSecondaryTextWithoutLosingTheActiveLine() {
        val state = mutableStateOf(
            PlayerUiState(
                player = PlayerState(positionMs = 1_200, durationMs = 3_000),
                lyrics = listOf(
                    PlayerLyricLineUi(0, "Before"),
                    PlayerLyricLineUi(
                        timeMs = 1_000,
                        text = "AB",
                        words = listOf(PlayerLyricWordUi(1_000, "A"), PlayerLyricWordUi(1_500, "B")),
                        translation = "Translation",
                        romanization = "Reading",
                    ),
                    PlayerLyricLineUi(2_000, "After"),
                ),
                synchronizedLyrics = true,
                lyricsTiming = com.xymusic.app.core.model.media.LyricsTiming.WORD,
                hasLyricsTranslation = true,
                hasLyricsRomanization = true,
                activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.TRANSLATION,
            ),
        )
        composeRule.setContent {
            XyMusicTheme {
                Box(Modifier.size(width = 354.dp, height = 460.dp).testTag(LYRICS_PANE_TAG)) {
                    LyricsContent(
                        uiState = state.value,
                        paneWidth = 354.dp,
                        paneHeight = 460.dp,
                        onSeek = { error("Resizing must not seek") },
                        centerActiveLine = true,
                    )
                }
            }
        }

        fun styleOf(text: String): TextStyle {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(text, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().layoutInput.style
        }

        val active = composeRule.onNodeWithTag(PlayerTestTags.lyricLine(1))
        assertThat(styleOf("AB").fontSize.value).isWithin(0.01f).of(30f)
        assertThat(styleOf("AB").fontWeight).isEqualTo(FontWeight.Bold)
        assertThat(styleOf("Translation").fontWeight).isEqualTo(FontWeight.Medium)
        assertThat(styleOf("AB").lineBreak).isEqualTo(LineBreak.Simple)
        assertThat(styleOf("Translation").lineBreak).isEqualTo(LineBreak.Simple)
        for (percent in listOf(80, 140)) {
            composeRule.runOnIdle { state.value = state.value.copy(lyricsFontScalePercent = percent) }
            composeRule.waitForIdle()
            val main = styleOf("AB")
            val secondary = styleOf("Translation")
            val expected = 30f * percent / 110f
            assertThat(main.fontSize.value).isWithin(0.01f).of(expected)
            assertThat(main.lineHeight.value).isWithin(0.01f).of(expected * 1.35f)
            assertThat(secondary.fontSize.value).isWithin(0.01f).of(expected * 0.68f)
            val center = active.assertIsSelected().fetchSemanticsNode().boundsInRoot.center.y
            assertThat(center).isWithin(2f).of(paneCenter())
        }
        val translationSize = styleOf("Translation").fontSize
        composeRule.runOnIdle {
            state.value = state.value.copy(activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.ROMANIZATION)
        }
        assertThat(styleOf("Reading").fontSize).isEqualTo(translationSize)
    }

    @Test
    fun activeLineTransitionMovesContinuouslyBeforeSettlingAtCenter() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "First animated lyric"),
                        PlayerLyricLineUi(1_000, "Second animated lyric"),
                        PlayerLyricLineUi(2_000, "Third animated lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 480.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter =
            composeRule
                .onNodeWithTag(LYRICS_PANE_TAG)
                .fetchSemanticsNode()
                .boundsInRoot
                .center.y
        val initialSecondCenter = secondLineCenter()
        val initialDistance = initialSecondCenter - paneCenter
        assertThat(initialDistance).isGreaterThan(2f)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value =
                uiState.value.copy(
                    player = uiState.value.player.copy(positionMs = 1_000),
                )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val transitionStartDistance = abs(secondLineCenter() - paneCenter)
        assertThat(transitionStartDistance).isGreaterThan(initialDistance * 0.7f)

        composeRule.mainClock.advanceTimeBy(100)
        composeRule.waitForIdle()
        val midwayDistance = abs(secondLineCenter() - paneCenter)
        assertThat(midwayDistance).isLessThan(transitionStartDistance)
        assertThat(midwayDistance).isGreaterThan(2f)

        composeRule.mainClock.advanceTimeBy(240)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(abs(secondLineCenter() - paneCenter)).isLessThan(2f)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port")
    fun portraitWrappedAdjacentLyricsMoveContinuouslyAndSettleAtCenter() {
        val firstText = "Portrait first lyric wraps across a narrow screen\nwithout shifting its anchor"
        val secondText = "Portrait second lyric wraps across a narrow screen\nduring the transition"
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, firstText),
                        PlayerLyricLineUi(1_000, secondText),
                        PlayerLyricLineUi(2_000, "Portrait final lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 360.dp, height = 600.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 360.dp,
                        paneHeight = 600.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter = paneCenter()
        assertThat(paneCenter).isGreaterThan(250f)
        assertThat(abs(lineCenter(firstText) - paneCenter)).isLessThan(2f)
        assertThat(lineBounds(firstText).height).isGreaterThan(60f)
        val secondBeforeTransition = lineCenter(secondText)

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 1_000),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        val transitionStart = lineCenter(secondText)
        assertThat(abs(transitionStart - secondBeforeTransition)).isLessThan(3f)
        val frameCenters = buildList {
            repeat(7) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                add(lineCenter(secondText))
            }
        }
        val largestFrameDelta = frameCenters
            .zipWithNext()
            .maxOfOrNull { (previous, current) -> abs(current - previous) }
            ?: 0f
        assertThat(largestFrameDelta).isLessThan(30f)
        assertThat(frameCenters.last()).isLessThan(transitionStart - 2f)

        composeRule.mainClock.advanceTimeBy(380)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(abs(lineCenter(secondText) - paneCenter)).isLessThan(2f)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port")
    fun activeWrappedLyricStaysWithinPaneWithoutHorizontalOverflow() {
        val longText = "long lyric ".repeat(28) + "\nsecond lyric line"
        val uiState =
            PlayerUiState(
                player = PlayerState(positionMs = 0),
                lyrics = listOf(PlayerLyricLineUi(0, longText)),
                synchronizedLyrics = true,
            )

        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 360.dp, height = 320.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState,
                        paneWidth = 360.dp,
                        paneHeight = 320.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val lyricBounds = composeRule
            .onNodeWithTag(PlayerTestTags.lyricLine(0))
            .fetchSemanticsNode()
            .boundsInRoot
        val paneBounds =
            composeRule
                .onNodeWithTag(LYRICS_PANE_TAG)
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(lyricBounds.height).isGreaterThan(75f)
        assertThat(lyricBounds.height).isAtMost(105f)
        assertThat(lyricBounds.right).isAtMost(paneBounds.right + 1f)
    }

    @Test
    @Config(qualifiers = "w360dp-h740dp-port")
    fun portraitOffscreenAdjacentTargetEntersLayoutWithoutASnap() {
        val firstText = (1..8).joinToString(separator = "\n") { line -> "Offscreen first lyric line $line" }
        val secondText = "Offscreen second lyric first line\nOffscreen second lyric second line"
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, firstText),
                        PlayerLyricLineUi(1_000, secondText),
                        PlayerLyricLineUi(2_000, "Offscreen final lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 360.dp, height = 320.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 360.dp,
                        paneHeight = 320.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter = paneCenter()
        val firstLineCenters = mutableListOf(lineCenter(firstText))
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 1_000),
            )
        }
        repeat(6) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            firstLineCenters += lineCenter(firstText)
        }

        val largestFrameDelta = firstLineCenters
            .zipWithNext()
            .maxOfOrNull { (previous, current) -> abs(current - previous) }
            ?: 0f
        assertThat(largestFrameDelta).isLessThan(55f)

        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(abs(lineCenter(secondText) - paneCenter)).isLessThan(2f)
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land-xxhdpi")
    fun highDensitySingleLineSettlesWithoutALateCorrection() {
        val position = showTimedLyrics()
        val center = paneCenter()
        val initial = lineCenter("Middle")
        assertThat(initial - center).isGreaterThan(100f)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { position.floatValue = 1_000f }
        val samples = List(25) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            lineCenter("Middle")
        }
        for ((before, after) in samples.zipWithNext()) {
            assertThat(after).isAtMost(before + 1f)
            assertThat(before - after).isLessThan((initial - center) * 0.1f)
        }
        assertThat(samples.last()).isWithin(2f).of(center)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(lineCenter("Middle")).isWithin(1f).of(samples.last())
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land-xxhdpi")
    fun midScrollRetargetKeepsMovingThroughTheFirstFrameOfTheNewLine() {
        val position = showTimedLyrics()
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { position.floatValue = 1_000f }
        var previous = lineCenter("Middle")
        fun nextStep(): Float {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            val current = lineCenter("Middle")
            val step = previous - current
            previous = current
            return step
        }
        repeat(9) { nextStep() }
        val before = nextStep()
        assertThat(before).isGreaterThan(4f)
        composeRule.runOnIdle { position.floatValue = 1_150f }
        repeat(3) {
            assertThat(nextStep()).isWithin(before * 0.5f).of(before)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(lineCenter("Last")).isWithin(2f).of(paneCenter())
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land-xxhdpi")
    fun lineSpacingAndTextSizeStayStableThroughoutTheScroll() {
        val position = showTimedLyrics()
        fun spacing() = lineCenter("Last") - lineCenter("Middle")
        val original = spacing()
        val height = lineBounds("Middle").height
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { position.floatValue = 1_000f }
        repeat(25) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            assertThat(spacing()).isWithin(1f).of(original)
            assertThat(lineBounds("Middle").height).isWithin(0.5f).of(height)
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(spacing()).isWithin(2f).of(original)
        assertThat(lineCenter("Middle")).isWithin(2f).of(paneCenter())
    }

    @Test
    @Config(qualifiers = "w360dp-h780dp-port-xxhdpi")
    fun translationAndWrappedLineTravelTogetherAcrossAChangeOfTarget() {
        val position = mutableFloatStateOf(0f)
        val state = PlayerUiState(
            lyrics = listOf(
                PlayerLyricLineUi(0, "Start", translation = "First"),
                PlayerLyricLineUi(1_000, "One\nTwo", translation = "Middle"),
                PlayerLyricLineUi(1_150, "End", translation = "Last"),
            ),
            synchronizedLyrics = true,
            hasLyricsTranslation = true,
            activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.TRANSLATION,
        )
        composeRule.setContent {
            XyMusicTheme {
                Box(Modifier.size(354.dp, 620.dp).testTag(LYRICS_PANE_TAG)) {
                    LyricsContent(
                        uiState = state,
                        paneWidth = 354.dp,
                        paneHeight = 620.dp,
                        onSeek = {},
                        centerActiveLine = true,
                        playbackPosition = position,
                    )
                }
            }
        }
        fun centerOf(text: String) = composeRule.onNodeWithText(text, useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.center.y
        val offset = centerOf("Middle") - centerOf("One\nTwo")
        assertThat(offset).isGreaterThan(0f)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { position.floatValue = 1_000f }
        var previous = centerOf("Middle")
        repeat(36) { frame ->
            if (frame == 10) composeRule.runOnIdle { position.floatValue = 1_150f }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
            val current = centerOf("Middle")
            assertThat(current).isAtMost(previous + 1f)
            assertThat(current - centerOf("One\nTwo")).isWithin(1f).of(offset)
            previous = current
        }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val lastRow = composeRule.onNodeWithTag(PlayerTestTags.lyricLine(2))
        assertThat(lastRow.assertIsSelected().fetchSemanticsNode().boundsInRoot.center.y)
            .isWithin(2f).of(paneCenter())
    }

    @Test
    fun tappingAMovingLineSeeksToItsOwnTimestamp() {
        var requested = -1L
        val position = showTimedLyrics { requested = it }
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { position.floatValue = 1_000f }
        repeat(11) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        composeRule.onNodeWithText("Last").performTouchInput { click() }
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(requested).isEqualTo(1_150L)
    }

    @Test
    fun draggingPausesFollowUntilTheListenerResumesIt() {
        val position = showTimedLyrics()
        val resume = ApplicationProvider.getApplicationContext<android.content.Context>()
            .getString(R.string.player_resume_lyrics_follow)
        composeRule.onNodeWithTag(PlayerTestTags.LyricsList).performTouchInput { swipeUp() }
        composeRule.waitForIdle()
        composeRule.onNodeWithText(resume).assertIsDisplayed()
        val heldCenter = lineCenter("Middle")
        composeRule.runOnIdle { position.floatValue = 1_000f }
        composeRule.waitForIdle()
        assertThat(lineCenter("Middle")).isWithin(1f).of(heldCenter)
        composeRule.onNodeWithText(resume).performClick()
        composeRule.waitForIdle()
        assertThat(lineCenter("Middle")).isWithin(2f).of(paneCenter())
    }

    private fun showTimedLyrics(onSeek: (Long) -> Unit = {}): MutableFloatState {
        val position = mutableFloatStateOf(0f)
        val state = PlayerUiState(
            player = PlayerState(positionMs = 0),
            lyrics = listOf(
                PlayerLyricLineUi(0, "First"),
                PlayerLyricLineUi(1_000, "Middle"),
                PlayerLyricLineUi(1_150, "Last"),
            ),
            synchronizedLyrics = true,
        )
        composeRule.setContent {
            XyMusicTheme {
                Box(Modifier.size(480.dp, 300.dp).testTag(LYRICS_PANE_TAG)) {
                    LyricsContent(
                        uiState = state,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = onSeek,
                        playbackPosition = position,
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        return position
    }

    @Test
    fun denseLyricTargetsChaseTheLatestLineWithoutSnappingEachUpdate() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Dense first lyric"),
                        PlayerLyricLineUi(1_000, "Dense second lyric"),
                        PlayerLyricLineUi(2_000, "Dense third lyric"),
                        PlayerLyricLineUi(3_000, "Dense fourth lyric"),
                        PlayerLyricLineUi(4_000, "Dense fifth lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        val playbackPosition = mutableFloatStateOf(0f)
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 480.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        centerActiveLine = true,
                        playbackPosition = playbackPosition,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter = paneCenter()
        composeRule.mainClock.autoAdvance = false
        for (index in 1..3) {
            composeRule.runOnIdle {
                playbackPosition.floatValue = index * 1_000f
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()

            assertThat(abs(lineCenter("Dense ${denseLyricName(index)} lyric") - paneCenter))
                .isGreaterThan(2f)
        }

        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertThat(abs(lineCenter("Dense fourth lyric") - paneCenter)).isLessThan(2f)
    }

    @Test
    fun offscreenLastLyricDoesNotWaitBehindATallPreviousLine() {
        val tallPreviousText = (1..18).joinToString(separator = "\n") { line ->
            "Tall previous lyric line $line"
        }
        val lastText = "Offscreen last lyric"
        val uiState = mutableStateOf(
            PlayerUiState(
                player = PlayerState(positionMs = 0),
                lyrics = listOf(
                    PlayerLyricLineUi(0, "First lyric"),
                    PlayerLyricLineUi(1_000, tallPreviousText),
                    PlayerLyricLineUi(2_000, lastText),
                ),
                synchronizedLyrics = true,
            ),
        )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier = Modifier
                        .size(width = 360.dp, height = 320.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 360.dp,
                        paneHeight = 320.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 2_000),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()

        assertThat(abs(lineCenter(lastText) - paneCenter())).isLessThan(3f)
    }

    @Test
    fun denseTimestampJumpAnimatesWhenPlaybackSkipsSeveralLines() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Dense jump first lyric"),
                        PlayerLyricLineUi(150, "Dense jump second lyric"),
                        PlayerLyricLineUi(300, "Dense jump third lyric"),
                        PlayerLyricLineUi(450, "Dense jump fourth lyric"),
                        PlayerLyricLineUi(600, "Dense jump fifth lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 480.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter = paneCenter()
        // Larger fonts can put the fourth row outside the composed window at the start.
        val intermediate = "Dense jump second lyric"
        val initialCenter = lineCenter(intermediate)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 450),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        assertThat(lineCenter(intermediate)).isGreaterThan(paneCenter + 2f)

        composeRule.mainClock.advanceTimeBy(120)
        composeRule.waitForIdle()
        assertThat(lineCenter(intermediate)).isLessThan(initialCenter - 2f)

        composeRule.mainClock.advanceTimeBy(600)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(abs(lineCenter("Dense jump fourth lyric") - paneCenter)).isLessThan(2f)
    }

    @Test
    fun longPlaybackRunKeepsMixedHeightLyricsCentered() {
        val lines = (0..24).map { index ->
            val text =
                if (index % 3 == 0) {
                    "Long run lyric $index\nwith a second visual line"
                } else {
                    "Long run lyric $index"
                }
            PlayerLyricLineUi(index * 1_000L, text)
        }
        val uiState = mutableStateOf(
            PlayerUiState(
                player = PlayerState(positionMs = 0),
                lyrics = lines,
                synchronizedLyrics = true,
            ),
        )
        val playbackPosition = mutableFloatStateOf(0f)
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier = Modifier
                        .size(width = 480.dp, height = 500.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 500.dp,
                        onSeek = {},
                        playbackPosition = playbackPosition,
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()
        composeRule.mainClock.autoAdvance = false

        for (index in 1..24) {
            val text = if (index % 3 == 0) {
                "Long run lyric $index\nwith a second visual line"
            } else {
                "Long run lyric $index"
            }
            composeRule.runOnIdle {
                playbackPosition.floatValue = index * 1_000f
            }
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.mainClock.autoAdvance = true
            composeRule.mainClock.advanceTimeBy(650)
            composeRule.waitForIdle()
            composeRule.mainClock.autoAdvance = false

            assertThat(abs(lineCenter(text) - paneCenter())).isLessThan(3f)
        }
        composeRule.mainClock.autoAdvance = true
    }

    @Test
    fun portraitSeekUsesTheSettledTargetAsTheFirstFollowingTransitionBaseline() {
        val clickedText = "Portrait clicked lyric with a second visual line to exercise layout"
        val followingText = "Portrait following lyric"
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Portrait first lyric"),
                        PlayerLyricLineUi(1_000, "Portrait second lyric"),
                        PlayerLyricLineUi(2_000, "Portrait third lyric"),
                        PlayerLyricLineUi(3_000, "Portrait fourth lyric"),
                        PlayerLyricLineUi(4_000, clickedText),
                        PlayerLyricLineUi(5_000, followingText),
                        PlayerLyricLineUi(6_000, "Portrait sixth lyric"),
                        PlayerLyricLineUi(7_000, "Portrait seventh lyric"),
                        PlayerLyricLineUi(8_000, "Portrait eighth lyric"),
                        PlayerLyricLineUi(9_000, "Portrait ninth lyric"),
                        PlayerLyricLineUi(10_000, "Portrait tenth lyric"),
                        PlayerLyricLineUi(11_000, "Portrait eleventh lyric"),
                        PlayerLyricLineUi(12_000, "Portrait last lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 360.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 360.dp,
                        paneHeight = 300.dp,
                        onSeek = { position ->
                            uiState.value = uiState.value.copy(
                                player = uiState.value.player.copy(positionMs = position),
                            )
                        },
                        centerActiveLine = false,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText(clickedText).performClick()
        composeRule.waitForIdle()
        composeRule.onNodeWithText(clickedText).assertIsSelected()

        val followingBeforeTransition = lineCenter(followingText)
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 5_000),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()
        val transitionStart = lineCenter(followingText)
        assertThat(abs(transitionStart - followingBeforeTransition)).isLessThan(2f)

        val transitionFrameCenters = buildList {
            repeat(6) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                add(lineCenter(followingText))
            }
        }
        val transitionMiddle = transitionFrameCenters.last()
        val remainingFrameCenters = buildList {
            repeat(7) {
                composeRule.mainClock.advanceTimeByFrame()
                composeRule.waitForIdle()
                add(lineCenter(followingText))
            }
        }
        val largestFrameDelta = transitionFrameCenters
            .plus(remainingFrameCenters)
            .zipWithNext()
            .maxOfOrNull { (previous, current) -> abs(current - previous) }
            ?: 0f
        assertThat(largestFrameDelta).isLessThan(20f)

        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        val transitionEnd = lineCenter(followingText)
        assertThat(transitionMiddle).isLessThan(transitionStart - 2f)
        assertThat(transitionEnd).isLessThan(transitionMiddle - 2f)
    }

    @Test
    fun coldStartPausedLyricSeekAnimatesFromTheCurrentLineToTheTarget() {
        var requestedPositionMs: Long? = null
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0, isPlaying = false),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Seek first lyric"),
                        PlayerLyricLineUi(1_000, "Seek second lyric"),
                        PlayerLyricLineUi(2_000, "Seek target lyric"),
                        PlayerLyricLineUi(3_000, "Seek following lyric"),
                        PlayerLyricLineUi(4_000, "Seek last lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 480.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = { position -> requestedPositionMs = position },
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        val paneCenter = paneCenter()
        val sourceCenter = lineCenter("Seek first lyric")
        val targetCenterBeforeSeek = targetLineCenter()
        assertThat(abs(sourceCenter - paneCenter)).isLessThan(2f)
        assertThat(targetCenterBeforeSeek).isGreaterThan(paneCenter + 2f)

        composeRule.mainClock.autoAdvance = false
        composeRule.onNodeWithText("Seek target lyric").performClick()
        composeRule.waitForIdle()

        assertThat(requestedPositionMs).isEqualTo(2_000L)
        assertThat(abs(lineCenter("Seek first lyric") - sourceCenter)).isLessThan(2f)
        assertThat(abs(targetLineCenter() - targetCenterBeforeSeek)).isLessThan(2f)
        composeRule.onNodeWithText("Seek first lyric").assertIsSelected()
        composeRule.onNodeWithText("Seek target lyric").assertIsNotSelected()

        // Simulate the player acknowledging the seek while it remains paused.
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = requestedPositionMs!!),
            )
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.waitForIdle()

        assertThat(abs(targetLineCenter() - targetCenterBeforeSeek)).isLessThan(2f)

        // Layout stabilization consumes a few frames before the shared scroll/emphasis clock starts.
        repeat(4) {
            composeRule.mainClock.advanceTimeByFrame()
            composeRule.waitForIdle()
        }
        composeRule.mainClock.advanceTimeBy(180)
        composeRule.waitForIdle()
        val targetCenterDuringAnimation = targetLineCenter()
        assertThat(targetCenterDuringAnimation).isLessThan(targetCenterBeforeSeek - 2f)
        assertThat(targetCenterDuringAnimation).isGreaterThan(paneCenter + 2f)
        composeRule.onNodeWithText("Seek target lyric").assertIsSelected()
        composeRule.runOnIdle {
            assertThat(uiState.value.player.isPlaying).isFalse()
        }

        composeRule.mainClock.advanceTimeBy(900)
        composeRule.mainClock.autoAdvance = true
        composeRule.waitForIdle()
        assertThat(abs(targetLineCenter() - paneCenter)).isLessThan(2f)
        composeRule.runOnIdle {
            assertThat(uiState.value.player.positionMs).isEqualTo(2_000L)
            assertThat(uiState.value.player.isPlaying).isFalse()
        }
    }

    @Test
    fun lyricSeekDoesNotSettleOnAnIntermediateLineBeforeTheTarget() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Intermediate first lyric"),
                        PlayerLyricLineUi(1_000, "Intermediate second lyric"),
                        PlayerLyricLineUi(2_000, "Intermediate target lyric"),
                        PlayerLyricLineUi(3_000, "Intermediate following lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(
                    modifier =
                    Modifier
                        .size(width = 480.dp, height = 300.dp)
                        .testTag(LYRICS_PANE_TAG),
                ) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        centerActiveLine = true,
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Intermediate target lyric").performClick()
        composeRule.waitForIdle()

        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 1_000),
            )
        }
        composeRule.waitForIdle()
        val paneCenter =
            composeRule
                .onNodeWithTag(LYRICS_PANE_TAG)
                .fetchSemanticsNode()
                .boundsInRoot
                .center.y
        assertThat(abs(intermediateSecondLineCenter() - paneCenter)).isGreaterThan(2f)

        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 2_000),
            )
        }
        composeRule.waitForIdle()

        assertThat(abs(intermediateTargetLineCenter() - paneCenter)).isLessThan(2f)
        composeRule.onNodeWithText("Intermediate target lyric").assertIsSelected()
    }

    @Test
    fun clickingTheCurrentLineDoesNotBlockTheNextTransition() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(0, "Current lyric"),
                        PlayerLyricLineUi(1_000, "Next lyric"),
                    ),
                    synchronizedLyrics = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = { position ->
                            uiState.value = uiState.value.copy(
                                player = uiState.value.player.copy(positionMs = position),
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Current lyric").performClick()
        composeRule.waitForIdle()
        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                player = uiState.value.player.copy(positionMs = 1_000),
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Next lyric").assertIsSelected()
    }

    @Test
    fun wordTimedHighlightOnlyAppliesToCurrentLineAndResetsPreviousLine() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0, durationMs = 2_000),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(
                            0,
                            "AB",
                            words = listOf(PlayerLyricWordUi(0, "A"), PlayerLyricWordUi(500, "B")),
                        ),
                        PlayerLyricLineUi(
                            1_000,
                            "CD",
                            words = listOf(PlayerLyricWordUi(1_000, "C"), PlayerLyricWordUi(1_500, "D")),
                        ),
                    ),
                    synchronizedLyrics = true,
                    lyricsTiming = com.xymusic.app.core.model.media.LyricsTiming.WORD,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                    )
                }
            }
        }

        composeRule.onNodeWithText("AB").assertIsSelected()
        composeRule.onNodeWithText("CD").assertIsNotSelected()

        composeRule.runOnIdle {
            uiState.value =
                uiState.value.copy(
                    player = uiState.value.player.copy(positionMs = 1_000),
                )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("AB").assertIsNotSelected()
        composeRule.onNodeWithText("CD").assertIsSelected()
    }

    @Test
    fun suppliedPlaybackPositionDrivesTheActiveLine() {
        val playbackPosition = mutableFloatStateOf(0f)
        val uiState =
            PlayerUiState(
                player = PlayerState(positionMs = 0, durationMs = 2_000),
                lyrics =
                listOf(
                    PlayerLyricLineUi(0, "Shared position first lyric"),
                    PlayerLyricLineUi(1_000, "Shared position second lyric"),
                ),
                synchronizedLyrics = true,
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                    LyricsContent(
                        uiState = uiState,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        playbackPosition = playbackPosition,
                    )
                }
            }
        }

        composeRule.onNodeWithText("Shared position first lyric").assertIsSelected()
        composeRule.onNodeWithText("Shared position second lyric").assertIsNotSelected()

        composeRule.runOnIdle { playbackPosition.floatValue = 1_000f }
        composeRule.waitForIdle()

        composeRule.onNodeWithText("Shared position first lyric").assertIsNotSelected()
        composeRule.onNodeWithText("Shared position second lyric").assertIsSelected()
    }

    @Test
    fun translationShortcutButtonCyclesSecondaryTracksAndRendersSingleSecondaryLine() {
        var toggleCalls = 0
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0, durationMs = 2_000),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(
                            timeMs = 0,
                            text = "Original line",
                            translation = "Translated line",
                            romanization = "Romanized line",
                        ),
                    ),
                    synchronizedLyrics = true,
                    hasLyricsTranslation = true,
                    hasLyricsRomanization = true,
                    secondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
                    activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.TRANSLATION,
                    showLyricsTranslationButton = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                        onToggleLyricsTranslation = {
                            toggleCalls += 1
                            val nextMode =
                                uiState.value.secondaryLyricsMode.cycled(
                                    hasTranslation = uiState.value.hasLyricsTranslation,
                                    hasRomanization = uiState.value.hasLyricsRomanization,
                                )
                            uiState.value = uiState.value.copy(
                                secondaryLyricsMode = nextMode,
                                activeSecondaryLyricsTrack = nextMode.resolveActiveTrack(
                                    hasTranslation = uiState.value.hasLyricsTranslation,
                                    hasRomanization = uiState.value.hasLyricsRomanization,
                                ),
                            )
                        },
                    )
                }
            }
        }
        composeRule.waitForIdle()

        // Step 1: TRANSLATION active — displays translation only, never both secondary lines.
        composeRule.onNodeWithText("Translated line").assertIsDisplayed()
        composeRule.onNodeWithText("Romanized line").assertDoesNotExist()
        composeRule.onNodeWithText("译").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PlayerTestTags.ToggleLyricsTranslation)
            .assertIsDisplayed()
            .assertIsSelected()
            .performClick()
        composeRule.waitForIdle()

        // Step 2: ROMANIZATION active — displays romanization only and switches label to "音".
        assertThat(toggleCalls).isEqualTo(1)
        composeRule.onNodeWithText("Translated line").assertDoesNotExist()
        composeRule.onNodeWithText("Romanized line").assertIsDisplayed()
        composeRule.onNodeWithText("音").assertIsDisplayed()
        composeRule
            .onNodeWithTag(PlayerTestTags.ToggleLyricsTranslation)
            .assertIsDisplayed()
            .assertIsSelected()
            .performClick()
        composeRule.waitForIdle()

        // Step 3: OFF — hides secondary line and marks button unselected.
        assertThat(toggleCalls).isEqualTo(2)
        composeRule.onNodeWithText("Translated line").assertDoesNotExist()
        composeRule.onNodeWithText("Romanized line").assertDoesNotExist()
        composeRule
            .onNodeWithTag(PlayerTestTags.ToggleLyricsTranslation)
            .assertIsDisplayed()
            .assertIsNotSelected()
    }

    @Test
    fun hidingTranslationShortcutButtonLeavesSecondaryLyricsControlledBySetting() {
        val uiState =
            mutableStateOf(
                PlayerUiState(
                    player = PlayerState(positionMs = 0, durationMs = 2_000),
                    lyrics =
                    listOf(
                        PlayerLyricLineUi(
                            timeMs = 0,
                            text = "Original line",
                            romanization = "jyun loeng ngo",
                        ),
                    ),
                    synchronizedLyrics = true,
                    hasLyricsTranslation = false,
                    hasLyricsRomanization = true,
                    secondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
                    activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.ROMANIZATION,
                    showLyricsTranslationButton = false,
                ),
            )
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 480.dp, height = 300.dp)) {
                    LyricsContent(
                        uiState = uiState.value,
                        paneWidth = 480.dp,
                        paneHeight = 300.dp,
                        onSeek = {},
                    )
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PlayerTestTags.ToggleLyricsTranslation).assertDoesNotExist()
        composeRule.onNodeWithText("jyun loeng ngo").assertIsDisplayed()

        composeRule.runOnIdle {
            uiState.value = uiState.value.copy(
                secondaryLyricsMode = SecondaryLyricsMode.OFF,
                activeSecondaryLyricsTrack = ActiveSecondaryLyricsTrack.NONE,
            )
        }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PlayerTestTags.ToggleLyricsTranslation).assertDoesNotExist()
        composeRule.onNodeWithText("jyun loeng ngo").assertDoesNotExist()
    }

    private fun secondLineCenter(): Float = composeRule
        .onNodeWithText("Second animated lyric")
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private fun lineCenter(text: String): Float = composeRule
        .onNodeWithText(text)
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private fun paneCenter(): Float = composeRule
        .onNodeWithTag(LYRICS_PANE_TAG)
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private fun denseLyricName(index: Int): String = when (index) {
        1 -> "second"
        2 -> "third"
        else -> "fourth"
    }

    private fun lineBounds(text: String) = composeRule
        .onNodeWithText(text)
        .fetchSemanticsNode()
        .boundsInRoot

    private fun targetLineCenter(): Float = composeRule
        .onNodeWithText("Seek target lyric")
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private fun intermediateTargetLineCenter(): Float = composeRule
        .onNodeWithText("Intermediate target lyric")
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private fun intermediateSecondLineCenter(): Float = composeRule
        .onNodeWithText("Intermediate second lyric")
        .fetchSemanticsNode()
        .boundsInRoot
        .center.y

    private companion object {
        const val LYRICS_PANE_TAG = "player_lyrics_animation_pane"
    }
}
