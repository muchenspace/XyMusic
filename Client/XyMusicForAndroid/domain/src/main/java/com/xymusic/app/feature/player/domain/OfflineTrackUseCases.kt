package com.xymusic.app.feature.player.domain

import kotlinx.coroutines.flow.Flow

fun interface DownloadedTracks {
    fun observeAll(): Flow<List<OfflineTrack>>
}

class OfflineTrackUseCases(private val repository: OfflineTrackRepository) : DownloadedTracks {
    override fun observeAll() = repository.observeAll()

    fun observeDownloaded(trackId: String) = repository.observeDownloaded(trackId)

    suspend fun download(trackId: String) = repository.download(trackId)

    suspend fun remove(trackId: String) = repository.remove(trackId)
}
