package com.xymusic.app.core.data.media.remote

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.data.media.toWriteModel
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import org.junit.Test

class LyricsResourceDtoTest {
    @Test
    fun timingIsRequiredInTheServerResponse() {
        val failure =
            runCatching {
                Json.decodeFromString<LyricsResourceDto>(
                    """{"id":"lyrics-1","trackId":"track-1","language":"und","format":"LRC","content":"[00:01.00]line","isDefault":true,"trackVersion":1,"updatedAt":"2026-07-28T00:00:00Z"}""",
                )
            }.exceptionOrNull()

        assertThat(failure).isInstanceOf(SerializationException::class.java)
    }

    @Test
    fun romanizationAndTranslationDecodeAndMapToEntity() {
        val trackId = "11111111-1111-4111-8111-111111111111"
        val lyricId = "22222222-2222-4222-8222-222222222222"
        val artistId = "33333333-3333-4333-8333-333333333333"
        val dto =
            Json.decodeFromString<LyricsResourceDto>(
                """{"id":"$lyricId","trackId":"$trackId","language":"yue","format":"LRC","timing":"LINE","offsetTenths":5008,"content":"[00:01.00]原谅我这一生不羁放纵爱自由","translation":" [00:01.00]翻译 ","romanization":" [00:01.00]jyun loeng ngo ze jat sang ","trackVersion":1,"updatedAt":"2026-07-28T00:00:00Z"}""",
            )

        assertThat(dto.translation).isEqualTo(" [00:01.00]翻译 ")
        assertThat(dto.romanization).isEqualTo(" [00:01.00]jyun loeng ngo ze jat sang ")

        val detail =
            TrackDetailDto(
                id = trackId,
                title = "海阔天空",
                artists = listOf(ArtistReferenceDto(id = artistId, name = "Beyond")),
                album = null,
                artwork = null,
                durationMs = 326_000,
                trackNumber = 1,
                discNumber = 1,
                isFavorite = false,
                publishedAt = "2026-07-28T00:00:00Z",
                lyric = dto,
            )

        val lyricEntity = checkNotNull(detail.toWriteModel(cachedAtEpochMs = 1_000L).lyrics).single()
        assertThat(lyricEntity.offsetTenths).isEqualTo(5_008L)
        assertThat(lyricEntity.translation).isEqualTo("[00:01.00]翻译")
        assertThat(lyricEntity.romanization).isEqualTo("[00:01.00]jyun loeng ngo ze jat sang")
    }
}
