package com.xymusic.app.core.ui.component

import android.app.Application
import android.graphics.Bitmap
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.cache.Cache
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import coil3.asImage
import coil3.decode.DataSource
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.app.session.ServerCacheCleaner
import com.xymusic.app.core.data.media.CoilArtworkPaletteExtractor
import com.xymusic.app.core.database.XyMusicDatabase
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.session.SessionInvalidator
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkPaletteExtractor
import com.xymusic.app.domain.artwork.ArtworkPaletteResult
import com.xymusic.app.domain.artwork.ArtworkPaletteUseCases
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.domain.session.AppSessionProvider
import com.xymusic.app.domain.session.AppSessionState
import com.xymusic.app.feature.player.data.media.OfflineMediaCache
import com.xymusic.app.feature.player.domain.PlaybackGrant
import com.xymusic.app.feature.player.domain.PlaybackGrantRepository
import com.xymusic.app.feature.player.domain.PlayerEvent
import com.xymusic.app.feature.player.domain.PlayerRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.PlayerState
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.feature.search.data.SearchOverviewStore
import com.xymusic.app.feature.search.data.remote.SearchOverviewRemote
import com.xymusic.app.feature.search.domain.model.SearchOverview
import com.xymusic.app.feature.search.domain.model.SearchQuery
import com.xymusic.app.feature.settings.data.ProfileMemoryCache
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import android.graphics.Color as AndroidColor

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@UnstableApi
class AmbientColorExtractorTest {
    private val context: Application = ApplicationProvider.getApplicationContext()

    @Test
    fun softwareDecodeUsesIndependentMemoryEntryAndCropsOffScreenSides() = runTest {
        lateinit var captured: ImageRequest
        val bitmap = Bitmap.createBitmap(128, 48, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.RED)
            for (y in 0 until 48) {
                for (x in 40 until 88) setPixel(x, y, AndroidColor.BLUE)
            }
        }
        val extractor = CoilArtworkPaletteExtractor(context) { request ->
            captured = request
            SuccessResult(image = bitmap.asImage(), request = request, dataSource = DataSource.NETWORK)
        }
        val result = requireNotNull(extractor.extract("https://media.example.test/cover.jpg", "asset"))
        assertThat(captured.allowHardware).isFalse()
        assertThat(captured.memoryCacheKey).isEqualTo("asset:ambient-128")
        assertThat(captured.diskCacheKey).isEqualTo("asset")
        assertThat(result.dominant.color.packed).isEqualTo(0x0000ff)
        assertThat(result.dominant.weight).isEqualTo(1.0)
        assertThat(bitmap.isRecycled).isFalse()
    }

    @Test
    fun whiteFrameIsRemovedBeforeSelectingTheSubject() = runTest {
        val bitmap = Bitmap.createBitmap(64, 64, Bitmap.Config.ARGB_8888).apply {
            eraseColor(AndroidColor.WHITE)
            for (y in 16 until 48) {
                for (x in 16 until 48) setPixel(x, y, AndroidColor.rgb(0xe0, 0x3a, 0x4a))
            }
        }
        val extractor = CoilArtworkPaletteExtractor(context) { request ->
            SuccessResult(image = bitmap.asImage(), request = request, dataSource = DataSource.NETWORK)
        }
        val result = requireNotNull(extractor.extract("https://media.example.test/border.jpg", "frame"))
        assertThat(result.dominant.color.packed).isEqualTo(0xe03a4a)
    }

    @Test
    fun concurrentInFlightMissesShareOneImageRequest() = runTest {
        val requests = AtomicInteger()
        val release = CompletableDeferred<Unit>()
        val bitmap = Bitmap.createBitmap(16, 16, Bitmap.Config.ARGB_8888).apply { eraseColor(AndroidColor.RED) }
        val extractor = CoilArtworkPaletteExtractor(context) { request ->
            requests.incrementAndGet()
            release.await()
            SuccessResult(image = bitmap.asImage(), request = request, dataSource = DataSource.NETWORK)
        }
        val palettes = ArtworkPaletteUseCases(extractor, StandardTestDispatcher(testScheduler))
        val first = async { palettes.load("https://media.example.test/first", "shared") }
        val second = async { palettes.load("https://media.example.test/second", "shared") }
        testScheduler.runCurrent()
        release.complete(Unit)
        val results = awaitAll(first, second)
        assertThat(requests.get()).isEqualTo(1)
        assertThat(results[0]).isInstanceOf(ArtworkPaletteResult.Ready::class.java)
        assertThat(results[1]).isEqualTo(results[0])
    }

    @Test
    fun serverCacheCleanerEvictsAmbientPaletteCache() = runTest {
        val cacheKey = "artwork:server-old:v1"
        var loads = 0
        val palettes = ArtworkPaletteUseCases(
            ArtworkPaletteExtractor { _, _ ->
                loads++
                ArtworkPalette(ArtworkSwatch(Rgb(0x112233), 1.0))
            },
            StandardTestDispatcher(testScheduler),
        )
        repeat(2) { palettes.load("image", cacheKey) }
        assertThat(loads).isEqualTo(1)

        val database =
            Room
                .inMemoryDatabaseBuilder(context, XyMusicDatabase::class.java)
                .allowMainThreadQueries()
                .build()
        val httpClient = OkHttpClient()
        try {
            val cleaner =
                ServerCacheCleaner(
                    context = context,
                    sessionProvider =
                    object : AppSessionProvider {
                        override val sessionState: StateFlow<AppSessionState> =
                            MutableStateFlow<AppSessionState>(AppSessionState.SignedOut)

                        override suspend fun restoreSession() = Unit
                    },
                    sessionInvalidator = SessionInvalidator { },
                    database = database,
                    playerRepository = NoOpPlayerRepository(),
                    playbackGrantRepository =
                    object : PlaybackGrantRepository {
                        override suspend fun get(trackId: String, forceRefresh: Boolean): PlayerResult<PlaybackGrant> =
                            error("Not used")

                        override fun invalidate(trackId: String) = Unit

                        override fun clear() = Unit
                    },
                    offlineMediaCache = NoOpOfflineMediaCache(),
                    searchOverviewStore =
                    object : SearchOverviewStore {
                        override fun observe(query: SearchQuery): Flow<SearchOverview?> = emptyFlow()

                        override suspend fun replace(query: SearchQuery, overview: SearchOverviewRemote) = Unit
                    },
                    profileMemoryCache = ProfileMemoryCache(ServerRuntimeCoordinator()),
                    artworkPalettes = palettes,
                    apiHttpClient = httpClient,
                    authHttpClient = httpClient,
                    mediaHttpClient = httpClient,
                )

            cleaner.clearAllServerData()

            palettes.load("image", cacheKey)
            assertThat(loads).isEqualTo(2)
        } finally {
            database.close()
        }
    }

    private class NoOpOfflineMediaCache : OfflineMediaCache {
        override fun pin(cacheKey: String) = Unit

        override fun unpin(cacheKey: String) = Unit

        override fun promotePin(cacheKey: String) = Unit

        override fun isFullyCached(cacheKey: String, contentLength: Long): Boolean = false

        override fun cachedContentLength(cacheKey: String): Long? = null

        override val cache: Cache
            get() = error("Not used")

        override suspend fun remove(cacheKey: String) = Unit

        override suspend fun clear() = Unit
    }

    private class NoOpPlayerRepository : PlayerRepository {
        override val state: StateFlow<PlayerState> = MutableStateFlow(PlayerState())
        override val events: Flow<PlayerEvent> = emptyFlow()

        override suspend fun connect(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun disconnect() = Unit

        override suspend fun setQueue(
            items: List<PlayerQueueItem>,
            startQueueItemId: String?,
            startPositionMs: Long,
            playWhenReady: Boolean,
        ): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun addToQueue(items: List<PlayerQueueItem>): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun removeFromQueue(queueItemId: String): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun moveQueueItem(queueItemId: String, newIndex: Int): PlayerResult<Unit> =
            PlayerResult.Success(Unit)

        override suspend fun clearQueue(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun play(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun pause(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun togglePlayback(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun seekTo(positionMs: Long): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun seekToQueueItem(queueItemId: String, positionMs: Long): PlayerResult<Unit> =
            PlayerResult.Success(Unit)

        override suspend fun skipToNext(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun skipToPrevious(): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun setRepeatMode(mode: RepeatMode): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun setShuffleEnabled(enabled: Boolean): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun setPlaybackSpeed(speed: Float): PlayerResult<Unit> = PlayerResult.Success(Unit)

        override suspend fun setSleepTimer(durationMs: Long?): PlayerResult<Unit> = PlayerResult.Success(Unit)
    }
}
