package com.xymusic.app.app.playback

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.feature.player.domain.PlaybackSnapshot
import com.xymusic.app.feature.player.domain.PlaybackSnapshotRepository
import com.xymusic.app.feature.player.domain.PlaybackSnapshotTarget
import com.xymusic.app.feature.player.domain.PlaybackSnapshotUseCases
import com.xymusic.app.feature.player.domain.PlaybackSnapshotWrite
import com.xymusic.app.feature.player.domain.SnapshotOwner
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.support.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaybackHandoffViewModelTest {
    @get:Rule
    val main = MainDispatcherRule()

    private val remote = Snapshots()
    private val preferences = HandoffSettings()
    private val applied = mutableListOf<Pair<PlaybackSnapshot, Boolean>>()
    private val target = object : PlaybackSnapshotTarget {
        override val state = MutableStateFlow(PlayerState())
        override val localPlaybackChanges = MutableStateFlow(0L)

        override suspend fun applySnapshot(
            snapshot: PlaybackSnapshot,
            playWhenReady: Boolean,
            stillCurrent: () -> Boolean,
        ): Boolean {
            val canApply = stillCurrent() && !state.value.isPlaying
            if (canApply) applied += snapshot to playWhenReady
            return canApply
        }
    }

    private fun viewModel() = PlaybackHandoffViewModel(
        PlaybackSnapshotUseCases(remote, target),
        AppSettingsUseCases(preferences),
    )

    @Test
    fun onlyForegroundTransitionsCheckAndAnIgnoredOfferDoesNotReturn() = runTest {
        val model = viewModel()
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value?.title).isEqualTo("晴天")
        assertThat(model.offer.value?.positionMs).isEqualTo(155_000L)
        assertThat(applied).isEmpty()
        advanceTimeBy(8_001)
        assertThat(model.offer.value).isNull()
        model.enterForeground()
        runCurrent()
        assertThat(remote.reads).isEqualTo(1)
        model.leaveForeground()
        val restarted = viewModel()
        restarted.enterForeground()
        runCurrent()
        assertThat(remote.reads).isEqualTo(2)
        assertThat(restarted.offer.value).isNull()
        assertThat(applied).isEmpty()
        restarted.leaveForeground()
    }

    @Test
    fun acceptRestoresTheExactOccurrenceAndPlaysOnlyOnce() = runTest {
        val model = viewModel()
        model.enterForeground()
        runCurrent()
        model.accept()
        model.accept()
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(applied.single()).isEqualTo(remote.snapshot to true)
        assertThat(applied.single().first.currentIndex).isEqualTo(1)
        model.leaveForeground()
    }

    @Test
    fun explicitPauseInLastSecondRetainsPositionButCompletedPlaybackIsSkipped() = runTest {
        val model = viewModel()
        remote.snapshot = remote.snapshot.copy(positionMs = 219_501)
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value?.positionMs).isEqualTo(219_501L)
        model.leaveForeground()
        remote.snapshot = remote.snapshot.copy(revision = 2, state = SnapshotState.COMPLETED, pauseId = "other")
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(applied).isEmpty()
        model.leaveForeground()
    }

    @Test
    fun silentRecoveryWaitsForAnIdleForegroundTransition() = runTest {
        preferences.mutate { it.copy(playbackHandoffMode = PlaybackHandoffMode.SILENT) }
        val model = viewModel()
        target.state.value = PlayerState(isPlaying = true)
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(applied).isEmpty()
        assertThat(remote.handled).isEqualTo(0L)
        target.state.value = PlayerState()
        model.leaveForeground()
        model.enterForeground()
        runCurrent()
        assertThat(applied.single()).isEqualTo(remote.snapshot to false)
        assertThat(remote.handled).isEqualTo(remote.snapshot.revision)
        assertThat(model.offer.value).isNull()
        model.leaveForeground()
    }

    @Test
    fun aVisibleOfferExpiresWhenItsSourceResumesWithoutFetchingAnotherQueue() = runTest {
        val model = viewModel()
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNotNull()
        remote.snapshot = remote.snapshot.copy(revision = 2, state = SnapshotState.PLAYING)
        advanceTimeBy(1_001)
        assertThat(model.offer.value).isNull()
        assertThat(remote.reads).isEqualTo(1)
        assertThat(applied).isEmpty()
        model.leaveForeground()
    }

    @Test
    fun localPlaybackAndResumedOrPreviouslySeenPausesCannotBeTakenOver() = runTest {
        val model = viewModel()
        target.state.value = PlayerState(isPlaying = true)
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNull()
        model.leaveForeground()
        target.state.value = PlayerState()
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNotNull()
        remote.snapshot = remote.snapshot.copy(revision = 2, state = SnapshotState.PLAYING)
        assertThat(model.accept()?.await()).isFalse()
        assertThat(applied).isEmpty()
        model.leaveForeground()
        remote.snapshot = remote.snapshot.copy(revision = 3, state = SnapshotState.PAUSED)
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNull()
        model.leaveForeground()
    }

    @Test
    fun aPausedQueueEditInvalidatesAnInFlightSilentCheckWithoutNeedingAPlayEvent() = runTest {
        preferences.mutate { it.copy(playbackHandoffMode = PlaybackHandoffMode.SILENT) }
        val model = viewModel()
        val waiting = CompletableDeferred<Unit>()
        remote.delayResponse = waiting
        model.enterForeground()
        runCurrent()
        target.localPlaybackChanges.value++
        waiting.complete(Unit)
        runCurrent()
        assertThat(remote.reads).isEqualTo(1)
        assertThat(applied).isEmpty()
        assertThat(remote.handled).isEqualTo(0L)
        model.leaveForeground()
    }

    @Test
    fun changingPreferencesDismissesTheOfferWithoutStartingAnotherCheck() = runTest {
        val model = viewModel()
        model.enterForeground()
        runCurrent()
        preferences.mutate { it.copy(playbackHandoffMode = PlaybackHandoffMode.SILENT) }
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(applied).isEmpty()
        assertThat(remote.reads).isEqualTo(1)
        model.leaveForeground()
        remote.snapshot = remote.snapshot.copy(revision = 2, occurredAtEpochMillis = 3_000, pauseId = "pause-2")
        model.enterForeground()
        runCurrent()
        assertThat(applied.single()).isEqualTo(remote.snapshot to false)
        model.leaveForeground()
    }

    @Test
    fun responsesCannotSurviveAnAccountSwitchOrOverrideNewerLocalPlayback() = runTest {
        val model = viewModel()
        val waiting = CompletableDeferred<Unit>()
        remote.delayResponse = waiting
        model.enterForeground()
        runCurrent()
        remote.owner = remote.owner.copy(userId = "second")
        waiting.complete(Unit)
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(remote.handled).isEqualTo(0L)
        model.leaveForeground()
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNotNull()
        remote.markLocalEvent(remote.owner, 5_000)
        model.accept()
        runCurrent()
        assertThat(applied).isEmpty()
        model.leaveForeground()
    }

    @Test
    fun closingOrBackgroundingNeverAppliesTheQueue() = runTest {
        val model = viewModel()
        model.enterForeground()
        runCurrent()
        model.dismiss()
        model.accept()
        assertThat(model.offer.value).isNull()
        model.leaveForeground()
        remote.snapshot = remote.snapshot.copy(revision = 2)
        val waiting = CompletableDeferred<Unit>()
        remote.delayResponse = waiting
        model.enterForeground()
        runCurrent()
        model.leaveForeground()
        waiting.complete(Unit)
        runCurrent()
        assertThat(remote.handled).isEqualTo(1L)
        assertThat(model.offer.value).isNull()
        assertThat(applied).isEmpty()
    }

    private class HandoffSettings : AppSettingsRepository {
        override val settings = MutableStateFlow(AppSettings())

        override suspend fun update(settings: AppSettings) {
            this.settings.value = settings
        }

        override suspend fun mutate(transform: (AppSettings) -> AppSettings) = update(transform(settings.value))

        override suspend fun reset() = update(AppSettings())
    }

    private class Snapshots : PlaybackSnapshotRepository {
        var owner = SnapshotOwner("server", "first", "session", 1)
        var reads = 0
        var handled = 0L
        var handledPause: String? = null
        var claimed = false
        var localEvent = 0L
        var delayResponse: CompletableDeferred<Unit>? = null
        var snapshot = PlaybackSnapshot(
            revision = 1,
            sourcePlatform = "WINDOWS",
            queueId = "queue",
            tracks = List(2) { PlayerQueueItem("entry-$it", "A", "晴天", emptyList(), null, null, null, 220_000) },
            currentIndex = 1,
            positionMs = 155_000,
            occurredAtEpochMillis = 2_000,
            state = SnapshotState.PAUSED,
            pauseId = "pause-1",
        )

        override fun activeOwner() = owner

        override suspend fun latest(owner: SnapshotOwner): PlaybackSnapshot {
            reads++
            delayResponse?.await()
            return snapshot
        }

        override suspend fun confirm(owner: SnapshotOwner, snapshot: PlaybackSnapshot, claim: Boolean): Boolean {
            if (claimed ||
                owner != this.owner ||
                this.snapshot.state != SnapshotState.PAUSED ||
                snapshot.pauseId != this.snapshot.pauseId ||
                snapshot.revision != this.snapshot.revision
            ) {
                return false
            }
            claimed = claim
            return true
        }

        override suspend fun publish(owner: SnapshotOwner, snapshot: PlaybackSnapshotWrite): SnapshotWriteResult =
            error("Restoring a queue must not publish a playback event")

        override fun lastLocalEvent(owner: SnapshotOwner) = localEvent

        override fun latestRemoteEvent(owner: SnapshotOwner) = snapshot.occurredAtEpochMillis

        override fun markLocalEvent(owner: SnapshotOwner, occurredAtEpochMillis: Long) {
            localEvent = occurredAtEpochMillis
        }

        override fun handledRevision(owner: SnapshotOwner) = handled

        override fun handledPauseId(owner: SnapshotOwner) = handledPause

        override fun markHandled(owner: SnapshotOwner, revision: Long, pauseId: String) {
            handled = revision
            handledPause = pauseId
        }
    }
}
