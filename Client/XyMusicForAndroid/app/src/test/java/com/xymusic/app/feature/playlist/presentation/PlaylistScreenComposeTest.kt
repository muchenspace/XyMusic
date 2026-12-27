package com.xymusic.app.feature.playlist.presentation

import android.content.Context
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.hasScrollToIndexAction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isFocused
import androidx.compose.ui.test.junit4.ComposeContentTestRule
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performScrollToIndex
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.core.ui.media.CatalogAlbumLinkUi
import com.xymusic.app.core.ui.media.CatalogArtistLinkUi
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.MainBackdropTheme
import com.xymusic.app.ui.theme.XyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class)
class PlaylistScreenComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    private val context: Context
        get() = ApplicationProvider.getApplicationContext()

    @Test
    fun populatedPlaylistDisplaysMetadataAndDispatchesPlayback() {
        var playedEntryId: String? = "unset"
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = detail()),
            onPlay = { playedEntryId = it },
        )

        composeRule.onNodeWithText("Night Drive").assertIsDisplayed()
        composeRule.onNodeWithText("Late-night favorites").assertIsDisplayed()
        composeRule
            .onNodeWithText(context.getString(R.string.playlist_play_all))
            .performScrollTo()
            .performClick()
        assertThat(playedEntryId).isNull()

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        composeRule.onNodeWithText(context.getString(R.string.playlist_track_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText("First Track").assertIsDisplayed().performClick()
        assertThat(playedEntryId).isEqualTo("entry-1")
    }

    @Test
    fun draggingReorderHandleDispatchesUpdatedVisibleOrder() {
        var reorderedEntryIds: List<String>? = null
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = reorderableDetail()),
            onReorder = { reorderedEntryIds = it },
        )

        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        val reorderHandle =
            composeRule.onNodeWithTag(
                PlaylistDetailTestTags.reorderHandle("entry-1"),
                useUnmergedTree = true,
            )
        val dragDistance = reorderHandle.fetchSemanticsNode().boundsInRoot.height * 1.5f
        reorderHandle
            .performTouchInput {
                down(center)
                advanceEventTime(100)
                moveBy(Offset(0f, dragDistance))
                advanceEventTime(100)
                moveBy(Offset(0f, dragDistance))
                advanceEventTime(100)
                up()
            }
        composeRule.waitForIdle()

        assertThat(reorderedEntryIds)
            .containsExactly("entry-2", "entry-3", "entry-1")
            .inOrder()
    }

    @Test
    fun draggingOneRowDoesNotSkipTheAdjacentTrack() {
        assertDragOrder(1.35f, expected = listOf("entry-2", "entry-1", "entry-3"))
    }

    @Test
    fun reversingAHighVelocityDragUsesTheLatestPreviewIndex() {
        assertDragOrder(2.15f, -1.0f, expected = listOf("entry-2", "entry-1", "entry-3"))
    }

    @Test
    fun onePointerSampleCanCrossTwoRows() {
        assertDragOrder(2.2f, expected = listOf("entry-2", "entry-3", "entry-1"))
    }

    private fun assertDragOrder(vararg distances: Float, expected: List<String>) {
        val commits = mutableListOf<List<String>>()
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = reorderableDetail()),
            onReorder = { commits.add(it) },
        )
        composeRule.onNode(hasScrollToIndexAction()).performScrollToIndex(1)
        val rowHeight = composeRule.onNodeWithTag(PlaylistDetailTestTags.track("entry-1"), useUnmergedTree = true)
            .fetchSemanticsNode().boundsInRoot.height
        composeRule.onNodeWithTag(PlaylistDetailTestTags.reorderHandle("entry-1"), useUnmergedTree = true)
            .performTouchInput {
                down(center)
                for (distance in distances) {
                    advanceEventTime(16)
                    moveBy(Offset(0f, rowHeight * distance))
                }
                up()
            }
        composeRule.waitForIdle()
        assertThat(commits).containsExactly(expected)
    }

    @Test
    fun editMenuPrefillsFieldsAndDispatchesUpdatedValues() {
        var updatedName: String? = null
        var updatedDescription: String? = null
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = detail()),
            onUpdate = { name, description ->
                updatedName = name
                updatedDescription = description
            },
        )

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_more_actions)).performClick()
        composeRule
            .onNode(
                hasText(context.getString(R.string.playlist_edit)) and isFocused(),
            ).performClick()
        composeRule
            .onNode(hasSetTextAction() and hasText("Night Drive"))
            .performTextReplacement("Morning Focus")
        composeRule.onNodeWithText(context.getString(R.string.common_confirm)).performClick()

        assertThat(updatedName).isEqualTo("Morning Focus")
        assertThat(updatedDescription).isEqualTo("Late-night favorites")
    }

    @Test
    fun deleteMenuRequiresConfirmation() {
        var deleteCount = 0
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = detail()),
            onDelete = { deleteCount += 1 },
        )

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_more_actions)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.playlist_delete)).performClick()
        composeRule.onNodeWithText(context.getString(R.string.playlist_delete_title)).assertIsDisplayed()
        assertThat(deleteCount).isEqualTo(0)
        composeRule.onNodeWithText(context.getString(R.string.playlist_delete)).performClick()

        assertThat(deleteCount).isEqualTo(1)
    }

    @Test
    fun loadingStateKeepsBackAndRefreshActionsAvailable() {
        var backCount = 0
        var refreshCount = 0
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(),
            onBack = { backCount += 1 },
            onRefresh = { refreshCount += 1 },
        )

        composeRule.onNodeWithContentDescription(context.getString(R.string.common_back)).performClick()
        composeRule.onNodeWithContentDescription(context.getString(R.string.catalog_refresh)).performClick()

        assertThat(backCount).isEqualTo(1)
        assertThat(refreshCount).isEqualTo(1)
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun compactLandscapeShowsMetadataBesideFirstTrack() {
        composeRule.setPlaylistContent(uiState = PlaylistUiState(detail = detail()))

        composeRule.waitForIdle()
        val header =
            composeRule
                .onNodeWithTag(PlaylistDetailTestTags.LandscapeHeader)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val tracks =
            composeRule
                .onNodeWithTag(PlaylistDetailTestTags.LandscapeTracks)
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot
        val firstTrack =
            composeRule
                .onNodeWithTag(PlaylistDetailTestTags.track("entry-1"))
                .assertIsDisplayed()
                .fetchSemanticsNode()
                .boundsInRoot

        assertThat(header.right).isAtMost(tracks.left + 1f)
        assertThat(firstTrack.top).isAtLeast(tracks.top)
        assertThat(firstTrack.bottom).isAtMost(tracks.bottom + 1f)
    }

    @Test
    @Config(qualifiers = "w740dp-h320dp-land")
    fun compactLandscapeEditorKeepsScrollableFormAndActionsReachable() {
        var updatedDescription: String? = null
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = detail()),
            onUpdate = { _, description -> updatedDescription = description },
        )

        composeRule.onNodeWithText(context.getString(R.string.playlist_edit)).performClick()
        composeRule
            .onNode(hasSetTextAction() and hasText("Late-night favorites"))
            .performScrollTo()
            .performTextReplacement("  Early morning  ")
        composeRule
            .onNodeWithText(context.getString(R.string.common_confirm))
            .performScrollTo()
            .assertIsDisplayed()
            .performClick()

        assertThat(updatedDescription).isEqualTo("Early morning")
    }

    @Test
    @Config(qualifiers = "w1024dp-h768dp-land")
    fun landscapeTabletKeepsPlaylistAndTrackActionsVisibleOverTheBackdrop() {
        var played: String? = null
        composeRule.setPlaylistContent(
            uiState = PlaylistUiState(detail = detail()),
            backdropEnabled = true,
            onPlay = { played = it },
        )
        composeRule.onNodeWithTag(PlaylistDetailTestTags.LandscapeHeader).assertIsDisplayed()
        composeRule.onNodeWithText(context.getString(R.string.playlist_track_count, 1)).assertIsDisplayed()
        composeRule.onNodeWithText("First Track").assertIsDisplayed().performClick()
        assertThat(played).isEqualTo("entry-1")
    }

    private fun ComposeContentTestRule.setPlaylistContent(
        uiState: PlaylistUiState,
        backdropEnabled: Boolean = false,
        onBack: () -> Unit = {},
        onRefresh: () -> Unit = {},
        onPlay: (String?) -> Unit = {},
        onUpdate: (String, String?) -> Unit = { _, _ -> },
        onDelete: () -> Unit = {},
        onReorder: (List<String>) -> Unit = {},
    ) {
        val palette = ArtworkPalette(ArtworkSwatch(Rgb(0x0000ff), 1.0))
        setContent {
            XyMusicTheme(darkTheme = false) {
                MainBackdropTheme(palette = palette.takeIf { backdropEnabled }) {
                    PlaylistScreen(
                        uiState = uiState,
                        snackbarHostState = SnackbarHostState(),
                        onBack = onBack,
                        onRefresh = onRefresh,
                        onLoadMore = {},
                        onPlay = onPlay,
                        onUpdate = onUpdate,
                        onDelete = onDelete,
                        onRemove = {},
                        onReorder = onReorder,
                        onTrackMore = {},
                    )
                }
            }
        }
    }

    private fun reorderableDetail(): PlaylistDetailUi {
        val first = detail().entries.single().copy(position = 2)
        return detail().copy(
            trackCount = 3,
            entries =
            listOf(
                first,
                first.copy(
                    entryId = "entry-2",
                    position = 1,
                    track = first.track.copy(id = "track-2", title = "Second Track"),
                ),
                first.copy(
                    entryId = "entry-3",
                    position = 0,
                    track = first.track.copy(id = "track-3", title = "Third Track"),
                ),
            ),
        )
    }

    private fun detail() = PlaylistDetailUi(
        id = "playlist-1",
        name = "Night Drive",
        description = "Late-night favorites",
        trackCount = 1,
        version = 3,
        entries =
        listOf(
            PlaylistEntryUi(
                entryId = "entry-1",
                position = 0,
                track =
                CatalogTrackUi(
                    id = "track-1",
                    title = "First Track",
                    artists = listOf(CatalogArtistLinkUi("artist-1", "First Artist")),
                    album = CatalogAlbumLinkUi("album-1", "First Album"),
                    artwork = null,
                    durationMs = 180_000,
                    discNumber = 1,
                    trackNumber = 1,
                ),
            ),
        ),
    )
}
