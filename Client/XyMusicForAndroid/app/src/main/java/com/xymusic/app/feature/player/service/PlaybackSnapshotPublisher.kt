package com.xymusic.app.feature.player.service

import com.xymusic.app.feature.player.domain.PlaybackCheckpoint
import com.xymusic.app.feature.player.domain.PlaybackEventType
import com.xymusic.app.feature.player.domain.PlaybackSnapshotRepository
import com.xymusic.app.feature.player.domain.PlaybackSnapshotWrite
import com.xymusic.app.feature.player.domain.SnapshotOwner
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch

/** Confined to the playback service's main scope. Only the latest unsent position is needed. */
internal class PlaybackSnapshotPublisher(
    private val scope: CoroutineScope,
    private val repository: PlaybackSnapshotRepository,
) {
    private var owner: SnapshotOwner? = null
    private var queue: List<String> = emptyList()
    private var queueId: String? = null
    private var acknowledgedQueueId: String? = null
    private var pending: PlaybackSnapshotWrite? = null
    private var worker: Job? = null

    suspend fun awaitPendingUpload() {
        worker?.join()
    }

    fun switchUser(userId: String?) {
        worker?.cancel()
        worker = null
        pending = null
        queue = emptyList()
        queueId = null
        acknowledgedQueueId = null
        owner = repository.activeOwner()?.takeIf { it.userId == userId }
    }

    fun offer(
        userId: String,
        trackIds: List<String>,
        currentIndex: Int,
        checkpoint: PlaybackCheckpoint,
        pauseId: String?,
    ) {
        val source = owner ?: return
        if (source.userId != userId || repository.activeOwner() != source) return
        if (trackIds.getOrNull(currentIndex) != checkpoint.trackId) return
        if (queue != trackIds) {
            queue = trackIds
            queueId = UUID.randomUUID().toString()
        }
        // The server ignores duplicate event times. Consecutive player callbacks
        // can share a millisecond, particularly during an automatic transition.
        val timestamp = maxOf(
            checkpoint.occurredAtEpochMillis,
            repository.lastLocalEvent(source) + 1,
            repository.latestRemoteEvent(source) + 1,
        )
        repository.markLocalEvent(source, timestamp)
        val state = when (checkpoint.event) {
            PlaybackEventType.STARTED, PlaybackEventType.PROGRESS -> SnapshotState.PLAYING
            PlaybackEventType.COMPLETED -> SnapshotState.COMPLETED
            PlaybackEventType.PAUSED -> if (pauseId == null) SnapshotState.INACTIVE else SnapshotState.PAUSED
        }
        pending = PlaybackSnapshotWrite(
            queueId = checkNotNull(queueId),
            trackIds = queue,
            currentIndex = currentIndex,
            positionMs = checkpoint.positionMs,
            occurredAtEpochMillis = timestamp,
            state = state,
            pauseId = pauseId.takeIf { state == SnapshotState.PAUSED },
        )
        if (worker?.isActive == true) return
        val job = scope.launch(start = CoroutineStart.LAZY) { drain(source) }
        worker = job
        job.start()
    }

    private suspend fun drain(source: SnapshotOwner) {
        while (repository.activeOwner() == source) {
            val full = pending ?: return
            pending = null
            val incremental = full.queueId == acknowledgedQueueId
            val request = if (incremental) full.copy(trackIds = null) else full
            var result = repository.publish(source, request)
            currentCoroutineContext().ensureActive()
            if (result == SnapshotWriteResult.QUEUE_CONFLICT && incremental) {
                acknowledgedQueueId = null
                // If playback advanced while the request was in flight, send the newer queue instead.
                if (pending != null) continue
                if (repository.activeOwner() != source) return
                result = repository.publish(source, full)
                currentCoroutineContext().ensureActive()
            }
            acknowledgedQueueId = full.queueId.takeIf { result == SnapshotWriteResult.SAVED }
        }
    }
}
