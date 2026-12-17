package com.xymusic.app.feature.playlist.presentation

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.ui.media.CatalogTrackUi
import org.junit.Test

class PlaylistReorderStateTest {
    @Test
    fun moveKeepsVisibleOrderBackedByDescendingPositions() {
        val state =
            PlaylistReorderState(
                listOf(
                    entry("newest", 2),
                    entry("middle", 1),
                    entry("oldest", 0),
                ),
            )

        assertThat(state.move("oldest", -1)).isTrue()

        assertThat(state.entries.map(PlaylistEntryUi::entryId))
            .containsExactly("newest", "oldest", "middle")
            .inOrder()
        assertThat(state.entries.map(PlaylistEntryUi::position))
            .containsExactly(2, 1, 0)
            .inOrder()
        assertThat(state.finish())
            .containsExactly("newest", "oldest", "middle")
            .inOrder()
    }

    @Test
    fun dragLifecycleExposesActiveEntryAndCancelRestoresSourceOrder() {
        val original =
            listOf(
                entry("first", 2),
                entry("second", 1),
                entry("third", 0),
            )
        val state = PlaylistReorderState(original)

        assertThat(state.startDrag("second")).isTrue()
        assertThat(state.draggedEntryId).isEqualTo("second")
        assertThat(state.move("second", 1)).isTrue()
        assertThat(state.entries.map(PlaylistEntryUi::entryId))
            .containsExactly("first", "third", "second")
            .inOrder()

        state.cancel()

        assertThat(state.draggedEntryId).isNull()
        assertThat(state.entries).containsExactlyElementsIn(original).inOrder()
    }

    @Test
    fun crossingSeveralRowsKeepsUnchangedEntriesAndThePreviousPreviewIntact() {
        val original = List(100) { entry("id-$it", 99 - it) }
        val state = PlaylistReorderState(original)
        assertThat(state.startDrag("id-40")).isTrue()
        assertThat(state.move("id-40", 3)).isTrue()
        val forward = state.entries
        assertThat(forward.subList(40, 44).map { it.entryId })
            .containsExactly("id-41", "id-42", "id-43", "id-40").inOrder()
        assertThat(forward[39]).isSameInstanceAs(original[39])
        assertThat(forward[44]).isSameInstanceAs(original[44])
        assertThat(state.move("id-40", -2)).isTrue()
        assertThat(state.entries[41].entryId).isEqualTo("id-40")
        assertThat(forward[43].entryId).isEqualTo("id-40")
        assertThat(state.entries.map { it.position }).containsExactlyElementsIn((99 downTo 0).toList()).inOrder()
        assertThat(state.move("id-40", -1)).isTrue()
        assertThat(state.finish()).isNull()
    }

    @Test
    fun cancellingAfterARefreshRestoresTheLatestSourceAndClearsTheDragIndex() {
        val original = listOf(entry("a", 2), entry("b", 1), entry("c", 0))
        val state = PlaylistReorderState(original)
        state.startDrag("a")
        assertThat(state.move("a", 2)).isTrue()
        assertThat(state.move("a", 1)).isFalse()
        val refreshed = listOf(entry("b", 2), entry("a", 1), entry("c", 0))
        state.sync(refreshed)
        assertThat(state.entries.last().entryId).isEqualTo("a")
        state.cancel()
        assertThat(state.entries).isSameInstanceAs(refreshed)
        assertThat(state.startDrag("a")).isTrue()
        assertThat(state.move("a", -1)).isTrue()
        assertThat(state.finish()).containsExactly("a", "b", "c").inOrder()
    }

    private fun entry(id: String, position: Int) = PlaylistEntryUi(
        entryId = id,
        position = position,
        track =
        CatalogTrackUi(
            id = "track-$id",
            title = id,
            artists = emptyList(),
            album = null,
            artwork = null,
            durationMs = 1_000,
            discNumber = 1,
            trackNumber = null,
        ),
    )
}
