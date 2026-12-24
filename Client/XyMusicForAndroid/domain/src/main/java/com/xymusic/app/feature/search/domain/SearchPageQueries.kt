package com.xymusic.app.feature.search.domain

import com.xymusic.app.feature.search.domain.model.SearchQuery
import kotlinx.coroutines.flow.Flow

/** The caller selects the page representation. Query inputs remain domain types. */
interface SearchPageQueries<TrackPage, ArtistPage, AlbumPage> {
    fun pagedTracks(query: SearchQuery): Flow<TrackPage>

    fun pagedArtists(query: SearchQuery): Flow<ArtistPage>

    fun pagedAlbums(query: SearchQuery): Flow<AlbumPage>
}
