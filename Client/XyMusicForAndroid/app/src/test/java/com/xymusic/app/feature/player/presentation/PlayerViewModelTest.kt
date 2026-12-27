package com.xymusic.app.feature.player.presentation

import app.cash.turbine.test
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.ArtistReference
import com.xymusic.app.core.model.media.Lyrics
import com.xymusic.app.core.model.media.LyricsFormat
import com.xymusic.app.core.model.media.LyricsTiming
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.model.media.TrackDetail
import com.xymusic.app.domain.artwork.ArtworkPaletteExtractor
import com.xymusic.app.domain.artwork.ArtworkPaletteUseCases
import com.xymusic.app.domain.settings.ActiveSecondaryLyricsTrack
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.domain.settings.ThemePreference
import com.xymusic.app.feature.catalog.domain.CatalogRepository
import com.xymusic.app.feature.catalog.domain.CatalogResult
import com.xymusic.app.feature.player.domain.LyricsSource
import com.xymusic.app.feature.player.domain.PlaybackQueueStore
import com.xymusic.app.feature.player.domain.PlaybackQueueUseCases
import com.xymusic.app.feature.player.domain.PlayerEvent
import com.xymusic.app.feature.player.domain.PlayerRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import com.xymusic.app.feature.player.domain.StoredPlaybackQueueItem
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerFailure
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.support.MainDispatcherRule
import kotlin.math.abs
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun bufferingToggleDelegatesToOnePlayerCommandWhileAudioIsNotPlaying() = runTest {
        val player = FakePlayerRepository(PlayerState(playbackState = PlaybackState.BUFFERING, isPlaying = false))
        val viewModel = createPlayerViewModel(player = player)

        viewModel.togglePlayback()
        runCurrent()

        assertThat(player.togglePlaybackCalls).isEqualTo(1)
    }

    @Test
    fun currentTrackRefreshesDetailAndPublishesLyrics() = runTest {
        val item = queueItem("track-1")
        val player =
            FakePlayerRepository(
                PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId),
            )
        val catalog = RefreshingCatalogRepository()
        val viewModel = createPlayerViewModel(player = player, lyricsSource = lyricsSource(catalog))
        backgroundScope.launch { viewModel.structuralUiState.collect() }

        advanceUntilIdle()

        assertThat(catalog.refreshedTrackIds).containsExactly("track-1")
        assertThat(
            viewModel.structuralUiState.value.lyrics
                .map(PlayerLyricLineUi::text),
        ).containsExactly("First line", "Second line")
        assertThat(viewModel.structuralUiState.value.synchronizedLyrics).isTrue()
    }

    @Test
    fun explicitWordTimingIsPublishedWithParsedWordSegments() = runTest {
        val item = queueItem("track-word")
        val player =
            FakePlayerRepository(
                PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId),
            )
        val viewModel =
            createPlayerViewModel(
                player = player,
                lyricsSource = lyricsSource(RefreshingCatalogRepository(wordLyrics = true)),
            )
        backgroundScope.launch { viewModel.structuralUiState.collect() }

        advanceUntilIdle()

        assertThat(viewModel.structuralUiState.value.lyricsTiming).isEqualTo(LyricsTiming.WORD)
        assertThat(viewModel.structuralUiState.value.lyrics.first().words)
            .containsExactly(
                PlayerLyricWordUi(0, "First ", endTimeMs = 500),
                PlayerLyricWordUi(500, "line", endTimeMs = 860),
            ).inOrder()
    }

    @Test
    fun changingOnlyTheServerOffsetRefreshesTheCurrentLyrics() = runTest {
        val item = queueItem("track-offset")
        val player = FakePlayerRepository(PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId))
        val catalog = RefreshingCatalogRepository(wordLyrics = true, offsetTenths = 5_008L)
        val viewModel = createPlayerViewModel(player = player, lyricsSource = lyricsSource(catalog))
        backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()

        val line = viewModel.structuralUiState.value.lyrics.first()
        assertThat(line.timeMs).isEqualTo(500_800L)
        assertThat(line.words.last().timeMs).isEqualTo(501_300L)

        catalog.offsetTenths = -1L
        viewModel.refreshLyrics()
        advanceUntilIdle()
        val updated = viewModel.structuralUiState.value.lyrics
        assertThat(updated.first().words.last().timeMs).isEqualTo(400L)
        assertThat(updated.last().timeMs).isEqualTo(9_900L)
    }

    @Test
    fun explicitRefreshReloadsLyricsForTheCurrentTrack() = runTest {
        val item = queueItem("track-refresh")
        val player =
            FakePlayerRepository(
                PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId),
            )
        val catalog = RefreshingCatalogRepository()
        val viewModel = createPlayerViewModel(player = player, lyricsSource = lyricsSource(catalog))
        backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.lyricsTiming).isEqualTo(LyricsTiming.LINE)

        catalog.wordLyrics = true
        viewModel.refreshLyrics()
        advanceUntilIdle()

        assertThat(catalog.refreshedTrackIds).containsExactly("track-refresh", "track-refresh").inOrder()
        assertThat(viewModel.structuralUiState.value.lyricsTiming).isEqualTo(LyricsTiming.WORD)
        assertThat(viewModel.structuralUiState.value.lyrics).isNotEmpty()
        assertThat(viewModel.structuralUiState.value.lyrics.all { line -> line.words.isNotEmpty() }).isTrue()
    }

    @Test
    fun cachedLyricsArePublishedWhileRefreshIsStillRunning() = runTest {
        val item = queueItem("track-1")
        val player =
            FakePlayerRepository(
                PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId),
            )
        val catalog = BlockingRefreshCatalogRepository("track-1")
        val viewModel = createPlayerViewModel(player = player, lyricsSource = lyricsSource(catalog))
        backgroundScope.launch { viewModel.structuralUiState.collect() }

        runCurrent()

        assertThat(catalog.refreshStarted.isCompleted).isTrue()
        assertThat(
            viewModel.structuralUiState.value.lyrics
                .map(PlayerLyricLineUi::text),
        ).containsExactly("Cached line")
        catalog.allowRefreshToFinish.complete(Unit)
    }

    @Test
    fun switchingTracksNeverPairsTheNewPlayerWithThePreviousTracksLyrics() = runTest {
        val first = queueItem("track-first")
        val second = queueItem("track-second")
        val secondLyrics = MutableStateFlow<Lyrics?>(null)
        val player =
            FakePlayerRepository(
                PlayerState(
                    queue = listOf(first, second),
                    currentQueueItemId = first.queueItemId,
                ),
            )
        val source = object : LyricsSource {
            override fun observe(trackId: String): Flow<Lyrics?> = if (trackId == first.trackId) {
                flowOf(
                    Lyrics(
                        id = "lyrics-first",
                        trackId = first.trackId,
                        language = "und",
                        format = LyricsFormat.PLAIN,
                        timing = LyricsTiming.LINE,
                        offsetTenths = 0L,
                        content = "First track lyric",
                        trackVersion = 1,
                        updatedAtEpochMillis = 1,
                    ),
                )
            } else {
                secondLyrics
            }

            override suspend fun refresh(trackId: String) = Unit
        }
        val viewModel = createPlayerViewModel(player = player, lyricsSource = source)
        backgroundScope.launch { viewModel.structuralUiState.collect() }

        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.lyrics.single().text).isEqualTo("First track lyric")

        player.switchCurrent(second.queueItemId)
        runCurrent()
        assertThat(viewModel.structuralUiState.value.lyrics).isEmpty()

        secondLyrics.value = Lyrics(
            id = "lyrics-second",
            trackId = second.trackId,
            language = "und",
            format = LyricsFormat.PLAIN,
            timing = LyricsTiming.LINE,
            offsetTenths = 0L,
            content = "Second track lyric",
            trackVersion = 1,
            updatedAtEpochMillis = 1,
        )
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.lyrics.single().text).isEqualTo("Second track lyric")
    }

    @Test
    fun positionUpdatesReuseParsedLyrics() = runTest {
        val item = queueItem("track-1")
        val player =
            FakePlayerRepository(
                PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId),
            )
        val catalog = RefreshingCatalogRepository()
        val viewModel = createPlayerViewModel(player = player, lyricsSource = lyricsSource(catalog))
        backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()
        val parsedLyrics = viewModel.structuralUiState.value.lyrics

        player.updatePosition(15_000)
        advanceUntilIdle()

        assertThat(viewModel.structuralUiState.value.lyrics).isSameInstanceAs(parsedLyrics)
        assertThat(player.state.value.positionMs).isEqualTo(15_000)
    }

    @Test
    fun structuralUiStateDoesNotEmitForPositionOnlySamples() = runTest {
        val player = FakePlayerRepository(PlayerState(positionMs = 1_000))
        val viewModel = createPlayerViewModel(player = player)
        val emissions = mutableListOf<PlayerUiState>()
        backgroundScope.launch {
            viewModel.structuralUiState.collect { emissions += it }
        }

        advanceUntilIdle()
        emissions.clear()
        player.updatePosition(2_000)
        advanceUntilIdle()

        assertThat(emissions).isEmpty()
    }

    @Test
    fun playbackSpeedIsForwardedToPlayerRepository() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val viewModel = createPlayerViewModel(player = player)

        viewModel.setPlaybackSpeed(1.5f)
        advanceUntilIdle()

        assertThat(player.lastPlaybackSpeed).isEqualTo(1.5f)
    }

    @Test
    fun playbackModeCyclesThroughRepeatAllRepeatOneAndShuffle() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val viewModel = createPlayerViewModel(player = player)
        backgroundScope.launch { viewModel.structuralUiState.collect() }
        runCurrent()

        assertThat(player.state.value.shuffleEnabled).isFalse()
        assertThat(player.state.value.repeatMode).isEqualTo(RepeatMode.ALL)

        viewModel.cyclePlaybackMode()
        advanceUntilIdle()
        assertThat(player.state.value.shuffleEnabled).isFalse()
        assertThat(player.state.value.repeatMode).isEqualTo(RepeatMode.ONE)

        viewModel.cyclePlaybackMode()
        advanceUntilIdle()
        assertThat(player.state.value.shuffleEnabled).isTrue()
        assertThat(player.state.value.repeatMode).isEqualTo(RepeatMode.ALL)

        viewModel.cyclePlaybackMode()
        advanceUntilIdle()
        assertThat(player.state.value.shuffleEnabled).isFalse()
        assertThat(player.state.value.repeatMode).isEqualTo(RepeatMode.ALL)
    }

    @Test
    fun sleepTimerUsesRepositoryStateAcrossViewModelRecreation() = runTest {
        val player = FakePlayerRepository(PlayerState(isPlaying = true))
        val firstViewModel = createPlayerViewModel(player = player)
        backgroundScope.launch { firstViewModel.structuralUiState.collect() }

        firstViewModel.setSleepTimer(15)
        advanceUntilIdle()

        assertThat(player.sleepTimerRequests).containsExactly(15 * 60_000L)
        assertThat(firstViewModel.structuralUiState.value.sleepTimerRemainingMs)
            .isEqualTo(15 * 60_000L)

        val recreatedViewModel = createPlayerViewModel(player = player)
        backgroundScope.launch { recreatedViewModel.structuralUiState.collect() }
        advanceUntilIdle()

        assertThat(recreatedViewModel.structuralUiState.value.sleepTimerRemainingMs)
            .isEqualTo(15 * 60_000L)

        recreatedViewModel.setSleepTimer(null)
        advanceUntilIdle()

        assertThat(player.sleepTimerRequests)
            .containsExactlyElementsIn(listOf(15 * 60_000L, null))
            .inOrder()
        assertThat(recreatedViewModel.structuralUiState.value.sleepTimerRemainingMs).isNull()
    }

    @Test
    fun playbackFailuresPublishSpecificMessagesWithoutRepeatingForStateUpdates() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val viewModel = createPlayerViewModel(player = player)

        viewModel.effects.test {
            player.updateFailure(PlayerFailure.ConnectionUnavailable)
            advanceTimeBy(PLAYER_FAILURE_MESSAGE_DELAY_MS)
            runCurrent()
            assertThat(awaitItem())
                .isEqualTo(PlayerUiEffect.ShowMessage(R.string.player_connection_unavailable))
            player.updatePosition(1_000)
            expectNoEvents()

            player.updateFailure(null)
            runCurrent()
            player.updateFailure(PlayerFailure.InvalidQueue)
            advanceTimeBy(PLAYER_FAILURE_MESSAGE_DELAY_MS)
            runCurrent()
            assertThat(awaitItem())
                .isEqualTo(PlayerUiEffect.ShowMessage(R.string.player_invalid_queue))

            player.updateFailure(null)
            runCurrent()
            player.updateFailure(PlayerFailure.PlaybackUnavailable)
            advanceTimeBy(PLAYER_FAILURE_MESSAGE_DELAY_MS)
            runCurrent()
            assertThat(awaitItem())
                .isEqualTo(PlayerUiEffect.ShowMessage(R.string.player_playback_unavailable))

            player.updateFailure(null)
            runCurrent()
            player.updateFailure(PlayerFailure.Unexpected("ERROR_CODE_DECODING_FAILED"))
            advanceTimeBy(PLAYER_FAILURE_MESSAGE_DELAY_MS)
            runCurrent()
            assertThat(awaitItem())
                .isEqualTo(PlayerUiEffect.ShowMessage(R.string.player_playback_failed))
        }
    }

    @Test
    fun recoveredTransientFailureDoesNotPublishAStaleErrorMessage() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val viewModel = createPlayerViewModel(player = player)

        viewModel.effects.test {
            player.updateFailure(PlayerFailure.Unexpected("ERROR_CODE_DECODING_FAILED"))
            runCurrent()
            player.updateFailure(null)
            advanceTimeBy(PLAYER_FAILURE_MESSAGE_DELAY_MS)
            runCurrent()

            expectNoEvents()
        }
    }

    @Test
    fun backdropPathChangesOnEveryTrackSwitchAndStaysStableAcrossPauseOrResubscription() = runTest {
        val first = queueItem("track-1")
        val second = queueItem("track-2")
        val duplicateOfSecond = second.copy(queueItemId = "queue-track-2-second-entry")
        val player =
            FakePlayerRepository(
                PlayerState(
                    queue = listOf(first, second, duplicateOfSecond),
                    currentQueueItemId = first.queueItemId,
                    isPlaying = true,
                    playWhenReady = true,
                ),
            )
        val settings = FakeAppSettingsRepository()
        val viewModel = createPlayerViewModel(player = player, settingsRepository = settings)

        val firstSubscription = backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()
        val firstPath = viewModel.structuralUiState.value.backdropPath
        assertThat(viewModel.structuralUiState.value.playerBarBackdropEnabled).isFalse()
        settings.mutate { it.copy(playerBarBackdropEnabled = true) }
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.playerBarBackdropEnabled).isTrue()
        assertThat(viewModel.structuralUiState.value.backdropPath).isEqualTo(firstPath)
        PlayerBackdropMode.entries.forEach { mode ->
            settings.mutate { it.copy(playerBackdropMode = mode) }
            advanceUntilIdle()
            assertThat(viewModel.structuralUiState.value.backdropMode).isEqualTo(mode)
            assertThat(viewModel.structuralUiState.value.backdropPath).isEqualTo(firstPath)
        }

        // Playback mode and position changes on the same track must not re-randomize the backdrop path.
        viewModel.cyclePlaybackMode()
        player.updatePosition(12_000L)
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.backdropPath).isEqualTo(firstPath)

        // Unsubscribing past WhileSubscribed timeout and re-collecting on the same track keeps the exact same path.
        firstSubscription.cancel()
        advanceTimeBy(6_000L)
        val secondSubscription = backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.backdropPath).isEqualTo(firstPath)

        // Switching to a new track immediately computes a fresh rotated backdrop path.
        player.switchCurrent(second.queueItemId)
        advanceUntilIdle()
        val secondPath = viewModel.structuralUiState.value.backdropPath
        assertThat(secondPath).isNotEqualTo(firstPath)
        assertThat(abs(shortestBackdropAngleDelta(firstPath.angleDeg, secondPath.angleDeg))).isAtLeast(85f)

        // Switching to another queue occurrence (even same track/artwork) also computes a fresh rotated path.
        player.switchCurrent(duplicateOfSecond.queueItemId)
        advanceUntilIdle()
        val thirdPath = viewModel.structuralUiState.value.backdropPath
        assertThat(thirdPath).isNotEqualTo(secondPath)
        assertThat(abs(shortestBackdropAngleDelta(secondPath.angleDeg, thirdPath.angleDeg))).isAtLeast(85f)

        secondSubscription.cancel()
    }

    @Test
    fun secondaryLyricsModePersistsAcrossViewModelRecreationAndCyclesByAvailableTracks() = runTest {
        val item = queueItem("track-yue")
        val player =
            FakePlayerRepository(
                PlayerState(
                    queue = listOf(item),
                    currentQueueItemId = item.queueItemId,
                ),
            )
        val catalogRepository =
            RefreshingCatalogRepository(
                romanization = "[00:00.00]jat hang\n[00:10.00]ji hang",
            )
        val settingsRepository = FakeAppSettingsRepository()
        val firstViewModel =
            createPlayerViewModel(
                player = player,
                lyricsSource = lyricsSource(catalogRepository),
                settingsRepository = settingsRepository,
            )
        val firstSubscription = backgroundScope.launch { firstViewModel.structuralUiState.collect() }
        advanceUntilIdle()

        // Default TRANSLATION mode automatically falls back to ROMANIZATION on Cantonese tracks.
        assertThat(firstViewModel.structuralUiState.value.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.TRANSLATION)
        assertThat(firstViewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)
        assertThat(firstViewModel.structuralUiState.value.showLyricsTranslationButton).isTrue()

        // Single-track Cantonese song toggles directly OFF, then back to ROMANIZATION.
        firstViewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(settingsRepository.current.secondaryLyricsMode).isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(firstViewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)
        assertThat(firstViewModel.structuralUiState.value.showLyricsTranslationButton).isTrue()
        firstSubscription.cancel()

        val recreatedViewModel =
            createPlayerViewModel(
                player = player,
                lyricsSource = lyricsSource(catalogRepository),
                settingsRepository = settingsRepository,
            )
        val secondSubscription = backgroundScope.launch { recreatedViewModel.structuralUiState.collect() }
        advanceUntilIdle()
        assertThat(recreatedViewModel.structuralUiState.value.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(recreatedViewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)

        recreatedViewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)
        assertThat(recreatedViewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)

        settingsRepository.mutate {
            it.copy(
                secondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
                showPlayerLyricsTranslationButton = false,
            )
        }
        advanceUntilIdle()
        assertThat(recreatedViewModel.structuralUiState.value.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.TRANSLATION)
        assertThat(recreatedViewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)
        assertThat(recreatedViewModel.structuralUiState.value.showLyricsTranslationButton).isFalse()
        secondSubscription.cancel()
    }

    @Test
    fun dualTrackLyricsShortcutCyclesTranslationRomanizationAndOff() = runTest {
        val item = queueItem("track-ja")
        val player =
            FakePlayerRepository(
                PlayerState(
                    queue = listOf(item),
                    currentQueueItemId = item.queueItemId,
                ),
            )
        val catalogRepository =
            RefreshingCatalogRepository(
                translation = "[00:00.00]第一行\n[00:10.00]第二行",
                romanization = "[00:00.00]dai ichi gyou\n[00:10.00]dai ni gyou",
            )
        val settingsRepository = FakeAppSettingsRepository()
        val viewModel =
            createPlayerViewModel(
                player = player,
                lyricsSource = lyricsSource(catalogRepository),
                settingsRepository = settingsRepository,
            )
        val subscription = backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()

        assertThat(viewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.TRANSLATION)

        viewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.ROMANIZATION)
        assertThat(viewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.ROMANIZATION)

        viewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.OFF)
        assertThat(viewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)

        viewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(settingsRepository.current.secondaryLyricsMode)
            .isEqualTo(SecondaryLyricsMode.TRANSLATION)
        assertThat(viewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.TRANSLATION)
        subscription.cancel()
    }

    @Test
    fun lyricsSizeChangesReuseParsedLinesAndStayIndependentOfTranslation() = runTest {
        val item = queueItem("track-1")
        val player = FakePlayerRepository(PlayerState(queue = listOf(item), currentQueueItemId = item.queueItemId))
        val catalog = RefreshingCatalogRepository(translation = "[00:00.00]第一行\n[00:10.00]第二行")
        val settings = FakeAppSettingsRepository(AppSettings(lyricsFontScalePercent = 90))
        val viewModel = createPlayerViewModel(player, lyricsSource(catalog), settings)
        backgroundScope.launch { viewModel.structuralUiState.collect() }
        advanceUntilIdle()

        val initial = viewModel.structuralUiState.value
        assertThat(initial.lyricsFontScalePercent).isEqualTo(90)
        assertThat(initial.activeSecondaryLyricsTrack).isEqualTo(ActiveSecondaryLyricsTrack.TRANSLATION)

        settings.mutate { it.copy(lyricsFontScalePercent = 125) }
        advanceUntilIdle()

        val resized = viewModel.structuralUiState.value
        assertThat(resized).isEqualTo(initial.copy(lyricsFontScalePercent = 125))
        assertThat(resized.lyrics).isSameInstanceAs(initial.lyrics)
        assertThat(catalog.refreshedTrackIds).containsExactly(item.trackId)

        viewModel.toggleLyricsTranslation()
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.activeSecondaryLyricsTrack)
            .isEqualTo(ActiveSecondaryLyricsTrack.NONE)
        assertThat(viewModel.structuralUiState.value.lyricsFontScalePercent).isEqualTo(125)
        assertThat(settings.current.lyricsFontScalePercent).isEqualTo(125)

        settings.reset()
        advanceUntilIdle()
        assertThat(viewModel.structuralUiState.value.lyricsFontScalePercent)
            .isEqualTo(AppSettings.DEFAULT_LYRICS_FONT_SCALE_PERCENT)
    }

    @Test
    fun unrelatedSettingsChangesDoNotEmitRedundantStructuralUiState() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val settingsRepository = FakeAppSettingsRepository()
        val viewModel = createPlayerViewModel(player = player, settingsRepository = settingsRepository)
        val emissions = mutableListOf<PlayerUiState>()
        val subscription = backgroundScope.launch {
            viewModel.structuralUiState.collect { emissions += it }
        }
        advanceUntilIdle()
        emissions.clear()

        settingsRepository.mutate {
            it.copy(
                theme = ThemePreference.DARK,
                cacheLimitMiB = 2_048,
            )
        }
        advanceUntilIdle()

        assertThat(emissions).isEmpty()
        subscription.cancel()
    }

    @Test
    fun toggleLyricsTranslationFailureEmitsSaveFailedMessage() = runTest {
        val player = FakePlayerRepository(PlayerState())
        val settingsRepository = FakeAppSettingsRepository().apply {
            mutateFailure = IllegalStateException("disk full")
        }
        val viewModel = createPlayerViewModel(player = player, settingsRepository = settingsRepository)

        viewModel.effects.test {
            viewModel.toggleLyricsTranslation()
            advanceUntilIdle()

            assertThat(awaitItem()).isEqualTo(
                PlayerUiEffect.ShowMessage(R.string.settings_save_failed),
            )
        }
    }

    private fun createPlayerViewModel(
        player: FakePlayerRepository,
        lyricsSource: LyricsSource = lyricsSource(RefreshingCatalogRepository()),
        settingsRepository: FakeAppSettingsRepository = FakeAppSettingsRepository(),
    ) = PlayerViewModel(
        playerUseCases = PlayerUseCases(player),
        artworkPalettes = ArtworkPaletteUseCases(ArtworkPaletteExtractor { _, _ -> null }, mainDispatcherRule.dispatcher),
        lyricsSource = lyricsSource,
        playbackQueueUseCases = PlaybackQueueUseCases(EmptyPlaybackQueueStore),
        appSettingsUseCases = AppSettingsUseCases(settingsRepository),
        defaultDispatcher = mainDispatcherRule.dispatcher,
    )

    private fun queueItem(trackId: String) = PlayerQueueItem(
        queueItemId = "queue-$trackId",
        trackId = trackId,
        title = "Track",
        artistNames = listOf("Artist"),
        albumTitle = null,
        artworkUrl = null,
        artworkCacheKey = null,
        durationMs = 60_000,
    )
}

private fun lyricsSource(repository: CatalogRepository): LyricsSource = object : LyricsSource {
    override fun observe(trackId: String): Flow<Lyrics?> =
        repository.observeTrack(trackId).map { detail -> detail?.lyrics?.singleOrNull() }

    override suspend fun refresh(trackId: String) {
        repository.refreshTrack(trackId)
    }
}

private object EmptyPlaybackQueueStore : PlaybackQueueStore {
    override fun observe(): Flow<List<StoredPlaybackQueueItem>> = flowOf(emptyList())

    override suspend fun hasItems(): Boolean = false

    override suspend fun replace(ownerUserId: String, items: List<StoredPlaybackQueueItem>): PlayerResult<Unit> =
        PlayerResult.Success(Unit)

    override suspend fun updatePosition(
        ownerUserId: String,
        queueItemId: String,
        positionMs: Long,
    ): PlayerResult<Unit> = PlayerResult.Success(Unit)

    override suspend fun setCurrent(ownerUserId: String, queueItemId: String, positionMs: Long): PlayerResult<Unit> =
        PlayerResult.Success(Unit)

    override suspend fun clear(ownerUserId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)
}

private class RefreshingCatalogRepository(
    var wordLyrics: Boolean = false,
    var translation: String? = null,
    var romanization: String? = null,
    var offsetTenths: Long = 0L,
) : CatalogRepository {
    private val details = mutableMapOf<String, MutableStateFlow<TrackDetail?>>()
    val refreshedTrackIds = mutableListOf<String>()

    override fun observeTrack(trackId: String): Flow<TrackDetail?> =
        details.getOrPut(trackId) { MutableStateFlow(null) }

    override suspend fun refreshTrack(trackId: String): CatalogResult<Unit> {
        refreshedTrackIds += trackId
        details.getOrPut(trackId) { MutableStateFlow(null) }.value =
            TrackDetail(
                track =
                Track(
                    id = trackId,
                    title = "Track",
                    artists = listOf(ArtistReference("artist-1", "Artist")),
                    album = null,
                    artwork = null,
                    durationMs = 60_000,
                    trackNumber = 1,
                    discNumber = 1,
                    publishedAtEpochMillis = 1,
                ),
                lyrics = listOf(
                    Lyrics(
                        id = "lyrics-1",
                        trackId = trackId,
                        language = "und",
                        format = LyricsFormat.LRC,
                        timing = if (wordLyrics) LyricsTiming.WORD else LyricsTiming.LINE,
                        offsetTenths = offsetTenths,
                        content =
                        if (wordLyrics) {
                            "[00:00.00]<00:00.00>First <00:00.50>line\n[00:10.00]<00:10.00>Second <00:10.50>line"
                        } else {
                            "[00:00.00]First line\n[00:10.00]Second line"
                        },
                        translation = translation,
                        romanization = romanization,
                        trackVersion = 1,
                        updatedAtEpochMillis = 1,
                    ),
                ),
            )
        return CatalogResult.Success(Unit)
    }

    override suspend fun randomAlbums(limit: Int): CatalogResult<List<Album>> = CatalogResult.Success(emptyList())

    override suspend fun randomTracks(limit: Int): CatalogResult<List<Track>> = CatalogResult.Success(emptyList())

    override suspend fun albumTracks(albumId: String): CatalogResult<List<Track>> = CatalogResult.Success(emptyList())

    override fun observeArtist(artistId: String): Flow<Artist?> = flowOf(null)

    override fun observeAlbum(albumId: String): Flow<Album?> = flowOf(null)

    override suspend fun refreshArtist(artistId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)

    override suspend fun refreshAlbum(albumId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)
}

private class BlockingRefreshCatalogRepository(trackId: String) : CatalogRepository {
    val refreshStarted = CompletableDeferred<Unit>()
    val allowRefreshToFinish = CompletableDeferred<Unit>()
    private val detail =
        MutableStateFlow(
            TrackDetail(
                track =
                Track(
                    id = trackId,
                    title = "Track",
                    artists = listOf(ArtistReference("artist-1", "Artist")),
                    album = null,
                    artwork = null,
                    durationMs = 60_000,
                    trackNumber = 1,
                    discNumber = 1,
                    publishedAtEpochMillis = 1,
                ),
                lyrics =
                listOf(
                    Lyrics(
                        id = "lyrics-cached",
                        trackId = trackId,
                        language = "und",
                        format = LyricsFormat.PLAIN,
                        timing = LyricsTiming.LINE,
                        offsetTenths = 0L,
                        content = "Cached line",
                        trackVersion = 1,
                        updatedAtEpochMillis = 1,
                    ),
                ),
            ),
        )

    override fun observeTrack(trackId: String): Flow<TrackDetail?> = detail

    override suspend fun refreshTrack(trackId: String): CatalogResult<Unit> {
        refreshStarted.complete(Unit)
        allowRefreshToFinish.await()
        return CatalogResult.Success(Unit)
    }

    override suspend fun randomAlbums(limit: Int): CatalogResult<List<Album>> = CatalogResult.Success(emptyList())

    override suspend fun randomTracks(limit: Int): CatalogResult<List<Track>> = CatalogResult.Success(emptyList())

    override suspend fun albumTracks(albumId: String): CatalogResult<List<Track>> = CatalogResult.Success(emptyList())

    override fun observeArtist(artistId: String): Flow<Artist?> = flowOf(null)

    override fun observeAlbum(albumId: String): Flow<Album?> = flowOf(null)

    override suspend fun refreshArtist(artistId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)

    override suspend fun refreshAlbum(albumId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)
}

private class FakePlayerRepository(initialState: PlayerState) : PlayerRepository {
    private val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<PlayerState> = mutableState
    private val mutableEvents = MutableSharedFlow<PlayerEvent>(extraBufferCapacity = 1)
    override val events: Flow<PlayerEvent> = mutableEvents
    var lastPlaybackSpeed: Float? = null
    var togglePlaybackCalls = 0
    val sleepTimerRequests = mutableListOf<Long?>()

    override suspend fun connect(): PlayerResult<Unit> = success()

    override suspend fun disconnect() = Unit

    override suspend fun setQueue(
        items: List<PlayerQueueItem>,
        startQueueItemId: String?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): PlayerResult<Unit> = success()

    override suspend fun addToQueue(items: List<PlayerQueueItem>): PlayerResult<Unit> = success()

    override suspend fun removeFromQueue(queueItemId: String): PlayerResult<Unit> = success()

    override suspend fun moveQueueItem(queueItemId: String, newIndex: Int): PlayerResult<Unit> = success()

    override suspend fun clearQueue(): PlayerResult<Unit> = success()

    override suspend fun play(): PlayerResult<Unit> = success()

    override suspend fun pause(): PlayerResult<Unit> = success()

    override suspend fun togglePlayback(): PlayerResult<Unit> {
        togglePlaybackCalls++
        return success()
    }

    override suspend fun seekTo(positionMs: Long): PlayerResult<Unit> = success()

    override suspend fun seekToQueueItem(queueItemId: String, positionMs: Long): PlayerResult<Unit> = success()

    override suspend fun skipToNext(): PlayerResult<Unit> = success()

    override suspend fun skipToPrevious(): PlayerResult<Unit> = success()

    override suspend fun setRepeatMode(mode: RepeatMode): PlayerResult<Unit> {
        mutableState.value = mutableState.value.copy(repeatMode = mode)
        return success()
    }

    override suspend fun setShuffleEnabled(enabled: Boolean): PlayerResult<Unit> {
        mutableState.value = mutableState.value.copy(shuffleEnabled = enabled)
        return success()
    }

    override suspend fun setPlaybackSpeed(speed: Float): PlayerResult<Unit> {
        lastPlaybackSpeed = speed
        return success()
    }

    override suspend fun setSleepTimer(durationMs: Long?): PlayerResult<Unit> {
        sleepTimerRequests += durationMs
        mutableState.value = mutableState.value.copy(sleepTimerRemainingMs = durationMs)
        return success()
    }

    fun updatePosition(positionMs: Long) {
        mutableState.value = mutableState.value.copy(positionMs = positionMs)
    }

    fun switchCurrent(queueItemId: String) {
        mutableState.value = mutableState.value.copy(
            currentQueueItemId = queueItemId,
            positionMs = 0L,
        )
    }

    fun updateFailure(failure: PlayerFailure?) {
        mutableState.value = mutableState.value.copy(failure = failure)
    }

    fun emit(event: PlayerEvent) {
        check(mutableEvents.tryEmit(event))
    }

    private fun success(): PlayerResult<Unit> = PlayerResult.Success(Unit)
}

private class FakeAppSettingsRepository(initialSettings: AppSettings = AppSettings()) : AppSettingsRepository {
    private val state = MutableStateFlow(initialSettings)
    override val settings: Flow<AppSettings> = state
    val current: AppSettings
        get() = state.value
    var mutateFailure: Throwable? = null

    override suspend fun update(settings: AppSettings) {
        state.value = settings
    }

    override suspend fun mutate(transform: (AppSettings) -> AppSettings) {
        mutateFailure?.let { throw it }
        state.value = transform(state.value)
    }

    override suspend fun reset() {
        state.value = AppSettings()
    }
}
