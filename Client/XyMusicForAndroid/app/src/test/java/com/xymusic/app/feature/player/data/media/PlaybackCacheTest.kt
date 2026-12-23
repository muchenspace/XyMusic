package com.xymusic.app.feature.player.data.media

import android.app.Application
import android.content.Context
import android.content.ContextWrapper
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheSpan
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.database.dao.OfflineTrackDao
import com.xymusic.app.core.database.entity.OfflineTrackEntity
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import java.io.File
import java.lang.reflect.Proxy
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@UnstableApi
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
class PlaybackCacheTest {
    @Test
    fun constructionDoesNotReadTheCacheDirectory() {
        val context =
            object : ContextWrapper(
                ApplicationProvider.getApplicationContext<Context>(),
            ) {
                var filesDirReadCount = 0

                override fun getFilesDir(): File {
                    filesDirReadCount += 1
                    error("Cache directory must be resolved lazily")
                }
            }

        PlaybackCache(
            context = context,
            settingsRepository = EmptySettingsRepository,
            offlineTrackDao = EmptyOfflineTrackDao,
            ioDispatcher = Dispatchers.Unconfined,
        )

        assertThat(context.filesDirReadCount).isEqualTo(0)
    }

    @Test
    fun cacheDataSourceFactoryDefersCacheLookupUntilSourceCreation() {
        var cacheLookupCount = 0
        val factory =
            deferredCacheDataSourceFactory(
                cacheProvider = {
                    cacheLookupCount += 1
                    throw ExpectedCacheLookup()
                },
                upstreamFactory = DataSource.Factory { error("Upstream source must not be created") },
            )

        assertThat(cacheLookupCount).isEqualTo(0)

        val failure = runCatching { factory.createDataSource() }.exceptionOrNull()

        assertThat(failure).isInstanceOf(ExpectedCacheLookup::class.java)
        assertThat(cacheLookupCount).isEqualTo(1)
    }

    @Test
    fun loweringCacheLimitImmediatelyEvictsLeastRecentlyUsedWholeTrack() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        cache.add(cachedSpan(key = "old", position = 0, length = 60, lastTouchTimestamp = 1))
        cache.add(cachedSpan(key = "new", position = 0, length = 60, lastTouchTimestamp = 2))

        evictor.updatePolicy(maxBytes = 200, persistentPins = emptySet())
        evictor.onCacheCreated(cache.delegate)
        assertThat(cache.removedKeys).isEmpty()

        evictor.updatePolicy(maxBytes = 100, persistentPins = emptySet())
        evictor.evictIfNeeded(cache.delegate)

        assertThat(cache.removedKeys).containsExactly("old")
        assertThat(cache.activeKeys).containsExactly("new")
    }

    @Test
    fun offlineDownloadedTracksDoNotConsumeStreamingCacheBudget() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        cache.add(cachedSpan(key = "downloaded-1", position = 0, length = 200, lastTouchTimestamp = 1))
        cache.add(cachedSpan(key = "downloaded-2", position = 0, length = 200, lastTouchTimestamp = 2))
        cache.add(cachedSpan(key = "streamed", position = 0, length = 80, lastTouchTimestamp = 3))

        evictor.updatePolicy(
            maxBytes = 100,
            persistentPins = setOf("downloaded-1", "downloaded-2"),
        )
        evictor.onCacheCreated(cache.delegate)

        assertThat(cache.removedKeys).isEmpty()
        assertThat(cache.activeKeys).containsExactly("downloaded-1", "downloaded-2", "streamed")

        evictor.pin("downloading-now")
        evictor.onStartFile(cache.delegate, "downloading-now", 0, 150)

        assertThat(cache.removedKeys).isEmpty()
        assertThat(cache.activeKeys).containsExactly("downloaded-1", "downloaded-2", "streamed")
    }

    @Test
    fun multiSpanEvictionRemovesWholeOldestTrackAndPreservesNewerTrackOpeningFragment() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        // Track A's opening fragment (ts=10) is older than Track B's (ts=15),
        // but Track A was finished more recently (ts=30 > ts=25), so Track B must be evicted whole.
        cache.add(cachedSpan(key = "track-a", position = 0, length = 40, lastTouchTimestamp = 10))
        cache.add(cachedSpan(key = "track-a", position = 40, length = 40, lastTouchTimestamp = 30))
        cache.add(cachedSpan(key = "track-b", position = 0, length = 40, lastTouchTimestamp = 15))
        cache.add(cachedSpan(key = "track-b", position = 40, length = 40, lastTouchTimestamp = 25))

        evictor.updatePolicy(maxBytes = 100, persistentPins = emptySet())
        evictor.onCacheCreated(cache.delegate)

        assertThat(cache.activeKeys).containsExactly("track-a")
        assertThat(cache.activeSpanPositions("track-a")).containsExactly(0L, 40L)
        assertThat(cache.removedKeys).containsExactly("track-b", "track-b")
    }

    @Test
    fun activePlaybackPinProtectsPlayingTrackWhileStillCountingTowardBudget() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        cache.add(cachedSpan(key = "playing", position = 0, length = 60, lastTouchTimestamp = 1))
        cache.add(cachedSpan(key = "idle", position = 0, length = 60, lastTouchTimestamp = 2))

        evictor.pinActivePlayback("playing", touchedAtMs = 1)
        evictor.updatePolicy(maxBytes = 100, persistentPins = emptySet())
        evictor.onCacheCreated(cache.delegate)

        assertThat(cache.removedKeys).containsExactly("idle")
        assertThat(cache.activeKeys).containsExactly("playing")
    }

    @Test
    fun releasingTheLastDownloadPinReturnsTheEntryToItsLruPosition() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        cache.add(cachedSpan("download", 0, 80, 1))
        cache.add(cachedSpan("other", 0, 80, 2))
        evictor.pin("download")
        evictor.pin("download")
        evictor.updatePolicy(maxBytes = 100, persistentPins = emptySet())
        evictor.unpin("download")
        evictor.evictIfNeeded(cache.delegate)
        assertThat(cache.removedKeys).isEmpty()
        evictor.unpin("download")
        evictor.evictIfNeeded(cache.delegate)
        assertThat(cache.removedKeys).containsExactly("download")
    }

    @Test
    fun promotingAndThenRemovingOfflinePinsPreservesAgeAndByteAccounting() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        cache.add(cachedSpan("download", 0, 60, 1))
        cache.add(cachedSpan("other", 0, 60, 2))
        evictor.pin("download")
        evictor.promotePin("download")
        evictor.unpin("download")
        evictor.updatePolicy(maxBytes = 100, persistentPins = setOf("download"))
        evictor.evictIfNeeded(cache.delegate)
        assertThat(cache.removedKeys).isEmpty()
        evictor.pinActivePlayback("download", touchedAtMs = 3)
        evictor.unpinActivePlayback("download")
        evictor.updatePolicy(maxBytes = 100, persistentPins = emptySet())
        evictor.evictIfNeeded(cache.delegate)
        assertThat(cache.removedKeys).containsExactly("other")
    }

    @Test
    fun trimmingLargeCacheRespectsTouchesAndDoesNotEvictOfflineTracks() {
        val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
        val cache = RecordingCache(evictor)
        repeat(1_000) { index -> cache.add(cachedSpan("t$index", 0, 10, index.toLong())) }
        evictor.updatePolicy(maxBytes = 30, persistentPins = setOf("t2"))
        evictor.pinActivePlayback("t1", touchedAtMs = 1_001)
        evictor.unpinActivePlayback("t1")
        evictor.evictIfNeeded(cache.delegate)
        assertThat(cache.activeKeys).containsExactly("t1", "t2", "t998", "t999")
        assertThat(cache.removedKeys).hasSize(996)
    }

    private object EmptySettingsRepository : AppSettingsRepository {
        override val settings: Flow<AppSettings> = emptyFlow()

        override suspend fun update(settings: AppSettings) = Unit

        override suspend fun mutate(transform: (AppSettings) -> AppSettings) = Unit

        override suspend fun reset() = Unit
    }

    private object EmptyOfflineTrackDao : OfflineTrackDao {
        override fun observeAll(ownerUserId: String): Flow<List<OfflineTrackEntity>> = emptyFlow()

        override fun observeDownloaded(ownerUserId: String, trackId: String): Flow<Boolean> = emptyFlow()

        override suspend fun track(ownerUserId: String, trackId: String): OfflineTrackEntity? = null

        override suspend fun tracks(ownerUserId: String): List<OfflineTrackEntity> = emptyList()

        override fun observeCacheKeys(): Flow<List<String>> = emptyFlow()

        override suspend fun cacheKeyReferenceCount(cacheKey: String): Int = 0

        override suspend fun upsert(track: OfflineTrackEntity) = Unit

        override suspend fun delete(ownerUserId: String, trackId: String): Int = 0

        override suspend fun deleteOwner(ownerUserId: String): Int = 0

        override suspend fun clear(): Int = 0
    }

    private class ExpectedCacheLookup : RuntimeException()

    private class RecordingCache(private val evictor: AdjustableLeastRecentlyUsedCacheEvictor) {
        private val spans = linkedSetOf<CacheSpan>()
        val removedKeys = mutableListOf<String>()
        val activeKeys: Set<String>
            get() = spans.mapTo(linkedSetOf(), CacheSpan::key)

        fun activeSpanPositions(key: String): List<Long> = spans.filter { it.key == key }.map(CacheSpan::position)

        val delegate: Cache =
            Proxy.newProxyInstance(
                Cache::class.java.classLoader,
                arrayOf(Cache::class.java),
            ) { _, method, args ->
                when (method.name) {
                    "removeSpan" -> {
                        val span = args!![0] as CacheSpan
                        if (spans.remove(span)) {
                            removedKeys += span.key
                            evictor.onSpanRemoved(delegate, span)
                        }
                        Unit
                    }

                    "getCacheSpace" -> spans.sumOf(CacheSpan::length)
                    "getKeys" -> activeKeys
                    "getCachedSpans" -> java.util.TreeSet(spans)
                    "getUid" -> 1L
                    "isCached" -> false
                    "getCachedLength", "getCachedBytes" -> 0L
                    "toString" -> "RecordingCache"
                    "hashCode" -> System.identityHashCode(this)
                    "equals" -> args?.firstOrNull() === this
                    else -> defaultValue(method.returnType)
                }
            } as Cache

        fun add(span: CacheSpan) {
            spans += span
            evictor.onSpanAdded(delegate, span)
        }
    }

    private companion object {
        fun cachedSpan(key: String, position: Long, length: Long, lastTouchTimestamp: Long): CacheSpan =
            CacheSpan(key, position, length, lastTouchTimestamp, File("$key.$position.cache"))

        fun defaultValue(type: Class<*>): Any? = when (type) {
            java.lang.Boolean.TYPE -> false
            java.lang.Byte.TYPE -> 0.toByte()
            java.lang.Short.TYPE -> 0.toShort()
            java.lang.Integer.TYPE -> 0
            java.lang.Long.TYPE -> 0L
            java.lang.Float.TYPE -> 0f
            java.lang.Double.TYPE -> 0.0
            java.lang.Character.TYPE -> '\u0000'
            else -> null
        }
    }
}
