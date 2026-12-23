package com.xymusic.app.feature.player.service

import android.net.Uri
import android.os.Bundle
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaMetadata
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.domain.StoredPlaybackQueueItem
import com.xymusic.app.feature.player.domain.resolveResumePositionMs
import java.util.UUID

internal class PreparedPlaybackQueue(
    val mediaItems: List<MediaItem>,
    val enqueuedAt: MutableMap<String, Long>,
    val currentIndex: Int,
    val startPositionMs: Long,
)

internal fun preparePlaybackQueue(storedItems: List<StoredPlaybackQueueItem>): PreparedPlaybackQueue? {
    val restored = selectRestorablePlaybackQueue(storedItems) ?: return null
    val enqueuedAt = HashMap<String, Long>(restored.items.size)
    val mediaItems = restored.items.map { stored ->
        enqueuedAt[stored.queueItemId] = stored.enqueuedAtEpochMillis
        stored.toPlaybackMediaItem()
    }
    return PreparedPlaybackQueue(mediaItems, enqueuedAt, restored.currentIndex, restored.startPositionMs)
}

internal fun StoredPlaybackQueueItem.toPlaybackMediaItem(): MediaItem = MediaItem
    .Builder()
    .setMediaId(queueItemId)
    .setUri(PlaybackMediaUri.forTrack(trackId))
    .setMediaMetadata(toMediaMetadata())
    .build()

private fun StoredPlaybackQueueItem.toMediaMetadata(): MediaMetadata {
    val extras =
        Bundle().apply {
            putString(PlaybackMediaMetadata.EXTRA_TRACK_ID, trackId)
            albumId?.takeIf(String::isNotBlank)?.let { id ->
                putString(PlaybackMediaMetadata.EXTRA_ALBUM_ID, id)
            }
            putStringArrayList(PlaybackMediaMetadata.EXTRA_ARTISTS, ArrayList(artistNames))
            putString(PlaybackMediaMetadata.EXTRA_ARTWORK_CACHE_KEY, artworkCacheKey)
        }
    return MediaMetadata
        .Builder()
        .setTitle(title.ifBlank { trackId })
        .setArtist(artistNames.joinToString(" / "))
        .setAlbumTitle(albumTitle)
        .setArtworkUri(artworkUrl?.let(Uri::parse))
        .setDurationMs(durationMs.takeIf { it > 0 })
        .setExtras(extras)
        .build()
}

internal data class RestorablePlaybackQueue(
    val items: List<StoredPlaybackQueueItem>,
    val currentIndex: Int,
    val startPositionMs: Long,
)

internal fun selectRestorablePlaybackQueue(storedItems: List<StoredPlaybackQueueItem>): RestorablePlaybackQueue? {
    val orderedItems = if ((1 until storedItems.size).all {
            storedItems[it - 1].position <= storedItems[it].position
        }
    ) {
        storedItems
    } else {
        storedItems.sortedBy(StoredPlaybackQueueItem::position)
    }
    val preferredCurrentId =
        orderedItems
            .firstOrNull(StoredPlaybackQueueItem::isCurrent)
            ?.queueItemId
    val restorableItems =
        orderedItems.filter { item ->
            item.queueItemId.isNotBlank() && runCatching { UUID.fromString(item.trackId) }.isSuccess
        }
    if (restorableItems.isEmpty()) return null
    val currentIndex =
        restorableItems
            .indexOfFirst { it.queueItemId == preferredCurrentId }
            .takeIf { it >= 0 }
            ?: 0
    return RestorablePlaybackQueue(
        items = restorableItems,
        currentIndex = currentIndex,
        startPositionMs = restorableItems[currentIndex].restorablePositionMs(),
    )
}

private fun StoredPlaybackQueueItem.restorablePositionMs(): Long = resolveResumePositionMs(
    positionMs = resumePositionMs,
    durationMs = durationMs,
)
