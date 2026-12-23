package com.xymusic.app.feature.player.domain

import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerState
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map

private val PlayerState.canReceive: Boolean
    get() = !isPlaying && !playWhenReady && playbackState != PlaybackState.BUFFERING

class PlaybackHandoffOffer internal constructor(
    internal val owner: SnapshotOwner,
    internal val snapshot: PlaybackSnapshot,
    internal val localVersion: Long,
) {
    private val track get() = snapshot.tracks[snapshot.currentIndex]
    val trackId: String get() = track.trackId
    val queueItemId: String get() = track.queueItemId
    val title: String get() = track.title
    val artworkUrl: String? get() = track.artworkUrl
    val artworkCacheKey: String? get() = track.artworkCacheKey
    val sourcePlatform: String get() = snapshot.sourcePlatform
    val positionMs: Long get() = snapshot.positionMs
}

class PlaybackSnapshotUseCases(
    private val repository: PlaybackSnapshotRepository,
    private val target: PlaybackSnapshotTarget,
) {
    val localPlaybackChanges get() = target.localPlaybackChanges
    val canReceive = target.state.map { it.canReceive }.distinctUntilChanged()

    suspend fun check(mode: PlaybackHandoffMode, isForeground: () -> Boolean): PlaybackHandoffOffer? {
        if (!isForeground() || !target.state.value.canReceive) return null
        val owner = repository.activeOwner() ?: return null
        val localVersion = localPlaybackChanges.value
        val snapshot = repository.latest(owner) ?: return null
        val offer = prepareOffer(owner, snapshot, localVersion) ?: return null
        if (!isForeground() || !isCurrent(offer)) return null
        return when (mode) {
            PlaybackHandoffMode.CAPSULE -> {
                // Dismissing or ignoring a shown offer must not bring it back on the next launch.
                repository.markHandled(owner, snapshot.revision, snapshot.pauseId)
                offer
            }
            PlaybackHandoffMode.SILENT -> {
                val applied = apply(offer, playWhenReady = false, isForeground = isForeground)
                if (applied && repository.activeOwner() == owner) {
                    repository.markHandled(owner, snapshot.revision, snapshot.pauseId)
                }
                null
            }
        }
    }

    private fun prepareOffer(owner: SnapshotOwner, snapshot: PlaybackSnapshot, version: Long): PlaybackHandoffOffer? {
        val track = snapshot.tracks.getOrNull(snapshot.currentIndex) ?: return null
        if (snapshot.state != SnapshotState.PAUSED || snapshot.pauseId.isBlank() || snapshot.positionMs < 0) return null
        if (snapshot.pauseId == repository.handledPauseId(owner) ||
            snapshot.revision <= repository.handledRevision(owner)
        ) {
            return null
        }
        // A user pause in the final second is still resumable.
        val position = snapshot.positionMs.coerceAtMost(track.durationMs.coerceAtLeast(0))
        val bounded = if (position == snapshot.positionMs) snapshot else snapshot.copy(positionMs = position)
        return PlaybackHandoffOffer(owner, bounded, version)
    }

    suspend fun accept(offer: PlaybackHandoffOffer, isForeground: () -> Boolean): Boolean =
        apply(offer, playWhenReady = true, isForeground = isForeground)

    suspend fun stillAvailable(offer: PlaybackHandoffOffer): Boolean =
        isCurrent(offer) && repository.confirm(offer.owner, offer.snapshot, claim = false) && isCurrent(offer)

    private fun isCurrent(offer: PlaybackHandoffOffer): Boolean = target.state.value.canReceive &&
        localPlaybackChanges.value == offer.localVersion &&
        repository.activeOwner() == offer.owner &&
        offer.snapshot.occurredAtEpochMillis > repository.lastLocalEvent(offer.owner) &&
        repository.handledRevision(offer.owner) <= offer.snapshot.revision

    private suspend fun apply(
        offer: PlaybackHandoffOffer,
        playWhenReady: Boolean,
        isForeground: () -> Boolean,
    ): Boolean {
        val stillCurrent = { isForeground() && isCurrent(offer) }
        if (!stillCurrent() || !repository.confirm(offer.owner, offer.snapshot, claim = playWhenReady)) return false
        return stillCurrent() && target.applySnapshot(offer.snapshot, playWhenReady, stillCurrent)
    }
}
