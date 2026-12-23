package com.xymusic.app.feature.player.data.media

import android.app.Application
import android.net.Uri
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.ContentMetadataMutations
import androidx.media3.datasource.cache.NoOpCacheEvictor
import androidx.media3.datasource.cache.SimpleCache
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.network.ServerGeneration
import com.xymusic.app.core.session.ActiveSessionIdentity
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.data.network.DefaultNetworkMonitor
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.domain.PlaybackGrant
import com.xymusic.app.feature.player.domain.PlaybackGrantRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.model.PlayerFailure
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException
import java.nio.file.Files
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class GrantResolvingDataSourceTest {
    private lateinit var cacheDir: File
    private lateinit var simpleCache: SimpleCache

    @Before
    fun setUp() {
        cacheDir = Files.createTempDirectory("xy-playback-cache-test").toFile()
        simpleCache = SimpleCache(
            cacheDir,
            NoOpCacheEvictor(),
            StandaloneDatabaseProvider(ApplicationProvider.getApplicationContext<Application>()),
        )
    }

    @After
    fun tearDown() {
        simpleCache.release()
        cacheDir.deleteRecursively()
    }

    @Test
    fun cachedTrackReplaysFromDiskWithZeroGrantAndZeroNetworkRequests() {
        val payload = ByteArray(1_024) { index -> (index % 251).toByte() }
        val networkFactory = InMemoryNetworkDataSourceFactory(payload = payload)
        val grantRepository = ScriptedGrantRepository(
            mutableListOf(PlayerResult.Success(progressiveGrant(TICKET_1))),
        )
        val cachePort = RecordingActivePlaybackCachePort(simpleCache)
        val factory = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = cachePort,
            identityProvider = MutableIdentityProvider(IDENTITY),
        )

        val firstRead = readAll(factory.createDataSource(), PlaybackMediaUri.forTrack(TRACK_ID))
        assertThat(firstRead).isEqualTo(payload)
        assertThat(grantRepository.calls).hasSize(1)
        assertThat(networkFactory.openedUris).containsExactly(Uri.parse(streamUrl(TICKET_1)))

        // Simulate expired grants and offline network: replay must hit SimpleCache directly.
        grantRepository.results.clear()
        grantRepository.results += PlayerResult.Failure(PlayerFailure.ConnectionUnavailable)
        networkFactory.failAllOpens = true

        val secondRead = readAll(factory.createDataSource(), PlaybackMediaUri.forTrack(TRACK_ID))
        assertThat(secondRead).isEqualTo(payload)
        assertThat(grantRepository.calls).hasSize(1)
        assertThat(networkFactory.openedUris).hasSize(1)
        assertThat(cachePort.activePinCount).isEqualTo(0)
        assertThat(cachePort.acquiredKeys).containsExactly(CACHE_KEY, CACHE_KEY)
    }

    @Test
    fun cacheMetadataNeverPersistsTemporaryTicketUrl() {
        val payload = ByteArray(256) { 7 }
        val networkFactory = InMemoryNetworkDataSourceFactory(payload = payload)
        val grantRepository = ScriptedGrantRepository(
            mutableListOf(PlayerResult.Success(progressiveGrant(TICKET_1))),
        )
        val factory = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = RecordingActivePlaybackCachePort(simpleCache),
            identityProvider = MutableIdentityProvider(IDENTITY),
        )

        val source = factory.createDataSource()
        source.open(DataSpec.Builder().setUri(PlaybackMediaUri.forTrack(TRACK_ID)).build())
        try {
            assertThat(source.uri).isEqualTo(PlaybackMediaUri.forTrack(TRACK_ID))
            val buffer = ByteArray(256)
            while (source.read(buffer, 0, buffer.size) != C.RESULT_END_OF_INPUT) {
                // Drain stream into SimpleCache.
            }
        } finally {
            source.close()
        }

        val redirectedUri = ContentMetadata.getRedirectedUri(simpleCache.getContentMetadata(CACHE_KEY))
        assertThat(redirectedUri).isNull()
    }

    @Test
    fun expiredTicketHttp401TriggersSingleForceRefreshRetry() {
        val payload = ByteArray(512) { 42 }
        val networkFactory = InMemoryNetworkDataSourceFactory(
            payload = payload,
            failFirstOpenWithHttpCode = 401,
        )
        val grantRepository = ScriptedGrantRepository(
            mutableListOf(
                PlayerResult.Success(progressiveGrant(TICKET_1)),
                PlayerResult.Success(progressiveGrant(TICKET_2)),
            ),
        )
        val factory = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = RecordingActivePlaybackCachePort(simpleCache),
            identityProvider = MutableIdentityProvider(IDENTITY),
        )

        val bytes = readAll(factory.createDataSource(), PlaybackMediaUri.forTrack(TRACK_ID))

        assertThat(bytes).isEqualTo(payload)
        assertThat(grantRepository.calls).containsExactly(
            GrantCall(TRACK_ID, forceRefresh = false),
            GrantCall(TRACK_ID, forceRefresh = true),
        ).inOrder()
        assertThat(networkFactory.openedUris).containsExactly(
            Uri.parse(streamUrl(TICKET_1)),
            Uri.parse(streamUrl(TICKET_2)),
        ).inOrder()
    }

    @Test
    fun playbackRequestsUseTheBoundCacheKeyEvenIfMedia3ReportsARedirect() {
        val payload = ByteArray(256) { 9 }
        val mutations = ContentMetadataMutations()
        ContentMetadataMutations.setRedirectedUri(mutations, Uri.parse(streamUrl("expired-ticket")))
        simpleCache.applyContentMetadataMutations(CACHE_KEY, mutations)

        val networkFactory = InMemoryNetworkDataSourceFactory(payload = payload)
        val grantRepository = ScriptedGrantRepository(
            mutableListOf(PlayerResult.Success(progressiveGrant(TICKET_2))),
        )
        val factory = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = RecordingActivePlaybackCachePort(simpleCache),
            identityProvider = MutableIdentityProvider(IDENTITY),
        )

        val bytes = readAll(factory.createDataSource(), PlaybackMediaUri.forTrack(TRACK_ID))

        assertThat(bytes).isEqualTo(payload)
        assertThat(networkFactory.openedUris).containsExactly(Uri.parse(streamUrl(TICKET_2)))
    }

    @Test
    fun nonCanonicalUriIsRejectedBeforeTouchingCacheOrGrant() {
        val grantRepository = ScriptedGrantRepository(mutableListOf())
        val networkFactory = InMemoryNetworkDataSourceFactory(payload = ByteArray(16))
        val cachePort = RecordingActivePlaybackCachePort(simpleCache)
        val source = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = cachePort,
            identityProvider = MutableIdentityProvider(IDENTITY),
        ).createDataSource()

        val failure = runCatching {
            source.open(DataSpec.Builder().setUri(Uri.parse(streamUrl(TICKET_1))).build())
        }.exceptionOrNull()

        assertThat(failure).isInstanceOf(IOException::class.java)
        assertThat(grantRepository.calls).isEmpty()
        assertThat(networkFactory.openedUris).isEmpty()
        assertThat(cachePort.acquiredKeys).isEmpty()
    }

    @Test
    fun unauthenticatedSessionIsRejectedAndSwitchingSessionStopsReads() {
        val payload = ByteArray(64) { 3 }
        val identityProvider = MutableIdentityProvider(null)
        val grantRepository = ScriptedGrantRepository(
            mutableListOf(PlayerResult.Success(progressiveGrant(TICKET_1))),
        )
        val networkFactory = InMemoryNetworkDataSourceFactory(payload = payload)
        val cachePort = RecordingActivePlaybackCachePort(simpleCache)
        val factory = pipelineFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            cachePort = cachePort,
            identityProvider = identityProvider,
        )

        val unauthenticatedFailure = runCatching {
            factory.createDataSource().open(DataSpec.Builder().setUri(PlaybackMediaUri.forTrack(TRACK_ID)).build())
        }.exceptionOrNull()
        assertThat(unauthenticatedFailure).isInstanceOf(IOException::class.java)

        identityProvider.identity = IDENTITY
        val source = factory.createDataSource()
        source.open(DataSpec.Builder().setUri(PlaybackMediaUri.forTrack(TRACK_ID)).build())
        assertThat(cachePort.activePinCount).isEqualTo(1)

        identityProvider.identity = OTHER_IDENTITY
        val readFailure = runCatching { source.read(ByteArray(8), 0, 8) }.exceptionOrNull()
        assertThat(readFailure).isInstanceOf(IOException::class.java)
        source.close()
        assertThat(cachePort.activePinCount).isEqualTo(0)
    }

    private fun pipelineFactory(
        networkFactory: DataSource.Factory,
        grantRepository: PlaybackGrantRepository,
        cachePort: ActivePlaybackCachePort,
        identityProvider: SessionIdentityProvider,
    ): DataSource.Factory {
        val networkPolicy =
            PlaybackNetworkPolicy(
                networkMonitor = DefaultNetworkMonitor(
                    ApplicationProvider.getApplicationContext(),
                    Dispatchers.Unconfined,
                ),
                settingsRepository = StaticSettingsRepository(
                    AppSettings(mobileDataPolicy = MobileDataPolicy.ALLOW_STREAMING),
                ),
                ioDispatcher = Dispatchers.Unconfined,
            )
        val upstreamFactory =
            LazyGrantUpstreamDataSourceFactory(
                networkFactory = networkFactory,
                grantRepository = grantRepository,
                networkPolicy = networkPolicy,
                sessionIdentityProvider = identityProvider,
            )
        val cacheFactory =
            deferredCacheDataSourceFactory(
                cacheProvider = { cachePort.cache },
                upstreamFactory = upstreamFactory,
            )
        return SessionGuardedPlaybackDataSourceFactory(
            cacheDataSourceFactory = cacheFactory,
            activePlaybackCache = cachePort,
            sessionIdentityProvider = identityProvider,
        )
    }

    private fun readAll(source: DataSource, uri: Uri): ByteArray {
        val output = ByteArrayOutputStream()
        try {
            source.open(DataSpec.Builder().setUri(uri).build())
            val buffer = ByteArray(128)
            while (true) {
                val read = source.read(buffer, 0, buffer.size)
                if (read == C.RESULT_END_OF_INPUT) break
                output.write(buffer, 0, read)
            }
        } finally {
            source.close()
        }
        return output.toByteArray()
    }

    private class MutableIdentityProvider(var identity: ActiveSessionIdentity?) : SessionIdentityProvider {
        override fun activeIdentity(): ActiveSessionIdentity? = identity
    }

    private class StaticSettingsRepository(initial: AppSettings) : AppSettingsRepository {
        private val flow = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = flow

        override suspend fun update(settings: AppSettings) {
            flow.value = settings
        }

        override suspend fun mutate(transform: (AppSettings) -> AppSettings) {
            flow.value = transform(flow.value)
        }

        override suspend fun reset() {
            flow.value = AppSettings()
        }
    }

    private class RecordingActivePlaybackCachePort(override val cache: Cache) : ActivePlaybackCachePort {
        val acquiredKeys = mutableListOf<String>()
        var activePinCount = 0

        override fun acquirePlaybackPin(cacheKey: String): AutoCloseable {
            acquiredKeys += cacheKey
            activePinCount += 1
            var closed = false
            return AutoCloseable {
                if (!closed) {
                    closed = true
                    activePinCount -= 1
                }
            }
        }
    }

    private data class GrantCall(val trackId: String, val forceRefresh: Boolean)

    private class ScriptedGrantRepository(val results: MutableList<PlayerResult<PlaybackGrant>>) :
        PlaybackGrantRepository {
        val calls = mutableListOf<GrantCall>()

        override suspend fun get(trackId: String, forceRefresh: Boolean): PlayerResult<PlaybackGrant> {
            calls += GrantCall(trackId, forceRefresh)
            return if (results.size > 1) results.removeAt(0) else results.first()
        }

        override fun invalidate(trackId: String) = Unit

        override fun clear() = Unit
    }

    private class InMemoryNetworkDataSourceFactory(
        private val payload: ByteArray,
        private var failFirstOpenWithHttpCode: Int? = null,
    ) : DataSource.Factory {
        val openedUris = mutableListOf<Uri>()
        var failAllOpens = false

        override fun createDataSource(): DataSource = object : DataSource {
            private var uri: Uri? = null
            private var offset = 0
            private var remaining = 0

            override fun addTransferListener(transferListener: TransferListener) = Unit

            override fun open(dataSpec: DataSpec): Long {
                openedUris += dataSpec.uri
                if (failAllOpens) throw IOException("Network unavailable")
                failFirstOpenWithHttpCode?.let { code ->
                    failFirstOpenWithHttpCode = null
                    throw HttpDataSource.InvalidResponseCodeException(
                        code,
                        "Expired ticket",
                        null,
                        emptyMap(),
                        dataSpec,
                        ByteArray(0),
                    )
                }
                uri = dataSpec.uri
                offset = dataSpec.position.toInt()
                val available = (payload.size - offset).coerceAtLeast(0)
                remaining =
                    if (dataSpec.length == C.LENGTH_UNSET.toLong()) {
                        available
                    } else {
                        minOf(available.toLong(), dataSpec.length).toInt()
                    }
                return remaining.toLong()
            }

            override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
                if (remaining <= 0) return C.RESULT_END_OF_INPUT
                val toCopy = minOf(length, remaining)
                System.arraycopy(payload, this.offset, buffer, offset, toCopy)
                this.offset += toCopy
                remaining -= toCopy
                return toCopy
            }

            override fun getUri(): Uri? = uri

            override fun getResponseHeaders(): Map<String, List<String>> = emptyMap()

            override fun close() {
                uri = null
                remaining = 0
            }
        }
    }

    private fun progressiveGrant(ticket: String) = PlaybackGrant(
        trackId = TRACK_ID,
        streamUrl = streamUrl(ticket),
        expiresAtEpochMillis = Long.MAX_VALUE,
        mimeType = "audio/mpeg",
        codec = "mp3",
        container = "mp3",
        bitrate = 320_000,
        sampleRate = 44_100,
        contentLength = 1_024L,
        durationMs = 180_000L,
    )

    private fun streamUrl(ticket: String): String = "$BASE?ticket=$ticket"

    private companion object {
        const val TRACK_ID = "00000000-0000-0000-0000-000000000001"
        const val CACHE_KEY = "track:$TRACK_ID"
        const val SESSION_ID = "10000000-0000-0000-0000-000000000001"
        const val OTHER_SESSION_ID = "10000000-0000-0000-0000-000000000002"
        const val TICKET_1 = "ticket-value-1"
        const val TICKET_2 = "ticket-value-2"
        const val BASE = "https://media.example.test/api/v1/playback/streams/$TRACK_ID"

        val IDENTITY = ActiveSessionIdentity(
            userId = "alice",
            sessionId = SESSION_ID,
            serverGeneration = ServerGeneration(0),
        )
        val OTHER_IDENTITY = ActiveSessionIdentity(
            userId = "bob",
            sessionId = OTHER_SESSION_ID,
            serverGeneration = ServerGeneration(0),
        )
    }
}
