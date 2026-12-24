package com.xymusic.app.feature.catalog.domain

import com.xymusic.app.feature.catalog.domain.model.AlbumQuery
import com.xymusic.app.feature.catalog.domain.model.ArtistQuery
import com.xymusic.app.feature.catalog.domain.model.TrackQuery
import kotlinx.coroutines.flow.Flow

/** The caller selects the page representation. Query inputs remain domain types. */
interface CatalogPageQueries<TrackPage, ArtistPage, AlbumPage> {
    fun pagedTracks(query: TrackQuery): Flow<TrackPage>

    fun pagedArtists(query: ArtistQuery): Flow<ArtistPage>

    fun pagedAlbums(query: AlbumQuery): Flow<AlbumPage>
}
