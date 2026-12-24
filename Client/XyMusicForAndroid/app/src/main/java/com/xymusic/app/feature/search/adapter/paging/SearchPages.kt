package com.xymusic.app.feature.search.adapter.paging

import androidx.paging.PagingData
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.search.domain.SearchPageQueries

typealias SearchPages = SearchPageQueries<PagingData<Track>, PagingData<Artist>, PagingData<Album>>
