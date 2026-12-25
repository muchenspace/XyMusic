package com.xymusic.app.feature.library.data

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.data.media.remote.ArtistReferenceDto
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import org.junit.Test

class MemoryTracksTest {
    @Test
    fun repeatedTracksMapOnceAndOnlyMissingOrChangedTracksAreWritten() {
        val rows = MemoryTracks()
        val song = TrackSummaryDto(
            "one", "夜行", listOf(ArtistReferenceDto("a", "甲")), null, null,
            120_000, null, 1, false, "2026-01-01T00:00:00Z",
        )
        val existing = rows.resolve(song)
        assertThat(rows.resolve(song.copy())).isSameInstanceAs(existing)
        assertThat(rows.changesSince(listOf(existing))).isEmpty()
        val missing = song.copy(id = "two")
        val updated = song.copy(id = "three")
        rows.resolve(missing)
        val stale = rows.resolve(updated).copy(title = "旧标题")
        assertThat(rows.changesSince(listOf(existing, stale))).containsExactly(missing, updated)
    }
}
