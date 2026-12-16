package com.xymusic.app.feature.player.domain

import com.xymusic.app.domain.settings.PlaybackHandoffMode

class PlaybackHandoffOffer internal constructor(
    internal val owner: SnapshotOwner,
    internal val snapshot: PlaybackSnapshot,
    internal val localVersion: Long,
) {
    private val track get() = snapshot.tracks[snapshot.currentIndex]
    val trackId: String get() = track.trackId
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

    suspend fun check(mode: PlaybackHandoffMode, isForeground: () -> Boolean): PlaybackHandoffOffer? {
        val owner = repository.activeOwner() ?: return null
        val localVersion = localPlaybackChanges.value
        val snapshot = repository.latest(owner) ?: return null
        val track = snapshot.tracks.getOrNull(snapshot.currentIndex) ?: return null
        if (snapshot.completed || snapshot.positionMs < 0 || snapshot.revision <= repository.handledRevision(owner)) {
            return null
        }
        // An explicit pause near the end is still a valid position. Only completed items are skipped.
        val position = snapshot.positionMs.coerceAtMost(track.durationMs.coerceAtLeast(0))
        val offer = PlaybackHandoffOffer(owner, snapshot.copy(positionMs = position), localVersion)
        if (!isForeground() || !isCurrent(offer)) return null
        return when (mode) {
            PlaybackHandoffMode.CAPSULE -> {
                // Dismissing or ignoring a shown offer must not bring it back on the next launch.
                repository.markHandled(owner, snapshot.revision)
                offer
            }
            PlaybackHandoffMode.SILENT -> {
                if (apply(offer, playWhenReady = false, isForeground = isForeground) && repository.activeOwner() == owner) {
                    repository.markHandled(owner, snapshot.revision)
                }
                null
            }
        }
    }

    suspend fun accept(offer: PlaybackHandoffOffer, isForeground: () -> Boolean): Boolean =
        apply(offer, playWhenReady = true, isForeground = isForeground)

    private fun isCurrent(offer: PlaybackHandoffOffer): Boolean =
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
        return stillCurrent() && target.applySnapshot(offer.snapshot, playWhenReady, stillCurrent)
    }
}
