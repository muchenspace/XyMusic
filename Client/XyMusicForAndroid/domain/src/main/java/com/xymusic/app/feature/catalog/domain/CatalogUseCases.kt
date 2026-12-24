package com.xymusic.app.feature.catalog.domain

class CatalogUseCases(private val repository: CatalogRepository) {

    suspend fun randomAlbums(limit: Int) = repository.randomAlbums(limit)

    suspend fun randomTracks(limit: Int) = repository.randomTracks(limit)

    suspend fun albumTracks(albumId: String) = repository.albumTracks(albumId)

    fun observeTrack(trackId: String) = repository.observeTrack(trackId)

    fun observeArtist(artistId: String) = repository.observeArtist(artistId)

    fun observeAlbum(albumId: String) = repository.observeAlbum(albumId)

    suspend fun refreshTrack(trackId: String) = repository.refreshTrack(trackId)

    suspend fun refreshArtist(artistId: String, forceRefresh: Boolean = false) =
        repository.refreshArtist(artistId, forceRefresh)

    suspend fun refreshAlbum(albumId: String, forceRefresh: Boolean = false) =
        repository.refreshAlbum(albumId, forceRefresh)
}
