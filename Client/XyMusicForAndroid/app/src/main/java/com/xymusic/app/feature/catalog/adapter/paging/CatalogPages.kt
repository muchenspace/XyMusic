package com.xymusic.app.feature.catalog.adapter.paging

import androidx.paging.PagingData
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.feature.catalog.domain.CatalogPageQueries

typealias CatalogPages = CatalogPageQueries<PagingData<Track>, PagingData<Artist>, PagingData<Album>>
