package com.xymusic.app.feature.library.data

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.data.media.remote.ArtistReferenceDto
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.feature.library.data.remote.LibraryProtocolException
import com.xymusic.app.feature.library.data.remote.ListeningSummaryDto
import kotlinx.serialization.json.Json
import org.junit.Assert.assertThrows
import org.junit.Test

class MemoryTracksTest {
    @Test
    fun rankedMediaPreserveIdsAndArtworkWhileEqualNamesStayDistinct() {
        val dto = Json.decodeFromString<ListeningSummaryDto>(
            """
            {
              "plays":12, "trackCount":2, "listenedMs":12000, "tracks":[],
              "artists":[
                {"item":{"id":"one","name":"同名","artwork":null},"plays":7},
                {"item":{"id":"two","name":"同名","artwork":{
                  "assetId":"image1","url":"/portrait","cacheKey":"artist-key","mimeType":"image/jpeg"
                }},"plays":5}
              ],
              "albums":[
                {"item":{"id":"album","title":"冬日","artists":[{"id":"two","name":"同名"}],
                  "cover":{"assetId":"image2","url":"/album","cacheKey":"album-key","mimeType":"image/jpeg"},
                  "trackCount":3,"releaseDate":null},"plays":5}
              ]
            }
            """.trimIndent(),
        )
        val rows = MemoryTracks()
        val summary = rows.summary(dto)
        assertThat(summary.artists.map { it.id }).containsExactly("one", "two").inOrder()
        assertThat(summary.artists.first().artwork).isNull()
        assertThat(summary.artists.last().artwork?.url).isEqualTo("/portrait")
        assertThat(summary.artists.last().artwork?.cacheKey).isEqualTo("artist-key")
        val album = summary.albums.single()
        assertThat(album.id).isEqualTo("album")
        assertThat(album.name).isEqualTo("冬日")
        assertThat(album.plays).isEqualTo(5L)
        assertThat(album.artwork?.url).isEqualTo("/album")
        assertThat(album.artwork?.cacheKey).isEqualTo("album-key")
        assertThrows(LibraryProtocolException::class.java) {
            rows.summary(dto.copy(artists = dto.artists + dto.artists.first()))
        }
    }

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
