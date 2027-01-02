package com.xymusic.app.feature.library.data.remote

import com.xymusic.app.core.data.media.remote.AlbumSummaryDto
import com.xymusic.app.core.data.media.remote.ArtistSummaryDto
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.DELETE
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Path
import retrofit2.http.Query

interface MemoriesApi {
    @GET("api/v1/library/memories")
    suspend fun report(@Query("date") date: String, @Query("zone") zone: String): Response<ListeningReportDto>

    @GET("api/v1/library/journal")
    suspend fun journal(@Query("q") query: String, @Query("cursor") cursor: String?): Response<JournalPageDto>

    @PUT("api/v1/library/journal/{id}")
    suspend fun save(@Path("id") id: String, @Body note: NoteWriteDto): Response<Unit>

    @DELETE("api/v1/library/journal/{id}")
    suspend fun delete(@Path("id") id: String, @Query("version") version: Int): Response<Unit>
}

@Serializable
data class NoteWriteDto(val trackId: String, val body: String, val positionMs: Long?, val version: Int)

@Serializable
data class NoteDto(
    val id: String,
    val trackId: String,
    val trackTitle: String,
    val body: String,
    val positionMs: Long?,
    val version: Int,
    val createdAt: String,
    val updatedAt: String,
    val track: TrackSummaryDto?,
)

@Serializable
data class JournalPageDto(val items: List<NoteDto>, val nextCursor: String?)

@Serializable
data class ListeningDayDto(val date: String, val plays: Long, val listenedMs: Long)

@Serializable
data class ListeningRankDto<T>(val item: T, val plays: Long)

@Serializable
data class MemoryTrackDto(val track: TrackSummaryDto, val plays: Long, val listenedMs: Long, val at: String? = null)

@Serializable
data class ListeningSummaryDto(
    val plays: Long,
    val trackCount: Int,
    val listenedMs: Long,
    val tracks: List<MemoryTrackDto>,
    val artists: List<ListeningRankDto<ArtistSummaryDto>>,
    val albums: List<ListeningRankDto<AlbumSummaryDto>>,
)

@Serializable
data class ListeningReportDto(
    val allTime: ListeningSummaryDto,
    val year: ListeningSummaryDto,
    val month: ListeningSummaryDto,
    val days: List<ListeningDayDto>,
    val timeline: List<MemoryTrackDto>,
    val onThisDay: List<MemoryTrackDto>,
)
