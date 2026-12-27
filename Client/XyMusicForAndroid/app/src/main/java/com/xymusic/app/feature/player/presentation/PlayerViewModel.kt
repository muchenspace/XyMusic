package com.xymusic.app.feature.player.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.common.runCatchingPreservingCancellation
import com.xymusic.app.core.model.media.Lyrics
import com.xymusic.app.core.model.media.LyricsFormat
import com.xymusic.app.core.model.media.LyricsTiming
import com.xymusic.app.domain.artwork.ArtworkPaletteUseCases
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.domain.settings.PlayerBackdropMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.feature.player.domain.LyricsSource
import com.xymusic.app.feature.player.domain.PlaybackQueueUseCases
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import com.xymusic.app.feature.player.domain.model.PlayerFailure
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

@HiltViewModel
@OptIn(ExperimentalCoroutinesApi::class)
class PlayerViewModel
@Inject
constructor(
    private val playerUseCases: PlayerUseCases,
    internal val artworkPalettes: ArtworkPaletteUseCases,
    private val lyricsSource: LyricsSource,
    private val playbackQueueUseCases: PlaybackQueueUseCases,
    private val appSettingsUseCases: AppSettingsUseCases,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val mutableEffects = MutableSharedFlow<PlayerUiEffect>(extraBufferCapacity = 1)
    private val lyricsRefreshMutex = Mutex()
    private val playbackSessionStarted = java.util.concurrent.atomic.AtomicBoolean(false)
    private val backdropPathTracker = PlayerBackdropPathTracker()
    val effects = mutableEffects.asSharedFlow()

    private val selectedLyrics =
        playerUseCases.state
            .map { state -> state.currentItem?.trackId }
            .distinctUntilChanged()
            .flatMapLatest { trackId ->
                if (trackId == null) {
                    flowOf(null)
                } else {
                    flow<Lyrics?> {
                        coroutineScope {
                            launch {
                                runCatchingPreservingCancellation {
                                    refreshLyricsForTrack(trackId)
                                }
                            }
                            this@flow.emitAll(
                                lyricsSource.observe(trackId),
                            )
                        }
                    }
                }
            }

    private val parsedLyrics =
        selectedLyrics
            .map { lyrics ->
                lyrics?.let {
                    SelectedLyricsContent(
                        trackId = it.trackId,
                        language = it.language,
                        format = it.format,
                        timing = it.timing,
                        offsetTenths = it.offsetTenths,
                        content = it.content,
                        translation = it.translation,
                        romanization = it.romanization,
                    )
                }
            }.distinctUntilChanged()
            .mapLatest { lyrics ->
                withContext(defaultDispatcher) {
                    lyrics?.let {
                        ParsedLyricsForTrack(
                            trackId = it.trackId,
                            lyrics = runCatchingPreservingCancellation {
                                parsePlayerLyrics(
                                    content = it.content,
                                    format = it.format,
                                    timing = it.timing,
                                    offsetTenths = it.offsetTenths,
                                    language = it.language,
                                    translation = it.translation,
                                    romanization = it.romanization,
                                )
                            }.getOrDefault(ParsedPlayerLyrics.Empty),
                        )
                    } ?: ParsedLyricsForTrack.Empty
                }
            }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = ParsedLyricsForTrack.Empty,
            )

    private val structuralPlayerState =
        playerUseCases.state
            .distinctUntilChanged { previous, current ->
                previous.isStructurallyEqualTo(current)
            }.map(PlayerState::withoutPlaybackPosition)

    private val playerDisplaySettings =
        appSettingsUseCases.settings
            .map { settings ->
                PlayerDisplaySettings(
                    backdropMode = settings.playerBackdropMode,
                    playerBarBackdropEnabled = settings.playerBarBackdropEnabled,
                    secondaryLyricsMode = settings.secondaryLyricsMode,
                    showPlayerLyricsTranslationButton = settings.showPlayerLyricsTranslationButton,
                    lyricsFontScalePercent = settings.lyricsFontScalePercent,
                )
            }.distinctUntilChanged()

    /**
     * State consumed by the composed player tree. It is built from the
     * position-free player projection, so position samples never rebuild the
     * lyrics/UI state pipeline or compare the complete PlayerUiState.
     */
    val structuralUiState =
        combine(
            structuralPlayerState,
            parsedLyrics,
            playerDisplaySettings,
        ) { player, lyrics, displaySettings ->
            buildPlayerUiState(player, lyrics, displaySettings, backdropPathTracker)
        }
            .stateIn(
                scope = viewModelScope,
                started = SharingStarted.WhileSubscribed(5_000),
                initialValue = buildPlayerUiState(
                    playerUseCases.state.value.withoutPlaybackPosition(),
                    parsedLyrics.value,
                    PlayerDisplaySettings(),
                    backdropPathTracker,
                ),
            )

    /** The source for the single frame-clock playback position projection. */
    val playbackState = playerUseCases.state

    init {
        viewModelScope.launch {
            playerUseCases.state
                .map { state -> state.failure }
                .distinctUntilChanged()
                .mapLatest { failure ->
                    if (failure != null) delay(PLAYER_FAILURE_MESSAGE_DELAY_MS)
                    failure
                }
                .filterNotNull()
                .collect { failure ->
                    mutableEffects.emit(PlayerUiEffect.ShowMessage(failure.messageRes()))
                }
        }
    }

    /**
     * Starts the playback service when the persisted queue is non-empty. Connecting
     * builds PlaybackService, ExoPlayer and the media session on the main thread, so
     * callers defer this past the first drawn frame to keep it out of the cold-start
     * window. Idempotent.
     */
    fun startPlaybackSession() {
        if (!playbackSessionStarted.compareAndSet(false, true)) return
        viewModelScope.launch {
            if (playbackQueueUseCases.hasItems()) playerUseCases.connect()
        }
    }

    fun togglePlayback() {
        execute { playerUseCases.togglePlayback() }
    }

    fun seekTo(positionMs: Long) {
        execute { playerUseCases.seekTo(positionMs.coerceAtLeast(0)) }
    }

    fun skipToPrevious() {
        execute { playerUseCases.skipToPrevious() }
    }

    fun skipToNext() {
        execute { playerUseCases.skipToNext() }
    }

    fun cyclePlaybackMode() {
        val nextMode = playerUseCases.state.value.nextPlaybackMode()
        execute { setPlaybackMode(nextMode) }
    }

    fun setPlaybackSpeed(speed: Float) {
        execute { playerUseCases.setPlaybackSpeed(speed) }
    }

    fun setSleepTimer(minutes: Int?) {
        val durationMs =
            minutes?.let {
                require(it > 0) { "Sleep timer duration must be positive" }
                it * 60_000L
            }
        execute { playerUseCases.setSleepTimer(durationMs) }
    }

    fun selectQueueItem(queueItemId: String) {
        execute { playerUseCases.seekToQueueItem(queueItemId) }
    }

    fun removeQueueItem(queueItemId: String) {
        execute { playerUseCases.removeFromQueue(queueItemId) }
    }

    fun moveQueueItem(queueItemId: String, direction: Int) {
        val queue = playerUseCases.state.value.queue
        val currentIndex = queue.indexOfFirst { it.queueItemId == queueItemId }
        val targetIndex = currentIndex + direction
        if (currentIndex < 0 || targetIndex !in queue.indices) return
        execute { playerUseCases.moveQueueItem(queueItemId, targetIndex) }
    }

    fun clearQueue() {
        execute { playerUseCases.clearQueue() }
    }

    fun refreshLyrics() {
        val trackId = playerUseCases.state.value.currentItem?.trackId ?: return
        viewModelScope.launch {
            runCatchingPreservingCancellation {
                refreshLyricsForTrack(trackId)
            }
        }
    }

    fun toggleLyricsTranslation() {
        val currentTrackId = playerUseCases.state.value.currentItem?.trackId
        val activeLyrics =
            parsedLyrics.value.lyrics.takeIf {
                parsedLyrics.value.trackId != null && parsedLyrics.value.trackId == currentTrackId
            } ?: ParsedPlayerLyrics.Empty
        viewModelScope.launch {
            runCatchingPreservingCancellation {
                appSettingsUseCases.mutate { settings ->
                    settings.copy(
                        secondaryLyricsMode = settings.secondaryLyricsMode.cycled(
                            hasTranslation = activeLyrics.hasTranslation,
                            hasRomanization = activeLyrics.hasRomanization,
                        ),
                    )
                }
            }.onFailure {
                mutableEffects.emit(PlayerUiEffect.ShowMessage(R.string.settings_save_failed))
            }
        }
    }

    private suspend fun refreshLyricsForTrack(trackId: String) {
        lyricsRefreshMutex.withLock {
            lyricsSource.refresh(trackId)
        }
    }

    private suspend fun setPlaybackMode(mode: PlayerPlaybackMode): PlayerResult<Unit> {
        val repeatResult =
            playerUseCases.setRepeatMode(
                when (mode) {
                    PlayerPlaybackMode.Shuffle,
                    PlayerPlaybackMode.RepeatAll,
                    -> RepeatMode.ALL
                    PlayerPlaybackMode.RepeatOne -> RepeatMode.ONE
                },
            )
        if (repeatResult is PlayerResult.Failure) return repeatResult
        return playerUseCases.setShuffleEnabled(mode == PlayerPlaybackMode.Shuffle)
    }

    private fun execute(showFailure: Boolean = true, command: suspend () -> PlayerResult<Unit>) {
        viewModelScope.launch {
            val failed =
                runCatchingPreservingCancellation {
                    command()
                }.getOrNull() is PlayerResult.Failure
            if (failed && showFailure) {
                mutableEffects.emit(PlayerUiEffect.ShowMessage(R.string.player_command_failed))
            }
        }
    }
}

private fun buildPlayerUiState(
    player: PlayerState,
    parsedLyrics: ParsedLyricsForTrack,
    displaySettings: PlayerDisplaySettings,
    backdropPathTracker: PlayerBackdropPathTracker,
): PlayerUiState {
    val lyrics =
        parsedLyrics.lyrics.takeIf {
            parsedLyrics.trackId != null && parsedLyrics.trackId == player.currentItem?.trackId
        }
            ?: ParsedPlayerLyrics.Empty
    val trackKey = player.currentItem?.let { item -> item.queueItemId.ifBlank { item.trackId } }
    val activeSecondaryTrack =
        displaySettings.secondaryLyricsMode.resolveActiveTrack(
            hasTranslation = lyrics.hasTranslation,
            hasRomanization = lyrics.hasRomanization,
        )
    return PlayerUiState(
        player = player,
        lyrics = lyrics.lines,
        lyricsLanguage = lyrics.language,
        synchronizedLyrics = lyrics.synchronized,
        lyricsTiming = lyrics.timing,
        hasLyricsTranslation = lyrics.hasTranslation,
        hasLyricsRomanization = lyrics.hasRomanization,
        secondaryLyricsMode = displaySettings.secondaryLyricsMode,
        activeSecondaryLyricsTrack = activeSecondaryTrack,
        showLyricsTranslationButton = displaySettings.showPlayerLyricsTranslationButton,
        lyricsFontScalePercent = displaySettings.lyricsFontScalePercent,
        sleepTimerRemainingMs = player.sleepTimerRemainingMs,
        backdropMode = displaySettings.backdropMode,
        playerBarBackdropEnabled = displaySettings.playerBarBackdropEnabled,
        backdropPath = backdropPathTracker.resolveForTrack(trackKey),
    )
}

private fun PlayerFailure.messageRes(): Int = when (this) {
    PlayerFailure.ConnectionUnavailable -> R.string.player_connection_unavailable
    PlayerFailure.InvalidQueue -> R.string.player_invalid_queue
    PlayerFailure.PlaybackUnavailable -> R.string.player_playback_unavailable
    is PlayerFailure.Unexpected -> R.string.player_playback_failed
}

internal const val PLAYER_FAILURE_MESSAGE_DELAY_MS = 300L

private data class SelectedLyricsContent(
    val trackId: String,
    val language: String,
    val format: LyricsFormat,
    val timing: LyricsTiming,
    val offsetTenths: Long,
    val content: String,
    val translation: String? = null,
    val romanization: String? = null,
)

private data class PlayerDisplaySettings(
    val backdropMode: PlayerBackdropMode = AppSettings.DEFAULT_PLAYER_BACKDROP_MODE,
    val playerBarBackdropEnabled: Boolean = false,
    val secondaryLyricsMode: SecondaryLyricsMode = SecondaryLyricsMode.TRANSLATION,
    val showPlayerLyricsTranslationButton: Boolean = true,
    val lyricsFontScalePercent: Int = AppSettings.DEFAULT_LYRICS_FONT_SCALE_PERCENT,
)

private data class ParsedLyricsForTrack(val trackId: String?, val lyrics: ParsedPlayerLyrics) {
    companion object {
        val Empty = ParsedLyricsForTrack(trackId = null, lyrics = ParsedPlayerLyrics.Empty)
    }
}
