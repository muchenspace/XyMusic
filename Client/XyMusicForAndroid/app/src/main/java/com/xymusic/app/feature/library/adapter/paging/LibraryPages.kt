package com.xymusic.app.feature.library.adapter.paging

import androidx.paging.PagingData
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.library.domain.LibraryPageQueries
import com.xymusic.app.feature.library.domain.model.PlaybackHistoryItem

typealias LibraryPages = LibraryPageQueries<PagingData<Track>, PagingData<PlaybackHistoryItem>>
