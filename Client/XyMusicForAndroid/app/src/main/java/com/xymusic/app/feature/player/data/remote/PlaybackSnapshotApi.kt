package com.xymusic.app.feature.player.data.remote

import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.data.network.SessionRequestContext
import kotlinx.serialization.Serializable
import retrofit2.Response
import retrofit2.http.Body
import retrofit2.http.GET
import retrofit2.http.PUT
import retrofit2.http.Tag

interface PlaybackSnapshotApi {
    @GET("api/v1/library/playback-snapshot")
    suspend fun latest(@Tag context: SessionRequestContext): Response<PlaybackSnapshotResponseDto>

    @PUT("api/v1/library/playback-snapshot")
    suspend fun publish(
        @Tag context: SessionRequestContext,
        @Body request: PlaybackSnapshotWriteDto,
    ): Response<Unit>
}

@Serializable
data class PlaybackSnapshotResponseDto(val snapshot: PlaybackSnapshotDto?)

@Serializable
data class PlaybackSnapshotDto(
    val revision: Long,
    val sourcePlatform: String,
    val queueId: String,
    val tracks: List<TrackSummaryDto>,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAt: String,
    val completed: Boolean,
)

@Serializable
data class PlaybackSnapshotWriteDto(
    val queueId: String,
    val trackIds: List<String>?,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAt: String,
    val completed: Boolean,
)
