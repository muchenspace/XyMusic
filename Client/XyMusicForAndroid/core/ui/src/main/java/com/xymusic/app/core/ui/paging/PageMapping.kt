package com.xymusic.app.core.ui.paging

import androidx.paging.PagingData
import androidx.paging.map
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map

/**
 * Maps page items off the main thread.
 *
 * Paging delivers page events on the main dispatcher and the UI mappers build several
 * collections per item, so a plain `map` does that work on the frame that is about to
 * draw the newly loaded page.
 */
fun <T : Any, R : Any> Flow<PagingData<T>>.mapPagedItems(
    dispatcher: CoroutineDispatcher,
    transform: (T) -> R,
): Flow<PagingData<R>> {
    val executor = dispatcher.asExecutor()
    return map { pagingData -> pagingData.map(executor, transform) }
}
