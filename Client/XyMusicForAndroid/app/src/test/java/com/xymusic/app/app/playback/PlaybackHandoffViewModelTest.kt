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
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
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
    private var busy = false
    private val target = object : PlaybackSnapshotTarget {
        override val localPlaybackChanges = MutableStateFlow(0L)

        override suspend fun applySnapshot(
            snapshot: PlaybackSnapshot,
            playWhenReady: Boolean,
            stillCurrent: () -> Boolean,
        ): Boolean {
            val canApply = stillCurrent() && (playWhenReady || !busy)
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
        remote.snapshot = remote.snapshot.copy(revision = 2, completed = true)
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
        busy = true
        model.enterForeground()
        runCurrent()
        assertThat(model.offer.value).isNull()
        assertThat(applied).isEmpty()
        assertThat(remote.handled).isEqualTo(0L)
        busy = false
        model.leaveForeground()
        model.enterForeground()
        runCurrent()
        assertThat(applied.single()).isEqualTo(remote.snapshot to false)
        assertThat(remote.handled).isEqualTo(remote.snapshot.revision)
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
        remote.snapshot = remote.snapshot.copy(revision = 2, occurredAtEpochMillis = 3_000)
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
            completed = false,
        )

        override fun activeOwner() = owner

        override suspend fun latest(owner: SnapshotOwner): PlaybackSnapshot {
            reads++
            delayResponse?.await()
            return snapshot
        }

        override suspend fun publish(owner: SnapshotOwner, snapshot: PlaybackSnapshotWrite): SnapshotWriteResult =
            error("Restoring a queue must not publish a playback event")

        override fun lastLocalEvent(owner: SnapshotOwner) = localEvent

        override fun latestRemoteEvent(owner: SnapshotOwner) = snapshot.occurredAtEpochMillis

        override fun markLocalEvent(owner: SnapshotOwner, occurredAtEpochMillis: Long) {
            localEvent = occurredAtEpochMillis
        }

        override fun handledRevision(owner: SnapshotOwner) = handled

        override fun markHandled(owner: SnapshotOwner, revision: Long) {
            handled = revision
        }
    }
}
