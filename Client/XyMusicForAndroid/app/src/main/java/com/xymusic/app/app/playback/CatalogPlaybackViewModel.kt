package com.xymusic.app.app.playback

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.core.ui.media.toPlaybackQueue
import com.xymusic.app.core.ui.media.toPlayerQueueItem
import com.xymusic.app.feature.catalog.domain.CatalogResult
import com.xymusic.app.feature.catalog.domain.CatalogUseCases
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

sealed interface CatalogPlaybackUiEffect {
    data class ShowMessage(@param:StringRes val messageRes: Int) : CatalogPlaybackUiEffect
}

@HiltViewModel
class CatalogPlaybackViewModel
@Inject
constructor(
    private val playerUseCases: PlayerUseCases,
    private val catalogUseCases: CatalogUseCases,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val mutableLoadingAlbumId = MutableStateFlow<String?>(null)
    private val mutableEffects = Channel<CatalogPlaybackUiEffect>(Channel.BUFFERED)
    private var queueJob: Job? = null

    val loadingAlbumId: StateFlow<String?> = mutableLoadingAlbumId.asStateFlow()
    val effects = mutableEffects.receiveAsFlow()

    fun playNow(track: CatalogTrackUi) {
        playQueue(tracks = listOf(track), startTrack = track)
    }

    fun playQueue(tracks: List<CatalogTrackUi>, startTrack: CatalogTrackUi, startPositionMs: Long = 0L) {
        if (tracks.isEmpty()) return
        cancelQueueRequest()
        queueJob = viewModelScope.launch {
            val selection = withContext(defaultDispatcher) {
                tracks.toPlaybackQueue(startTrack, playerUseCases::nextQueueItemId)
            }
            if (selection == null) {
                sendMessage(R.string.player_command_failed)
                return@launch
            }
            val result = playerUseCases.setQueue(
                items = selection.items,
                startQueueItemId = selection.startId,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                playWhenReady = true,
            )
            if (result is PlayerResult.Failure) sendMessage(R.string.player_command_failed)
        }
    }

    fun toggleOrPlayAlbum(albumId: String) {
        if (albumId.isBlank()) return
        val currentAlbumId = playerUseCases.state.value.currentItem?.albumId
        if (currentAlbumId == albumId) {
            cancelQueueRequest()
            viewModelScope.launch {
                if (playerUseCases.togglePlayback() is PlayerResult.Failure) {
                    sendMessage(R.string.player_command_failed)
                }
            }
            return
        }
        playAlbum(albumId)
    }

    fun playAlbum(albumId: String) {
        if (albumId.isBlank()) return
        if (mutableLoadingAlbumId.value == albumId) return
        cancelQueueRequest()
        mutableLoadingAlbumId.value = albumId
        queueJob =
            viewModelScope.launch {
                try {
                    val result = withContext(defaultDispatcher) { catalogUseCases.albumTracks(albumId) }
                    when (result) {
                        is CatalogResult.Success -> startAlbumQueue(result.value)
                        is CatalogResult.Failure -> sendMessage(R.string.catalog_album_play_failed)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    sendMessage(R.string.catalog_album_play_failed)
                } finally {
                    if (isActive) {
                        mutableLoadingAlbumId.value = null
                    }
                }
            }
    }

    fun addToQueue(track: CatalogTrackUi) {
        viewModelScope.launch {
            val item = track.toPlayerQueueItem(playerUseCases.nextQueueItemId())
            if (playerUseCases.addToQueue(listOf(item)) is PlayerResult.Failure) {
                sendMessage(R.string.player_command_failed)
            }
        }
    }

    private fun cancelQueueRequest() {
        queueJob?.cancel()
        mutableLoadingAlbumId.value = null
    }

    private suspend fun startAlbumQueue(tracks: List<Track>) {
        if (tracks.isEmpty()) {
            sendMessage(R.string.catalog_album_play_empty)
            return
        }
        val queueItems = withContext(defaultDispatcher) { tracks.map(playerUseCases::queueItem) }
        val result =
            playerUseCases.setQueue(
                items = queueItems,
                startQueueItemId = queueItems.first().queueItemId,
                startPositionMs = 0L,
                playWhenReady = true,
            )
        if (result is PlayerResult.Failure) {
            sendMessage(R.string.player_command_failed)
        }
    }

    private fun sendMessage(@StringRes messageRes: Int) {
        mutableEffects.trySend(CatalogPlaybackUiEffect.ShowMessage(messageRes))
    }
}
