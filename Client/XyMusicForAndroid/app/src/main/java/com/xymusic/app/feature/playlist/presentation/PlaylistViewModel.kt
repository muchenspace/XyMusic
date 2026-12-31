package com.xymusic.app.feature.playlist.presentation

import androidx.compose.runtime.Immutable
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.common.runCatchingPreservingCancellation
import com.xymusic.app.core.ui.media.CatalogArtworkUi
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.core.ui.media.toPlayerQueueItem
import com.xymusic.app.core.ui.media.toUi
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.QueuePlayback
import com.xymusic.app.feature.playlist.domain.PlaylistResult
import com.xymusic.app.feature.playlist.domain.PlaylistUseCases
import com.xymusic.app.feature.playlist.domain.model.PlaylistDetail
import com.xymusic.app.feature.playlist.domain.model.PlaylistDetailPage
import com.xymusic.app.feature.playlist.domain.model.RemovePlaylistTrackCommand
import com.xymusic.app.feature.playlist.domain.model.ReorderPlaylistCommand
import com.xymusic.app.feature.playlist.domain.model.UpdatePlaylistCommand
import com.xymusic.app.feature.playlist.domain.model.ValueChange
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

object PlaylistRouteArgs {
    const val PlaylistId = "playlistId"
}

@Immutable
data class PlaylistEntryUi(val entryId: String, val position: Int, val track: CatalogTrackUi)

@Immutable
data class PlaylistDetailUi(
    val id: String,
    val name: String,
    val description: String?,
    val cover: CatalogArtworkUi? = null,
    val trackCount: Int,
    val version: Long,
    val entries: List<PlaylistEntryUi>,
)

@Immutable
data class PlaylistUiState(
    val detail: PlaylistDetailUi? = null,
    val isRefreshing: Boolean = false,
    val refreshFailed: Boolean = false,
    val hasMore: Boolean = false,
    val isLoadingMore: Boolean = false,
    val loadMoreFailed: Boolean = false,
    val isMutating: Boolean = false,
) {
    val entriesComplete: Boolean
        get() = detail != null && !hasMore && detail.entries.size == detail.trackCount
}

sealed interface PlaylistUiEffect {
    data class ShowMessage(val messageRes: Int) : PlaylistUiEffect

    data object Deleted : PlaylistUiEffect
}

@HiltViewModel
class PlaylistViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val playlistUseCases: PlaylistUseCases,
    private val playerUseCases: QueuePlayback,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val playlistId = requireNotNull(savedStateHandle.get<String>(PlaylistRouteArgs.PlaylistId))
    private val content = MutableStateFlow(PlaylistContent())
    private val isRefreshing = MutableStateFlow(false)
    private val refreshFailed = MutableStateFlow(false)
    private val isLoadingMore = MutableStateFlow(false)
    private val loadMoreFailed = MutableStateFlow(false)
    private val isMutating = MutableStateFlow(false)
    private val mutableEffects = MutableSharedFlow<PlaylistUiEffect>(extraBufferCapacity = 1)
    private var queueJob: Job? = null
    private var refreshJob: Job? = null
    private var loadMoreJob: Job? = null
    val effects = mutableEffects.asSharedFlow()

    private val loadingState =
        combine(
            isRefreshing,
            refreshFailed,
            isLoadingMore,
            loadMoreFailed,
        ) { refreshing, failed, loadingMore, appendFailed ->
            PlaylistLoadingState(refreshing, failed, loadingMore, appendFailed)
        }

    val uiState =
        combine(
            content,
            loadingState,
            isMutating,
        ) { page, loading, mutating ->
            PlaylistUiState(
                detail = page.detail,
                isRefreshing = loading.refreshing,
                refreshFailed = loading.refreshFailed,
                hasMore = page.nextCursor != null,
                isLoadingMore = loading.loadingMore,
                loadMoreFailed = loading.loadMoreFailed,
                isMutating = mutating,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = PlaylistUiState(),
        )

    init {
        viewModelScope.launch {
            playlistUseCases.playlist(playlistId).collectLatest { cached ->
                val before = content.value
                if (acceptsCachedDetail(before)) {
                    val detail = withContext(defaultDispatcher) { cached?.toUi() }
                    // A page may have arrived while the cached rows were being converted.
                    if (before === content.value && acceptsCachedDetail(before)) {
                        content.value = before.copy(detail = detail)
                    }
                }
            }
        }
        refresh()
    }

    private fun acceptsCachedDetail(page: PlaylistContent): Boolean = page.detail == null ||
        (page.nextCursor == null && !isRefreshing.value && !isLoadingMore.value)

    fun refresh() {
        if (refreshJob?.isActive == true) return
        loadMoreJob?.cancel()
        loadMoreJob = null
        refreshJob = viewModelScope.launch {
            isRefreshing.value = true
            refreshFailed.value = false
            loadMoreFailed.value = false
            try {
                when (
                    val result =
                        runCatchingPreservingCancellation {
                            playlistUseCases.loadPlaylistPage(playlistId, cursor = null)
                        }.getOrNull()
                ) {
                    is PlaylistResult.Success -> {
                        val page = result.value
                        val detail = withContext(defaultDispatcher) {
                            PlaylistDetail(page.playlist, page.entries).toUi()
                        }
                        content.value = PlaylistContent(detail, page.nextCursor)
                    }
                    else -> refreshFailed.value = true
                }
            } finally {
                isRefreshing.value = false
                refreshJob = null
            }
        }
    }

    fun loadMore() {
        val cursor = content.value.nextCursor ?: return
        if (isRefreshing.value || loadMoreJob?.isActive == true) return
        loadMoreJob = viewModelScope.launch {
            isLoadingMore.value = true
            loadMoreFailed.value = false
            try {
                when (
                    val result =
                        runCatchingPreservingCancellation {
                            playlistUseCases.loadPlaylistPage(playlistId, cursor)
                        }.getOrNull()
                ) {
                    is PlaylistResult.Success -> appendPage(result.value)
                    else -> loadMoreFailed.value = true
                }
            } finally {
                isLoadingMore.value = false
                loadMoreJob = null
            }
        }
    }

    private suspend fun appendPage(page: PlaylistDetailPage) {
        val current = content.value
        val merged = withContext(defaultDispatcher) { current.detail?.append(page) }
        if (merged == null || content.value !== current) {
            loadMoreFailed.value = true
            return
        }
        content.value = PlaylistContent(merged, page.nextCursor)
    }

    fun playFrom(entryId: String? = null) {
        val detail = uiState.value.detail ?: return
        if (detail.entries.isEmpty()) return
        if (entryId == null && !uiState.value.entriesComplete) {
            mutableEffects.tryEmit(PlaylistUiEffect.ShowMessage(R.string.playlist_load_all_before_action))
            return
        }
        queueJob?.cancel()
        queueJob = viewModelScope.launch {
            val items =
                withContext(defaultDispatcher) {
                    detail.entries.map { entry -> entry.track.toPlayerQueueItem(entry.entryId) }
                }
            val startId = entryId ?: items.first().queueItemId
            if (
                playerUseCases.setQueue(
                    items = items,
                    startQueueItemId = startId,
                    playWhenReady = true,
                ) is PlayerResult.Failure
            ) {
                mutableEffects.emit(PlaylistUiEffect.ShowMessage(R.string.player_command_failed))
            }
        }
    }

    fun update(name: String, description: String?) {
        val detail = uiState.value.detail ?: return
        mutate {
            playlistUseCases.update(
                UpdatePlaylistCommand(
                    playlistId = detail.id,
                    expectedVersion = detail.version,
                    name = ValueChange.Set(name.trim()),
                    description = ValueChange.Set(description?.trim()?.takeIf(String::isNotBlank)),
                ),
            )
        }
    }

    fun delete() {
        if (isMutating.value) return
        val detail = uiState.value.detail ?: return
        viewModelScope.launch {
            isMutating.value = true
            try {
                when (
                    runCatchingPreservingCancellation {
                        playlistUseCases.delete(detail.id, detail.version)
                    }.getOrNull()
                ) {
                    is PlaylistResult.Success -> mutableEffects.emit(PlaylistUiEffect.Deleted)
                    is PlaylistResult.Conflict -> handleConflict()
                    else -> showFailure()
                }
            } finally {
                isMutating.value = false
            }
        }
    }

    fun remove(entryId: String) {
        val detail = uiState.value.detail ?: return
        mutate {
            playlistUseCases.removeTrack(
                RemovePlaylistTrackCommand(
                    playlistId = detail.id,
                    entryId = entryId,
                    expectedVersion = detail.version,
                ),
            )
        }
    }

    fun reorder(orderedEntryIds: List<String>) {
        if (!uiState.value.entriesComplete) {
            mutableEffects.tryEmit(PlaylistUiEffect.ShowMessage(R.string.playlist_load_all_before_action))
            return
        }
        val detail = uiState.value.detail ?: return
        if (orderedEntryIds.size != detail.entries.size) return
        val currentIds = detail.entries.map(PlaylistEntryUi::entryId)
        if (orderedEntryIds == currentIds || orderedEntryIds.toSet() != currentIds.toSet()) return
        mutate {
            playlistUseCases.reorder(
                ReorderPlaylistCommand(
                    playlistId = detail.id,
                    expectedVersion = detail.version,
                    orderedEntryIds = orderedEntryIds,
                ),
            )
        }
    }

    private fun mutate(command: suspend () -> PlaylistResult<*>) {
        if (isMutating.value) return
        viewModelScope.launch {
            isMutating.value = true
            try {
                when (runCatchingPreservingCancellation { command() }.getOrNull()) {
                    is PlaylistResult.Success -> refresh()
                    is PlaylistResult.Conflict -> handleConflict()
                    else -> showFailure()
                }
            } finally {
                isMutating.value = false
            }
        }
    }

    private suspend fun handleConflict() {
        mutableEffects.emit(PlaylistUiEffect.ShowMessage(R.string.playlist_version_conflict))
        refresh()
    }

    private suspend fun showFailure() {
        mutableEffects.emit(PlaylistUiEffect.ShowMessage(R.string.playlist_operation_failed))
    }
}

private data class PlaylistContent(val detail: PlaylistDetailUi? = null, val nextCursor: String? = null)

internal fun PlaylistDetailUi.append(page: PlaylistDetailPage): PlaylistDetailUi? {
    if (id != page.playlist.id || version != page.playlist.version) return null
    val incoming = PlaylistDetail(page.playlist, page.entries).toUi()
    val ids = incoming.entries.mapTo(hashSetOf(), PlaylistEntryUi::entryId)
    if (ids.size != incoming.entries.size || entries.any { it.entryId in ids }) return null
    // Both sources are in descending display order. Reuse existing row models even
    // when the next page contains positions interleaved with the previous page.
    val merged = buildList(entries.size + incoming.entries.size) {
        var next = 0
        for (entry in entries) {
            while (next < incoming.entries.size && incoming.entries[next].position > entry.position) {
                add(incoming.entries[next++])
            }
            add(entry)
        }
        while (next < incoming.entries.size) add(incoming.entries[next++])
    }
    return incoming.copy(entries = merged)
}

internal fun PlaylistDetail.toUi(): PlaylistDetailUi = PlaylistDetailUi(
    id = playlist.id,
    name = playlist.name,
    description = playlist.description,
    cover = playlist.cover?.toUi(),
    trackCount = playlist.trackCount,
    version = playlist.version,
    entries =
    entries.map { entry ->
        PlaylistEntryUi(
            entryId = entry.id,
            position = entry.position,
            track = entry.track.toUi(),
        )
    },
)

private data class PlaylistLoadingState(
    val refreshing: Boolean,
    val refreshFailed: Boolean,
    val loadingMore: Boolean,
    val loadMoreFailed: Boolean,
)
