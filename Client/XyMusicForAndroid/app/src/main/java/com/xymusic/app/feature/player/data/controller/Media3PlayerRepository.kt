package com.xymusic.app.feature.player.data.controller

import android.net.Uri
import android.os.Bundle
import android.os.SystemClock
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Player
import androidx.media3.common.Timeline
import androidx.media3.session.MediaController
import androidx.media3.session.SessionCommand
import androidx.media3.session.SessionResult
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.model.player.PlayerQueueItem
import com.xymusic.app.feature.player.adapter.media3.MAX_SLEEP_TIMER_DURATION_MS
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaMetadata
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.adapter.media3.PlaybackSessionCommands
import com.xymusic.app.feature.player.adapter.media3.globalPlaybackDurationMs
import com.xymusic.app.feature.player.adapter.media3.globalPlaybackPositionMs
import com.xymusic.app.feature.player.adapter.media3.playbackMetadataDurationMs
import com.xymusic.app.feature.player.domain.PlaybackSnapshot
import com.xymusic.app.feature.player.domain.PlaybackSnapshotTarget
import com.xymusic.app.feature.player.domain.PlayerRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.isValidPlayerQueue
import com.xymusic.app.feature.player.domain.model.PlaybackStartAction
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerConnectionState
import com.xymusic.app.feature.player.domain.model.PlayerFailure
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.feature.player.domain.resolveQueueStartPositionMs
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

@Singleton
class Media3PlayerRepository
@Inject
constructor(
    private val connection: MediaControllerConnection,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : PlayerRepository,
    PlaybackSnapshotTarget {
    private val mutableState = MutableStateFlow(PlayerState())
    private val localChanges = MutableStateFlow(0L)
    override val localPlaybackChanges = localChanges.asStateFlow()
    override val state: StateFlow<PlayerState> = mutableState.asStateFlow()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)
    private var attachedController: MediaController? = null
    private var foreground = false
    private var positionUpdateJob: Job? = null
    private val queueMutations = Mutex()
    private var queueMappingJob: Job? = null
    private var queueMappingGeneration = 0L
    private val sleepTimer = ControllerSleepTimer(scope) { remaining ->
        val previous = mutableState.value
        if (previous.sleepTimerRemainingMs != remaining) {
            mutableState.value = previous.copy(sleepTimerRemainingMs = remaining)
        }
    }
    private val pendingRestoredMediaItemSeek = PendingRestoredMediaItemSeek()

    private val connectionListener =
        object : MediaControllerConnection.Listener {
            override fun onDisconnected(controller: MediaController) {
                onControllerDisconnected(controller)
            }

            override fun onCustomCommand(controller: MediaController, command: SessionCommand, args: Bundle): Boolean {
                if (controller !== attachedController) return false
                return when (command.customAction) {
                    PlaybackSessionCommands.SLEEP_TIMER_CHANGED.customAction -> {
                        sleepTimer.update(PlaybackSessionCommands.sleepTimerDeadline(args))
                        true
                    }
                    else -> false
                }
            }
        }

    private val listener =
        object : Player.Listener {
            override fun onEvents(player: Player, events: Player.Events) {
                if (player !== attachedController) return
                val restoredSeekPositionMs = applyPendingRestoredMediaItemSeek(player)
                updateState(
                    player = player,
                    rebuildQueue =
                    events.contains(Player.EVENT_TIMELINE_CHANGED) ||
                        events.contains(Player.EVENT_MEDIA_METADATA_CHANGED),
                    positionDiscontinuity =
                    events.contains(Player.EVENT_POSITION_DISCONTINUITY) ||
                        events.contains(Player.EVENT_MEDIA_ITEM_TRANSITION) ||
                        restoredSeekPositionMs != null,
                    publishedPositionMs = restoredSeekPositionMs,
                )
            }
        }

    init {
        connection.addListener(connectionListener)
        // The service owns playback and checkpoints. Only the UI needs periodic
        // position samples. Refresh the anchor immediately when it becomes visible.
        scope.launch {
            ProcessLifecycleOwner.get().lifecycle.currentStateFlow
                .map { it.isAtLeast(Lifecycle.State.STARTED) }
                .distinctUntilChanged()
                .collect { visible ->
                    foreground = visible
                    attachedController?.let { player ->
                        if (canSample(player)) updateProgress(player)
                        syncPositionUpdates(player)
                    }
                }
        }
    }

    override suspend fun connect(): PlayerResult<Unit> = withContext(Dispatchers.Main.immediate) {
        val connected = connection.current()
        if (connected != null && connected === attachedController) {
            return@withContext PlayerResult.Success(Unit)
        }
        mutableState.value =
            mutableState.value.copy(
                connectionState = PlayerConnectionState.CONNECTING,
                failure = null,
            )
        try {
            attach(connection.connect())
            PlayerResult.Success(Unit)
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            detachController()
            mutableState.value = disconnectedPlayerState()
            PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
        }
    }

    override suspend fun disconnect() = withContext(Dispatchers.Main.immediate) {
        pendingRestoredMediaItemSeek.cancel()
        detachController()
        connection.disconnect()
        mutableState.value = PlayerState()
    }

    override suspend fun applySnapshot(
        snapshot: PlaybackSnapshot,
        playWhenReady: Boolean,
        stillCurrent: () -> Boolean,
    ): Boolean {
        if (!stillCurrent() || snapshot.state != SnapshotState.PAUSED || snapshot.pauseId.isBlank()) return false
        val items = withContext(defaultDispatcher) {
            val current = snapshot.tracks.getOrNull(snapshot.currentIndex) ?: return@withContext null
            if (!isValidPlayerQueue(snapshot.tracks, current.queueItemId, snapshot.positionMs)) {
                return@withContext null
            }
            snapshot.tracks.map(PlayerQueueItem::toMedia3MediaItem)
        } ?: return false
        val position = snapshot.positionMs
        if (!stillCurrent()) return false
        val result = withController(
            changesLocalPlayback = false,
            rebuildQueueAfterCommand = true,
            positionDiscontinuity = { true },
            publishedPositionMs = { position },
        ) { controller ->
            // Connecting an empty player and converting a large queue can both suspend.
            // Recheck the owner and playback intent on the controller's own thread.
            if (!stillCurrent() || !controller.canApplySnapshot()) {
                return@withController PlayerResult.Failure(PlayerFailure.PlaybackUnavailable)
            }
            pendingRestoredMediaItemSeek.cancel()
            controller.installSnapshot(items, snapshot.currentIndex, position, playWhenReady)
            PlayerResult.Success(Unit)
        }
        return result is PlayerResult.Success
    }

    override suspend fun setQueue(
        items: List<PlayerQueueItem>,
        startQueueItemId: String?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): PlayerResult<Unit> {
        localChanges.update { it + 1 }
        val prepared =
            withContext(defaultDispatcher) {
                if (isValidPlayerQueue(items, startQueueItemId, startPositionMs)) {
                    val startIndex =
                        startQueueItemId?.let { id ->
                            items.indexOfFirst { it.queueItemId == id }
                        } ?: 0
                    val resolvedStartPositionMs =
                        resolveQueueStartPositionMs(
                            items = items,
                            startIndex = startIndex,
                            startPositionMs = startPositionMs,
                        )
                    Triple(
                        items.map(PlayerQueueItem::toMedia3MediaItem),
                        startIndex,
                        resolvedStartPositionMs,
                    )
                } else {
                    null
                }
            } ?: return PlayerResult.Failure(PlayerFailure.InvalidQueue)
        val (mediaItems, startIndex, resolvedStartPositionMs) = prepared
        return withController(
            changesLocalPlayback = false,
            rebuildQueueAfterCommand = true,
            positionDiscontinuity = { true },
        ) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            if (mediaItems.isEmpty()) {
                controller.clearMediaItems()
            } else {
                controller.setMediaItems(mediaItems, startIndex, resolvedStartPositionMs)
                controller.prepare()
                controller.playWhenReady = playWhenReady
            }
            PlayerResult.Success(Unit)
        }
    }

    override suspend fun addToQueue(items: List<PlayerQueueItem>): PlayerResult<Unit> {
        localChanges.update { it + 1 }
        val prepared =
            withContext(defaultDispatcher) {
                if (items.isNotEmpty() && isValidPlayerQueue(items, null, 0)) {
                    val mediaItems = items.map(PlayerQueueItem::toMedia3MediaItem)
                    val candidateIds = items.mapTo(HashSet(items.size)) { it.queueItemId }
                    mediaItems to candidateIds
                } else {
                    null
                }
            } ?: return PlayerResult.Failure(PlayerFailure.InvalidQueue)
        val (mediaItems, candidateIds) = prepared
        return withController(changesLocalPlayback = false, rebuildQueueAfterCommand = true) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            withQueueIndex(controller, candidateIds::contains) { duplicate ->
                if (duplicate >= 0) return@withQueueIndex invalidQueue()
                controller.addMediaItems(mediaItems)
                PlayerResult.Success(Unit)
            }
        }
    }

    // Media3 timelines are immutable. A result for a replaced queue must
    // never be applied at the same numerical position in its successor.
    private suspend fun withQueueIndex(
        controller: MediaController,
        matches: (String) -> Boolean,
        command: suspend (Int) -> PlayerResult<Unit>,
    ): PlayerResult<Unit> {
        val snapshot = controller.currentTimeline
        val generation = queueMappingGeneration
        val window = Timeline.Window()
        val index = findQueueIndex(
            count = snapshot.windowCount,
            dispatcher = defaultDispatcher,
            idAt = { snapshot.getWindow(it, window).mediaItem.mediaId },
            matches = matches,
        )
        if (connection.current() !== controller) return PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
        if (generation != queueMappingGeneration && controller.currentTimeline !== snapshot) return invalidQueue()
        return command(index)
    }

    override suspend fun removeFromQueue(queueItemId: String): PlayerResult<Unit> =
        withController(rebuildQueueAfterCommand = true) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            withQueueIndex(controller, queueItemId::equals) { index ->
                if (index < 0) return@withQueueIndex invalidQueue()
                controller.removeMediaItem(index)
                PlayerResult.Success(Unit)
            }
        }

    override suspend fun moveQueueItem(queueItemId: String, newIndex: Int): PlayerResult<Unit> =
        withController(rebuildQueueAfterCommand = true) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            withQueueIndex(controller, queueItemId::equals) { oldIndex ->
                if (oldIndex < 0 || newIndex !in 0 until controller.mediaItemCount) return@withQueueIndex invalidQueue()
                controller.moveMediaItem(oldIndex, newIndex)
                PlayerResult.Success(Unit)
            }
        }

    override suspend fun clearQueue(): PlayerResult<Unit> = withController(rebuildQueueAfterCommand = true) {
        pendingRestoredMediaItemSeek.cancel()
        it.clearMediaItems()
        PlayerResult.Success(Unit)
    }

    override suspend fun play(): PlayerResult<Unit> = playbackCommand { it.startPlayback() }

    override suspend fun pause(): PlayerResult<Unit> = playbackCommand { it.pause() }

    override suspend fun togglePlayback(): PlayerResult<Unit> = playbackCommand { it.togglePlaybackIntent() }

    override suspend fun seekTo(positionMs: Long): PlayerResult<Unit> {
        if (positionMs < 0) return invalidQueue()
        val expectedQueueItemId = mutableState.value.currentQueueItemId
        var didChangePosition = false
        var publishedPositionMs: Long? = null
        return withController(
            positionDiscontinuity = { didChangePosition },
            publishedPositionMs = { publishedPositionMs },
        ) { controller ->
            val currentQueueItemId = controller.currentMediaItem?.mediaId
            if (currentQueueItemId == null) {
                pendingRestoredMediaItemSeek.defer(expectedQueueItemId, positionMs)
                didChangePosition = mutableState.value.positionMs != positionMs
                publishedPositionMs = positionMs
                return@withController PlayerResult.Success(Unit)
            }
            pendingRestoredMediaItemSeek.cancel()
            if (expectedQueueItemId != null && currentQueueItemId != expectedQueueItemId) {
                return@withController PlayerResult.Success(Unit)
            }
            didChangePosition = mutableState.value.positionMs != positionMs
            val seekResult = sendGlobalSeek(controller, currentQueueItemId, positionMs)
            if (seekResult is PlayerResult.Failure) return@withController seekResult
            publishedPositionMs = positionMs
            PlayerResult.Success(Unit)
        }
    }

    override suspend fun seekToQueueItem(queueItemId: String, positionMs: Long): PlayerResult<Unit> {
        if (positionMs < 0) return invalidQueue()
        var didChangePosition = false
        var publishedPositionMs: Long? = null
        return withController(
            positionDiscontinuity = { didChangePosition },
            publishedPositionMs = { publishedPositionMs },
        ) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            withQueueIndex(controller, queueItemId::equals) { index ->
                if (index < 0) return@withQueueIndex invalidQueue()
                didChangePosition =
                    index != controller.currentMediaItemIndex ||
                    mutableState.value.positionMs != positionMs
                sendGlobalSeek(controller, queueItemId, positionMs).also { result ->
                    if (result is PlayerResult.Success) publishedPositionMs = positionMs
                }
            }
        }
    }

    override suspend fun skipToNext(): PlayerResult<Unit> {
        var didChangePosition = false
        return withController(positionDiscontinuity = { didChangePosition }) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            if (controller.hasNextMediaItem()) {
                didChangePosition = true
                controller.seekToNextMediaItem()
            }
            PlayerResult.Success(Unit)
        }
    }

    override suspend fun skipToPrevious(): PlayerResult<Unit> {
        var didChangePosition = false
        return withController(positionDiscontinuity = { didChangePosition }) { controller ->
            pendingRestoredMediaItemSeek.cancel()
            if (controller.hasPreviousMediaItem()) {
                didChangePosition = true
                controller.seekToPreviousMediaItem()
            } else {
                val currentItem = controller.currentMediaItem
                val queueItemId = currentItem?.mediaId
                if (queueItemId == null) {
                    didChangePosition = false
                } else {
                    didChangePosition = mutableState.value.positionMs != 0L
                    val seekResult = sendGlobalSeek(controller, queueItemId, 0L)
                    if (seekResult is PlayerResult.Failure) return@withController seekResult
                }
            }
            PlayerResult.Success(Unit)
        }
    }

    override suspend fun setRepeatMode(mode: RepeatMode): PlayerResult<Unit> =
        withController(changesLocalPlayback = false) {
            it.repeatMode =
                when (mode) {
                    RepeatMode.ONE -> Player.REPEAT_MODE_ONE
                    RepeatMode.ALL -> Player.REPEAT_MODE_ALL
                }
            PlayerResult.Success(Unit)
        }

    override suspend fun setShuffleEnabled(enabled: Boolean): PlayerResult<Unit> =
        playbackCommand(changesLocalPlayback = false) { it.shuffleModeEnabled = enabled }

    override suspend fun setPlaybackSpeed(speed: Float): PlayerResult<Unit> {
        if (speed !in MIN_PLAYBACK_SPEED..MAX_PLAYBACK_SPEED) return invalidQueue()
        return playbackCommand(changesLocalPlayback = false) { it.setPlaybackSpeed(speed) }
    }

    override suspend fun setSleepTimer(durationMs: Long?): PlayerResult<Unit> {
        if (durationMs != null && durationMs !in 1L..MAX_SLEEP_TIMER_DURATION_MS) {
            return PlayerResult.Failure(
                PlayerFailure.Unexpected("Sleep timer duration is out of range"),
            )
        }
        val args =
            Bundle().apply {
                putLong(PlaybackSessionCommands.ARG_SLEEP_TIMER_DURATION_MS, durationMs ?: 0L)
            }
        return withController(changesLocalPlayback = false) { controller ->
            if (!controller.isSessionCommandAvailable(PlaybackSessionCommands.SET_SLEEP_TIMER)) {
                return@withController PlayerResult.Failure(
                    PlayerFailure.Unexpected("Sleep timer command is unavailable"),
                )
            }
            val result =
                controller
                    .sendCustomCommand(
                        PlaybackSessionCommands.SET_SLEEP_TIMER,
                        args,
                    ).awaitFuture()
            if (result.resultCode != SessionResult.RESULT_SUCCESS) {
                return@withController PlayerResult.Failure(
                    PlayerFailure.Unexpected("Sleep timer command failed: ${result.resultCode}"),
                )
            }
            sleepTimer.update(
                PlaybackSessionCommands.sleepTimerDeadline(result.extras),
            )
            PlayerResult.Success(Unit)
        }
    }

    private suspend fun playbackCommand(
        changesLocalPlayback: Boolean = true,
        command: (MediaController) -> Unit,
    ): PlayerResult<Unit> = withController(changesLocalPlayback = changesLocalPlayback) {
        command(it)
        PlayerResult.Success(Unit)
    }

    private suspend fun runQueueMutation(
        controller: MediaController,
        command: suspend (MediaController) -> PlayerResult<Unit>,
    ): PlayerResult<Unit> = queueMutations.withLock {
        if (connection.current() !== controller) {
            return@withLock PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
        }
        command(controller)
    }

    private suspend fun withController(
        changesLocalPlayback: Boolean = true,
        rebuildQueueAfterCommand: Boolean = false,
        positionDiscontinuity: () -> Boolean = { false },
        publishedPositionMs: () -> Long? = { null },
        command: suspend (MediaController) -> PlayerResult<Unit>,
    ): PlayerResult<Unit> = withContext(Dispatchers.Main.immediate) {
        if (changesLocalPlayback) localChanges.update { it + 1 }
        if (connection.current() == null) {
            val connected = connect()
            if (connected is PlayerResult.Failure) return@withContext connected
        }
        val controller = connection.current()
            ?: return@withContext PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
        try {
            val result = if (rebuildQueueAfterCommand) runQueueMutation(controller, command) else command(controller)
            if (connection.current() !== controller) {
                return@withContext PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
            }
            val commandSucceeded = result is PlayerResult.Success
            updateState(
                player = controller,
                rebuildQueue = rebuildQueueAfterCommand,
                positionDiscontinuity =
                shouldMarkPositionDiscontinuity(
                    commandSucceeded = commandSucceeded,
                    didChangePosition = positionDiscontinuity(),
                ),
                publishedPositionMs = publishedPositionMs().takeIf { commandSucceeded },
            )
            result
        } catch (failure: CancellationException) {
            throw failure
        } catch (_: Exception) {
            PlayerResult.Failure(PlayerFailure.Unexpected(null))
        }
    }

    private fun attach(controller: MediaController) {
        if (attachedController === controller) return
        detachController()
        attachedController = controller
        controller.addListener(listener)
        updateState(controller, rebuildQueue = true)
        sleepTimer.refresh(controller)
    }

    private fun onControllerDisconnected(controller: MediaController) {
        scope.launch {
            if (!detachController(controller)) return@launch
            pendingRestoredMediaItemSeek.cancel()
            mutableState.value = disconnectedPlayerState()
        }
    }

    private fun detachController(expectedController: MediaController? = attachedController): Boolean {
        val controller = attachedController
        if (controller == null || controller !== expectedController) return false
        stopPositionUpdates()
        sleepTimer.clear()
        cancelPendingQueueMapping()
        controller.removeListener(listener)
        attachedController = null
        return true
    }

    private fun updateProgress(player: Player) {
        val previous = mutableState.value
        val item = player.currentMediaItem ?: return
        if (item.mediaId != previous.currentQueueItemId) return
        val positionMs = item.globalPlaybackPositionMs(player.currentPosition)
        val bufferedPositionMs = item.globalPlaybackPositionMs(player.bufferedPosition)
        val durationMs = player.resolvedDurationMs(item)
        mutableState.value =
            playerStateWithProgressSample(
                previous = previous,
                positionMs = positionMs,
                bufferedPositionMs = bufferedPositionMs,
                durationMs = durationMs,
                sampledAtElapsedRealtimeMs = SystemClock.elapsedRealtime(),
            )
    }

    private fun applyPendingRestoredMediaItemSeek(player: Player): Long? {
        val mediaItem = player.currentMediaItem ?: return null
        val positionMs =
            pendingRestoredMediaItemSeek.takeForRestoredItem(
                queueItemId = mediaItem.mediaId,
            ) ?: return null
        val localPositionMs = positionMs
        if (player.currentPosition.coerceAtLeast(0) == localPositionMs) return null
        player.seekTo(localPositionMs.coerceAtLeast(0))
        return positionMs
    }

    private fun updateState(
        player: Player,
        rebuildQueue: Boolean,
        positionDiscontinuity: Boolean = false,
        publishedPositionMs: Long? = null,
    ) {
        val previous = mutableState.value
        val currentMediaItem = player.currentMediaItem
        val currentQueueItemId = currentMediaItem?.mediaId
        val currentIndex = player.currentMediaItemIndex
        val mediaItemCount = player.mediaItemCount
        val needsCurrentItem = !(rebuildQueue && mediaItemCount <= SYNC_QUEUE_MAP_THRESHOLD) &&
            previous.queue.getOrNull(currentIndex)?.queueItemId != currentQueueItemId
        val queue =
            resolveQueueSnapshot(
                mediaItemCount = mediaItemCount,
                itemAt = { index -> player.getMediaItemAt(index).toPlayerQueueItem() },
                previousQueue = previous.queue,
                currentItem = if (needsCurrentItem) currentMediaItem?.toPlayerQueueItem() else null,
                rebuildQueue = rebuildQueue,
                onSyncRebuild = ::cancelPendingQueueMapping,
                onAsyncRebuild = { scheduleQueueMapping(player) },
            )
        val isPlaying = player.isPlaying
        val sampledAtElapsedRealtimeMs = SystemClock.elapsedRealtime()
        mutableState.value =
            playerStateWithPublishedPosition(
                previous = previous,
                controllerState =
                PlayerState(
                    connectionState = PlayerConnectionState.CONNECTED,
                    playbackState = player.playbackState.toDomainPlaybackState(),
                    queue = queue,
                    currentQueueItemId = currentQueueItemId,
                    currentIndexHint = currentIndex,
                    isPlaying = isPlaying,
                    positionMs = currentMediaItem.positionOrLocal(player.currentPosition),
                    positionAnchorElapsedRealtimeMs = sampledAtElapsedRealtimeMs,
                    bufferedPositionMs = currentMediaItem.positionOrLocal(player.bufferedPosition),
                    durationMs = player.resolvedDurationMs(currentMediaItem),
                    repeatMode =
                    when (player.repeatMode) {
                        Player.REPEAT_MODE_ONE -> RepeatMode.ONE
                        else -> RepeatMode.ALL
                    },
                    shuffleEnabled = player.shuffleModeEnabled,
                    playbackSpeed = player.playbackParameters.speed,
                    sleepTimerRemainingMs = previous.sleepTimerRemainingMs,
                    failure = player.playerError?.let { PlayerFailure.Unexpected(it.errorCodeName) },
                    playWhenReady = player.playWhenReady,
                ),
                publishedPositionMs = publishedPositionMs,
                sampledAtElapsedRealtimeMs = sampledAtElapsedRealtimeMs,
                positionDiscontinuity = positionDiscontinuity,
            )
        syncPositionUpdates(player)
    }

    private fun MediaItem?.positionOrLocal(localPositionMs: Long): Long =
        this?.globalPlaybackPositionMs(localPositionMs) ?: localPositionMs.coerceAtLeast(0)

    private fun cancelPendingQueueMapping() {
        queueMappingJob?.cancel()
        queueMappingJob = null
        queueMappingGeneration++
    }

    private fun scheduleQueueMapping(player: Player) {
        // Capture the immutable timeline on the controller thread. Reuse a single window
        // on the worker instead of collecting thousands of MediaItems on the main thread.
        val timeline = player.currentTimeline
        val generation = ++queueMappingGeneration
        queueMappingJob?.cancel()
        queueMappingJob =
            scope.launch(defaultDispatcher) {
                val window = Timeline.Window()
                val queue = List(timeline.windowCount) { index ->
                    ensureActive()
                    timeline.getWindow(index, window).mediaItem.toPlayerQueueItem()
                }
                withContext(Dispatchers.Main.immediate) {
                    if (generation == queueMappingGeneration && player === attachedController) {
                        mutableState.value = mutableState.value.copy(queue = queue)
                    }
                }
            }
    }

    private suspend fun sendGlobalSeek(
        controller: MediaController,
        queueItemId: String,
        positionMs: Long,
    ): PlayerResult<Unit> {
        if (!controller.isSessionCommandAvailable(PlaybackSessionCommands.SEEK_TO_GLOBAL_POSITION)) {
            return PlayerResult.Failure(PlayerFailure.Unexpected("Global seek command is unavailable"))
        }
        val result =
            withTimeoutOrNull(SEEK_COMMAND_TIMEOUT_MS) {
                controller
                    .sendCustomCommand(
                        PlaybackSessionCommands.SEEK_TO_GLOBAL_POSITION,
                        Bundle().apply {
                            putString(PlaybackSessionCommands.ARG_SEEK_QUEUE_ITEM_ID, queueItemId)
                            putLong(PlaybackSessionCommands.ARG_SEEK_POSITION_MS, positionMs)
                        },
                    ).awaitFuture()
            }
        if (result == null) {
            return PlayerResult.Failure(PlayerFailure.Unexpected("Global seek timed out"))
        }
        return if (result.resultCode == SessionResult.RESULT_SUCCESS) {
            PlayerResult.Success(Unit)
        } else {
            PlayerResult.Failure(PlayerFailure.Unexpected("Global seek command failed: ${result.resultCode}"))
        }
    }

    private fun canSample(player: Player): Boolean = player === attachedController &&
        shouldSamplePlaybackPosition(
            foreground = foreground,
            isPlaying = player.isPlaying,
            hasCurrentMediaItem = player.currentMediaItem != null,
        )

    private fun syncPositionUpdates(player: Player) {
        if (!canSample(player)) {
            stopPositionUpdates()
            return
        }
        if (positionUpdateJob?.isActive == true) return
        positionUpdateJob =
            scope.launch {
                while (isActive) {
                    delay(POSITION_UPDATE_INTERVAL_MS)
                    if (!canSample(player)) break
                    updateProgress(player)
                }
            }
    }

    private fun stopPositionUpdates() {
        positionUpdateJob?.cancel()
        positionUpdateJob = null
    }

    private fun Player.resolvedDurationMs(item: MediaItem?): Long {
        val mediaDurationMs = duration.takeUnless { it == C.TIME_UNSET }?.coerceAtLeast(0) ?: 0
        return item?.globalPlaybackDurationMs(mediaDurationMs) ?: mediaDurationMs
    }

    private fun invalidQueue(): PlayerResult.Failure = PlayerResult.Failure(PlayerFailure.InvalidQueue)

    private companion object {
        const val POSITION_UPDATE_INTERVAL_MS = 1_000L
        const val SEEK_COMMAND_TIMEOUT_MS = 12_000L
        const val MIN_PLAYBACK_SPEED = 0.5f
        const val MAX_PLAYBACK_SPEED = 2f
    }
}

internal const val SYNC_QUEUE_MAP_THRESHOLD = 200

internal suspend fun findQueueIndex(
    count: Int,
    dispatcher: CoroutineDispatcher,
    idAt: (Int) -> String,
    matches: (String) -> Boolean,
): Int {
    suspend fun scan(): Int {
        val context = currentCoroutineContext()
        for (index in 0 until count) {
            context.ensureActive()
            if (matches(idAt(index))) return index
        }
        return -1
    }
    return if (count <= SYNC_QUEUE_MAP_THRESHOLD) scan() else withContext(dispatcher) { scan() }
}

internal fun resolveQueueSnapshot(
    mediaItemCount: Int,
    itemAt: (Int) -> PlayerQueueItem,
    previousQueue: List<PlayerQueueItem>,
    currentItem: PlayerQueueItem?,
    rebuildQueue: Boolean,
    onSyncRebuild: () -> Unit,
    onAsyncRebuild: () -> Unit,
): List<PlayerQueueItem> {
    if (!rebuildQueue) {
        return ensureQueueContainsCurrentItem(previousQueue, currentItem)
    }
    if (mediaItemCount <= SYNC_QUEUE_MAP_THRESHOLD) {
        onSyncRebuild()
        return List(mediaItemCount, itemAt)
    }
    onAsyncRebuild()
    return ensureQueueContainsCurrentItem(previousQueue, currentItem)
}

internal fun ensureQueueContainsCurrentItem(
    queue: List<PlayerQueueItem>,
    currentItem: PlayerQueueItem?,
): List<PlayerQueueItem> {
    if (currentItem == null) return queue
    if (queue.any { it.queueItemId == currentItem.queueItemId }) return queue
    return queue + currentItem
}

private fun Int.toDomainPlaybackState(): PlaybackState = when (this) {
    Player.STATE_BUFFERING -> PlaybackState.BUFFERING
    Player.STATE_READY -> PlaybackState.READY
    Player.STATE_ENDED -> PlaybackState.ENDED
    else -> PlaybackState.IDLE
}

internal fun Player.startPlayback() {
    when (playbackState.toDomainPlaybackState().resolveStartAction(hasCurrentItem = currentMediaItem != null)) {
        PlaybackStartAction.PREPARE_AND_PLAY -> prepare()
        PlaybackStartAction.REPLAY_FROM_START -> seekToDefaultPosition()
        PlaybackStartAction.PLAY -> Unit
    }
    play()
}

internal fun Player.togglePlaybackIntent() {
    if (playbackState.toDomainPlaybackState().shouldPauseOnToggle(playWhenReady)) {
        pause()
    } else {
        startPlayback()
    }
}

internal fun Player.canApplySnapshot(): Boolean =
    !isPlaying && !playWhenReady && playbackState != Player.STATE_BUFFERING

internal fun Player.installSnapshot(items: List<MediaItem>, index: Int, positionMs: Long, startPlaying: Boolean) {
    // A prepared but paused ExoPlayer would otherwise start fetching the new track immediately.
    if (!startPlaying && playbackState != Player.STATE_IDLE) stop()
    setMediaItems(items, index, positionMs)
    if (startPlaying) {
        prepare()
        play()
    }
}

internal fun MediaItem.toPlayerQueueItem(): PlayerQueueItem {
    val extras = mediaMetadata.extras
    val trackId =
        extras?.getString(PlaybackMediaMetadata.EXTRA_TRACK_ID) ?: runCatching {
            PlaybackMediaUri.trackId(requireNotNull(localConfiguration).uri)
        }.getOrDefault("")
    return PlayerQueueItem(
        queueItemId = mediaId,
        trackId = trackId,
        title =
        mediaMetadata.title
            ?.toString()
            .orEmpty(),
        artistNames = extras?.getStringArrayList(PlaybackMediaMetadata.EXTRA_ARTISTS).orEmpty(),
        albumTitle = mediaMetadata.albumTitle?.toString(),
        artworkUrl = mediaMetadata.artworkUri?.toString(),
        artworkCacheKey = extras?.getString(PlaybackMediaMetadata.EXTRA_ARTWORK_CACHE_KEY),
        durationMs = playbackMetadataDurationMs(),
        albumId = extras?.getString(PlaybackMediaMetadata.EXTRA_ALBUM_ID)?.takeIf(String::isNotBlank),
    )
}

internal fun PlayerQueueItem.toMedia3MediaItem(): MediaItem {
    val extras =
        Bundle().apply {
            putString(PlaybackMediaMetadata.EXTRA_TRACK_ID, trackId)
            albumId?.takeIf(String::isNotBlank)?.let { id ->
                putString(PlaybackMediaMetadata.EXTRA_ALBUM_ID, id)
            }
            putStringArrayList(PlaybackMediaMetadata.EXTRA_ARTISTS, ArrayList(artistNames))
            putString(PlaybackMediaMetadata.EXTRA_ARTWORK_CACHE_KEY, artworkCacheKey)
        }
    val metadata =
        MediaMetadata
            .Builder()
            .setTitle(title)
            .setArtist(artistNames.joinToString(" / "))
            .setAlbumTitle(albumTitle)
            .setArtworkUri(artworkUrl?.let(Uri::parse))
            .setDurationMs(durationMs.takeIf { it > 0 })
            .setExtras(extras)
            .build()
    return MediaItem
        .Builder()
        .setMediaId(queueItemId)
        .setUri(PlaybackMediaUri.forTrack(trackId))
        .setMediaMetadata(metadata)
        .build()
}

internal class PendingRestoredMediaItemSeek {
    private var request: Request? = null

    fun defer(expectedQueueItemId: String?, positionMs: Long) {
        request = Request(expectedQueueItemId = expectedQueueItemId, positionMs = positionMs)
    }

    fun cancel() {
        request = null
    }

    fun takeForRestoredItem(queueItemId: String?): Long? {
        if (queueItemId == null) return null
        val pending = request ?: return null
        request = null
        return pending.positionMs.takeIf {
            pending.expectedQueueItemId == null || pending.expectedQueueItemId == queueItemId
        }
    }

    private data class Request(val expectedQueueItemId: String?, val positionMs: Long)
}

internal fun shouldSamplePlaybackPosition(
    foreground: Boolean,
    isPlaying: Boolean,
    hasCurrentMediaItem: Boolean,
): Boolean = foreground && isPlaying && hasCurrentMediaItem

internal fun playerStateWithProgressSample(
    previous: PlayerState,
    positionMs: Long,
    bufferedPositionMs: Long,
    durationMs: Long,
    sampledAtElapsedRealtimeMs: Long,
): PlayerState = previous.copy(
    positionMs = positionMs.coerceAtLeast(0),
    positionAnchorElapsedRealtimeMs = sampledAtElapsedRealtimeMs.coerceAtLeast(0),
    bufferedPositionMs = bufferedPositionMs.coerceAtLeast(0),
    durationMs = durationMs.coerceAtLeast(0),
)

internal fun playerStateWithPublishedPosition(
    previous: PlayerState,
    controllerState: PlayerState,
    publishedPositionMs: Long?,
    sampledAtElapsedRealtimeMs: Long,
    positionDiscontinuity: Boolean,
): PlayerState {
    val retainPreviousItem =
        publishedPositionMs != null &&
            controllerState.currentQueueItemId == null &&
            previous.currentQueueItemId != null
    val currentQueueItemId =
        if (retainPreviousItem) previous.currentQueueItemId else controllerState.currentQueueItemId
    // The first item can already carry a restored position while playback is paused.
    val resetProgress = previous.currentQueueItemId != null && previous.currentQueueItemId != currentQueueItemId
    val resolvedPositionMs = when {
        publishedPositionMs != null -> publishedPositionMs
        resetProgress -> 0L
        else -> controllerState.positionMs
    }.coerceAtLeast(0)
    return controllerState.copy(
        currentQueueItemId = currentQueueItemId,
        positionMs = resolvedPositionMs,
        positionAnchorElapsedRealtimeMs = sampledAtElapsedRealtimeMs.coerceAtLeast(0),
        positionDiscontinuitySequence =
        nextPositionDiscontinuitySequence(
            previous = previous,
            currentQueueItemId = currentQueueItemId,
            explicitDiscontinuity = positionDiscontinuity,
        ),
        bufferedPositionMs =
        when {
            retainPreviousItem -> previous.bufferedPositionMs
            resetProgress -> 0L
            else -> controllerState.bufferedPositionMs
        },
        durationMs = if (retainPreviousItem) previous.durationMs else controllerState.durationMs,
    )
}

internal fun nextPositionDiscontinuitySequence(
    previous: PlayerState,
    currentQueueItemId: String?,
    explicitDiscontinuity: Boolean,
): Long = previous.positionDiscontinuitySequence +
    if (
        explicitDiscontinuity ||
        previous.currentQueueItemId != currentQueueItemId
    ) {
        1L
    } else {
        0L
    }

internal fun shouldMarkPositionDiscontinuity(commandSucceeded: Boolean, didChangePosition: Boolean): Boolean =
    commandSucceeded && didChangePosition

internal fun disconnectedPlayerState(): PlayerState = PlayerState(
    failure = PlayerFailure.ConnectionUnavailable,
)
