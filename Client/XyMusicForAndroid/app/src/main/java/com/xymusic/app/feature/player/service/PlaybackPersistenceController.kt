package com.xymusic.app.feature.player.service

import android.os.SystemClock
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaMetadata
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.adapter.media3.globalPlaybackDurationMs
import com.xymusic.app.feature.player.adapter.media3.globalPlaybackPositionMs
import com.xymusic.app.feature.player.adapter.media3.playbackMetadataDurationMs
import com.xymusic.app.feature.player.adapter.media3.playbackTrackId
import com.xymusic.app.feature.player.domain.PlaybackCheckpoint
import com.xymusic.app.feature.player.domain.PlaybackEventSink
import com.xymusic.app.feature.player.domain.PlaybackEventType
import com.xymusic.app.feature.player.domain.PlaybackModePreference
import com.xymusic.app.feature.player.domain.PlaybackModeStore
import com.xymusic.app.feature.player.domain.PlaybackQueueStore
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.StoredPlaybackQueueItem
import com.xymusic.app.feature.player.domain.model.RepeatMode
import java.time.Clock
import java.util.Collections
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

internal class PlaybackPersistenceController(
    private val player: Player,
    private val serviceScope: CoroutineScope,
    private val queueStore: PlaybackQueueStore,
    private val modeStore: PlaybackModeStore,
    private val eventSink: PlaybackEventSink,
    private val publishSnapshot: (String, List<String>, Int, PlaybackCheckpoint, String?) -> Unit,
    private val clock: Clock,
    private val cancelSleepTimer: () -> Unit,
    private val clearPlaybackGrants: () -> Unit,
    private val ioDispatcher: CoroutineDispatcher = Dispatchers.IO,
) {
    private val persistenceMutex = Mutex()
    private val persistenceJobs = Collections.synchronizedSet(mutableSetOf<Job>())
    private var enqueuedAtByQueueItemId = mutableMapOf<String, Long>()

    private var checkpointJob: Job? = null
    private var structuralPersistenceJob: Job? = null
    private var finalFlushJob: Job? = null
    private var activeUserId: String? = null
    private var persistedMediaItems: List<MediaItem>? = null
    private var suppressPersistence = true
    private var activePlaybackSessionId: String? = null
    private var activePlaybackQueueItemId: String? = null
    private var lastCheckpoint: PlaybackCheckpoint? = null
    private val listening = ListeningClock(SystemClock::elapsedRealtime)
    private var activePauseId: String? = null
    private var timerPause = false
    private var snapshotTrackIds: List<String>? = null
    private var snapshotIndex = C.INDEX_UNSET
    private var persistenceGeneration = 0L

    fun isActiveUser(userId: String): Boolean = activeUserId == userId

    fun pauseForSleepTimer() {
        // Media3 reports a programmatic pause as a user request too.
        if (!player.playWhenReady) return
        timerPause = true
        player.pause()
    }

    fun clearForAccountChange(nextUserId: String?) {
        suppressPersistence = true
        persistenceGeneration += 1
        checkpointJob?.cancel()
        cancelSleepTimer()
        structuralPersistenceJob?.cancel()
        finalFlushJob?.cancel()
        val jobsToCancel =
            synchronized(persistenceJobs) {
                persistenceJobs.toList().also { persistenceJobs.clear() }
            }
        jobsToCancel.forEach(Job::cancel)
        player.stop()
        player.clearMediaItems()
        clearPlaybackGrants()
        enqueuedAtByQueueItemId.clear()
        persistedMediaItems = null
        snapshotTrackIds = null
        snapshotIndex = C.INDEX_UNSET
        resetPlaybackSession()
        activeUserId = nextUserId
    }

    suspend fun restoreQueue() = coroutineScope {
        val generation = persistenceGeneration
        val modeRead = async { modeStore.read() }
        val storedItems = queueStore.observe().first()
        val prepared = withContext(ioDispatcher) { preparePlaybackQueue(storedItems) }
        val mode = modeRead.await()
        if (generation != persistenceGeneration) return@coroutineScope
        player.repeatMode = mode.repeatMode.toMedia3RepeatMode()
        player.shuffleModeEnabled = mode.shuffleEnabled
        if (prepared != null) {
            enqueuedAtByQueueItemId = prepared.enqueuedAt
            player.setMediaItems(prepared.mediaItems, prepared.currentIndex, prepared.startPositionMs)
            player.playWhenReady = false
        }
        // Invalid stored entries are skipped by the restorer. Do not treat a
        // filtered queue as persisted until it has been saved successfully.
        persistedMediaItems = prepared?.mediaItems.orEmpty().takeIf { it.size == storedItems.size }
        suppressPersistence = false
    }

    fun flushForTaskRemoval(stopAfterFlush: Boolean, onFlushed: () -> Unit) {
        structuralPersistenceJob?.cancel()
        finalFlushJob?.cancel()
        // Removing an idle task must not stamp an old pause as the account's latest play.
        val checkpoint = if (player.isPlaying) currentCheckpoint(PlaybackEventType.PROGRESS) else null
        val target = currentPersistenceTarget()
        finalFlushJob =
            launchPersistence {
                if (target != null) persistSafely(target, checkpoint)
                if (stopAfterFlush) onFlushed()
            }
    }

    fun cancelForDestroy(cancelSleepTimerJob: () -> Unit) {
        checkpointJob?.cancel()
        cancelSleepTimerJob()
        structuralPersistenceJob?.cancel()
        finalFlushJob?.cancel()
    }

    private fun scheduleCheckpoint(checkpoint: PlaybackCheckpoint, markCurrent: Boolean) {
        val target = currentPersistenceTarget() ?: return
        launchPersistence { persistCheckpointSafely(target, checkpoint, markCurrent) }
    }

    private fun scheduleStructuralPersistence() {
        val target = currentPersistenceTarget() ?: return
        structuralPersistenceJob?.cancel()
        structuralPersistenceJob =
            launchPersistence {
                delay(STRUCTURAL_PERSISTENCE_DEBOUNCE_MS)
                persistSafely(target, checkpoint = null)
            }
    }

    private fun schedulePlaybackModePersistence() {
        val target = currentPersistenceTarget() ?: return
        val preference = PlaybackModePreference(
            repeatMode = player.repeatMode.toDomainRepeatMode(),
            shuffleEnabled = player.shuffleModeEnabled,
        )
        launchPersistence {
            try {
                persistenceMutex.withLock {
                    if (isCurrentPersistenceTarget(target)) modeStore.write(preference)
                }
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                // The next mode change will retry local preference persistence.
            }
        }
    }

    private fun scheduleCurrentCheckpoint(event: PlaybackEventType) {
        val checkpoint = currentCheckpoint(event) ?: return
        scheduleCheckpoint(checkpoint, markCurrent = true)
    }

    private fun scheduleCurrentState() {
        val target = currentPersistenceTarget() ?: return
        val queueItemId = player.currentMediaItem?.mediaId ?: return
        val positionMs = player.currentMediaItem?.globalPlaybackPositionMs(player.currentPosition)
            ?: 0
        launchPersistence {
            persistCurrentStateSafely(target, queueItemId, positionMs)
        }
    }

    private suspend fun persistProgressSafely(event: PlaybackEventType) {
        val target = currentPersistenceTarget() ?: return
        val checkpoint = currentCheckpoint(event) ?: return
        persistCheckpointSafely(target, checkpoint, markCurrent = false)
    }

    private suspend fun persistCheckpointSafely(
        target: PersistenceTarget,
        checkpoint: PlaybackCheckpoint,
        markCurrent: Boolean,
    ) {
        try {
            persistenceMutex.withLock {
                if (!isCurrentPersistenceTarget(target)) return@withLock
                val updateResult =
                    if (markCurrent) {
                        queueStore.setCurrent(
                            ownerUserId = target.ownerUserId,
                            queueItemId = checkpoint.queueItemId,
                            positionMs = checkpoint.positionMs,
                        )
                    } else {
                        queueStore.updatePosition(
                            ownerUserId = target.ownerUserId,
                            queueItemId = checkpoint.queueItemId,
                            positionMs = checkpoint.positionMs,
                        )
                    }
                if (updateResult is PlayerResult.Success) {
                    eventSink.record(target.ownerUserId, checkpoint)
                } else {
                    persistQueueLocked(target, checkpoint)
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // A later checkpoint or structural queue persistence will retry.
        }
    }

    private suspend fun persistCurrentStateSafely(target: PersistenceTarget, queueItemId: String, positionMs: Long) {
        try {
            persistenceMutex.withLock {
                if (!isCurrentPersistenceTarget(target)) return@withLock
                if (
                    queueStore.setCurrent(
                        ownerUserId = target.ownerUserId,
                        queueItemId = queueItemId,
                        positionMs = positionMs,
                    ) !is PlayerResult.Success
                ) {
                    persistQueueLocked(target, checkpoint = null)
                }
            }
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // A later state transition or structural queue persistence will retry.
        }
    }

    private suspend fun persistSafely(target: PersistenceTarget, checkpoint: PlaybackCheckpoint?) {
        try {
            persistQueue(target, checkpoint)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            // The next state transition or periodic checkpoint will retry local persistence.
        }
    }

    private suspend fun persistQueue(target: PersistenceTarget, checkpoint: PlaybackCheckpoint?) =
        persistenceMutex.withLock {
            persistQueueLocked(target, checkpoint)
        }

    private suspend fun persistQueueLocked(target: PersistenceTarget, checkpoint: PlaybackCheckpoint?) {
        if (!isCurrentPersistenceTarget(target)) return
        val currentQueueItemId = player.currentMediaItem?.mediaId
        val currentPosition =
            player.currentMediaItem?.globalPlaybackPositionMs(player.currentPosition) ?: 0
        val queue = List(player.mediaItemCount, player::getMediaItemAt)
        if (tryPersistExistingOrder(target, queue, currentQueueItemId, currentPosition, checkpoint)) {
            return
        }
        val stampedQueue = stampQueueMediaItems(queue)
        val (rawItems, retainedIds) =
            withContext(ioDispatcher) {
                val built = buildStoredQueueItems(stampedQueue, currentQueueItemId, currentPosition)
                built to built.mapTo(HashSet(built.size)) { it.queueItemId }
            }
        val items = ensureCurrentQueueItem(rawItems)
        if (!isCurrentPersistenceTarget(target)) return
        if (
            queueStore.replace(target.ownerUserId, items) is PlayerResult.Success &&
            isCurrentPersistenceTarget(target)
        ) {
            persistedMediaItems = queue.takeIf { it.size == items.size }
            enqueuedAtByQueueItemId.keys.retainAll(retainedIds)
            checkpoint?.let { eventSink.record(target.ownerUserId, it) }
        }
    }

    private suspend fun tryPersistExistingOrder(
        target: PersistenceTarget,
        queue: List<MediaItem>,
        currentQueueItemId: String?,
        currentPosition: Long,
        checkpoint: PlaybackCheckpoint?,
    ): Boolean {
        val persisted = persistedMediaItems ?: return false
        val sameReferences =
            queue.size == persisted.size &&
                queue.indices.all { index -> queue[index] === persisted[index] }
        if (!sameReferences) return false
        if (queue.isEmpty()) return true
        val itemId = currentQueueItemId ?: queue.first().mediaId
        val positionMs = if (currentQueueItemId != null) currentPosition else 0L
        if (queueStore.setCurrent(target.ownerUserId, itemId, positionMs) is PlayerResult.Success) {
            if (isCurrentPersistenceTarget(target)) checkpoint?.let { eventSink.record(target.ownerUserId, it) }
            return true
        }
        return !isCurrentPersistenceTarget(target)
    }

    private fun stampQueueMediaItems(queue: List<MediaItem>): List<Pair<MediaItem, Long>> {
        val now = clock.millis()
        return queue
            .filter { mediaItem -> mediaItem.mediaId.isNotBlank() }
            .map { mediaItem ->
                mediaItem to enqueuedAtByQueueItemId.getOrPut(mediaItem.mediaId) { now }
            }
    }

    private fun buildStoredQueueItems(
        mediaItems: List<Pair<MediaItem, Long>>,
        currentQueueItemId: String?,
        currentPosition: Long,
    ): List<StoredPlaybackQueueItem> = buildList {
        mediaItems.forEach { (mediaItem, enqueuedAtEpochMillis) ->
            toStoredQueueItem(
                mediaItem = mediaItem,
                position = size,
                currentQueueItemId = currentQueueItemId,
                currentPosition = currentPosition,
                enqueuedAtEpochMillis = enqueuedAtEpochMillis,
            )?.let(::add)
        }
    }

    private fun toStoredQueueItem(
        mediaItem: MediaItem,
        position: Int,
        currentQueueItemId: String?,
        currentPosition: Long,
        enqueuedAtEpochMillis: Long,
    ): StoredPlaybackQueueItem? {
        val trackId = mediaItem.resolveTrackId() ?: return null
        val isCurrent = mediaItem.mediaId == currentQueueItemId
        return StoredPlaybackQueueItem(
            queueItemId = mediaItem.mediaId,
            position = position,
            trackId = trackId,
            resumePositionMs = if (isCurrent) currentPosition else 0L,
            isCurrent = isCurrent,
            enqueuedAtEpochMillis = enqueuedAtEpochMillis,
            title = mediaItem.mediaMetadata.title?.toString().orEmpty().ifBlank { trackId },
            artistNames = mediaItem.mediaMetadata.extras
                ?.getStringArrayList(PlaybackMediaMetadata.EXTRA_ARTISTS)
                .orEmpty(),
            albumTitle = mediaItem.mediaMetadata.albumTitle?.toString(),
            artworkUrl = mediaItem.mediaMetadata.artworkUri?.toString(),
            artworkCacheKey = mediaItem.mediaMetadata.extras
                ?.getString(PlaybackMediaMetadata.EXTRA_ARTWORK_CACHE_KEY),
            durationMs = mediaItem.playbackMetadataDurationMs(),
            albumId = mediaItem.mediaMetadata.extras
                ?.getString(PlaybackMediaMetadata.EXTRA_ALBUM_ID)
                ?.takeIf(String::isNotBlank),
        )
    }

    private fun ensureCurrentQueueItem(items: List<StoredPlaybackQueueItem>): List<StoredPlaybackQueueItem> {
        if (items.isEmpty() || items.any(StoredPlaybackQueueItem::isCurrent)) return items
        return items.mapIndexed { index, item ->
            if (index == 0) item.copy(isCurrent = true, resumePositionMs = 0) else item
        }
    }

    private fun currentPersistenceTarget(): PersistenceTarget? = activeUserId
        ?.takeUnless { suppressPersistence }
        ?.let { ownerUserId -> PersistenceTarget(ownerUserId, persistenceGeneration) }

    private fun isCurrentPersistenceTarget(target: PersistenceTarget): Boolean = !suppressPersistence &&
        activeUserId == target.ownerUserId &&
        persistenceGeneration == target.generation

    private fun launchPersistence(block: suspend () -> Unit): Job {
        val job = serviceScope.launch { block() }
        persistenceJobs += job
        job.invokeOnCompletion { persistenceJobs -= job }
        return job
    }

    private fun currentCheckpoint(event: PlaybackEventType, updateHistory: Boolean = true): PlaybackCheckpoint? {
        val mediaItem = player.currentMediaItem ?: return null
        val sessionId = activePlaybackSessionId ?: return null
        if (activePlaybackQueueItemId != mediaItem.mediaId) return null
        val trackId = mediaItem.resolveTrackId() ?: return null
        return PlaybackCheckpoint(
            playbackSessionId = sessionId,
            queueItemId = mediaItem.mediaId,
            trackId = trackId,
            positionMs = mediaItem.globalPlaybackPositionMs(player.currentPosition),
            durationMs =
            mediaItem.globalPlaybackDurationMs(
                player.duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0,
            ),
            occurredAtEpochMillis = clock.millis(),
            listenedMs = listening.elapsedMs(),
            event = event,
        ).also {
            if (updateHistory) lastCheckpoint = it
            val target = currentPersistenceTarget() ?: return@also
            val trackIds = currentTrackIds() ?: return@also
            snapshotIndex = player.currentMediaItemIndex
            publishSnapshot(target.ownerUserId, trackIds, snapshotIndex, it, activePauseId)
        }
    }

    private fun currentTrackIds(): List<String>? {
        snapshotTrackIds?.let { return it }
        val ids = List(player.mediaItemCount) { index ->
            player.getMediaItemAt(index).resolveTrackId() ?: return null
        }
        snapshotTrackIds = ids
        return ids
    }

    private fun MediaItem.resolveTrackId(): String? =
        mediaMetadata.extras
            ?.getString(PlaybackMediaMetadata.EXTRA_TRACK_ID)
            ?.takeIf(String::isNotBlank)
            ?: playbackTrackId()

    private fun startPlaybackSessionIfNeeded(): Boolean {
        val queueItemId = player.currentMediaItem?.mediaId ?: return false
        if (activePlaybackSessionId != null && activePlaybackQueueItemId == queueItemId) return false
        activePlaybackSessionId = UUID.randomUUID().toString()
        listening.reset(player.isPlaying)
        activePlaybackQueueItemId = queueItemId
        lastCheckpoint = null
        return true
    }

    private fun resetPlaybackSession() {
        listening.reset(false)
        activePauseId = null
        timerPause = false
        activePlaybackSessionId = null
        activePlaybackQueueItemId = null
        lastCheckpoint = null
    }

    private fun invalidatePreviousPause() {
        if (activePauseId == null) return
        activePauseId = null
        val previous = lastCheckpoint ?: return
        val target = currentPersistenceTarget() ?: return
        val ids = snapshotTrackIds ?: return
        // A skip while paused can leave the new track idle indefinitely. Revoke
        // the old slot without recording a new listen or a pause on the new one.
        publishSnapshot(
            target.ownerUserId,
            ids,
            snapshotIndex,
            previous.copy(event = PlaybackEventType.PAUSED, occurredAtEpochMillis = clock.millis()),
            null,
        )
    }

    private fun startPeriodicCheckpoints() {
        checkpointJob?.cancel()
        checkpointJob =
            serviceScope.launch {
                while (isActive) {
                    delay(CHECKPOINT_INTERVAL_MS)
                    persistProgressSafely(PlaybackEventType.PROGRESS)
                }
            }
    }

    private val playerListener =
        object : Player.Listener {
            override fun onRepeatModeChanged(repeatMode: Int) {
                schedulePlaybackModePersistence()
            }

            override fun onShuffleModeEnabledChanged(shuffleModeEnabled: Boolean) {
                schedulePlaybackModePersistence()
            }

            override fun onTimelineChanged(timeline: Timeline, reason: Int) {
                if (reason == Player.TIMELINE_CHANGE_REASON_PLAYLIST_CHANGED) {
                    if (player.mediaItemCount == 0) invalidatePreviousPause()
                    val previousIds = snapshotTrackIds
                    snapshotTrackIds = null
                    if (
                        activePlaybackSessionId != null &&
                        player.currentMediaItem?.mediaId == activePlaybackQueueItemId &&
                        (previousIds != currentTrackIds() || snapshotIndex != player.currentMediaItemIndex)
                    ) {
                        // Queue edits change the handoff order without creating another history event.
                        currentCheckpoint(
                            if (player.playWhenReady) PlaybackEventType.PROGRESS else PlaybackEventType.PAUSED,
                        )
                    }
                    scheduleStructuralPersistence()
                }
            }

            @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
            override fun onPositionDiscontinuity(
                oldPosition: Player.PositionInfo,
                newPosition: Player.PositionInfo,
                reason: Int,
            ) {
                if (oldPosition.mediaItemIndex == newPosition.mediaItemIndex) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) {
                        scheduleCurrentCheckpoint(
                            if (player.playWhenReady) PlaybackEventType.PROGRESS else PlaybackEventType.PAUSED,
                        )
                    }
                    return
                }
                if (oldPosition.mediaItem?.mediaId == newPosition.mediaItem?.mediaId) return
                if (reason == Player.DISCONTINUITY_REASON_SEEK) invalidatePreviousPause()
                val transitionEvent =
                    if (reason == Player.DISCONTINUITY_REASON_AUTO_TRANSITION) {
                        PlaybackEventType.COMPLETED
                    } else {
                        PlaybackEventType.PROGRESS
                    }
                lastCheckpoint
                    ?.takeUnless { it.event == PlaybackEventType.PAUSED }
                    ?.copy(
                        listenedMs = listening.elapsedMs(),
                        positionMs =
                        oldPosition.mediaItem?.globalPlaybackPositionMs(oldPosition.positionMs)
                            ?: oldPosition.positionMs.coerceAtLeast(0),
                        occurredAtEpochMillis = clock.millis(),
                        event = transitionEvent,
                    )?.let { checkpoint ->
                        scheduleCheckpoint(checkpoint, markCurrent = false)
                    }
                resetPlaybackSession()
            }

            override fun onIsPlayingChanged(isPlaying: Boolean) {
                listening.setPlaying(isPlaying)
                if (isPlaying) {
                    activePauseId = null
                    timerPause = false
                    if (startPlaybackSessionIfNeeded()) {
                        scheduleCurrentCheckpoint(PlaybackEventType.STARTED)
                    } else if (lastCheckpoint?.event == PlaybackEventType.PAUSED) {
                        scheduleCurrentCheckpoint(PlaybackEventType.PROGRESS)
                    } else {
                        scheduleCurrentState()
                    }
                    startPeriodicCheckpoints()
                } else {
                    checkpointJob?.cancel()
                }
            }

            override fun onPlayWhenReadyChanged(playWhenReady: Boolean, reason: Int) {
                val timer = timerPause
                timerPause = false
                if (playWhenReady) {
                    // Revoke the pause even while the audio stream is buffering.
                    if (activePauseId != null) {
                        activePauseId = null
                        // onIsPlayingChanged records the actual history event.
                        currentCheckpoint(PlaybackEventType.PROGRESS, updateHistory = false)
                    }
                    return
                }
                if (activePlaybackSessionId == null || player.playbackState == Player.STATE_ENDED) return
                val userPause = !timer &&
                    (
                        reason == Player.PLAY_WHEN_READY_CHANGE_REASON_USER_REQUEST ||
                            reason == Player.PLAY_WHEN_READY_CHANGE_REASON_REMOTE
                        )
                activePauseId = if (userPause) activePauseId ?: UUID.randomUUID().toString() else null
                if (lastCheckpoint?.event !=
                    PlaybackEventType.PAUSED
                ) {
                    scheduleCurrentCheckpoint(PlaybackEventType.PAUSED)
                } else {
                    currentCheckpoint(PlaybackEventType.PAUSED)
                }
            }

            override fun onMediaItemTransition(mediaItem: MediaItem?, reason: Int) {
                val queueItemChanged =
                    activePlaybackQueueItemId != null &&
                        activePlaybackQueueItemId != mediaItem?.mediaId
                val repeated = reason == Player.MEDIA_ITEM_TRANSITION_REASON_REPEAT
                if (queueItemChanged || repeated) {
                    if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_SEEK) invalidatePreviousPause()
                    lastCheckpoint
                        ?.takeUnless { it.event == PlaybackEventType.PAUSED }
                        ?.copy(
                            listenedMs = listening.elapsedMs(),
                            occurredAtEpochMillis = clock.millis(),
                            event =
                            if (reason == Player.MEDIA_ITEM_TRANSITION_REASON_AUTO || repeated) {
                                PlaybackEventType.COMPLETED
                            } else {
                                PlaybackEventType.PROGRESS
                            },
                        )?.let { checkpoint ->
                            scheduleCheckpoint(checkpoint, markCurrent = false)
                        }
                    resetPlaybackSession()
                }
                if (player.isPlaying && startPlaybackSessionIfNeeded()) {
                    scheduleCurrentCheckpoint(PlaybackEventType.STARTED)
                } else {
                    scheduleCurrentState()
                }
            }

            override fun onPlaybackStateChanged(playbackState: Int) {
                if (playbackState == Player.STATE_ENDED) {
                    checkpointJob?.cancel()
                    val completed = currentCheckpoint(PlaybackEventType.COMPLETED)
                    completed?.let { checkpoint ->
                        scheduleCheckpoint(checkpoint, markCurrent = true)
                    }
                    resetPlaybackSession()
                }
            }
        }

    init {
        player.addListener(playerListener)
    }

    private companion object {
        // Each checkpoint writes the queue row, upserts history and schedules sync work.
        // The resume position only needs to survive process death, so a coarser cadence
        // halves that work during playback without changing what the user observes.
        const val CHECKPOINT_INTERVAL_MS = 30_000L
        const val STRUCTURAL_PERSISTENCE_DEBOUNCE_MS = 250L
    }

    private data class PersistenceTarget(val ownerUserId: String, val generation: Long)
}

private fun RepeatMode.toMedia3RepeatMode(): Int = when (this) {
    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
}

private fun Int.toDomainRepeatMode(): RepeatMode = when (this) {
    Player.REPEAT_MODE_ONE -> RepeatMode.ONE
    else -> RepeatMode.ALL
}
