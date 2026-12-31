package com.xymusic.app.app.playback

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.R
import com.xymusic.app.core.model.media.Album
import com.xymusic.app.core.model.media.AlbumReference
import com.xymusic.app.core.model.media.Artist
import com.xymusic.app.core.model.media.ArtistReference
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.model.media.TrackDetail
import com.xymusic.app.core.model.player.PlayerQueueItem
import com.xymusic.app.core.ui.media.CatalogAlbumLinkUi
import com.xymusic.app.core.ui.media.CatalogArtistLinkUi
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.domain.error.DomainError
import com.xymusic.app.feature.catalog.domain.CatalogRepository
import com.xymusic.app.feature.catalog.domain.CatalogResult
import com.xymusic.app.feature.catalog.domain.CatalogUseCases
import com.xymusic.app.feature.player.domain.PlayerRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.support.MainDispatcherRule
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Rule
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogPlaybackViewModelTest {
    @get:Rule
    val mainDispatcherRule = MainDispatcherRule()

    @Test
    fun playQueuePreservesTrackOrderAndStartsFromSelectedTrack() = runTest {
        val repository = RecordingPlayerRepository()
        val tracks =
            listOf(
                track("track-1"),
                track("track-2"),
                track("track-3"),
            )
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(repository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(FakeAlbumCatalogRepository()),
            )

        viewModel.playQueue(tracks = tracks, startTrack = tracks[1])
        advanceUntilIdle()

        val request = requireNotNull(repository.lastSetQueueRequest)
        assertThat(request.items.map(PlayerQueueItem::trackId))
            .containsExactly("track-1", "track-2", "track-3")
            .inOrder()
        assertThat(request.items.single { it.queueItemId == request.startQueueItemId }.trackId)
            .isEqualTo("track-2")
        assertThat(request.playWhenReady).isTrue()
    }

    @Test
    fun repeatedTracksStartAtTheSelectedOccurrence() = runTest {
        val repository = RecordingPlayerRepository()
        val tracks = listOf(track("repeat"), track("middle"), track("repeat"))
        var sequence = 0
        val viewModel = CatalogPlaybackViewModel(
            defaultDispatcher = mainDispatcherRule.dispatcher,
            playerUseCases = PlayerUseCases(repository) { "entry-${++sequence}" },
            catalogUseCases = CatalogUseCases(FakeAlbumCatalogRepository()),
        )
        viewModel.playQueue(tracks, tracks.last(), startPositionMs = 4_000)
        advanceUntilIdle()
        val request = requireNotNull(repository.lastSetQueueRequest)
        assertThat(request.startQueueItemId).isEqualTo("entry-3")
        assertThat(request.startPositionMs).isEqualTo(4_000)
    }

    @Test
    fun playNowKeepsSingleTrackQueueBehavior() = runTest {
        val repository = RecordingPlayerRepository()
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(repository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(FakeAlbumCatalogRepository()),
            )

        viewModel.playNow(track("track-1"))
        advanceUntilIdle()

        val request = requireNotNull(repository.lastSetQueueRequest)
        assertThat(request.items.map(PlayerQueueItem::trackId)).containsExactly("track-1")
    }

    @Test
    fun playAlbumLoadsAlbumTracksAndStartsFromFirstTrack() = runTest {
        val playerRepository = RecordingPlayerRepository()
        val catalogRepository =
            FakeAlbumCatalogRepository(
                albumTracksResult =
                CatalogResult.Success(
                    listOf(
                        domainTrack("track-1", trackNumber = 1),
                        domainTrack("track-2", trackNumber = 2),
                    ),
                ),
            )
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(playerRepository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(catalogRepository),
            )

        viewModel.playAlbum("album-1")
        advanceUntilIdle()

        val request = requireNotNull(playerRepository.lastSetQueueRequest)
        assertThat(catalogRepository.requestedAlbumIds).containsExactly("album-1")
        assertThat(request.items.map(PlayerQueueItem::trackId)).containsExactly("track-1", "track-2").inOrder()
        assertThat(request.items.single { it.queueItemId == request.startQueueItemId }.trackId).isEqualTo("track-1")
        assertThat(request.playWhenReady).isTrue()
        assertThat(viewModel.loadingAlbumId.value).isNull()
    }

    @Test
    fun repeatedAlbumTapSharesOneLoadAndANewSelectionSupersedesIt() = runTest {
        val player = RecordingPlayerRepository()
        val resumeAlbum = CompletableDeferred<Unit>()
        val catalog = FakeAlbumCatalogRepository(
            CatalogResult.Success(listOf(domainTrack("old", 1))),
            resumeAlbum,
        )
        val viewModel = CatalogPlaybackViewModel(
            playerUseCases = PlayerUseCases(player) { java.util.UUID.randomUUID().toString() },
            catalogUseCases = CatalogUseCases(catalog),
            defaultDispatcher = mainDispatcherRule.dispatcher,
        )
        viewModel.playAlbum("album-1")
        runCurrent()
        viewModel.playAlbum("album-1")
        runCurrent()
        assertThat(catalog.requestedAlbumIds).containsExactly("album-1")
        viewModel.playNow(track("selected"))
        resumeAlbum.complete(Unit)
        advanceUntilIdle()
        assertThat(viewModel.loadingAlbumId.value).isNull()
        assertThat(player.lastSetQueueRequest?.items?.single()?.trackId).isEqualTo("selected")
    }

    @Test
    fun playAlbumEmitsEmptyMessageWhenAlbumHasNoTracks() = runTest {
        val playerRepository = RecordingPlayerRepository()
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(playerRepository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(FakeAlbumCatalogRepository(CatalogResult.Success(emptyList()))),
            )

        viewModel.playAlbum("album-empty")
        advanceUntilIdle()

        assertThat(playerRepository.lastSetQueueRequest).isNull()
        assertThat(viewModel.effects.first())
            .isEqualTo(CatalogPlaybackUiEffect.ShowMessage(R.string.catalog_album_play_empty))
    }

    @Test
    fun playAlbumEmitsFailureMessageWhenCatalogLoadFails() = runTest {
        val playerRepository = RecordingPlayerRepository()
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(playerRepository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases =
                CatalogUseCases(
                    FakeAlbumCatalogRepository(
                        CatalogResult.Failure(DomainError.Network("offline")),
                    ),
                ),
            )

        viewModel.playAlbum("album-fail")
        advanceUntilIdle()

        assertThat(playerRepository.lastSetQueueRequest).isNull()
        assertThat(viewModel.effects.first())
            .isEqualTo(CatalogPlaybackUiEffect.ShowMessage(R.string.catalog_album_play_failed))
        assertThat(viewModel.loadingAlbumId.value).isNull()
    }

    @Test
    fun toggleOrPlayAlbumTogglesPlaybackWhenCurrentTrackBelongsToSameAlbum() = runTest {
        val currentQueueItem =
            PlayerQueueItem(
                queueItemId = "queue-1",
                trackId = "track-1",
                title = "Track 1",
                artistNames = listOf("Artist"),
                albumTitle = "Album",
                artworkUrl = null,
                artworkCacheKey = null,
                durationMs = 180_000,
                albumId = "album-1",
            )
        val playerRepository =
            RecordingPlayerRepository(
                initialState =
                PlayerState(
                    queue = listOf(currentQueueItem),
                    currentQueueItemId = "queue-1",
                    isPlaying = true,
                    playWhenReady = true,
                ),
            )
        val catalogRepository = FakeAlbumCatalogRepository()
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(playerRepository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(catalogRepository),
            )

        viewModel.toggleOrPlayAlbum("album-1")
        advanceUntilIdle()

        assertThat(playerRepository.togglePlaybackCalls).isEqualTo(1)
        assertThat(catalogRepository.requestedAlbumIds).isEmpty()
        assertThat(playerRepository.lastSetQueueRequest).isNull()
    }

    @Test
    fun toggleOrPlayAlbumLoadsAndPlaysWhenSwitchingToAnotherAlbum() = runTest {
        val currentQueueItem =
            PlayerQueueItem(
                queueItemId = "queue-1",
                trackId = "track-1",
                title = "Track 1",
                artistNames = listOf("Artist"),
                albumTitle = "Album 1",
                artworkUrl = null,
                artworkCacheKey = null,
                durationMs = 180_000,
                albumId = "album-1",
            )
        val playerRepository =
            RecordingPlayerRepository(
                initialState =
                PlayerState(
                    queue = listOf(currentQueueItem),
                    currentQueueItemId = "queue-1",
                    isPlaying = true,
                    playWhenReady = true,
                ),
            )
        val catalogRepository =
            FakeAlbumCatalogRepository(
                albumTracksResult =
                CatalogResult.Success(
                    listOf(domainTrack("track-9", trackNumber = 1, albumId = "album-2")),
                ),
            )
        val viewModel =
            CatalogPlaybackViewModel(
                defaultDispatcher = mainDispatcherRule.dispatcher,
                playerUseCases = PlayerUseCases(playerRepository) { java.util.UUID.randomUUID().toString() },
                catalogUseCases = CatalogUseCases(catalogRepository),
            )

        viewModel.toggleOrPlayAlbum("album-2")
        advanceUntilIdle()

        assertThat(playerRepository.togglePlaybackCalls).isEqualTo(0)
        assertThat(catalogRepository.requestedAlbumIds).containsExactly("album-2")
        val request = requireNotNull(playerRepository.lastSetQueueRequest)
        assertThat(request.items.map(PlayerQueueItem::trackId)).containsExactly("track-9")
        assertThat(request.items.first().albumId).isEqualTo("album-2")
    }
}

private class FakeAlbumCatalogRepository(
    private val albumTracksResult: CatalogResult<List<Track>> = CatalogResult.Success(emptyList()),
    private val resumeAlbum: CompletableDeferred<Unit>? = null,
) : CatalogRepository {
    val requestedAlbumIds = mutableListOf<String>()

    override suspend fun albumTracks(albumId: String): CatalogResult<List<Track>> {
        requestedAlbumIds += albumId
        resumeAlbum?.await()
        return albumTracksResult
    }

    override suspend fun randomAlbums(limit: Int): CatalogResult<List<Album>> = CatalogResult.Success(emptyList())

    override suspend fun randomTracks(limit: Int): CatalogResult<List<Track>> = CatalogResult.Success(emptyList())

    override fun observeTrack(trackId: String): Flow<TrackDetail?> = flowOf(null)

    override fun observeArtist(artistId: String): Flow<Artist?> = flowOf(null)

    override fun observeAlbum(albumId: String): Flow<Album?> = flowOf(null)

    override suspend fun refreshTrack(trackId: String): CatalogResult<Unit> = CatalogResult.Success(Unit)

    override suspend fun refreshArtist(artistId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)

    override suspend fun refreshAlbum(albumId: String, forceRefresh: Boolean): CatalogResult<Unit> =
        CatalogResult.Success(Unit)
}

private data class SetQueueRequest(
    val items: List<PlayerQueueItem>,
    val startQueueItemId: String?,
    val startPositionMs: Long,
    val playWhenReady: Boolean,
)

private class RecordingPlayerRepository(initialState: PlayerState = PlayerState()) : PlayerRepository {
    private val mutableState = MutableStateFlow(initialState)
    override val state: StateFlow<PlayerState> = mutableState

    var lastSetQueueRequest: SetQueueRequest? = null
    var togglePlaybackCalls = 0

    override suspend fun connect(): PlayerResult<Unit> = success()

    override suspend fun disconnect() = Unit

    override suspend fun setQueue(
        items: List<PlayerQueueItem>,
        startQueueItemId: String?,
        startPositionMs: Long,
        playWhenReady: Boolean,
    ): PlayerResult<Unit> {
        lastSetQueueRequest =
            SetQueueRequest(
                items = items,
                startQueueItemId = startQueueItemId,
                startPositionMs = startPositionMs,
                playWhenReady = playWhenReady,
            )
        return success()
    }

    override suspend fun addToQueue(items: List<PlayerQueueItem>): PlayerResult<Unit> = success()

    override suspend fun removeFromQueue(queueItemId: String): PlayerResult<Unit> = success()

    override suspend fun moveQueueItem(queueItemId: String, newIndex: Int): PlayerResult<Unit> = success()

    override suspend fun clearQueue(): PlayerResult<Unit> = success()

    override suspend fun play(): PlayerResult<Unit> = success()

    override suspend fun pause(): PlayerResult<Unit> = success()

    override suspend fun togglePlayback(): PlayerResult<Unit> {
        togglePlaybackCalls += 1
        return success()
    }

    override suspend fun seekTo(positionMs: Long): PlayerResult<Unit> = success()

    override suspend fun seekToQueueItem(queueItemId: String, positionMs: Long): PlayerResult<Unit> = success()

    override suspend fun skipToNext(): PlayerResult<Unit> = success()

    override suspend fun skipToPrevious(): PlayerResult<Unit> = success()

    override suspend fun setRepeatMode(mode: RepeatMode): PlayerResult<Unit> = success()

    override suspend fun setShuffleEnabled(enabled: Boolean): PlayerResult<Unit> = success()

    override suspend fun setPlaybackSpeed(speed: Float): PlayerResult<Unit> = success()

    override suspend fun setSleepTimer(durationMs: Long?): PlayerResult<Unit> = success()

    private fun success(): PlayerResult<Unit> = PlayerResult.Success(Unit)
}

private fun track(id: String): CatalogTrackUi = CatalogTrackUi(
    id = id,
    title = "Track $id",
    artists = listOf(CatalogArtistLinkUi("artist-1", "Artist")),
    album = CatalogAlbumLinkUi("album-1", "Album"),
    artwork = null,
    durationMs = 180_000,
    discNumber = 1,
    trackNumber = 1,
)

private fun domainTrack(id: String, trackNumber: Int, albumId: String = "album-1"): Track = Track(
    id = id,
    title = "Track $id",
    artists = listOf(ArtistReference("artist-1", "Artist")),
    album = AlbumReference(albumId, "Album"),
    artwork = null,
    durationMs = 180_000,
    trackNumber = trackNumber,
    discNumber = 1,
    publishedAtEpochMillis = 0L,
)
