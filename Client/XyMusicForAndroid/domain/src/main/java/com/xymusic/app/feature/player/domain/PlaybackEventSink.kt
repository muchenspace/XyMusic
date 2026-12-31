package com.xymusic.app.feature.player.domain

import com.xymusic.app.core.model.player.PlaybackEvent

data class PlaybackCheckpoint(
    val playbackSessionId: String,
    val queueItemId: String,
    val trackId: String,
    val positionMs: Long,
    val durationMs: Long,
    val occurredAtEpochMillis: Long,
    val event: PlaybackEvent,
    val listenedMs: Long = 0L,
)

fun interface PlaybackEventSink {
    suspend fun record(ownerUserId: String, checkpoint: PlaybackCheckpoint)
}
