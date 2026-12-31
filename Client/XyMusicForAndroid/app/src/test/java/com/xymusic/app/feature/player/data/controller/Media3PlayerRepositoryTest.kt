package com.xymusic.app.feature.player.data.controller

import androidx.media3.common.MediaItem
import androidx.media3.common.Player
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.model.player.PlayerQueueItem
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaMetadata
import com.xymusic.app.feature.player.domain.isValidPlayerQueue
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerConnectionState
import com.xymusic.app.feature.player.domain.model.PlayerFailure
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.resolveQueueStartPositionMs
import java.lang.reflect.Proxy
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class Media3PlayerRepositoryTest {
    @Test
    fun queueLookupScansOnlyUntilTheMatchingOccurrenceAndCanBeCancelled() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        var reads = 0
        val idAt: (Int) -> String = { index ->
            reads++
            "entry-$index"
        }
        val count = SYNC_QUEUE_MAP_THRESHOLD + 30
        val target = count - 2
        val found = findQueueIndex(count, dispatcher, idAt) { it == "entry-$target" }
        assertThat(found).isEqualTo(target)
        assertThat(reads).isEqualTo(target + 1)
        assertThat(findQueueIndex(0, dispatcher, idAt) { true }).isEqualTo(-1)
        val job = async { findQueueIndex(count, dispatcher, idAt) { false } }
        job.cancelAndJoin()
        assertThat(reads).isEqualTo(target + 1)
    }

    @Test
    fun silentSnapshotPopulatesEmptyQueueAtSecondOccurrenceWithoutPlaybackCommands() {
        val trackId = "00000000-0000-0000-0000-000000000001"
        val items = listOf("first", "repeat").map { queueItem(it, trackId).toMedia3MediaItem() }
        val idle = TogglePlayer(Player.STATE_IDLE, playWhenReady = false)

        assertThat(idle.delegate.canApplySnapshot()).isTrue()
        idle.delegate.installSnapshot(items, 1, 12_345, startPlaying = false)
        assertThat(idle.commands).containsExactly("queue")
        assertThat(idle.selectedItem).isEqualTo("repeat")
        assertThat(idle.selectedPosition).isEqualTo(12_345L)
        assertThat(idle.playWhenReady).isFalse()
    }

    @Test
    fun snapshotRespectsExistingPlaybackIntentAndOnlyManualAcceptanceStartsAudio() {
        val active = TogglePlayer(Player.STATE_READY, playWhenReady = true)
        val loading = TogglePlayer(Player.STATE_BUFFERING, playWhenReady = false)
        assertThat(active.delegate.canApplySnapshot()).isFalse()
        assertThat(loading.delegate.canApplySnapshot()).isFalse()
        val idle = TogglePlayer(Player.STATE_READY, playWhenReady = false)
        val items = listOf(queueItem("remote", "00000000-0000-0000-0000-000000000001").toMedia3MediaItem())

        idle.delegate.installSnapshot(items, 0, 10_000, startPlaying = false)
        assertThat(idle.commands).containsExactly("stop", "queue").inOrder()
        idle.commands.clear()
        idle.delegate.installSnapshot(items, 0, 10_000, startPlaying = true)
        assertThat(idle.commands).containsExactly("queue", "prepare", "play").inOrder()
        assertThat(idle.selectedPosition).isEqualTo(10_000L)
        assertThat(idle.playWhenReady).isTrue()
    }

    @Test
    fun togglingWhileBufferingCancelsThenRestoresPlaybackIntent() {
        val player = TogglePlayer(Player.STATE_BUFFERING, playWhenReady = true)

        player.delegate.togglePlaybackIntent()

        assertThat(player.commands).containsExactly("pause")
        assertThat(player.playWhenReady).isFalse()

        player.delegate.togglePlaybackIntent()

        assertThat(player.commands).containsExactly("pause", "play").inOrder()
        assertThat(player.playWhenReady).isTrue()
    }

    @Test
    fun togglingAStoppedItemStillPreparesItForPlayback() {
        val player = TogglePlayer(Player.STATE_IDLE, playWhenReady = true)

        player.delegate.togglePlaybackIntent()

        assertThat(player.commands).containsExactly("prepare", "play").inOrder()
    }

    @Test
    fun togglingOrStartingAnEndedItemRewindsBeforePlaying() {
        val toggled = TogglePlayer(Player.STATE_ENDED, playWhenReady = false)

        toggled.delegate.togglePlaybackIntent()

        assertThat(toggled.commands).containsExactly("seekToDefaultPosition", "play").inOrder()
        assertThat(toggled.playWhenReady).isTrue()

        val restarted = TogglePlayer(Player.STATE_ENDED, playWhenReady = true)
        restarted.delegate.startPlayback()
        assertThat(restarted.commands).containsExactly("seekToDefaultPosition", "play").inOrder()
    }

    @Test
    fun queueMediaItemPublishesDurationThroughStandardMediaMetadata() {
        val mediaItem =
            queueItem(
                queueItemId = "queue-1",
                trackId = "00000000-0000-0000-0000-000000000001",
            ).copy(durationMs = 180_000).toMedia3MediaItem()

        assertThat(mediaItem.mediaMetadata.durationMs).isEqualTo(180_000L)
    }

    @Test
    fun controllerDisconnectionClearsStalePlaybackState() {
        val disconnected = disconnectedPlayerState()

        assertThat(disconnected.connectionState).isEqualTo(PlayerConnectionState.DISCONNECTED)
        assertThat(disconnected.playbackState).isEqualTo(PlaybackState.IDLE)
        assertThat(disconnected.queue).isEmpty()
        assertThat(disconnected.currentQueueItemId).isNull()
        assertThat(disconnected.isPlaying).isFalse()
        assertThat(disconnected.positionMs).isEqualTo(0)
        assertThat(disconnected.bufferedPositionMs).isEqualTo(0)
        assertThat(disconnected.durationMs).isEqualTo(0)
        assertThat(disconnected.sleepTimerRemainingMs).isNull()
        assertThat(disconnected.failure).isEqualTo(PlayerFailure.ConnectionUnavailable)
    }

    @Test
    fun positionSamplingRunsOnlyForVisibleActivePlayback() {
        for (visible in listOf(true, false)) {
            for (playing in listOf(true, false)) {
                for (hasItem in listOf(true, false)) {
                    assertThat(shouldSamplePlaybackPosition(visible, playing, hasItem))
                        .isEqualTo(visible && playing && hasItem)
                }
            }
        }
    }

    @Test
    fun progressSampleRefreshesTheAnchorEvenWhenProgressValuesAreUnchanged() {
        val previous =
            PlayerState(
                currentQueueItemId = "queue-1",
                isPlaying = true,
                positionMs = 1_000,
                positionAnchorElapsedRealtimeMs = 10_000,
                positionDiscontinuitySequence = 3,
                bufferedPositionMs = 2_000,
                durationMs = 10_000,
            )

        val sampled =
            playerStateWithProgressSample(
                previous = previous,
                positionMs = 1_000,
                bufferedPositionMs = 2_000,
                durationMs = 10_000,
                sampledAtElapsedRealtimeMs = 11_000,
            )

        assertThat(sampled).isNotEqualTo(previous)
        assertThat(sampled.positionAnchorElapsedRealtimeMs).isEqualTo(11_000)
        assertThat(sampled.positionDiscontinuitySequence).isEqualTo(3)
    }

    @Test
    fun coldStartPublishesPausedProgressWhetherTheQueueArrivesAtAttachOrLater() {
        val connecting = PlayerState(connectionState = PlayerConnectionState.CONNECTING)
        val connected = PlayerState(connectionState = PlayerConnectionState.CONNECTED)
        val restored = connected.copy(
            currentQueueItemId = "queue-1",
            positionMs = 83_456,
            bufferedPositionMs = 90_000,
            durationMs = 180_000,
        )

        for ((previous, discontinuity) in listOf(connecting to false, connected to true)) {
            val published = playerStateWithPublishedPosition(
                previous = previous,
                controllerState = restored,
                publishedPositionMs = null,
                sampledAtElapsedRealtimeMs = 20_000,
                positionDiscontinuity = discontinuity,
            )

            assertThat(published.positionMs).isEqualTo(83_456L)
            assertThat(published.bufferedPositionMs).isEqualTo(90_000L)
            assertThat(published.positionDiscontinuitySequence).isEqualTo(1L)
            assertThat(published.isPlaying).isFalse()
        }
    }

    @Test
    fun explicitSeekTakesPriorityOverTheFirstRestoredPosition() {
        val published = playerStateWithPublishedPosition(
            previous = PlayerState(),
            controllerState = PlayerState(currentQueueItemId = "queue-1", positionMs = 83_456),
            publishedPositionMs = 12_345,
            sampledAtElapsedRealtimeMs = 20_000,
            positionDiscontinuity = true,
        )

        assertThat(published.positionMs).isEqualTo(12_345L)
    }

    @Test
    fun coldStartSeekPublishesTheTargetBeforeTheControllerTimelineIsRestored() {
        val previous =
            PlayerState(
                connectionState = PlayerConnectionState.CONNECTED,
                currentQueueItemId = "queue-1",
                positionMs = 1_000,
                positionDiscontinuitySequence = 3,
                bufferedPositionMs = 2_000,
                durationMs = 10_000,
            )
        val emptyControllerState =
            PlayerState(
                connectionState = PlayerConnectionState.CONNECTED,
                positionMs = 0,
                bufferedPositionMs = 0,
                durationMs = 0,
            )

        val published =
            playerStateWithPublishedPosition(
                previous = previous,
                controllerState = emptyControllerState,
                publishedPositionMs = 8_000,
                sampledAtElapsedRealtimeMs = 20_000,
                positionDiscontinuity = true,
            )

        assertThat(published.currentQueueItemId).isEqualTo("queue-1")
        assertThat(published.positionMs).isEqualTo(8_000)
        assertThat(published.positionAnchorElapsedRealtimeMs).isEqualTo(20_000)
        assertThat(published.positionDiscontinuitySequence).isEqualTo(4)
        assertThat(published.bufferedPositionMs).isEqualTo(2_000)
    }

    @Test
    fun trackTransitionClearsStalePositionAndIncrementsDiscontinuitySequence() {
        val previous =
            PlayerState(
                connectionState = PlayerConnectionState.CONNECTED,
                currentQueueItemId = "queue-1",
                positionMs = 210_000,
                positionDiscontinuitySequence = 3,
                bufferedPositionMs = 210_000,
                durationMs = 210_000,
            )
        val nextControllerState =
            PlayerState(
                connectionState = PlayerConnectionState.CONNECTED,
                currentQueueItemId = "queue-2",
                positionMs = 210_000,
                bufferedPositionMs = 210_000,
                durationMs = 180_000,
            )

        val updated =
            playerStateWithPublishedPosition(
                previous = previous,
                controllerState = nextControllerState,
                publishedPositionMs = null,
                sampledAtElapsedRealtimeMs = 30_000,
                positionDiscontinuity = false,
            )

        assertThat(updated.currentQueueItemId).isEqualTo("queue-2")
        assertThat(updated.positionMs).isEqualTo(0L)
        assertThat(updated.bufferedPositionMs).isEqualTo(0L)
        assertThat(updated.positionDiscontinuitySequence).isEqualTo(4)
        assertThat(updated.durationMs).isEqualTo(180_000)
    }

    @Test
    fun positionDiscontinuitySequenceChangesOnlyForTimelineDiscontinuities() {
        val previous =
            PlayerState(
                currentQueueItemId = "queue-1",
                isPlaying = true,
                positionDiscontinuitySequence = 3,
            )

        assertThat(
            nextPositionDiscontinuitySequence(
                previous = previous,
                currentQueueItemId = "queue-1",
                explicitDiscontinuity = false,
            ),
        ).isEqualTo(3)
        assertThat(
            nextPositionDiscontinuitySequence(
                previous = previous,
                currentQueueItemId = "queue-1",
                explicitDiscontinuity = true,
            ),
        ).isEqualTo(4)
        assertThat(
            nextPositionDiscontinuitySequence(
                previous = previous,
                currentQueueItemId = "queue-2",
                explicitDiscontinuity = false,
            ),
        ).isEqualTo(4)
        assertThat(
            nextPositionDiscontinuitySequence(
                previous = previous,
                currentQueueItemId = "queue-1",
                explicitDiscontinuity = false,
            ),
        ).isEqualTo(3)
    }

    @Test
    fun positionDiscontinuityIsNotMarkedForNoOpOrFailedCommands() {
        assertThat(
            shouldMarkPositionDiscontinuity(
                commandSucceeded = true,
                didChangePosition = false,
            ),
        ).isFalse()
        assertThat(
            shouldMarkPositionDiscontinuity(
                commandSucceeded = false,
                didChangePosition = true,
            ),
        ).isFalse()
        assertThat(
            shouldMarkPositionDiscontinuity(
                commandSucceeded = true,
                didChangePosition = true,
            ),
        ).isTrue()
    }

    @Test
    fun coldStartSeekWaitsForTheFirstRestoredMediaItem() {
        val pendingSeek = PendingRestoredMediaItemSeek()

        pendingSeek.defer(expectedQueueItemId = null, positionMs = 12_345)

        assertThat(pendingSeek.takeForRestoredItem(queueItemId = null)).isNull()
        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-1")).isEqualTo(12_345)
        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-1")).isNull()
    }

    @Test
    fun consecutiveColdStartSeeksOnlyApplyTheLatestPosition() {
        val pendingSeek = PendingRestoredMediaItemSeek()

        pendingSeek.defer(expectedQueueItemId = null, positionMs = 1_000)
        pendingSeek.defer(expectedQueueItemId = null, positionMs = 9_000)

        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-1")).isEqualTo(9_000)
    }

    @Test
    fun coldStartSeekCannotLeakOntoADifferentRestoredQueueItem() {
        val pendingSeek = PendingRestoredMediaItemSeek()

        pendingSeek.defer(expectedQueueItemId = "queue-1", positionMs = 8_000)

        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-2")).isNull()
        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-1")).isNull()
    }

    @Test
    fun explicitQueueActionCancelsAColdStartSeek() {
        val pendingSeek = PendingRestoredMediaItemSeek()

        pendingSeek.defer(expectedQueueItemId = null, positionMs = 8_000)
        pendingSeek.cancel()

        assertThat(pendingSeek.takeForRestoredItem(queueItemId = "queue-1")).isNull()
    }

    @Test
    fun sleepTimerRemainingTimeIsDerivedFromAuthoritativeDeadline() {
        assertThat(remainingSleepTimerMs(70_000L, 25_000L)).isEqualTo(45_000L)
        assertThat(remainingSleepTimerMs(70_000L, 70_000L)).isNull()
        assertThat(remainingSleepTimerMs(70_000L, 80_000L)).isNull()
        assertThat(remainingSleepTimerMs(null, 25_000L)).isNull()
    }

    @Test
    fun sleepTimerWakesOnlyWhenTheDisplayedMinuteChanges() {
        assertThat(nextSleepTimerLabelDelayMs(60_001L)).isEqualTo(1L)
        assertThat(nextSleepTimerLabelDelayMs(45_000L)).isEqualTo(45_000L)
        var remaining = 3_600_000L
        var wakeups = 0
        while (remaining > 0) {
            remaining -= nextSleepTimerLabelDelayMs(remaining)
            wakeups++
        }
        assertThat(wakeups).isEqualTo(60)
    }

    @Test
    fun progressSamplesUseOneQueueReadAndVerifyTheIndexAfterReordering() {
        val trackId = "00000000-0000-0000-0000-000000000001"
        val last = queueItem("last", trackId)
        val other = queueItem("other", trackId)
        var reads = 0
        val queue = object : AbstractList<PlayerQueueItem>() {
            override val size = 10_000

            override fun get(index: Int): PlayerQueueItem {
                reads++
                return if (index == lastIndex) last else other
            }
        }
        val player = PlayerState(queue = queue, currentQueueItemId = "last", currentIndexHint = queue.lastIndex)
        reads = 0
        repeat(100) {
            val sample = playerStateWithProgressSample(player, it.toLong(), 500L, 1_000L, 2_000L)
            assertThat(sample.currentItem).isSameInstanceAs(last)
        }
        assertThat(reads).isEqualTo(100)
        assertThat(player.copy(queue = listOf(last, other)).currentItem).isSameInstanceAs(last)
        assertThat(player.copy(currentQueueItemId = "other").currentItem).isSameInstanceAs(other)
    }

    @Test
    fun queueValidationRejectsDuplicateIdsInvalidStartAndNegativePosition() {
        val first = queueItem("first", "00000000-0000-0000-0000-000000000001")
        val second = queueItem("second", "00000000-0000-0000-0000-000000000002")

        assertThat(isValidPlayerQueue(listOf(first, second), "second", 10)).isTrue()
        assertThat(isValidPlayerQueue(listOf(first, first), "first", 0)).isFalse()
        assertThat(isValidPlayerQueue(listOf(first), "missing", 0)).isFalse()
        assertThat(isValidPlayerQueue(listOf(first), "first", -1)).isFalse()
    }

    @Test
    fun queueStartPositionResetsCompletedOrNearEndPositions() {
        val track = queueItem("item-1", "00000000-0000-0000-0000-000000000001").copy(durationMs = 180_000)

        assertThat(resolveQueueStartPositionMs(listOf(track), 0, 42_000)).isEqualTo(42_000)
        assertThat(resolveQueueStartPositionMs(listOf(track), 0, 179_000)).isEqualTo(0)
        assertThat(resolveQueueStartPositionMs(listOf(track), 0, 180_000)).isEqualTo(0)
        assertThat(resolveQueueStartPositionMs(listOf(track), 0, 185_000)).isEqualTo(0)
    }

    @Test
    fun toMedia3MediaItemPreservesAlbumIdExtra() {
        val itemWithAlbum =
            queueItem("item-1", "00000000-0000-0000-0000-000000000001")
                .copy(albumId = "album-42")
        val itemWithoutAlbum = queueItem("item-2", "00000000-0000-0000-0000-000000000002")

        val mediaWithAlbum = itemWithAlbum.toMedia3MediaItem()
        val mediaWithoutAlbum = itemWithoutAlbum.toMedia3MediaItem()

        assertThat(mediaWithAlbum.mediaMetadata.extras?.getString(PlaybackMediaMetadata.EXTRA_ALBUM_ID))
            .isEqualTo("album-42")
        assertThat(mediaWithoutAlbum.mediaMetadata.extras?.getString(PlaybackMediaMetadata.EXTRA_ALBUM_ID))
            .isNull()
    }

    @Test
    fun resolveQueueSnapshotRebuildsSmallQueueSynchronouslyWithoutNullCurrentItemGap() {
        val oldItem = queueItem("old-queue-id", "00000000-0000-0000-0000-000000000001")
        val newFirst = queueItem("new-queue-id-1", "00000000-0000-0000-0000-000000000002")
        val newSecond = queueItem("new-queue-id-2", "00000000-0000-0000-0000-000000000003")
        val newItems = listOf(newFirst, newSecond)
        var syncRebuilds = 0
        var asyncRebuilds = 0

        val resolved =
            resolveQueueSnapshot(
                mediaItemCount = newItems.size,
                itemAt = newItems::get,
                previousQueue = listOf(oldItem),
                currentItem = newSecond,
                rebuildQueue = true,
                onSyncRebuild = { syncRebuilds += 1 },
                onAsyncRebuild = { asyncRebuilds += 1 },
            )
        val state = PlayerState(queue = resolved, currentQueueItemId = newSecond.queueItemId)

        assertThat(syncRebuilds).isEqualTo(1)
        assertThat(asyncRebuilds).isEqualTo(0)
        assertThat(resolved).containsExactly(newFirst, newSecond).inOrder()
        assertThat(state.currentItem).isEqualTo(newSecond)
    }

    @Test
    fun resolveQueueSnapshotPreservesNonNullCurrentItemDuringAsyncLargeQueueRebuild() {
        val oldItem = queueItem("old-queue-id", "00000000-0000-0000-0000-000000000001")
        val newCurrent = queueItem("new-large-current", "00000000-0000-0000-0000-000000000002")
        var syncRebuilds = 0
        var asyncRebuilds = 0

        val resolved =
            resolveQueueSnapshot(
                mediaItemCount = SYNC_QUEUE_MAP_THRESHOLD + 50,
                itemAt = { error("Should map asynchronously for large queues") },
                previousQueue = listOf(oldItem),
                currentItem = newCurrent,
                rebuildQueue = true,
                onSyncRebuild = { syncRebuilds += 1 },
                onAsyncRebuild = { asyncRebuilds += 1 },
            )
        val state = PlayerState(queue = resolved, currentQueueItemId = newCurrent.queueItemId)

        assertThat(syncRebuilds).isEqualTo(0)
        assertThat(asyncRebuilds).isEqualTo(1)
        assertThat(state.currentItem).isEqualTo(newCurrent)
    }

    @Test
    fun resolveQueueSnapshotClearsQueueSynchronouslyWhenEmpty() {
        val oldItem = queueItem("old-queue-id", "00000000-0000-0000-0000-000000000001")
        var syncRebuilds = 0

        val resolved =
            resolveQueueSnapshot(
                mediaItemCount = 0,
                itemAt = { error("Empty queue has no items") },
                previousQueue = listOf(oldItem),
                currentItem = null,
                rebuildQueue = true,
                onSyncRebuild = { syncRebuilds += 1 },
                onAsyncRebuild = { error("Empty queue should not map asynchronously") },
            )

        assertThat(syncRebuilds).isEqualTo(1)
        assertThat(resolved).isEmpty()
    }

    private class TogglePlayer(private val playbackState: Int, var playWhenReady: Boolean) {
        val commands = mutableListOf<String>()
        var selectedItem: String? = null
        var selectedPosition = 0L

        val delegate =
            Proxy.newProxyInstance(
                Player::class.java.classLoader,
                arrayOf(Player::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "isPlaying" -> playbackState == Player.STATE_READY && playWhenReady
                    "stop" -> commands.add("stop")
                    "setMediaItems" -> {
                        val input = requireNotNull(args)
                        selectedItem = ((input[0] as List<*>)[input[1] as Int] as MediaItem).mediaId
                        selectedPosition = input[2] as Long
                        commands.add("queue")
                    }
                    "getPlaybackState" -> playbackState
                    "getPlayWhenReady" -> playWhenReady
                    "getCurrentMediaItem" -> MediaItem.EMPTY
                    "prepare" -> commands.add("prepare")
                    "seekToDefaultPosition" -> commands.add("seekToDefaultPosition")
                    "play" -> {
                        commands.add("play")
                        playWhenReady = true
                    }
                    "pause" -> {
                        commands.add("pause")
                        playWhenReady = false
                    }
                    else -> error("Unexpected player call: ${method.name}")
                }
            } as Player
    }

    private fun queueItem(queueItemId: String, trackId: String) = PlayerQueueItem(
        queueItemId = queueItemId,
        trackId = trackId,
        title = queueItemId,
        artistNames = emptyList(),
        albumTitle = null,
        artworkUrl = null,
        artworkCacheKey = null,
        durationMs = 1,
    )
}
