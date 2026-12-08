package com.xymusic.app.app.playback

import androidx.annotation.StringRes
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.core.ui.media.toPlayerQueueItem
import com.xymusic.app.core.ui.media.toUi
import com.xymusic.app.feature.catalog.domain.CatalogResult
import com.xymusic.app.feature.catalog.domain.CatalogUseCases
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.launch

sealed interface CatalogPlaybackUiEffect {
    data class ShowMessage(@param:StringRes val messageRes: Int) : CatalogPlaybackUiEffect
}

@HiltViewModel
class CatalogPlaybackViewModel
@Inject
constructor(
    private val playerUseCases: PlayerUseCases,
    private val catalogUseCases: CatalogUseCases,
) : ViewModel() {
    private val mutableLoadingAlbumId = MutableStateFlow<String?>(null)
    private val mutableEffects = Channel<CatalogPlaybackUiEffect>(Channel.BUFFERED)
    private var albumPlaybackJob: Job? = null

    val loadingAlbumId: StateFlow<String?> = mutableLoadingAlbumId.asStateFlow()
    val effects = mutableEffects.receiveAsFlow()

    fun playNow(track: CatalogTrackUi) {
        playQueue(tracks = listOf(track), startTrack = track)
    }

    fun playQueue(tracks: List<CatalogTrackUi>, startTrack: CatalogTrackUi, startPositionMs: Long = 0L) {
        val queueItems = tracks.map(CatalogTrackUi::toPlayerQueueItem)
        val startQueueItemId =
            queueItems
                .firstOrNull { queueItem -> queueItem.trackId == startTrack.id }
                ?.queueItemId
                ?: return
        viewModelScope.launch {
            playerUseCases.setQueue(
                items = queueItems,
                startQueueItemId = startQueueItemId,
                startPositionMs = startPositionMs.coerceAtLeast(0L),
                playWhenReady = true,
            )
        }
    }

    fun toggleOrPlayAlbum(albumId: String) {
        if (albumId.isBlank()) return
        val currentAlbumId = playerUseCases.state.value.currentItem?.albumId
        if (currentAlbumId == albumId) {
            albumPlaybackJob?.cancel()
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
        albumPlaybackJob?.cancel()
        mutableLoadingAlbumId.value = albumId
        albumPlaybackJob =
            viewModelScope.launch {
                try {
                    when (val result = catalogUseCases.albumTracks(albumId)) {
                        is CatalogResult.Success -> startAlbumQueue(result.value.map { track -> track.toUi() })
                        is CatalogResult.Failure -> sendMessage(R.string.catalog_album_play_failed)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    sendMessage(R.string.catalog_album_play_failed)
                } finally {
                    if (mutableLoadingAlbumId.value == albumId) {
                        mutableLoadingAlbumId.value = null
                    }
                }
            }
    }

    fun addToQueue(track: CatalogTrackUi) {
        viewModelScope.launch {
            playerUseCases.addToQueue(listOf(track.toPlayerQueueItem()))
        }
    }

    private suspend fun startAlbumQueue(tracks: List<CatalogTrackUi>) {
        if (tracks.isEmpty()) {
            sendMessage(R.string.catalog_album_play_empty)
            return
        }
        val queueItems = tracks.map(CatalogTrackUi::toPlayerQueueItem)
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
