package com.xymusic.app.feature.player.data.media

import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.exoplayer.drm.DrmSessionManagerProvider
import androidx.media3.exoplayer.source.DefaultMediaSourceFactory
import androidx.media3.exoplayer.source.ForwardingTimeline
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.WrappingMediaSource
import androidx.media3.exoplayer.upstream.LoadErrorHandlingPolicy
import com.xymusic.app.feature.player.adapter.media3.PlaybackDataSourceFactory
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.adapter.media3.globalPlaybackDurationMs
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Wraps progressive sources synchronously so playback checks SimpleCache immediately
 * without awaiting network grant resolution on prepare, while preserving catalog
 * duration and seekability metadata on the published Media3 Timeline.
 */
@Singleton
@UnstableApi
class TrackMediaSourceFactory
@Inject
constructor(@PlaybackDataSourceFactory dataSourceFactory: DataSource.Factory) :
    MediaSource.Factory {
    private val progressiveFactory = DefaultMediaSourceFactory(dataSourceFactory)

    override fun createMediaSource(mediaItem: MediaItem): MediaSource {
        val child = progressiveFactory.createMediaSource(mediaItem)
        val isTrackItem =
            mediaItem.localConfiguration
                ?.uri
                ?.let { uri -> runCatching { PlaybackMediaUri.trackId(uri) }.isSuccess } == true
        return if (isTrackItem) TrackTimelineMediaSource(child, mediaItem) else child
    }

    override fun getSupportedTypes(): IntArray = intArrayOf(C.CONTENT_TYPE_OTHER)

    override fun setDrmSessionManagerProvider(provider: DrmSessionManagerProvider): MediaSource.Factory {
        progressiveFactory.setDrmSessionManagerProvider(provider)
        return this
    }

    override fun setLoadErrorHandlingPolicy(policy: LoadErrorHandlingPolicy): MediaSource.Factory {
        progressiveFactory.setLoadErrorHandlingPolicy(policy)
        return this
    }
}

@UnstableApi
internal class TrackTimelineMediaSource(mediaSource: MediaSource, private val publishedMediaItem: MediaItem) :
    WrappingMediaSource(mediaSource) {
    override fun onChildSourceInfoRefreshed(newTimeline: Timeline) {
        refreshSourceInfo(newTimeline.withMediaItem(publishedMediaItem))
    }
}

@androidx.annotation.OptIn(UnstableApi::class)
internal fun Timeline.withMediaItem(mediaItem: MediaItem): Timeline = object : ForwardingTimeline(this) {
    override fun getWindow(
        windowIndex: Int,
        window: Timeline.Window,
        defaultPositionProjectionUs: Long,
    ): Timeline.Window = super.getWindow(windowIndex, window, defaultPositionProjectionUs).also {
        it.mediaItem = mediaItem
        val knownDurationMs = mediaItem.globalPlaybackDurationMs(
            if (it.durationUs == C.TIME_UNSET) 0 else it.durationUs / 1000L,
        )
        if (knownDurationMs > 0) {
            it.durationUs = knownDurationMs * 1000L
            it.isSeekable = true
            it.liveConfiguration = null
        }
    }

    override fun getPeriod(periodIndex: Int, period: Timeline.Period, setIds: Boolean): Timeline.Period =
        super.getPeriod(periodIndex, period, setIds).also {
            val knownDurationMs = mediaItem.globalPlaybackDurationMs(
                if (it.durationUs == C.TIME_UNSET) 0 else it.durationUs / 1000L,
            )
            if (knownDurationMs > 0 && it.durationUs == C.TIME_UNSET) {
                it.durationUs = knownDurationMs * 1000L
            }
        }
}
