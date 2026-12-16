package com.xymusic.app.feature.player.service

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.feature.player.domain.PlaybackCheckpoint
import com.xymusic.app.feature.player.domain.PlaybackEventType
import com.xymusic.app.feature.player.domain.PlaybackSnapshot
import com.xymusic.app.feature.player.domain.PlaybackSnapshotRepository
import com.xymusic.app.feature.player.domain.PlaybackSnapshotWrite
import com.xymusic.app.feature.player.domain.SnapshotOwner
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackSnapshotPublisherTest {
    @Test
    fun sendsOrderOnceThenPositionUntilTheQueueChangesOrAnotherDeviceTakesOver() = runTest {
        val repo = RecordingRepository()
        val publisher = PlaybackSnapshotPublisher(this, repo)
        publisher.switchUser(USER)
        publisher.offer(USER, IDS, 2, checkpoint(1_000), null)
        runCurrent()
        publisher.offer(USER, IDS, 2, checkpoint(2_000), null)
        runCurrent()
        repo.next = SnapshotWriteResult.QUEUE_CONFLICT
        publisher.offer(USER, IDS, 2, checkpoint(3_000), null)
        runCurrent()

        val changed = listOf("a", "a", "b")
        publisher.offer(USER, changed, 1, checkpoint(4_000), null)
        runCurrent()
        val writes = repo.writes
        assertThat(writes.all { it.state == SnapshotState.PLAYING && it.pauseId == null }).isTrue()
        assertThat(writes.map { it.trackIds }).containsExactly(IDS, null, null, IDS, changed).inOrder()
        assertThat(writes.map { it.currentIndex }).containsExactly(2, 2, 2, 2, 1).inOrder()
        assertThat(writes[2]).isEqualTo(writes[3].copy(trackIds = null))
        assertThat(writes.first().queueId).isEqualTo(writes[3].queueId)
        assertThat(writes.last().queueId).isNotEqualTo(writes.first().queueId)
        UUID.fromString(writes.first().queueId)
        assertThat(writes.map { it.occurredAtEpochMillis }).containsExactly(100L, 101L, 102L, 102L, 103L).inOrder()
    }

    @Test
    fun keepsLatestPositionDuringUploadAndSendsFullQueueAfterFailure() = runTest {
        val repo = RecordingRepository()
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        repo.next = SnapshotWriteResult.FAILED
        val publisher = PlaybackSnapshotPublisher(this, repo)
        publisher.switchUser(USER)
        publisher.offer(USER, IDS, 0, checkpoint(500), null)
        runCurrent()
        publisher.offer(USER, IDS, 0, checkpoint(800), null)
        val pauseId = UUID.randomUUID().toString()
        publisher.offer(USER, IDS, 0, checkpoint(1_250).copy(event = PlaybackEventType.PAUSED), pauseId)
        assertThat(repo.timestamp).isEqualTo(102L)
        gate.complete(Unit)
        runCurrent()
        assertThat(repo.writes.map { it.trackIds }).containsExactly(IDS, IDS)
        assertThat(repo.writes.map { it.positionMs }).containsExactly(500L, 1_250L).inOrder()
        assertThat(repo.writes.last().state).isEqualTo(SnapshotState.PAUSED)
        assertThat(repo.writes.last().pauseId).isEqualTo(pauseId)
    }

    @Test
    fun doesNotReplaySupersededQueueAfterConflictOrOnAccountChange() = runTest {
        val repo = RecordingRepository()
        val publisher = PlaybackSnapshotPublisher(this, repo)
        publisher.switchUser(USER)
        publisher.offer(USER, IDS, 2, checkpoint(1_000), null)
        runCurrent()
        val gate = CompletableDeferred<Unit>()
        repo.gate = gate
        repo.next = SnapshotWriteResult.QUEUE_CONFLICT
        publisher.offer(USER, IDS, 2, checkpoint(2_000), null)
        runCurrent()
        publisher.offer(USER, listOf("a"), 0, checkpoint(3_000), null)
        gate.complete(Unit)
        runCurrent()
        assertThat(repo.writes.map { it.trackIds }).containsExactly(IDS, null, listOf("a")).inOrder()

        publisher.offer(USER, IDS, 0, checkpoint(4_000), null)
        repo.owner = repo.owner.copy(userId = "other")
        publisher.switchUser("other")
        publisher.offer(USER, IDS, 0, checkpoint(5_000), null)
        publisher.offer("other", IDS, 1, checkpoint(6_000), null)
        runCurrent()
        assertThat(repo.writes).hasSize(3)
        publisher.offer("other", IDS, 0, checkpoint(7_000).copy(event = PlaybackEventType.COMPLETED), null)
        runCurrent()
        assertThat(repo.writes.last().trackIds).isEqualTo(IDS)
        assertThat(repo.writes.last().state).isEqualTo(SnapshotState.COMPLETED)
    }

    @Test
    fun firstLocalEventAfterHandoffAdvancesPastTheObservedRemoteTimestamp() = runTest {
        val repo = RecordingRepository()
        repo.remoteTimestamp = 601
        val publisher = PlaybackSnapshotPublisher(this, repo)
        publisher.switchUser(USER)
        publisher.offer(USER, IDS, 0, checkpoint(500), null)
        runCurrent()
        assertThat(repo.writes.single().occurredAtEpochMillis).isEqualTo(602L)
    }

    private class RecordingRepository : PlaybackSnapshotRepository {
        var owner = SnapshotOwner("https://music.test", USER, "session", 0)
        val writes = mutableListOf<PlaybackSnapshotWrite>()
        var timestamp = 0L
        var remoteTimestamp = 0L
        var gate: CompletableDeferred<Unit>? = null
        var next = SnapshotWriteResult.SAVED

        override fun activeOwner() = owner

        override suspend fun latest(owner: SnapshotOwner): PlaybackSnapshot? = error("Unexpected query")

        override suspend fun confirm(owner: SnapshotOwner, snapshot: PlaybackSnapshot, claim: Boolean): Boolean =
            error("Unexpected confirmation")

        override suspend fun publish(owner: SnapshotOwner, snapshot: PlaybackSnapshotWrite): SnapshotWriteResult {
            check(this.owner == owner)
            writes += snapshot
            gate?.await()
            return next.also { next = SnapshotWriteResult.SAVED }
        }

        override fun lastLocalEvent(owner: SnapshotOwner) = timestamp

        override fun latestRemoteEvent(owner: SnapshotOwner) = remoteTimestamp

        override fun markLocalEvent(owner: SnapshotOwner, occurredAtEpochMillis: Long) {
            timestamp = occurredAtEpochMillis
        }

        override fun handledRevision(owner: SnapshotOwner) = 0L

        override fun handledPauseId(owner: SnapshotOwner): String? = null

        override fun markHandled(owner: SnapshotOwner, revision: Long, pauseId: String) = error("Unexpected update")
    }

    private companion object {
        const val USER = "user"
        val IDS = listOf("a", "b", "a")

        fun checkpoint(positionMs: Long) = PlaybackCheckpoint(
            playbackSessionId = "session",
            queueItemId = "item",
            trackId = "a",
            positionMs = positionMs,
            durationMs = 7_000,
            occurredAtEpochMillis = 100,
            event = PlaybackEventType.PROGRESS,
        )
    }
}
