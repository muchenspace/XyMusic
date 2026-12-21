package com.xymusic.app.feature.player.data.remote

import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.data.network.SessionRequestContext
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.POST
import retrofit2.http.PUT
import retrofit2.http.Query
import retrofit2.http.Tag

interface PlaybackSnapshotApi {
    @GET("api/v1/library/playback-snapshot")
    suspend fun latest(
        @Tag context: SessionRequestContext,
        @Query("afterRevision") afterRevision: Long?,
        @Query("afterOccurredAt") afterOccurredAt: String?,
        @Query("excludePauseId") excludePauseId: String?,
    ): Response<PlaybackSnapshotResponseDto>

    @POST("api/v1/library/playback-snapshot/confirm")
    suspend fun confirm(
        @Tag context: SessionRequestContext,
        @Body request: ConfirmPlaybackDto,
    ): Response<PlaybackConfirmationDto>

    @PUT("api/v1/library/playback-snapshot")
    suspend fun publish(
        @Tag context: SessionRequestContext,
        @Body request: PlaybackSnapshotWriteDto,
    ): Response<Unit>
}

@Serializable
data class PlaybackSnapshotResponseDto(val snapshot: PlaybackSnapshotDto?)

@Serializable
data class ConfirmPlaybackDto(val pauseId: String, val revision: Long, val claim: Boolean)

@Serializable
data class PlaybackConfirmationDto(val valid: Boolean)

@Serializable
data class PlaybackSnapshotDto(
    val revision: Long,
    val sourcePlatform: String,
    val queueId: String,
    val tracks: List<TrackSummaryDto>,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAt: String,
    val state: String,
    val pauseId: String,
)

@Serializable
data class PlaybackSnapshotWriteDto(
    val queueId: String,
    val trackIds: List<String>?,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAt: String,
    val state: String,
    val pauseId: String?,
)
