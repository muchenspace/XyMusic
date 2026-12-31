package com.xymusic.app.app.home

import android.content.Context
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.assertContentDescriptionEquals
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.hasStateDescription
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.core.ui.media.CatalogAlbumLinkUi
import com.xymusic.app.core.ui.media.CatalogAlbumUi
import com.xymusic.app.core.ui.media.CatalogArtistLinkUi
import com.xymusic.app.core.ui.media.CatalogPlayback
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.core.ui.media.LocalCatalogPlayback
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.feature.catalog.presentation.CatalogRandomUiState
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.MainBackdropTheme
import com.xymusic.app.ui.theme.XyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class HomeScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun themeToggleDispatchesClickAndUpdatesAccessibilityLabel() {
        var toggleCount = 0
        composeRule.setHomeContent(
            isDarkTheme = false,
            onToggleTheme = { toggleCount += 1 },
        )

        composeRule
            .onNodeWithTag(HomeTestTags.ThemeToggle)
            .assertIsDisplayed()
            .performClick()
        composeRule
            .onNodeWithContentDescription(context.getString(R.string.home_switch_to_dark_theme))
            .assertIsDisplayed()

        composeRule.runOnIdle {
            assertThat(toggleCount).isEqualTo(1)
        }
    }

    @Test
    fun darkThemeToggleShowsSwitchToLightDescription() {
        composeRule.setHomeContent(isDarkTheme = true)

        composeRule
            .onNodeWithContentDescription(context.getString(R.string.home_switch_to_light_theme))
            .assertIsDisplayed()
    }

    @Test
    fun searchCapsuleDispatchesClick() {
        var searchClicked = false
        composeRule.setHomeContent(
            onSearchClick = { searchClicked = true },
        )

        composeRule
            .onNodeWithTag(HomeTestTags.Search)
            .assertIsDisplayed()
            .performClick()

        composeRule.runOnIdle {
            assertThat(searchClicked).isTrue()
        }
    }

    @Test
    fun profileButtonDispatchesClick() {
        var profileClicked = false
        composeRule.setHomeContent(onProfileClick = { profileClicked = true })

        composeRule
            .onNodeWithTag(HomeTestTags.Profile)
            .assertIsDisplayed()
            .performClick()

        composeRule.runOnIdle {
            assertThat(profileClicked).isTrue()
        }
    }

    @Test
    fun realProfileAvatarKeepsTheExistingButtonAndImageSize() {
        composeRule.setHomeContent(
            profileUiState =
            HomeProfileUiState(
                avatarUrl = "https://media.example/avatar.jpg",
                avatarCacheKey = "avatar:user-1:v2",
            ),
        )

        composeRule
            .onNodeWithTag(HomeTestTags.Profile)
            .assertWidthIsEqualTo(44.dp)
            .assertHeightIsEqualTo(44.dp)
        composeRule
            .onNodeWithTag(HomeTestTags.ProfileAvatar, useUnmergedTree = true)
            .assertWidthIsEqualTo(29.dp)
            .assertHeightIsEqualTo(29.dp)
        composeRule
            .onNodeWithTag(HomeTestTags.ProfileImage, useUnmergedTree = true)
            .fetchSemanticsNode()
    }

    @Test
    fun missingProfileAvatarKeepsTheDefaultPlaceholder() {
        composeRule.setHomeContent()

        composeRule
            .onNodeWithTag(HomeTestTags.ProfilePlaceholder, useUnmergedTree = true)
            .fetchSemanticsNode()
    }

    @Test
    fun featuredAlbumOpensItsDetailFromThePrimaryClickTarget() {
        var openedAlbum: String? = null
        composeRule.setHomeContent(
            onAlbumClick = { openedAlbum = it },
        )

        composeRule
            .onNodeWithTag(HomeTestTags.featuredAlbum("album-1"))
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle {
            assertThat(openedAlbum).isEqualTo("album-1")
        }
    }

    @Test
    @Config(qualifiers = "w390dp-h740dp-port-mdpi")
    fun firstFeaturedCoverLeadsTheSecondAndBothSettleOnTheSameBaseline() {
        composeRule.mainClock.autoAdvance = false
        composeRule.setHomeContent()
        val first = composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1"))
        val second = composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-2"))
        composeRule.mainClock.advanceTimeBy(64L)
        val firstTop = first.fetchSemanticsNode().boundsInRoot.top
        val secondTop = second.fetchSemanticsNode().boundsInRoot.top
        assertThat(firstTop).isLessThan(secondTop)
        composeRule.mainClock.advanceTimeBy(450L)
        val settled = first.fetchSemanticsNode().boundsInRoot.top
        assertThat(settled).isLessThan(firstTop)
        assertThat(second.fetchSemanticsNode().boundsInRoot.top).isWithin(0.5f).of(settled)
    }

    @Test
    @Config(qualifiers = "w320dp-h480dp-port")
    fun compactSearchFieldAlignsWithTheFeaturedCovers() {
        composeRule.setHomeContent()
        val search = composeRule.onNodeWithTag(HomeTestTags.Search).fetchSemanticsNode().boundsInRoot
        val left = composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).fetchSemanticsNode().boundsInRoot
        val right = composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-2")).fetchSemanticsNode().boundsInRoot
        assertThat(search.left).isWithin(1f).of(left.left)
        assertThat(search.right).isWithin(1f).of(right.right)
    }

    @Test
    @Config(qualifiers = "w390dp-h740dp-port")
    fun featuredAlbumTitleIsBelowTheCoverAndPlayTargetStaysInsideTheCover() {
        composeRule.setHomeContent()
        val card = composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1"))
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val play = composeRule.onNodeWithTag(HomeTestTags.featuredAlbumPlay("album-1"), useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val title = composeRule.onNodeWithText("Album One", useUnmergedTree = true)
            .assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val coverBottom = card.top + card.width
        assertThat(play.bottom).isAtMost(coverBottom + 1f)
        assertThat(play.left).isGreaterThan(card.center.x)
        assertThat(title.top).isAtLeast(coverBottom - 1f)
    }

    @Test
    fun loadingAlbumDisablesOnlyItsPlayButton() {
        var openedAlbum: String? = null
        composeRule.setHomeContent(loadingAlbumId = "album-1", onAlbumClick = { openedAlbum = it })
        composeRule.onNodeWithTag(HomeTestTags.featuredAlbumPlay("album-1"), useUnmergedTree = true)
            .assertIsNotEnabled()
        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).performClick()
        assertThat(openedAlbum).isEqualTo("album-1")
    }

    @Test
    fun featuredAlbumPlayButtonPlaysAlbumWithoutOpeningDetail() {
        var openedAlbum: String? = null
        var playedAlbum: String? = null
        composeRule.setHomeContent(
            onAlbumClick = { openedAlbum = it },
            onAlbumPlay = { playedAlbum = it },
        )

        composeRule
            .onNodeWithTag(HomeTestTags.featuredAlbumPlay("album-1"), useUnmergedTree = true)
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle {
            assertThat(playedAlbum).isEqualTo("album-1")
            assertThat(openedAlbum).isNull()
        }
    }

    @Test
    fun featuredAlbumShowsPlayingStateAndDispatchesToggleWithoutOpeningDetail() {
        var openedAlbum: String? = null
        var toggledAlbum: String? = null
        composeRule.setHomeContent(
            playingAlbumId = "album-1",
            onAlbumClick = { openedAlbum = it },
            onAlbumPlay = { toggledAlbum = it },
        )

        composeRule
            .onNodeWithTag(HomeTestTags.featuredAlbumPlay("album-1"), useUnmergedTree = true)
            .assertIsDisplayed()
            .assertContentDescriptionEquals(context.getString(R.string.catalog_pause_album, "Album One"))
            .performClick()
        composeRule
            .onNodeWithTag(HomeTestTags.featuredAlbumPlay("album-2"), useUnmergedTree = true)
            .assertContentDescriptionEquals(context.getString(R.string.catalog_play_album, "Album Two"))
        composeRule.runOnIdle {
            assertThat(toggledAlbum).isEqualTo("album-1")
            assertThat(openedAlbum).isNull()
        }
    }

    @Test
    @Config(qualifiers = "zh-rCN-w354dp-h605dp-port-560dpi")
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun fourthTrackAndPageIndicatorFitAboveThePlayerOnThePhone() {
        composeRule.setHomeContent(tracks = List(8) { track("track-$it", "Track $it") })
        composeRule.onNodeWithText("Track 3").assertIsDisplayed()
        val viewport = composeRule.onNodeWithTag(HomeTestTags.DiscoverList).fetchSemanticsNode().boundsInRoot
        val indicator = composeRule.onNodeWithTag(HomeTestTags.RecommendationsIndicator)
            .assertIsDisplayed().assertHeightIsEqualTo(4.dp).fetchSemanticsNode().boundsInRoot
        assertThat(indicator.bottom).isAtMost(viewport.bottom - with(composeRule.density) { 4.dp.toPx() })
    }

    @Test
    @Config(qualifiers = "w354dp-h664dp-port")
    fun recommendationsShowArtistOnlyAndKeepTheCurrentTrackSelectedWhenPaused() {
        var playing by mutableStateOf(true)
        val tracks = listOf(track("track-1", "Track One"), track("track-2", "Track Two").copy(artists = emptyList()))
        composeRule.setContent {
            XyMusicTheme {
                val playback = CatalogPlayback(activeTrackId = "track-1", animateTrack = playing)
                CompositionLocalProvider(LocalCatalogPlayback provides playback) {
                    HomeContent(
                        randomUiState = CatalogRandomUiState(
                            featuredAlbums = listOf(album("album-1", "Album One")),
                            recommendedTracks = tracks,
                        ),
                        profileUiState = HomeProfileUiState(),
                        onSearchClick = {},
                        onAlbumClick = {},
                        onRecommendedTrackPlay = {},
                        onTrackMore = {},
                        onRetryFeatured = {},
                        onRetryRecommended = {},
                    )
                }
            }
        }

        val current = composeRule.onNodeWithContentDescription(
            context.getString(R.string.player_play_track, "Track One"),
        )
        val playingState = hasStateDescription(context.getString(R.string.player_now_playing))
        current.assertIsSelected().assertIsDisplayed()
        composeRule.onNode(playingState).assertIsSelected()
        fun titleStyle(title: String): TextStyle {
            val layouts = mutableListOf<TextLayoutResult>()
            composeRule.onNodeWithText(title, useUnmergedTree = true)
                .performSemanticsAction(SemanticsActions.GetTextLayoutResult) { it(layouts) }
            return layouts.single().layoutInput.style
        }
        val activeStyle = titleStyle("Track One")
        assertThat(activeStyle.color).isEqualTo(titleStyle("Track Two").color)
        assertThat(activeStyle.fontWeight).isEqualTo(FontWeight.Bold)
        composeRule.onAllNodesWithText("Artist One · Album One").assertCountEquals(0)
        composeRule.onAllNodesWithText("Artist One").assertCountEquals(2)
        composeRule.onNodeWithText(context.getString(R.string.catalog_unknown_artist)).assertIsDisplayed()
        val before = current.fetchSemanticsNode().boundsInRoot
        composeRule.runOnIdle { playing = false }
        composeRule.onAllNodes(playingState).assertCountEquals(0)
        assertThat(current.assertIsSelected().fetchSemanticsNode().boundsInRoot).isEqualTo(before)
    }

    @Test
    @Config(qualifiers = "w390dp-h600dp-port")
    fun activeTrackStateUpdatePreservesDiscoverListScrollPosition() = checkTrackChangeScrollPosition(false)

    @Test
    @Config(qualifiers = "w390dp-h600dp-port")
    fun showingTheBackdropOnFirstPlaybackKeepsTheDiscoverListInPlace() = checkTrackChangeScrollPosition(true)

    private fun checkTrackChangeScrollPosition(backdropEnabled: Boolean) {
        val palette = ArtworkPalette(ArtworkSwatch(Rgb(0x0000ff), 1.0))
        var activeTrackId by mutableStateOf<String?>(null)
        composeRule.setContent {
            XyMusicTheme {
                MainBackdropTheme(palette = palette.takeIf { backdropEnabled && activeTrackId != null }) {
                    val playback = CatalogPlayback(activeTrackId = activeTrackId)
                    CompositionLocalProvider(LocalCatalogPlayback provides playback) {
                        HomeContent(
                            randomUiState =
                            CatalogRandomUiState(
                                featuredAlbums = listOf(album("album-1", "Album One"), album("album-2", "Album Two")),
                                recommendedTracks =
                                listOf(
                                    track("track-1", "Track One"),
                                    track("track-2", "Track Two"),
                                    track("track-3", "Track Three"),
                                    track("track-4", "Track Four"),
                                ),
                            ),
                            profileUiState = HomeProfileUiState(),
                            onSearchClick = {},
                            onAlbumClick = {},
                            onRecommendedTrackPlay = { activeTrackId = it.id },
                            onTrackMore = {},
                            onRetryFeatured = {},
                            onRetryRecommended = {},
                        )
                    }
                }
            }
        }

        val trackFourNode =
            composeRule.onNodeWithContentDescription(
                context.getString(R.string.player_play_track, "Track Four"),
            )
        composeRule.onNodeWithTag(HomeTestTags.DiscoverList).performScrollToIndex(4)
        composeRule.waitForIdle()
        trackFourNode.assertIsDisplayed()
        val topBefore = trackFourNode.fetchSemanticsNode().boundsInRoot.top

        trackFourNode.performClick()
        composeRule.waitForIdle()

        val topAfter = trackFourNode.fetchSemanticsNode().boundsInRoot.top
        assertThat(activeTrackId).isEqualTo("track-4")
        assertThat(topAfter).isWithin(2f).of(topBefore)
    }

    @Test
    fun featuredFailureRetriesWithoutHidingRecommendedTracks() {
        var retryCount = 0
        composeRule.setHomeContent(
            featuredAlbums = emptyList(),
            featuredFailed = true,
            onRetryFeatured = { retryCount += 1 },
        )

        composeRule
            .onNodeWithText(context.getString(R.string.common_retry))
            .assertIsDisplayed()
            .performClick()
        composeRule.onNodeWithTag(HomeTestTags.DiscoverList).performScrollToIndex(3)
        composeRule.onNodeWithText("Track One").fetchSemanticsNode()
        composeRule.runOnIdle {
            assertThat(retryCount).isEqualTo(1)
        }
    }

    @Test
    fun recommendedFailureRetriesWithoutHidingFeaturedAlbums() {
        var retryCount = 0
        composeRule.setHomeContent(
            recommendedTracks = emptyList(),
            recommendedFailed = true,
            onRetryRecommended = { retryCount += 1 },
        )

        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).fetchSemanticsNode()
        composeRule.onNodeWithTag(HomeTestTags.DiscoverList).performScrollToIndex(4)
        composeRule
            .onNodeWithText(context.getString(R.string.common_retry))
            .assertIsDisplayed()
            .performClick()
        composeRule.runOnIdle {
            assertThat(retryCount).isEqualTo(1)
        }
    }

    @Test
    fun emptyCatalogKeepsSearchReachable() {
        val emptyTitle = context.getString(R.string.home_empty_title)
        val emptyMessage = context.getString(R.string.home_empty_message)
        composeRule.setHomeContent(
            tracks = emptyList(),
            featuredAlbums = emptyList(),
            recommendedTracks = emptyList(),
        )

        composeRule.onNodeWithTag(HomeTestTags.Search).assertIsDisplayed()
        composeRule.waitUntil(timeoutMillis = 5_000) {
            composeRule.onAllNodesWithText(emptyTitle).fetchSemanticsNodes().isNotEmpty()
        }
        composeRule.onAllNodesWithText(emptyTitle)[0].assertIsDisplayed()
        composeRule.onAllNodesWithText(emptyMessage)[0].assertIsDisplayed()
    }

    @Test
    fun homeShowsOnlyTodayFeaturedAndNewTracks() {
        composeRule.setHomeContent()

        composeRule.onNodeWithText(context.getString(R.string.home_featured)).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.home_new_tracks)).assertIsDisplayed()
        composeRule.onAllNodesWithText(context.getString(R.string.search_view_all)).assertCountEquals(0)
        composeRule.runOnIdle {
            assertThat(composeRule.onAllNodesWithText("新碟上架").fetchSemanticsNodes()).isEmpty()
            assertThat(composeRule.onAllNodesWithText("歌手精选").fetchSemanticsNodes()).isEmpty()
        }
    }

    @Test
    @Config(qualifiers = "w900dp-h420dp-land")
    fun landscapeHomeShowsFeaturedAndRecommendationsSideBySide() {
        composeRule.setHomeContent()

        val featuredBounds =
            composeRule.onNodeWithTag(
                HomeTestTags.LandscapeFeaturedPane,
            ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val recommendedBounds =
            composeRule
                .onNodeWithTag(HomeTestTags.LandscapeRecommendedPane)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(featuredBounds.right).isLessThan(recommendedBounds.left)
        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).assertIsDisplayed()
        composeRule.onNodeWithText("Track One").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w800dp-h1280dp-port")
    fun portraitTabletHomeShowsFeaturedAlbumsAndTracks() {
        composeRule.setHomeContent()

        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).assertIsDisplayed()
        composeRule.onNodeWithText("Track One").assertIsDisplayed()
        composeRule.onNodeWithText("Track Two").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w1280dp-h800dp-land")
    fun landscapeTabletHomeShowsFeaturedGridAndRecommendations() {
        composeRule.setHomeContent()

        val featuredBounds =
            composeRule.onNodeWithTag(
                HomeTestTags.LandscapeFeaturedPane,
            ).assertIsDisplayed().fetchSemanticsNode().boundsInRoot
        val recommendedBounds =
            composeRule
                .onNodeWithTag(HomeTestTags.LandscapeRecommendedPane)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(featuredBounds.right).isLessThan(recommendedBounds.left)
        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).assertIsDisplayed()
        composeRule.onNodeWithText("Track One").assertIsDisplayed()
    }

    @Test
    fun refreshButtonsDispatchInPortraitHome() {
        var featuredClicks = 0
        var recommendedClicks = 0
        composeRule.setHomeContent(
            onRefreshFeatured = { featuredClicks += 1 },
            onRefreshRecommended = { recommendedClicks += 1 },
        )

        composeRule.onNodeWithTag(HomeTestTags.RefreshFeatured).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(HomeTestTags.DiscoverList).performScrollToIndex(3)
        composeRule.onNodeWithTag(HomeTestTags.RefreshRecommended).assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertThat(featuredClicks).isEqualTo(1)
            assertThat(recommendedClicks).isEqualTo(1)
        }
    }

    @Test
    fun refreshButtonsDisableWhileLoadingAndKeepItemsVisible() {
        composeRule.setHomeContent(
            featuredLoading = true,
            recommendedLoading = true,
        )

        composeRule.onNodeWithTag(HomeTestTags.RefreshFeatured).assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithTag(HomeTestTags.featuredAlbum("album-1")).assertIsDisplayed()
        composeRule.onNodeWithTag(HomeTestTags.DiscoverList).performScrollToIndex(3)
        composeRule.onNodeWithTag(HomeTestTags.RefreshRecommended).assertIsDisplayed().assertIsNotEnabled()
        composeRule.onNodeWithText("Track One").assertIsDisplayed()
    }

    @Test
    @Config(qualifiers = "w900dp-h420dp-land")
    fun refreshButtonsDispatchInLandscapeHome() {
        var featuredClicks = 0
        var recommendedClicks = 0
        composeRule.setHomeContent(
            onRefreshFeatured = { featuredClicks += 1 },
            onRefreshRecommended = { recommendedClicks += 1 },
        )

        composeRule.onNodeWithTag(HomeTestTags.RefreshFeatured).assertIsDisplayed().performClick()
        composeRule.onNodeWithTag(HomeTestTags.RefreshRecommended).assertIsDisplayed().performClick()

        composeRule.runOnIdle {
            assertThat(featuredClicks).isEqualTo(1)
            assertThat(recommendedClicks).isEqualTo(1)
        }
    }

    private fun ComposeContentTestRule.setHomeContent(
        tracks: List<CatalogTrackUi> =
            listOf(
                track("track-1", "Track One"),
                track("track-2", "Track Two"),
                track("track-3", "Track Three"),
            ),
        featuredAlbums: List<CatalogAlbumUi> =
            listOf(
                album("album-1", "Album One"),
                album("album-2", "Album Two"),
            ),
        recommendedTracks: List<CatalogTrackUi> = tracks,
        featuredLoading: Boolean = false,
        recommendedLoading: Boolean = false,
        featuredFailed: Boolean = false,
        recommendedFailed: Boolean = false,
        profileUiState: HomeProfileUiState = HomeProfileUiState(),
        isDarkTheme: Boolean = false,
        onToggleTheme: () -> Unit = {},
        onSearchClick: () -> Unit = {},
        onProfileClick: () -> Unit = {},
        onAlbumClick: (String) -> Unit = {},
        onAlbumPlay: (String) -> Unit = {},
        loadingAlbumId: String? = null,
        playingAlbumId: String? = null,
        onTrackPlay: (CatalogTrackUi) -> Unit = {},
        onRetryFeatured: () -> Unit = {},
        onRetryRecommended: () -> Unit = {},
        onRefreshFeatured: () -> Unit = {},
        onRefreshRecommended: () -> Unit = {},
    ) {
        setContent {
            XyMusicTheme(darkTheme = isDarkTheme) {
                val playback = CatalogPlayback(loadingAlbumId = loadingAlbumId, playingAlbumId = playingAlbumId)
                CompositionLocalProvider(LocalCatalogPlayback provides playback) {
                    HomeContent(
                        randomUiState =
                        CatalogRandomUiState(
                            featuredAlbums = featuredAlbums,
                            recommendedTracks = recommendedTracks,
                            featuredLoading = featuredLoading,
                            recommendedLoading = recommendedLoading,
                            featuredFailed = featuredFailed,
                            recommendedFailed = recommendedFailed,
                        ),
                        profileUiState = profileUiState,
                        isDarkTheme = isDarkTheme,
                        onToggleTheme = onToggleTheme,
                        onSearchClick = onSearchClick,
                        onProfileClick = onProfileClick,
                        onAlbumClick = onAlbumClick,
                        onAlbumPlay = onAlbumPlay,
                        onRecommendedTrackPlay = onTrackPlay,
                        onTrackMore = {},
                        onRetryFeatured = onRetryFeatured,
                        onRetryRecommended = onRetryRecommended,
                        onRefreshFeatured = onRefreshFeatured,
                        onRefreshRecommended = onRefreshRecommended,
                    )
                }
            }
        }
    }

    private fun album(id: String, title: String) = CatalogAlbumUi(
        id = id,
        title = title,
        artists = listOf(CatalogArtistLinkUi("artist-1", "Artist One")),
        cover = null,
        releaseDate = "2026-01-01",
        trackCount = 10,
    )

    private fun track(id: String, title: String) = CatalogTrackUi(
        id = id,
        title = title,
        artists = listOf(CatalogArtistLinkUi("artist-1", "Artist One")),
        album = CatalogAlbumLinkUi("album-1", "Album One"),
        artwork = null,
        durationMs = 185_000,
        discNumber = 1,
        trackNumber = 1,
    )
}
