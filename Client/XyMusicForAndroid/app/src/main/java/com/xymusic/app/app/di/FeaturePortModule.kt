package com.xymusic.app.app.di

import com.xymusic.app.feature.auth.domain.AuthUseCases
import com.xymusic.app.feature.auth.domain.SignOut
import com.xymusic.app.feature.player.domain.DownloadedTracks
import com.xymusic.app.feature.player.domain.OfflineTrackUseCases
import com.xymusic.app.feature.player.domain.PlayerUseCases
import com.xymusic.app.feature.player.domain.QueuePlayback
import com.xymusic.app.feature.player.domain.TrackReplay
import com.xymusic.app.feature.playlist.domain.PlaylistManagement
import com.xymusic.app.feature.playlist.domain.PlaylistUseCases
import dagger.Binds
import dagger.Module
import dagger.hilt.InstallIn
import dagger.hilt.components.SingletonComponent

@Module
@InstallIn(SingletonComponent::class)
interface FeaturePortModule {
    @Binds
    fun bindQueuePlayback(useCases: PlayerUseCases): QueuePlayback

    @Binds
    fun bindTrackReplay(useCases: PlayerUseCases): TrackReplay

    @Binds
    fun bindDownloadedTracks(useCases: OfflineTrackUseCases): DownloadedTracks

    @Binds
    fun bindPlaylistManagement(useCases: PlaylistUseCases): PlaylistManagement

    @Binds
    fun bindSignOut(useCases: AuthUseCases): SignOut
}
