package com.xymusic.app.feature.playlist.presentation

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.playlist.domain.model.PlaylistDetail
import com.xymusic.app.feature.playlist.domain.model.PlaylistDetailPage
import com.xymusic.app.feature.playlist.domain.model.PlaylistEntry
import com.xymusic.app.feature.playlist.domain.model.PlaylistSummary
import org.junit.Test

class PlaylistPageUiTest {
    private val summary = PlaylistSummary("id", "owner", "list", null, null, 4, 1, 0, 0)

    @Test
    fun mergingPagesRetainsOldRowsAndInterleavesPositions() {
        val before = PlaylistDetail(summary, listOf(entry(3), entry(1))).toUi()
        val next = PlaylistDetailPage(summary, listOf(entry(2), entry(0)), null)
        val after = checkNotNull(before.append(next))
        assertThat(after.entries.map { it.position }).containsExactly(3, 2, 1, 0).inOrder()
        assertThat(after.entries[0]).isSameInstanceAs(before.entries[0])
        assertThat(after.entries[2]).isSameInstanceAs(before.entries[1])
        assertThat(before.entries).hasSize(2)
    }

    @Test
    fun mismatchedOrDuplicatePagesAreRejected() {
        val before = PlaylistDetail(summary, listOf(entry(3), entry(2))).toUi()
        val next = PlaylistDetailPage(summary, listOf(entry(1), entry(0)), null)
        assertThat(before.append(next.copy(playlist = summary.copy(version = 2)))).isNull()
        assertThat(before.append(next.copy(playlist = summary.copy(id = "other")))).isNull()
        assertThat(before.append(next.copy(entries = listOf(entry(2))))).isNull()
        assertThat(before.append(next.copy(entries = listOf(entry(1), entry(1))))).isNull()
    }

    private fun entry(position: Int) = PlaylistEntry(
        id = "entry-$position",
        position = position,
        track = Track("track", "title", emptyList(), null, null, 1_000L, null, 1, 0),
        addedByUserId = "owner",
        addedAtEpochMillis = 0,
    )
}
