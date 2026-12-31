package com.xymusic.app.feature.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.paging.PagingData
import androidx.paging.cachedIn
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.model.search.SearchScope
import com.xymusic.app.core.ui.media.toUi
import com.xymusic.app.core.ui.paging.mapPagedItems
import com.xymusic.app.feature.search.adapter.paging.SearchPages
import com.xymusic.app.feature.search.domain.SearchResult
import com.xymusic.app.feature.search.domain.SearchUseCases
import com.xymusic.app.feature.search.domain.model.SearchHistoryItem
import com.xymusic.app.feature.search.domain.model.SearchOverview
import com.xymusic.app.feature.search.domain.model.SearchQuery
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

@OptIn(ExperimentalCoroutinesApi::class)
@HiltViewModel
class SearchViewModel
@Inject
constructor(
    private val useCases: SearchUseCases,
    pages: SearchPages,
    private val savedStateHandle: SavedStateHandle,
    @DefaultDispatcher defaultDispatcher: CoroutineDispatcher,
) : ViewModel() {
    private val activeSearch = MutableStateFlow<ActiveSearch?>(null)
    private var automaticSearchJob: Job? = null
    private var overviewRefreshJob: Job? = null
    private val mutableUiState =
        MutableStateFlow(
            SearchUiState(
                input = savedStateHandle.get<String>(KEY_INPUT).orEmpty(),
                selectedScope = savedStateHandle.get<String>(KEY_SCOPE)?.toScope() ?: SearchScope.ALL,
            ),
        )
    val uiState = mutableUiState.asStateFlow()

    private val mutableEffects = MutableSharedFlow<SearchUiEffect>(extraBufferCapacity = 1)
    val effects: SharedFlow<SearchUiEffect> = mutableEffects.asSharedFlow()

    val tracks =
        activeSearch
            .flatMapLatest { active ->
                if (active?.request?.scope == SearchScope.TRACKS) {
                    pages.pagedTracks(active.request.query)
                } else {
                    flowOf(PagingData.empty<Track>())
                }
            }.mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    val artists =
        activeSearch
            .flatMapLatest { active ->
                if (active?.request?.scope == SearchScope.ARTISTS) {
                    pages.pagedArtists(active.request.query)
                } else {
                    flowOf(PagingData.empty<Artist>())
                }
            }.mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    val albums =
        activeSearch
            .flatMapLatest { active ->
                if (active?.request?.scope == SearchScope.ALBUMS) {
                    pages.pagedAlbums(active.request.query)
                } else {
                    flowOf(PagingData.empty<Album>())
                }
            }.mapPagedItems(defaultDispatcher) { it.toUi() }
            .cachedIn(viewModelScope)

    init {
        observeOverview()
        observeHistory()
        queryOrNull(mutableUiState.value.input, reportError = false)?.let(::scheduleAutomaticSearch)
    }

    fun onQueryChanged(value: String) {
        savedStateHandle[KEY_INPUT] = value
        val query = queryOrNull(value, reportError = false)
        val tooLong = query == null && normalizedLength(value) > MAX_QUERY_LENGTH
        mutableUiState.update {
            it.copy(input = value, queryError = SearchQueryErrorUi.TooLong.takeIf { tooLong })
        }
        if (query == null) clearActiveSearch() else scheduleAutomaticSearch(query)
    }

    fun onScopeSelected(scope: SearchScope) {
        savedStateHandle[KEY_SCOPE] = scope.name
        mutableUiState.update { it.copy(selectedScope = scope) }
        queryOrNull(mutableUiState.value.input, reportError = false)?.let { query ->
            startExplicitSearch(SearchRequest(query, scope), shouldRecordHistory = false)
        }
    }

    fun submit() {
        val query = queryOrNull(mutableUiState.value.input, reportError = true) ?: return
        savedStateHandle[KEY_INPUT] = query.value
        mutableUiState.update { it.copy(input = query.value, queryError = null) }
        startExplicitSearch(SearchRequest(query, mutableUiState.value.selectedScope), shouldRecordHistory = true)
    }

    fun clearQuery() = onQueryChanged("")

    fun selectHistory(item: SearchHistoryUi) {
        val query = queryOrNull(item.query, reportError = false) ?: return
        savedStateHandle[KEY_INPUT] = query.value
        savedStateHandle[KEY_SCOPE] = item.scope.name
        mutableUiState.update {
            it.copy(input = query.value, selectedScope = item.scope, queryError = null)
        }
        startExplicitSearch(SearchRequest(query, item.scope), shouldRecordHistory = true)
    }

    fun recordOpenedResult() {
        val request = activeSearch.value?.request ?: return
        viewModelScope.launch {
            recordHistory(request)
        }
    }

    fun deleteHistory(item: SearchHistoryUi) {
        val query = queryOrNull(item.query, reportError = false) ?: return
        viewModelScope.launch {
            if (executeSafely { useCases.delete(query, item.scope) } !is SearchResult.Success) {
                mutableEffects.emit(SearchUiEffect.HistoryUpdateFailed)
            }
        }
    }

    fun clearHistory() {
        viewModelScope.launch {
            if (executeSafely { useCases.clearHistory() } !is SearchResult.Success) {
                mutableEffects.emit(SearchUiEffect.HistoryUpdateFailed)
            }
        }
    }

    private fun scheduleAutomaticSearch(query: SearchQuery) {
        cancelAutomaticSearch()
        val request = SearchRequest(query, mutableUiState.value.selectedScope)
        if (activeSearch.value?.request == request) return
        automaticSearchJob = viewModelScope.launch {
            delay(SEARCH_DEBOUNCE_MILLIS)
            automaticSearchJob = null
            activate(request, shouldRecordHistory = false)
        }
    }

    private fun startExplicitSearch(request: SearchRequest, shouldRecordHistory: Boolean) {
        // The explicit action replaces the pending debounce for the same input.
        cancelAutomaticSearch()
        activate(request, shouldRecordHistory)
    }

    private fun cancelAutomaticSearch() {
        automaticSearchJob?.cancel()
        automaticSearchJob = null
    }

    private fun observeOverview() {
        viewModelScope.launch {
            activeSearch.collectLatest { active ->
                if (active?.request?.scope == SearchScope.ALL) {
                    useCases.observeOverview(active.request.query).collect { overview ->
                        if (activeSearch.value === active) {
                            mutableUiState.update { it.copy(overview = overview?.toUi()) }
                        }
                    }
                }
            }
        }
    }

    private fun observeHistory() {
        viewModelScope.launch {
            useCases.observeHistory().collectLatest { history ->
                mutableUiState.update { state ->
                    state.copy(history = history.map(SearchHistoryItem::toUi))
                }
            }
        }
    }

    private fun activate(request: SearchRequest, shouldRecordHistory: Boolean) {
        cancelOverviewRefresh()
        val active = ActiveSearch(request)
        mutableUiState.update {
            it.copy(
                selectedScope = request.scope,
                activeQuery = request.query.value,
                overview = null,
                isOverviewRefreshing = request.scope == SearchScope.ALL,
                overviewRefreshFailed = false,
                queryError = null,
            )
        }
        activeSearch.value = active

        if (shouldRecordHistory) {
            viewModelScope.launch {
                recordHistory(request)
            }
        }

        if (request.scope == SearchScope.ALL) {
            overviewRefreshJob = viewModelScope.launch {
                val refreshFailed =
                    executeSafely {
                        useCases.refreshOverview(request.query)
                    } !is SearchResult.Success
                ensureActive()
                if (activeSearch.value !== active) return@launch
                mutableUiState.update {
                    it.copy(
                        isOverviewRefreshing = false,
                        overviewRefreshFailed = refreshFailed,
                    )
                }
            }
        }
    }

    private fun cancelOverviewRefresh() {
        overviewRefreshJob?.cancel()
        overviewRefreshJob = null
    }

    private fun clearActiveSearch() {
        cancelAutomaticSearch()
        cancelOverviewRefresh()
        activeSearch.value = null
        mutableUiState.update {
            it.copy(
                activeQuery = null,
                overview = null,
                isOverviewRefreshing = false,
                overviewRefreshFailed = false,
            )
        }
    }

    private fun queryOrNull(rawValue: String, reportError: Boolean): SearchQuery? {
        val query = runCatching { SearchQuery.from(rawValue) }.getOrNull()
        if (reportError && query == null && normalizedLength(rawValue) > MAX_QUERY_LENGTH) {
            mutableUiState.update { it.copy(queryError = SearchQueryErrorUi.TooLong) }
        }
        return query
    }

    private suspend fun recordHistory(request: SearchRequest) {
        if (executeSafely {
                useCases.record(request.query, request.scope)
            } !is SearchResult.Success
        ) {
            mutableEffects.emit(SearchUiEffect.HistoryUpdateFailed)
        }
    }

    private suspend fun <T> executeSafely(block: suspend () -> T): T? = try {
        block()
    } catch (cancellation: CancellationException) {
        throw cancellation
    } catch (_: Exception) {
        null
    }

    private data class SearchRequest(val query: SearchQuery, val scope: SearchScope)

    private class ActiveSearch(val request: SearchRequest)

    private companion object {
        const val KEY_INPUT = "search.input"
        const val KEY_SCOPE = "search.scope"
        const val SEARCH_DEBOUNCE_MILLIS = 350L
        const val MAX_QUERY_LENGTH = 200
    }
}

private fun SearchOverview.toUi(): SearchOverviewUi = SearchOverviewUi(
    tracks = tracks.map { it.toUi() },
    artists = artists.map { it.toUi() },
    albums = albums.map { it.toUi() },
)

private fun SearchHistoryItem.toUi(): SearchHistoryUi = SearchHistoryUi(
    query = query.value,
    scope = scope,
)

private fun String.toScope(): SearchScope = SearchScope.entries
    .firstOrNull { it.name == this }
    ?: SearchScope.ALL

private fun normalizedLength(value: String): Int = value
    .trim()
    .replace(WHITESPACE_REGEX, " ")
    .length

// Compiled once instead of on every keystroke.
private val WHITESPACE_REGEX = Regex("\\s+")
