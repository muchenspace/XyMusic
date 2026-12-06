package com.xymusic.app.feature.player.data.media

import java.util.UUID

internal object PlaybackCacheKeys {
    private const val TRACK_PREFIX = "track:"

    fun forTrack(trackId: String): String = "$TRACK_PREFIX$trackId"

    fun trackId(cacheKey: String?): String? {
        if (cacheKey == null || !cacheKey.startsWith(TRACK_PREFIX)) return null
        val candidate = cacheKey.removePrefix(TRACK_PREFIX)
        return candidate.takeIf { runCatching { UUID.fromString(it) }.isSuccess }
    }
}
