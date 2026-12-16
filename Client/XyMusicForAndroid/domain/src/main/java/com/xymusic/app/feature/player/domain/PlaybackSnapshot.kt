package com.xymusic.app.feature.player.domain

import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import kotlinx.coroutines.flow.StateFlow

data class SnapshotOwner(
    val server: String,
    val userId: String,
    val sessionId: String,
    val serverGeneration: Long,
)

data class PlaybackSnapshot(
    val revision: Long,
    val sourcePlatform: String,
    val queueId: String,
    val tracks: List<PlayerQueueItem>,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAtEpochMillis: Long,
    val completed: Boolean,
)

data class PlaybackSnapshotWrite(
    val queueId: String,
    val trackIds: List<String>?,
    val currentIndex: Int,
    val positionMs: Long,
    val occurredAtEpochMillis: Long,
    val completed: Boolean,
)

enum class SnapshotWriteResult { SAVED, QUEUE_CONFLICT, FAILED }

interface PlaybackSnapshotRepository {
    fun activeOwner(): SnapshotOwner?

    suspend fun latest(owner: SnapshotOwner): PlaybackSnapshot?

    suspend fun publish(owner: SnapshotOwner, snapshot: PlaybackSnapshotWrite): SnapshotWriteResult

    fun lastLocalEvent(owner: SnapshotOwner): Long

    fun latestRemoteEvent(owner: SnapshotOwner): Long

    fun markLocalEvent(owner: SnapshotOwner, occurredAtEpochMillis: Long)

    fun handledRevision(owner: SnapshotOwner): Long

    fun markHandled(owner: SnapshotOwner, revision: Long)
}

interface PlaybackSnapshotTarget {
    /** User commands can change a paused queue before the next real playback event. */
    val localPlaybackChanges: StateFlow<Long>

    suspend fun applySnapshot(
        snapshot: PlaybackSnapshot,
        playWhenReady: Boolean,
        stillCurrent: () -> Boolean,
    ): Boolean
}
