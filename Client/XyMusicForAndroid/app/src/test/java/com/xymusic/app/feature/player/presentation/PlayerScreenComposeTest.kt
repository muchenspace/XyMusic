package com.xymusic.app.feature.player.presentation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.Composable
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.swipeLeft
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.cacheArtworkAmbientPaletteForTest
import com.xymusic.app.core.ui.component.clearArtworkAmbientPaletteCacheForTest
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.DarkXyColors
import com.xymusic.app.ui.theme.LightXyColors
import com.xymusic.app.ui.theme.XyMusicTheme
import kotlin.math.abs
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class PlayerScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun mainBackdropUsesTheCurrentPaletteOnlyWhenEnabledAndClearsWithTheQueue() {
        val first = ArtworkAmbientPalette(Color.Red, Color.Magenta, Color.Yellow)
        val second = ArtworkAmbientPalette(Color.Blue, Color.Green, Color.Cyan)
        val enabled = mutableStateOf(false)
        fun track(key: String) = queueItem(
            queueItemId = key,
            artworkUrl = "https://media.example.test/$key",
            artworkCacheKey = key,
        )
        val player = mutableStateOf(playerState(listOf(track("red"))))
        lateinit var artwork: PlaybackArtwork
        cacheArtworkAmbientPaletteForTest("red", first)
        cacheArtworkAmbientPaletteForTest("blue", second)
        try {
            composeRule.setContent {
                XyMusicTheme {
                    artwork = rememberPlaybackArtwork(
                        PlayerUiState(player = player.value),
                        enabled.value,
                        playerVisible = false,
                        hasVisibleDynamicSurface = { true },
                    )
                }
            }
            composeRule.waitForIdle()
            assertThat(artwork.palette).isEqualTo(first)
            assertThat(artwork.mainBackdrop).isNull()

            composeRule.runOnIdle { enabled.value = true }
            composeRule.waitForIdle()
            assertThat(artwork.mainBackdrop).isNotNull()
            composeRule.runOnIdle { player.value = playerState(listOf(track("blue"))) }
            composeRule.waitForIdle()
            assertThat(artwork.palette).isEqualTo(second)
            assertThat(artwork.mainBackdrop).isNotNull()

            composeRule.runOnIdle { player.value = playerState() }
            composeRule.waitForIdle()
            assertThat(artwork.palette).isNull()
            assertThat(artwork.mainBackdrop).isNull()

            composeRule.runOnIdle { player.value = playerState(listOf(track("red"))) }
            composeRule.waitForIdle()
            assertThat(artwork.mainBackdrop).isNotNull()
            composeRule.runOnIdle { player.value = PlayerState() }
            composeRule.waitForIdle()
            assertThat(artwork.mainBackdrop).isNull()
        } finally {
            clearArtworkAmbientPaletteCacheForTest()
        }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun miniBarUsesOpaqueThemeSubtleGradientOrFullSameSourceGradient() {
        val dark = mutableStateOf(false)
        val showGradient = mutableStateOf(false)
        val fullBackdrop = mutableStateOf(false)
        val gradient = Brush.horizontalGradient(listOf(Color.Red, Color.Blue))
        val draw: DrawScope.() -> Unit = { drawRect(gradient) }
        lateinit var view: View
        composeRule.setContent {
            XyMusicTheme(darkTheme = dark.value) {
                view = LocalView.current
                PlayerMiniBar(
                    uiState = PlayerUiState(player = playerState()),
                    drawBackdrop = draw.takeIf { showGradient.value },
                    fullBackdrop = fullBackdrop.value,
                    onOpenPlayer = {},
                    onTogglePlayback = {},
                    onNext = {},
                )
            }
        }

        fun sample(): Pair<Color, Color> {
            composeRule.waitForIdle()
            val bounds = composeRule.onNodeWithTag(PlayerTestTags.MiniBar).fetchSemanticsNode().boundsInRoot
            return composeRule.runOnIdle {
                val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(pixels))
                    // Sample the clear strip between the top border and the artwork.
                    val y = (bounds.top + bounds.height * 0.14f).toInt()
                    val left = Color(pixels.getPixel((bounds.left + bounds.width * 0.25f).toInt(), y))
                    val right = Color(pixels.getPixel((bounds.left + bounds.width * 0.75f).toInt(), y))
                    left to right
                } finally {
                    pixels.recycle()
                }
            }
        }

        for (theme in listOf(LightXyColors, DarkXyColors)) {
            composeRule.runOnIdle {
                dark.value = !theme.isLight
                showGradient.value = false
                fullBackdrop.value = false
            }
            val (solidLeft, solidRight) = sample()
            assertThat(solidLeft.toArgb()).isEqualTo(theme.floatingSurface.copy(alpha = 1f).toArgb())
            assertThat(solidRight).isEqualTo(solidLeft)
            composeRule.runOnIdle { showGradient.value = true }
            val (subtleLeft, subtleRight) = sample()
            assertThat(subtleLeft.red - subtleRight.red).isWithin(0.04f).of(0.12f)
            assertThat(subtleRight.blue - subtleLeft.blue).isWithin(0.04f).of(0.12f)
            composeRule.runOnIdle { fullBackdrop.value = true }
            val (fullLeft, fullRight) = sample()
            val fullRedDelta = fullLeft.red - fullRight.red
            val fullBlueDelta = fullRight.blue - fullLeft.blue
            assertThat(fullRedDelta).isWithin(0.04f).of(0.56f)
            assertThat(fullBlueDelta).isWithin(0.04f).of(0.56f)
            assertThat(subtleLeft.red - subtleRight.red).isWithin(0.03f).of(fullRedDelta * 0.24f)
            assertThat(subtleRight.blue - subtleLeft.blue).isWithin(0.03f).of(fullBlueDelta * 0.24f)
        }
    }

    @Test
    fun miniBarWithArtworkShowsMetadataAndDispatchesCallbacks() {
        var openCount = 0
        var toggleCount = 0
        var nextCount = 0
        composeRule.setMiniBar(
            item =
            queueItem(
                artworkUrl = "https://media.example.test/cover.jpg?token=short-lived",
                artworkCacheKey = "artwork:track-1:v1",
            ),
            onOpenPlayer = { openCount += 1 },
            onTogglePlayback = { toggleCount += 1 },
            onNext = { nextCount += 1 },
        )

        composeRule
            .onNodeWithTag(
                PlayerTestTags.ArtworkImage,
                useUnmergedTree = true,
            ).fetchSemanticsNode()
        composeRule.onNodeWithTag(PlayerTestTags.MiniBar).assertHeightIsEqualTo(68.dp)
        composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback)
            .assertHeightIsEqualTo(48.dp)
            .assertWidthIsEqualTo(48.dp)
        composeRule.onNodeWithTag(PlayerTestTags.Next).assertHeightIsEqualTo(48.dp).assertWidthIsEqualTo(48.dp)
        composeRule.onNodeWithText("First Track").assertIsDisplayed()
        composeRule.onNodeWithText("First Artist").assertIsDisplayed()

        composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback).performClick()
        assertThat(toggleCount).isEqualTo(1)
        assertThat(openCount).isEqualTo(0)

        composeRule.onNodeWithTag(PlayerTestTags.Next).performClick()
        assertThat(nextCount).isEqualTo(1)

        composeRule.onNodeWithTag(PlayerTestTags.OpenPlayer).performClick()
        composeRule
            .onNodeWithTag(PlayerTestTags.MiniBar)
            .performSemanticsAction(SemanticsActions.OnClick)
        assertThat(openCount).isEqualTo(2)
    }

    @Test
    fun miniBarWithoutArtworkShowsPlaceholderAndPlayAction() {
        composeRule.setMiniBar(item = queueItem())

        composeRule
            .onNodeWithTag(
                PlayerTestTags.ArtworkPlaceholder,
                useUnmergedTree = true,
            ).fetchSemanticsNode()
        composeRule
            .onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(R.string.player_play),
            ).assertIsDisplayed()
    }

    @Test
    fun miniBarSwitchesTheBufferingActionWhenPlaybackIntentChanges() {
        val item = queueItem()
        val player =
            mutableStateOf(
                playerState(queue = listOf(item)).copy(
                    playbackState = PlaybackState.BUFFERING,
                    playWhenReady = true,
                ),
            )
        composeRule.setContent {
            XyMusicTheme(darkTheme = false) {
                PlayerMiniBar(
                    drawBackdrop = null,
                    uiState = PlayerUiState(player = player.value),
                    onOpenPlayer = {},
                    onTogglePlayback = {
                        player.value = player.value.copy(playWhenReady = !player.value.playWhenReady)
                    },
                    onNext = {},
                )
            }
        }

        composeRule.onNodeWithContentDescription(resourceString(R.string.player_pause)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_play)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_pause)).assertIsDisplayed()
    }

    @Test
    fun miniBarPlayingStateKeepsLongMetadataVisibleAndShowsPauseAction() {
        val longTitle = "A very long track title that must stay inside the compact player bar"
        val longArtist = "A very long artist name that must be ellipsized without moving controls"
        composeRule.setMiniBar(
            item = queueItem(title = longTitle, artistNames = listOf(longArtist)),
            isPlaying = true,
        )

        composeRule.onNodeWithText(longTitle).assertIsDisplayed()
        composeRule.onNodeWithText(longArtist).assertIsDisplayed()
        composeRule
            .onNodeWithContentDescription(
                RuntimeEnvironment.getApplication().getString(R.string.player_pause),
            ).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.OpenPlayer).assertIsDisplayed()
    }

    @Test
    fun compactLandscapeMiniBarUsesShortChromeAndKeepsControlsUsable() {
        composeRule.setMiniBar(
            item = queueItem(),
            compact = true,
        )

        composeRule.onNodeWithTag(PlayerTestTags.MiniBar).assertHeightIsEqualTo(52.dp)
        composeRule
            .onNodeWithTag(PlayerTestTags.ArtworkPlaceholder, useUnmergedTree = true)
            .assertHeightIsEqualTo(40.dp)
            .assertWidthIsEqualTo(40.dp)
        composeRule
            .onNodeWithTag(PlayerTestTags.TogglePlayback)
            .assertHeightIsEqualTo(40.dp)
            .assertWidthIsEqualTo(40.dp)
        composeRule
            .onNodeWithTag(PlayerTestTags.Next)
            .assertHeightIsEqualTo(40.dp)
            .assertWidthIsEqualTo(40.dp)
    }

    @Test
    fun fullPlayerDispatchesPrimaryControlsAndBackNavigation() {
        val secondItem =
            queueItem(
                queueItemId = "queue-2",
                trackId = "track-2",
                title = "Second Track",
            )
        var backCount = 0
        var toggleCount = 0
        var previousCount = 0
        var nextCount = 0
        var playbackModeCount = 0
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player =
                playerState(
                    queue = listOf(queueItem(), secondItem),
                    positionMs = 60_000,
                    shuffleEnabled = true,
                    repeatMode = RepeatMode.ALL,
                ),
            ),
            onBack = { backCount += 1 },
            onTogglePlayback = { toggleCount += 1 },
            onPrevious = { previousCount += 1 },
            onNext = { nextCount += 1 },
            onCyclePlaybackMode = { playbackModeCount += 1 },
        )

        composeRule.onNodeWithTag(PlayerTestTags.TopBar).assertIsDisplayed()
        val title = composeRule.onNodeWithText("First Track").assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val credits = composeRule.onNodeWithText("First Artist · First Album")
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val mode = composeRule.onNodeWithContentDescription(resourceString(R.string.player_playback_mode))
            .fetchSemanticsNode().boundsInRoot
        assertThat(title.bottom).isAtMost(credits.top)
        assertThat(title.right).isAtMost(mode.left)
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_previous)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_play)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_next)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_playback_mode)).performClick()
        composeRule.swipePlayerToLyrics()
        composeRule.onNodeWithText("First Track").assertIsDisplayed()
        composeRule.swipePlayerToQueue()
        composeRule.onNodeWithContentDescription(resourceString(R.string.player_playback_mode)).performClick()
        composeRule.onNodeWithContentDescription(resourceString(R.string.common_back)).performClick()

        assertThat(toggleCount).isEqualTo(1)
        assertThat(previousCount).isEqualTo(1)
        assertThat(nextCount).isEqualTo(1)
        assertThat(playbackModeCount).isEqualTo(2)
        assertThat(backCount).isEqualTo(1)
    }

    @Test
    fun progressDragPreviewsWithoutSeekingAndCommitsOnceOnRelease() {
        val seeks = mutableListOf<Long>()
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState(positionMs = 60_000)),
            onSeek = { seeks.add(it) },
        )
        val slider = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performTouchInput {
            down(Offset(width * 0.25f, center.y))
            moveTo(Offset(width * 0.75f, center.y))
            moveTo(Offset(width * 0.80f, center.y))
        }
        val preview = slider.fetchSemanticsNode().config[SemanticsProperties.ProgressBarRangeInfo].current
        assertThat(preview).isGreaterThan(135_000f)
        assertThat(seeks).isEmpty()
        slider.performTouchInput { up() }
        composeRule.waitForIdle()
        assertThat(seeks).hasSize(1)
        assertThat(seeks.single().toFloat()).isWithin(1f).of(preview)
    }

    @Test
    fun aTrackChangeDropsTheOldPreviewAndKeepsKeyboardSeeking() {
        val state = mutableStateOf(playerState())
        val clock = mutableFloatStateOf(12_300f)
        val seeks = mutableListOf<Long>()
        composeRule.setContent {
            XyMusicTheme {
                PlaybackControls(
                    uiState = PlayerUiState(player = state.value),
                    onSeek = { seeks.add(it) },
                    onTogglePlayback = {},
                    onPrevious = {},
                    onNext = {},
                    layoutSpec = playerLayoutSpec(400.dp, 760.dp),
                    playbackPosition = clock,
                )
            }
        }
        val slider = composeRule.onNode(SemanticsMatcher.keyIsDefined(SemanticsActions.SetProgress))
        slider.performTouchInput {
            down(Offset(width * 0.05f, center.y))
            moveTo(Offset(width * 0.7f, center.y))
        }
        composeRule.runOnIdle {
            clock.floatValue = 3_200f
            state.value = playerState(listOf(queueItem("queue-2", "track-2")))
        }
        composeRule.onNodeWithText(formatPlaybackTime(3_000L)).assertIsDisplayed()
        slider.performTouchInput { cancel() }
        composeRule.waitForIdle()
        assertThat(seeks).isEmpty()
        slider.performSemanticsAction(SemanticsActions.SetProgress) { it(70_000f) }
        composeRule.waitForIdle()
        assertThat(seeks).containsExactly(70_000L)
    }

    @Test
    fun writingANoteUsesTheSameBackdropAsThePlayer() {
        val playerBackdrop: DrawScope.() -> Unit = { drawRect(Color.Blue) }
        val writing = mutableStateOf(false)
        var editorBackdrop: (DrawScope.() -> Unit)? = null
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState()),
            artwork = PlaybackArtwork(null, null, playerBackdrop),
            onWriteNote = { writing.value = true },
            noteEditor = { if (writing.value) editorBackdrop = it },
        )

        composeRule.openPlayerOption(resourceString(R.string.journal_write))
        composeRule.runOnIdle { assertThat(editorBackdrop).isSameInstanceAs(playerBackdrop) }
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun speedAndTimerDrawThePlayerGradientAcrossTheirOwnWidths() {
        val gradient = Brush.horizontalGradient(listOf(Color.Red, Color.Blue))
        val draw: DrawScope.() -> Unit = { drawRect(gradient) }
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState()),
            artwork = PlaybackArtwork(null, null, draw),
        )
        val speed = resourceString(R.string.player_playback_speed)
        val timer = resourceString(R.string.player_sleep_timer)
        for (label in listOf("$speed - 1.0x", timer)) {
            composeRule.openPlayerOption(label)
            composeRule.runOnIdle {
                val view = checkNotNull(ShadowDialog.getLatestDialog().window).decorView
                val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
                try {
                    view.draw(Canvas(pixels))
                    val left = Color(pixels.getPixel(view.width / 10, view.height / 2))
                    val right = Color(pixels.getPixel(view.width * 9 / 10, view.height / 2))
                    assertThat(left.red - right.red).isGreaterThan(0.45f)
                    assertThat(right.blue - left.blue).isGreaterThan(0.45f)
                } finally {
                    pixels.recycle()
                }
            }
            composeRule.onNodeWithContentDescription(resourceString(R.string.common_close)).performClick()
        }
    }

    @Test
    fun playbackSpeedShowsCurrentSelectionAndAppliesNewSpeedImmediately() {
        val changes = mutableListOf<Float>()
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState().copy(playbackSpeed = 1.25f)),
            onPlaybackSpeedChange = { changes.add(it) },
        )

        val title = resourceString(R.string.player_playback_speed)
        composeRule.openPlayerOption("$title - 1.25x")
        composeRule.onNodeWithText(title).assertIsDisplayed()
        composeRule.onNodeWithText("1.25x").assertIsSelected()
        composeRule.onNodeWithText("1.0x").assertIsNotSelected().performClick()

        assertThat(changes).containsExactly(1f)
        composeRule.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun sleepTimerShowsPresetsAndAppliesSelectedMinutesImmediately() {
        val changes = mutableListOf<Int?>()
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState()),
            onSleepTimerChange = { changes.add(it) },
        )

        val title = resourceString(R.string.player_sleep_timer)
        composeRule.openPlayerOption(title)
        composeRule.onNodeWithText(resourceString(R.string.player_sleep_timer_off)).assertDoesNotExist()
        listOf(15, 30, 60).forEach { minutes ->
            composeRule.onNodeWithText(resourceString(R.string.player_sleep_timer_minutes, minutes)).assertIsDisplayed()
        }
        composeRule.onNodeWithText(resourceString(R.string.player_sleep_timer_minutes, 30)).performClick()

        assertThat(changes).containsExactly(30)
        composeRule.onNodeWithText(title).assertDoesNotExist()
    }

    @Test
    fun activeSleepTimerShowsRemainingMinutesAndOnlyTurnsOffOnExplicitRequest() {
        val changes = mutableListOf<Int?>()
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState(), sleepTimerRemainingMs = 690_000L),
            onSleepTimerChange = { changes.add(it) },
        )

        val remaining = resourceString(R.string.player_sleep_timer_remaining, 12)
        val menuLabel = resourceString(R.string.player_sleep_timer_active, remaining)
        composeRule.openPlayerOption(menuLabel)
        composeRule.onNodeWithText(remaining).assertIsDisplayed()
        composeRule.onNodeWithContentDescription(resourceString(R.string.common_close)).performClick()
        composeRule.onNodeWithText(remaining).assertDoesNotExist()
        assertThat(changes).isEmpty()

        composeRule.openPlayerOption(menuLabel)
        composeRule.onNodeWithText(resourceString(R.string.player_sleep_timer_off)).assertIsDisplayed().performClick()
        composeRule.onNodeWithText(remaining).assertDoesNotExist()
        assertThat(changes).isEqualTo(listOf<Int?>(null))
    }

    @Test
    fun shuffledTimelineKeepsNextAvailableAtOriginalQueueEnd() {
        val secondItem =
            queueItem(
                queueItemId = "queue-2",
                trackId = "track-2",
                title = "Second Track",
            )
        var nextCount = 0
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player =
                playerState(
                    queue = listOf(queueItem(), secondItem),
                    shuffleEnabled = true,
                ).copy(currentQueueItemId = secondItem.queueItemId),
            ),
            onNext = { nextCount += 1 },
        )

        composeRule.onNodeWithContentDescription(resourceString(R.string.player_next)).performClick()

        assertThat(nextCount).isEqualTo(1)
    }

    @Test
    @Config(qualifiers = "w900dp-h420dp-land")
    fun landscapePlayerMatchesReferenceLayoutAndDispatchesBottomActions() {
        val secondItem =
            queueItem(
                queueItemId = "queue-2",
                trackId = "track-2",
                title = "Second Track",
            )
        var toggleCount = 0
        var previousCount = 0
        var nextCount = 0
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(queue = listOf(queueItem(), secondItem), positionMs = 40_000),
                lyrics =
                listOf(
                    PlayerLyricLineUi(0, "Earlier lyric"),
                    PlayerLyricLineUi(20_000, "Previous lyric"),
                    PlayerLyricLineUi(40_000, "Centered landscape lyric"),
                    PlayerLyricLineUi(60_000, "Next lyric"),
                    PlayerLyricLineUi(80_000, "Later lyric"),
                ),
                synchronizedLyrics = true,
            ),
            onTogglePlayback = { toggleCount += 1 },
            onPrevious = { previousCount += 1 },
            onNext = { nextCount += 1 },
        )

        composeRule.onNodeWithTag(PlayerTestTags.TopBar).assertDoesNotExist()
        composeRule.onNodeWithContentDescription(resourceString(R.string.common_back)).assertDoesNotExist()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtworkPane).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtwork).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeLyricsPane).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTrackHeader).assertDoesNotExist()
        composeRule
            .onNode(
                hasText("First Track", substring = true) and
                    hasAnyAncestor(hasTestTag(PlayerTestTags.LandscapeArtworkPane)),
            ).assertDoesNotExist()
        composeRule
            .onNode(
                hasText("First Artist", substring = true) and
                    hasAnyAncestor(hasTestTag(PlayerTestTags.LandscapeArtworkPane)),
            ).assertDoesNotExist()
        composeRule.onNodeWithText("First Album").assertDoesNotExist()
        composeRule.onNodeWithText("Centered landscape lyric").assertIsDisplayed().assertIsSelected()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapePlaybackBar).assertDoesNotExist()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTimeline).assertDoesNotExist()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTime).assertDoesNotExist()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTransport).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.Favorite).assertDoesNotExist()

        val artworkPaneBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtworkPane).fetchSemanticsNode().boundsInRoot
        val artworkBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtwork).fetchSemanticsNode().boundsInRoot
        val lyricsPaneBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeLyricsPane).fetchSemanticsNode().boundsInRoot
        val lyricBounds =
            composeRule.onNodeWithText("Centered landscape lyric").fetchSemanticsNode().boundsInRoot
        val transportBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeTransport).fetchSemanticsNode().boundsInRoot
        val previousBounds = composeRule.onNodeWithTag(PlayerTestTags.Previous).fetchSemanticsNode().boundsInRoot
        val playBounds =
            composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback).fetchSemanticsNode().boundsInRoot
        val nextBounds = composeRule.onNodeWithTag(PlayerTestTags.Next).fetchSemanticsNode().boundsInRoot

        assertThat(artworkBounds.center.x).isLessThan(lyricsPaneBounds.center.x)
        assertThat(abs(artworkBounds.left - artworkPaneBounds.left)).isLessThan(2f)
        assertThat(abs(transportBounds.width - artworkBounds.width)).isLessThan(2f)
        assertThat(artworkBounds.bottom).isLessThan(transportBounds.top)
        assertThat(artworkBounds.height).isGreaterThan(transportBounds.height * 5f)
        assertThat(abs(lyricBounds.center.y - lyricsPaneBounds.center.y)).isLessThan(2f)
        assertThat(previousBounds.center.x).isLessThan(playBounds.center.x)
        assertThat(playBounds.center.x).isLessThan(nextBounds.center.x)
        assertThat(
            abs(
                (playBounds.center.x - previousBounds.center.x) -
                    (nextBounds.center.x - playBounds.center.x),
            ),
        ).isLessThan(2f)
        assertThat(playBounds.width).isGreaterThan(previousBounds.width)
        assertThat(playBounds.width).isGreaterThan(nextBounds.width)
        assertThat(previousBounds.left).isGreaterThan(artworkBounds.left)
        assertThat(nextBounds.right).isLessThan(artworkBounds.right)

        composeRule.onNodeWithTag(PlayerTestTags.Previous).performClick()
        composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback).performClick()
        composeRule.onNodeWithTag(PlayerTestTags.Next).performClick()
        composeRule.onNodeWithTag(PlayerTestTags.ContentPager).assertIsDisplayed()
        assertThat(previousCount).isEqualTo(1)
        assertThat(toggleCount).isEqualTo(1)
        assertThat(nextCount).isEqualTo(1)
    }

    @Test
    @Config(qualifiers = "w900dp-h420dp-land")
    fun landscapePlayerSwipesOnceToQueue() {
        val secondItem =
            queueItem(
                queueItemId = "queue-2",
                trackId = "track-2",
                title = "Second Track",
            )
        var selectedQueueItem: String? = null
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState(queue = listOf(secondItem))),
            onSelectQueueItem = { selectedQueueItem = it },
        )

        composeRule.onNodeWithTag(PlayerTestTags.TopBar).assertDoesNotExist()
        composeRule.onNodeWithTag(PlayerTestTags.ContentPager).performTouchInput { swipeLeft() }
        composeRule.waitForIdle()

        composeRule.onNodeWithTag(PlayerTestTags.QueueContent).assertIsDisplayed()
        composeRule
            .onNode(
                hasText("Second Track") and
                    hasAnyAncestor(hasTestTag(PlayerTestTags.QueueContent)),
            ).assertIsDisplayed()
            .performClick()
        assertThat(selectedQueueItem).isEqualTo("queue-2")
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun compactLandscapeKeepsReferenceRegionsVisible() {
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(positionMs = 80_000),
                lyrics =
                listOf(
                    PlayerLyricLineUi(0, "Compact first lyric"),
                    PlayerLyricLineUi(40_000, "Compact middle lyric"),
                    PlayerLyricLineUi(80_000, "Compact centered last lyric"),
                ),
                synchronizedLyrics = true,
            ),
        )

        composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtwork).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTrackHeader).assertDoesNotExist()
        composeRule.onNodeWithText("Compact centered last lyric").assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.LandscapeTransport).assertIsDisplayed()
        composeRule.onNodeWithTag(PlayerTestTags.Favorite).assertDoesNotExist()
        val artworkPaneBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtworkPane).fetchSemanticsNode().boundsInRoot
        val lyricsPaneBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeLyricsPane).fetchSemanticsNode().boundsInRoot
        val lyricBounds =
            composeRule.onNodeWithText("Compact centered last lyric").fetchSemanticsNode().boundsInRoot
        val artworkBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeArtwork).fetchSemanticsNode().boundsInRoot
        val transportBounds =
            composeRule.onNodeWithTag(PlayerTestTags.LandscapeTransport).fetchSemanticsNode().boundsInRoot
        val previousBounds = composeRule.onNodeWithTag(PlayerTestTags.Previous).fetchSemanticsNode().boundsInRoot
        val playBounds =
            composeRule.onNodeWithTag(PlayerTestTags.TogglePlayback).fetchSemanticsNode().boundsInRoot
        val nextBounds = composeRule.onNodeWithTag(PlayerTestTags.Next).fetchSemanticsNode().boundsInRoot
        assertThat(abs(artworkBounds.left - artworkPaneBounds.left)).isLessThan(2f)
        assertThat(abs(transportBounds.width - artworkBounds.width)).isLessThan(2f)
        assertThat(artworkBounds.height).isGreaterThan(transportBounds.height * 4f)
        assertThat(
            abs(
                (playBounds.center.x - previousBounds.center.x) -
                    (nextBounds.center.x - playBounds.center.x),
            ),
        ).isLessThan(2f)
        assertThat(previousBounds.left).isGreaterThan(artworkBounds.left)
        assertThat(nextBounds.right).isLessThan(artworkBounds.right)
        assertThat(abs(lyricBounds.center.y - lyricsPaneBounds.center.y)).isLessThan(2f)
    }

    @Test
    @Config(qualifiers = "w900dp-h420dp-land")
    fun landscapePlayerKeepsScreenOnOnlyWhileComposed() {
        val showPlayer = mutableStateOf(true)
        lateinit var rootView: View
        composeRule.setContent {
            rootView = LocalView.current
            XyMusicTheme(darkTheme = false) {
                if (showPlayer.value) {
                    PlayerScreen(
                        artwork = PlaybackArtwork(palette = null, mainBackdrop = null, playerBackdrop = null),
                        uiState = PlayerUiState(player = playerState()),
                        onBack = {},
                        onTogglePlayback = {},
                        onSeek = {},
                        onPrevious = {},
                        onNext = {},
                        onCyclePlaybackMode = {},
                        onSelectQueueItem = {},
                        onRemoveQueueItem = {},
                        onMoveQueueItem = { _, _ -> },
                        onClearQueue = {},
                        onPlaybackSpeedChange = {},
                        onSleepTimerChange = {},
                        onToggleFavorite = {},
                        onAddToPlaylist = {},
                    )
                }
            }
        }

        composeRule.waitForIdle()
        assertThat(rootView.keepScreenOn).isTrue()

        composeRule.runOnIdle { showPlayer.value = false }
        composeRule.waitForIdle()
        assertThat(rootView.keepScreenOn).isFalse()
    }

    @Test
    fun emptyPlayerStillExposesBackNavigation() {
        var backCount = 0
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(),
            onBack = { backCount += 1 },
        )

        composeRule.onNodeWithContentDescription(resourceString(R.string.common_back)).performClick()

        assertThat(backCount).isEqualTo(1)
    }

    @Test
    fun lyricsTabMarksTheCurrentLineAsSelected() {
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(positionMs = 10_000),
                lyrics =
                listOf(
                    PlayerLyricLineUi(0, "First lyric"),
                    PlayerLyricLineUi(10_000, "Current lyric"),
                    PlayerLyricLineUi(20_000, "Last lyric"),
                ),
                synchronizedLyrics = true,
            ),
        )

        composeRule.swipePlayerToLyrics()

        composeRule.onNodeWithText("Current lyric").assertIsDisplayed().assertIsSelected()
    }

    @Test
    fun swipingLeftRevealsLyrics() {
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(),
                lyrics = listOf(PlayerLyricLineUi(0, "Swipe lyric")),
            ),
        )

        composeRule.swipePlayerToLyrics()

        composeRule.onNodeWithText("Swipe lyric").assertIsDisplayed()
    }

    @Test
    fun plainLyricsRemainReadableWithoutAnActiveLine() {
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(),
                lyrics =
                listOf(
                    PlayerLyricLineUi(null, "Plain first line"),
                    PlayerLyricLineUi(null, "Plain second line"),
                ),
                synchronizedLyrics = false,
            ),
        )

        composeRule.swipePlayerToLyrics()

        composeRule.onNodeWithText("Plain first line").assertIsDisplayed()
        composeRule.onNodeWithText("Plain second line").assertIsDisplayed()
    }

    @Test
    fun clickingTimedLyricSeeksToItsTimestamp() {
        var seekPosition: Long? = null
        composeRule.setPlayerScreen(
            uiState =
            PlayerUiState(
                player = playerState(),
                lyrics =
                listOf(
                    PlayerLyricLineUi(0, "First lyric"),
                    PlayerLyricLineUi(12_345, "Jump lyric"),
                ),
                synchronizedLyrics = true,
            ),
            onSeek = { seekPosition = it },
        )

        composeRule.swipePlayerToLyrics()
        composeRule.onNodeWithText("Jump lyric").performClick()

        assertThat(seekPosition).isEqualTo(12_345)
    }

    @Test
    fun queueSheetSelectsItems() {
        val secondItem =
            queueItem(
                queueItemId = "queue-2",
                trackId = "track-2",
                title = "Second Track",
            )
        var selectedQueueItem: String? = null
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState(queue = listOf(queueItem(), secondItem))),
            onSelectQueueItem = { selectedQueueItem = it },
        )

        composeRule.swipePlayerToQueue()
        composeRule.onNodeWithText("Second Track").assertIsDisplayed().performClick()
        assertThat(selectedQueueItem).isEqualTo("queue-2")
    }

    @Test
    fun queueSheetRequiresConfirmationBeforeClearing() {
        var clearCount = 0
        composeRule.setPlayerScreen(
            uiState = PlayerUiState(player = playerState()),
            onClearQueue = { clearCount += 1 },
        )

        composeRule.swipePlayerToQueue()
        val clearLabel = resourceString(R.string.player_clear_queue)
        composeRule.onNodeWithText(clearLabel).performClick()
        composeRule.onNodeWithText(resourceString(R.string.player_clear_queue_title)).assertIsDisplayed()
        assertThat(clearCount).isEqualTo(0)
        composeRule.onAllNodesWithText(clearLabel)[1].performClick()

        assertThat(clearCount).isEqualTo(1)
    }

    private fun ComposeContentTestRule.setMiniBar(
        item: PlayerQueueItem,
        isPlaying: Boolean = false,
        onOpenPlayer: () -> Unit = {},
        onTogglePlayback: () -> Unit = {},
        onNext: () -> Unit = {},
        compact: Boolean = false,
    ) {
        setContent {
            XyMusicTheme(darkTheme = false) {
                Box(modifier = Modifier.width(320.dp)) {
                    PlayerMiniBar(
                        drawBackdrop = null,
                        uiState =
                        PlayerUiState(
                            player =
                            PlayerState(
                                queue = listOf(item),
                                currentQueueItemId = item.queueItemId,
                                playbackState = PlaybackState.READY,
                                isPlaying = isPlaying,
                                playWhenReady = isPlaying,
                                positionMs = 60_000,
                                durationMs = item.durationMs,
                            ),
                        ),
                        onOpenPlayer = onOpenPlayer,
                        onTogglePlayback = onTogglePlayback,
                        onNext = onNext,
                        compact = compact,
                    )
                }
            }
        }
    }

    private fun ComposeContentTestRule.openPlayerOption(label: String) {
        onNode(
            hasContentDescription(resourceString(R.string.common_more_actions)) and
                hasAnyAncestor(hasTestTag(PlayerTestTags.TopBar)),
        ).performClick()
        onNodeWithText(label).performClick()
    }

    private fun ComposeContentTestRule.swipePlayerToLyrics() {
        onNodeWithTag(PlayerTestTags.ContentPager).performTouchInput { swipeLeft() }
        waitForIdle()
    }

    private fun ComposeContentTestRule.swipePlayerToQueue() {
        repeat(2) {
            onNodeWithTag(PlayerTestTags.ContentPager).performTouchInput { swipeLeft() }
            waitForIdle()
        }
    }

    private fun ComposeContentTestRule.setPlayerScreen(
        uiState: PlayerUiState,
        artwork: PlaybackArtwork? = null,
        onBack: () -> Unit = {},
        onTogglePlayback: () -> Unit = {},
        onSeek: (Long) -> Unit = {},
        onPrevious: () -> Unit = {},
        onNext: () -> Unit = {},
        onCyclePlaybackMode: () -> Unit = {},
        onSelectQueueItem: (String) -> Unit = {},
        onClearQueue: () -> Unit = {},
        onPlaybackSpeedChange: (Float) -> Unit = {},
        onSleepTimerChange: (Int?) -> Unit = {},
        onToggleFavorite: () -> Unit = {},
        onAddToPlaylist: () -> Unit = {},
        onWriteNote: (() -> Unit)? = null,
        noteEditor: @Composable ((DrawScope.() -> Unit)?) -> Unit = {},
    ) {
        setContent {
            XyMusicTheme(darkTheme = false) {
                PlayerScreen(
                    artwork = artwork ?: rememberPlaybackArtwork(
                        uiState,
                        false,
                        playerVisible = true,
                        hasVisibleDynamicSurface = { true },
                    ),
                    uiState = uiState,
                    onWriteNote = onWriteNote,
                    noteEditor = noteEditor,
                    onBack = onBack,
                    onTogglePlayback = onTogglePlayback,
                    onSeek = onSeek,
                    onPrevious = onPrevious,
                    onNext = onNext,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                    onSelectQueueItem = onSelectQueueItem,
                    onRemoveQueueItem = {},
                    onMoveQueueItem = { _, _ -> },
                    onClearQueue = onClearQueue,
                    onPlaybackSpeedChange = onPlaybackSpeedChange,
                    onSleepTimerChange = onSleepTimerChange,
                    onToggleFavorite = onToggleFavorite,
                    onAddToPlaylist = onAddToPlaylist,
                )
            }
        }
    }

    private fun playerState(
        queue: List<PlayerQueueItem> = listOf(queueItem()),
        positionMs: Long = 0,
        shuffleEnabled: Boolean = false,
        repeatMode: RepeatMode = RepeatMode.ALL,
    ) = PlayerState(
        playbackState = PlaybackState.READY,
        queue = queue,
        currentQueueItemId = queue.first().queueItemId,
        positionMs = positionMs,
        durationMs = queue.first().durationMs,
        shuffleEnabled = shuffleEnabled,
        repeatMode = repeatMode,
    )

    private fun resourceString(resourceId: Int, vararg args: Any): String =
        RuntimeEnvironment.getApplication().getString(resourceId, *args)

    private fun queueItem(
        queueItemId: String = "queue-1",
        trackId: String = "track-1",
        title: String = "First Track",
        artistNames: List<String> = listOf("First Artist"),
        artworkUrl: String? = null,
        artworkCacheKey: String? = null,
    ) = PlayerQueueItem(
        queueItemId = queueItemId,
        trackId = trackId,
        title = title,
        artistNames = artistNames,
        albumTitle = "First Album",
        artworkUrl = artworkUrl,
        artworkCacheKey = artworkCacheKey,
        durationMs = 240_000,
    )
}
