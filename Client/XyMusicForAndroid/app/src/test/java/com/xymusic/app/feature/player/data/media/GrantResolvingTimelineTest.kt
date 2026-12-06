package com.xymusic.app.feature.player.data.media

import android.os.Handler
import android.os.HandlerThread
import android.os.Looper
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.Timeline
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.analytics.PlayerId
import androidx.media3.exoplayer.source.BaseMediaSource
import androidx.media3.exoplayer.source.MediaPeriod
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.SinglePeriodTimeline
import androidx.media3.exoplayer.upstream.Allocator
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class GrantResolvingTimelineTest {
    @Test
    fun unsetDurationTimelineIsPublishedAsFiniteSeekableTrack() {
        val publishedItem =
            MediaItem
                .Builder()
                .setMediaId("queue-1")
                .setMediaMetadata(
                    MediaMetadata
                        .Builder()
                        .setDurationMs(TRACK_DURATION_MS)
                        .build(),
                )
                .build()
        val childItem =
            MediaItem
                .Builder()
                .setMediaId("resolved")
                .setLiveConfiguration(
                    MediaItem.LiveConfiguration.Builder()
                        .setTargetOffsetMs(3_000)
                        .build(),
                )
                .build()
        val childTimeline =
            SinglePeriodTimeline(
                C.TIME_UNSET,
                false,
                true,
                true,
                null,
                childItem,
            )

        val publishedTimeline = childTimeline.withMediaItem(publishedItem)
        val window = publishedTimeline.getWindow(0, Timeline.Window(), 0)
        val period = publishedTimeline.getPeriod(0, Timeline.Period(), true)

        assertThat(window.mediaItem).isEqualTo(publishedItem)
        assertThat(window.durationUs).isEqualTo(TRACK_DURATION_MS * 1_000L)
        assertThat(window.isSeekable).isTrue()
        // isDynamic remains true for an active stream so ExoPlayer does not end early
        assertThat(window.isDynamic).isTrue()
        // isLive remains false because liveConfiguration is cleared, ensuring system media controls show seekbar and duration
        assertThat(window.isLive()).isFalse()
        assertThat(period.durationUs).isEqualTo(TRACK_DURATION_MS * 1_000L)
    }

    @Test
    fun knownChildDurationIsPreservedWhenMetadataHasNoDuration() {
        val item = MediaItem.Builder().setMediaId("queue-1").build()
        val childTimeline =
            SinglePeriodTimeline(
                25_000_000L,
                false,
                true,
                true,
                null,
                MediaItem
                    .Builder()
                    .setMediaId("resolved")
                    .setLiveConfiguration(
                        MediaItem.LiveConfiguration.Builder()
                            .setTargetOffsetMs(3_000)
                            .build(),
                    )
                    .build(),
            )

        val publishedTimeline = childTimeline.withMediaItem(item)
        val window = publishedTimeline.getWindow(0, Timeline.Window(), 0)

        assertThat(window.durationUs).isEqualTo(25_000_000L)
        assertThat(window.isSeekable).isTrue()
        assertThat(window.isDynamic).isTrue()
        assertThat(window.isLive()).isFalse()
    }

    @Test
    fun staticChildTimelineRemainsNonDynamic() {
        val item = MediaItem.Builder().setMediaId("queue-1").build()
        val childTimeline =
            SinglePeriodTimeline(
                TRACK_DURATION_MS * 1_000L,
                true,
                false,
                false,
                null,
                MediaItem.Builder().setMediaId("resolved").build(),
            )

        val publishedTimeline = childTimeline.withMediaItem(item)
        val window = publishedTimeline.getWindow(0, Timeline.Window(), 0)

        assertThat(window.durationUs).isEqualTo(TRACK_DURATION_MS * 1_000L)
        assertThat(window.isSeekable).isTrue()
        assertThat(window.isDynamic).isFalse()
        assertThat(window.isLive()).isFalse()
    }

    @Test
    fun trackTimelineMediaSourcePreparesChildSynchronouslyOnPlaybackLooper() {
        val playbackThread = HandlerThread("test-playback-looper").apply { start() }
        try {
            val playbackHandler = Handler(playbackThread.looper)
            val childPrepareLooper = AtomicReference<Looper?>()
            val refreshLooper = AtomicReference<Looper?>()
            val publishedTimeline = AtomicReference<Timeline?>()
            val refreshed = CountDownLatch(1)
            val released = CountDownLatch(1)
            val mediaItem =
                MediaItem
                    .Builder()
                    .setMediaId("queue-1")
                    .setUri(PlaybackMediaUri.forTrack(TRACK_ID))
                    .setMediaMetadata(
                        MediaMetadata.Builder().setDurationMs(TRACK_DURATION_MS).build(),
                    )
                    .build()
            val source =
                TrackTimelineMediaSource(
                    mediaSource = LooperRecordingMediaSource(mediaItem, childPrepareLooper),
                    publishedMediaItem = mediaItem,
                )
            val caller =
                MediaSource.MediaSourceCaller { _, timeline ->
                    refreshLooper.set(Looper.myLooper())
                    publishedTimeline.set(timeline)
                    refreshed.countDown()
                }

            playbackHandler.post {
                source.prepareSource(caller, null, PlayerId.UNSET)
            }

            assertThat(refreshed.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(playbackThread.looper).isNotSameInstanceAs(Looper.getMainLooper())
            assertThat(childPrepareLooper.get()).isSameInstanceAs(playbackThread.looper)
            assertThat(refreshLooper.get()).isSameInstanceAs(playbackThread.looper)
            val window = requireNotNull(publishedTimeline.get()).getWindow(0, Timeline.Window(), 0)
            assertThat(window.mediaItem).isEqualTo(mediaItem)
            assertThat(window.durationUs).isEqualTo(TRACK_DURATION_MS * 1_000L)

            playbackHandler.post {
                source.releaseSource(caller)
                released.countDown()
            }
            assertThat(released.await(5, TimeUnit.SECONDS)).isTrue()
        } finally {
            playbackThread.quitSafely()
        }
    }

    private class LooperRecordingMediaSource(
        private val item: MediaItem,
        private val prepareLooper: AtomicReference<Looper?>,
    ) : BaseMediaSource() {
        override fun getMediaItem(): MediaItem = item

        override fun prepareSourceInternal(mediaTransferListener: TransferListener?) {
            prepareLooper.set(Looper.myLooper())
            refreshSourceInfo(
                SinglePeriodTimeline(
                    C.TIME_UNSET,
                    false,
                    true,
                    true,
                    null,
                    item,
                ),
            )
        }

        override fun maybeThrowSourceInfoRefreshError() = Unit

        override fun createPeriod(
            id: MediaSource.MediaPeriodId,
            allocator: Allocator,
            startPositionUs: Long,
        ): MediaPeriod = error("Not used")

        override fun releasePeriod(mediaPeriod: MediaPeriod) = Unit

        override fun releaseSourceInternal() = Unit
    }

    private companion object {
        const val TRACK_DURATION_MS = 180_000L
        const val TRACK_ID = "11111111-1111-1111-1111-111111111111"
    }
}
