package com.xymusic.app.feature.playlist.domain

import com.xymusic.app.feature.playlist.domain.model.AddPlaylistTrackCommand
import com.xymusic.app.feature.playlist.domain.model.CreatePlaylistCommand
import com.xymusic.app.feature.playlist.domain.model.PlaylistSort
import com.xymusic.app.feature.playlist.domain.model.PlaylistSummary
import com.xymusic.app.feature.playlist.domain.model.RemovePlaylistTrackCommand
import com.xymusic.app.feature.playlist.domain.model.ReorderPlaylistCommand
import com.xymusic.app.feature.playlist.domain.model.UpdatePlaylistCommand
import kotlinx.coroutines.flow.Flow

interface PlaylistManagement {
    fun playlists(): Flow<List<PlaylistSummary>>

    suspend fun refreshPlaylists(sort: PlaylistSort = PlaylistSort.UPDATED_DESC): PlaylistResult<Unit>

    suspend fun create(command: CreatePlaylistCommand): PlaylistResult<PlaylistSummary>

    suspend fun update(command: UpdatePlaylistCommand): PlaylistResult<PlaylistSummary>

    suspend fun delete(playlistId: String, expectedVersion: Long): PlaylistResult<Unit>
}

class PlaylistUseCases(private val repository: PlaylistRepository) : PlaylistManagement {
    override fun playlists() = repository.observePlaylists()

    fun playlist(playlistId: String) = repository.observePlaylist(playlistId)

    override suspend fun refreshPlaylists(sort: PlaylistSort) = repository.refreshPlaylists(sort)

    suspend fun refreshPlaylist(playlistId: String) = repository.refreshPlaylist(playlistId)

    suspend fun loadPlaylistPage(playlistId: String, cursor: String? = null) =
        repository.loadPlaylistPage(playlistId, cursor)

    override suspend fun create(command: CreatePlaylistCommand) = repository.create(command)

    override suspend fun update(command: UpdatePlaylistCommand) = repository.update(command)

    override suspend fun delete(playlistId: String, expectedVersion: Long) =
        repository.delete(playlistId, expectedVersion)

    suspend fun addTrack(command: AddPlaylistTrackCommand) = repository.addTrack(command)

    suspend fun removeTrack(command: RemovePlaylistTrackCommand) = repository.removeTrack(command)

    suspend fun reorder(command: ReorderPlaylistCommand) = repository.reorder(command)
}
