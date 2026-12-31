package com.xymusic.app.feature.catalog.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.cachedIn
import com.xymusic.app.R
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.ui.media.toUi
import com.xymusic.app.core.ui.paging.mapPagedItems
import com.xymusic.app.feature.catalog.adapter.paging.CatalogPages
import com.xymusic.app.feature.catalog.domain.CatalogResult
import com.xymusic.app.feature.catalog.domain.CatalogUseCases
import com.xymusic.app.feature.catalog.domain.model.AlbumQuery
import com.xymusic.app.feature.catalog.domain.model.AlbumSort
import com.xymusic.app.feature.catalog.domain.model.TrackQuery
import com.xymusic.app.feature.catalog.domain.model.TrackSort
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.receiveAsFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@HiltViewModel
class CatalogViewModel
@Inject
constructor(private val useCases: CatalogUseCases) : ViewModel() {
    private val mutableRandomUiState = MutableStateFlow(CatalogRandomUiState())
    private val mutableEffects = Channel<CatalogRandomUiEffect>(Channel.BUFFERED)
    private var randomAlbumsJob: Job? = null
    private var randomTracksJob: Job? = null
    private var randomAlbumsLoaded = false
    private var randomTracksLoaded = false

    val randomUiState: StateFlow<CatalogRandomUiState> = mutableRandomUiState.asStateFlow()
    val effects = mutableEffects.receiveAsFlow()

    init {
        requestRandomAlbums(forceRefresh = false)
        requestRandomTracks(forceRefresh = false)
    }

    fun retryRandomAlbums() {
        if (!mutableRandomUiState.value.featuredFailed) return
        requestRandomAlbums(forceRefresh = false)
    }

    fun retryRandomTracks() {
        if (!mutableRandomUiState.value.recommendedFailed) return
        requestRandomTracks(forceRefresh = false)
    }

    fun refreshRandomAlbums() {
        requestRandomAlbums(forceRefresh = true)
    }

    fun refreshRandomTracks() {
        requestRandomTracks(forceRefresh = true)
    }

    private fun requestRandomAlbums(forceRefresh: Boolean) {
        launchRandomSection(
            forceRefresh = forceRefresh,
            alreadyLoaded = { randomAlbumsLoaded },
            currentJob = { randomAlbumsJob },
            assignJob = { randomAlbumsJob = it },
            hasItems = { it.featuredAlbums.isNotEmpty() },
            setLoading = { state, loading -> state.copy(featuredLoading = loading) },
            setFailed = { state, failed -> state.copy(featuredFailed = failed) },
            applySuccess = { state, albums ->
                state.copy(featuredAlbums = albums.map { album -> album.toUi() })
            },
            markLoaded = { randomAlbumsLoaded = true },
            fetch = { useCases.randomAlbums(RANDOM_ALBUM_LIMIT) },
        )
    }

    private fun requestRandomTracks(forceRefresh: Boolean) {
        launchRandomSection(
            forceRefresh = forceRefresh,
            alreadyLoaded = { randomTracksLoaded },
            currentJob = { randomTracksJob },
            assignJob = { randomTracksJob = it },
            hasItems = { it.recommendedTracks.isNotEmpty() },
            setLoading = { state, loading -> state.copy(recommendedLoading = loading) },
            setFailed = { state, failed -> state.copy(recommendedFailed = failed) },
            applySuccess = { state, tracks ->
                state.copy(recommendedTracks = tracks.map { track -> track.toUi() })
            },
            markLoaded = { randomTracksLoaded = true },
            fetch = { useCases.randomTracks(RANDOM_TRACK_LIMIT) },
        )
    }

    private fun <T> launchRandomSection(
        forceRefresh: Boolean,
        alreadyLoaded: () -> Boolean,
        currentJob: () -> Job?,
        assignJob: (Job) -> Unit,
        hasItems: (CatalogRandomUiState) -> Boolean,
        setLoading: (CatalogRandomUiState, Boolean) -> CatalogRandomUiState,
        setFailed: (CatalogRandomUiState, Boolean) -> CatalogRandomUiState,
        applySuccess: (CatalogRandomUiState, T) -> CatalogRandomUiState,
        markLoaded: () -> Unit,
        fetch: suspend () -> CatalogResult<T>,
    ) {
        if ((!forceRefresh && alreadyLoaded()) || currentJob()?.isActive == true) return
        mutableRandomUiState.update { state -> setFailed(setLoading(state, true), false) }
        val job =
            viewModelScope.launch {
                try {
                    when (val result = fetch()) {
                        is CatalogResult.Success -> {
                            markLoaded()
                            mutableRandomUiState.update { state ->
                                setFailed(applySuccess(state, result.value), false)
                            }
                        }

                        is CatalogResult.Failure -> handleRandomFailure(hasItems, setFailed)
                    }
                } catch (cancellation: CancellationException) {
                    throw cancellation
                } catch (_: Exception) {
                    handleRandomFailure(hasItems, setFailed)
                } finally {
                    mutableRandomUiState.update { state -> setLoading(state, false) }
                }
            }
        assignJob(job)
    }

    private fun handleRandomFailure(
        hasItems: (CatalogRandomUiState) -> Boolean,
        setFailed: (CatalogRandomUiState, Boolean) -> CatalogRandomUiState,
    ) {
        if (hasItems(mutableRandomUiState.value)) {
            mutableEffects.trySend(CatalogRandomUiEffect.ShowMessage(R.string.home_refresh_failed))
        } else {
            mutableRandomUiState.update { state -> setFailed(state, true) }
        }
    }

    private companion object {
        const val RANDOM_ALBUM_LIMIT = 10
        const val RANDOM_TRACK_LIMIT = 16
    }
}

@HiltViewModel
class AlbumDetailViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val useCases: CatalogUseCases,
    pages: CatalogPages,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val albumId: String = savedStateHandle.requiredId(CatalogRouteArgs.AlbumId)
    private val isRefreshing = MutableStateFlow(false)
    private val refreshFailed = MutableStateFlow(false)
    private var refreshJob: Job? = null

    val uiState =
        combine(
            useCases.observeAlbum(albumId),
            isRefreshing,
            refreshFailed,
        ) { album, refreshing, failed ->
            CatalogDetailUiState(
                item = album?.toDetailUi(),
                isRefreshing = refreshing,
                refreshFailed = failed,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = CatalogDetailUiState(),
        )

    val tracks =
        pages
            .pagedTracks(
                TrackQuery(
                    albumId = albumId,
                    sort = TrackSort.ALBUM_ORDER_ASC,
                ),
            ).mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    init {
        refresh(forceRefresh = false)
    }

    fun refresh() {
        refresh(forceRefresh = true)
    }

    private fun refresh(forceRefresh: Boolean) {
        if (refreshJob?.isActive == true) return
        refreshJob =
            viewModelScope.launch {
                isRefreshing.value = true
                refreshFailed.value = false
                refreshFailed.value =
                    try {
                        useCases.refreshAlbum(albumId, forceRefresh = forceRefresh) is CatalogResult.Failure
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        true
                    } finally {
                        isRefreshing.value = false
                    }
            }
    }
}

@HiltViewModel
class ArtistDetailViewModel
@Inject
constructor(
    savedStateHandle: SavedStateHandle,
    private val useCases: CatalogUseCases,
    pages: CatalogPages,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val artistId: String = savedStateHandle.requiredId(CatalogRouteArgs.ArtistId)
    private val isRefreshing = MutableStateFlow(false)
    private val refreshFailed = MutableStateFlow(false)
    private var refreshJob: Job? = null

    val uiState =
        combine(
            useCases.observeArtist(artistId),
            isRefreshing,
            refreshFailed,
        ) { artist, refreshing, failed ->
            CatalogDetailUiState(
                item = artist?.toDetailUi(),
                isRefreshing = refreshing,
                refreshFailed = failed,
            )
        }.stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5_000),
            initialValue = CatalogDetailUiState(),
        )

    val albums =
        pages
            .pagedAlbums(
                AlbumQuery(
                    artistId = artistId,
                    sort = AlbumSort.RELEASE_DATE_DESC,
                ),
            ).mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    val tracks =
        pages
            .pagedTracks(
                TrackQuery(
                    artistId = artistId,
                    sort = TrackSort.PUBLISHED_DESC,
                ),
            ).mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    init {
        refresh(forceRefresh = false)
    }

    fun refresh() {
        refresh(forceRefresh = true)
    }

    private fun refresh(forceRefresh: Boolean) {
        if (refreshJob?.isActive == true) return
        refreshJob =
            viewModelScope.launch {
                isRefreshing.value = true
                refreshFailed.value = false
                refreshFailed.value =
                    try {
                        useCases.refreshArtist(artistId, forceRefresh = forceRefresh) is CatalogResult.Failure
                    } catch (cancellation: CancellationException) {
                        throw cancellation
                    } catch (_: Exception) {
                        true
                    } finally {
                        isRefreshing.value = false
                    }
            }
    }
}

private fun SavedStateHandle.requiredId(key: String): String =
    requireNotNull(get<String>(key)?.takeIf(String::isNotBlank)) {
        "Missing catalog destination argument: $key"
    }
