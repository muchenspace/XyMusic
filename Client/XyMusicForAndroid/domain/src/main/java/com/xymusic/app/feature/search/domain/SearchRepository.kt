package com.xymusic.app.feature.search.domain

import com.xymusic.app.domain.error.DomainError
import com.xymusic.app.feature.search.domain.model.SearchHistoryItem
import com.xymusic.app.feature.search.domain.model.SearchOverview
import com.xymusic.app.feature.search.domain.model.SearchQuery
import com.xymusic.app.feature.search.domain.model.SearchScope
import kotlinx.coroutines.flow.Flow

interface SearchRepository {
    fun observeOverview(query: SearchQuery): Flow<SearchOverview?>

    suspend fun refreshOverview(query: SearchQuery): SearchResult<Unit>

    fun observeHistory(): Flow<List<SearchHistoryItem>>

    suspend fun record(query: SearchQuery, scope: SearchScope): SearchResult<Unit>

    suspend fun delete(query: SearchQuery, scope: SearchScope): SearchResult<Unit>

    suspend fun clearHistory(): SearchResult<Unit>
}

sealed interface SearchResult<out T> {
    data class Success<T>(val value: T) : SearchResult<T>

    data class Failure(val error: DomainError) : SearchResult<Nothing>
}
