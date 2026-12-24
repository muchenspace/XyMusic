package com.xymusic.app.feature.search.presentation

import androidx.lifecycle.SavedStateHandle
import androidx.paging.PagingData
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.search.adapter.paging.SearchPages
import com.xymusic.app.feature.search.domain.SearchRepository
import com.xymusic.app.feature.search.domain.SearchResult
import com.xymusic.app.feature.search.domain.SearchUseCases
import com.xymusic.app.feature.search.domain.model.SearchHistoryItem
import com.xymusic.app.feature.search.domain.model.SearchOverview
import com.xymusic.app.feature.search.domain.model.SearchQuery
import com.xymusic.app.feature.search.domain.model.SearchScope
import com.xymusic.app.support.MainDispatcherRule
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun automaticSearchDebouncesNormalizesAndDoesNotRecordHistory() = runTest {
        val repository = FakeSearchRepository()
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("  First   Track  ")
        advanceTimeBy(349)
        assertThat(repository.refreshOverviewCalls).isEqualTo(0)

        advanceTimeBy(1)
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.activeQuery).isEqualTo("First Track")
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)
        assertThat(repository.recordCalls).isEqualTo(0)
    }

    @Test
    fun explicitSubmitBypassesDebounceAndRecordsOnlyOnce() = runTest {
        val repository = FakeSearchRepository()
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        viewModel.submit()
        advanceUntilIdle()

        assertThat(repository.refreshOverviewCalls).isEqualTo(1)
        assertThat(repository.recordCalls).isEqualTo(1)
        assertThat(repository.lastRecordedQuery?.value).isEqualTo("First Track")
        assertThat(repository.lastRecordedScope).isEqualTo(SearchScope.ALL)
    }

    @Test
    fun typingTheSameQueryAfterClearingStartsANewAutomaticSearch() = runTest {
        val repository = FakeSearchRepository()
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        advanceUntilIdle()
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)

        viewModel.clearQuery()
        assertThat(viewModel.uiState.value.isIdle).isTrue()
        viewModel.onQueryChanged("First Track")
        advanceUntilIdle()

        assertThat(repository.refreshOverviewCalls).isEqualTo(2)
        assertThat(viewModel.uiState.value.activeQuery).isEqualTo("First Track")
        assertThat(repository.recordCalls).isEqualTo(0)
    }

    @Test
    fun debounceDoesNotCancelASlowExplicitOverviewRefreshForTheSameQuery() = runTest {
        val repository = FakeSearchRepository()
        val refresh = repository.blockRefresh("First Track")
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("  First   Track  ")
        viewModel.submit()
        runCurrent()
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)

        advanceTimeBy(400)
        runCurrent()
        assertThat(repository.cancelledRefreshes).isEmpty()
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.isOverviewRefreshing).isTrue()

        refresh.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.completedRefreshes).containsExactly("First Track")
        assertThat(repository.recordCalls).isEqualTo(1)
        assertThat(viewModel.uiState.value.isOverviewRefreshing).isFalse()
        assertThat(viewModel.uiState.value.overviewRefreshFailed).isFalse()
    }

    @Test
    fun aDifferentDebouncedQueryCancelsThePreviousRefresh() = runTest {
        val repository = FakeSearchRepository()
        repository.blockRefresh("First Track")
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        viewModel.submit()
        runCurrent()
        assertThat(viewModel.uiState.value.isOverviewRefreshing).isTrue()

        viewModel.onQueryChanged("Second Track")
        advanceUntilIdle()

        assertThat(repository.cancelledRefreshes).containsExactly("First Track")
        assertThat(repository.completedRefreshes).containsExactly("Second Track")
        assertThat(viewModel.uiState.value.activeQuery).isEqualTo("Second Track")
        assertThat(viewModel.uiState.value.isOverviewRefreshing).isFalse()
    }

    @Test
    fun clearingCancelsThePendingDebounceAndTheInFlightRefresh() = runTest {
        val repository = FakeSearchRepository()
        val refresh = repository.blockRefresh("First Track")
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        viewModel.submit()
        runCurrent()
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)

        viewModel.onQueryChanged("Second Track")
        viewModel.clearQuery()
        runCurrent()
        refresh.complete(Unit)
        advanceUntilIdle()

        assertThat(repository.cancelledRefreshes).containsExactly("First Track")
        assertThat(repository.refreshOverviewCalls).isEqualTo(1)
        assertThat(repository.completedRefreshes).isEmpty()
        assertThat(viewModel.uiState.value.isIdle).isTrue()
        assertThat(viewModel.uiState.value.overview).isNull()
        assertThat(viewModel.uiState.value.isOverviewRefreshing).isFalse()
    }

    @Test
    fun explicitOverviewRefreshStartsWithoutWaitingForHistoryWrite() = runTest {
        val repository = FakeSearchRepository().apply { blockRecord = true }
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        viewModel.submit()
        runCurrent()

        assertThat(repository.refreshOverviewCalls).isEqualTo(1)

        repository.allowRecord.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.recordCalls).isEqualTo(1)
    }

    @Test
    fun aBlockedHistoryWriteDoesNotBlockTheNextExplicitSearch() = runTest {
        val repository = FakeSearchRepository().apply { blockRecord = true }
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("First Track")
        viewModel.submit()
        runCurrent()

        viewModel.onQueryChanged("Second Track")
        viewModel.submit()
        runCurrent()

        assertThat(viewModel.uiState.value.activeQuery).isEqualTo("Second Track")

        repository.allowRecord.complete(Unit)
        advanceUntilIdle()
        assertThat(repository.recordCalls).isEqualTo(2)
    }

    @Test
    fun overlyLongInputIsRejectedBeforeSearch() = runTest {
        val repository = FakeSearchRepository()
        val viewModel = SearchViewModel(SearchUseCases(repository), repository, SavedStateHandle())

        viewModel.onQueryChanged("x".repeat(201))
        viewModel.submit()
        advanceUntilIdle()

        assertThat(viewModel.uiState.value.queryError).isEqualTo(SearchQueryErrorUi.TooLong)
        assertThat(repository.refreshOverviewCalls).isEqualTo(0)
    }
}

private class FakeSearchRepository :
    SearchRepository,
    SearchPages {
    private val history = MutableStateFlow<List<SearchHistoryItem>>(emptyList())
    var refreshOverviewCalls = 0
    var recordCalls = 0
    var lastRecordedQuery: SearchQuery? = null
    var lastRecordedScope: SearchScope? = null
    var blockRecord = false
    val allowRecord = CompletableDeferred<Unit>()
    val cancelledRefreshes = mutableListOf<String>()
    val completedRefreshes = mutableListOf<String>()
    private val blockedRefreshes = mutableMapOf<String, CompletableDeferred<Unit>>()

    fun blockRefresh(query: String): CompletableDeferred<Unit> =
        CompletableDeferred<Unit>().also { blockedRefreshes[query] = it }

    override fun observeOverview(query: SearchQuery): Flow<SearchOverview?> = flowOf(
        SearchOverview(query, emptyList(), emptyList(), emptyList()),
    )

    override suspend fun refreshOverview(query: SearchQuery): SearchResult<Unit> {
        refreshOverviewCalls += 1
        try {
            blockedRefreshes[query.value]?.await()
            completedRefreshes += query.value
            return SearchResult.Success(Unit)
        } catch (cancellation: CancellationException) {
            cancelledRefreshes += query.value
            throw cancellation
        }
    }

    override fun pagedTracks(query: SearchQuery): Flow<PagingData<Track>> = flowOf(PagingData.empty<Track>())

    override fun pagedArtists(query: SearchQuery): Flow<PagingData<Artist>> = flowOf(PagingData.empty<Artist>())

    override fun pagedAlbums(query: SearchQuery): Flow<PagingData<Album>> = flowOf(PagingData.empty<Album>())

    override fun observeHistory(): Flow<List<SearchHistoryItem>> = history

    override suspend fun record(query: SearchQuery, scope: SearchScope): SearchResult<Unit> {
        recordCalls += 1
        lastRecordedQuery = query
        lastRecordedScope = scope
        if (blockRecord) allowRecord.await()
        return SearchResult.Success(Unit)
    }

    override suspend fun delete(query: SearchQuery, scope: SearchScope): SearchResult<Unit> = SearchResult.Success(Unit)

    override suspend fun clearHistory(): SearchResult<Unit> = SearchResult.Success(Unit)
}
