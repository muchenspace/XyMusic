package com.xymusic.app.feature.player.domain

import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.model.player.PlayerQueueItem
import com.xymusic.app.domain.playback.resolveResumePositionMs
import java.util.UUID

fun interface QueueItemIdGenerator {
    fun next(): String
}

internal fun Track.toPlayerQueueItem(queueItemId: String): PlayerQueueItem = PlayerQueueItem(
    queueItemId = queueItemId,
    trackId = id,
    title = title,
    artistNames = artists.map { it.name },
    albumTitle = album?.title,
    albumId = album?.id?.takeIf(String::isNotBlank),
    artworkUrl = artwork?.url,
    artworkCacheKey = artwork?.cacheKey,
    durationMs = durationMs,
)

/** Track IDs may repeat in a queue. Each occurrence has its own queue item ID. */
fun isValidPlayerQueue(items: List<PlayerQueueItem>, startQueueItemId: String?, startPositionMs: Long): Boolean {
    if (startPositionMs < 0) return false
    val queueItemIds = HashSet<String>(items.size)
    for (item in items) {
        if (item.queueItemId.isBlank() || !queueItemIds.add(item.queueItemId) || item.durationMs <= 0) return false
        if (runCatching { UUID.fromString(item.trackId) }.isFailure) return false
    }
    return startQueueItemId == null || startQueueItemId in queueItemIds
}

fun resolveQueueStartPositionMs(items: List<PlayerQueueItem>, startIndex: Int, startPositionMs: Long): Long {
    val startItem = items.getOrNull(startIndex) ?: return startPositionMs.coerceAtLeast(0L)
    return resolveResumePositionMs(positionMs = startPositionMs, durationMs = startItem.durationMs)
}
