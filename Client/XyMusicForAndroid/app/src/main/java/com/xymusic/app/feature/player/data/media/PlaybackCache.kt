package com.xymusic.app.feature.player.data.media

import android.content.Context
import androidx.media3.common.C
import androidx.media3.common.util.UnstableApi
import androidx.media3.database.StandaloneDatabaseProvider
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.cache.Cache
import androidx.media3.datasource.cache.CacheDataSource
import androidx.media3.datasource.cache.CacheEvictor
import androidx.media3.datasource.cache.CacheSpan
import androidx.media3.datasource.cache.ContentMetadata
import androidx.media3.datasource.cache.SimpleCache
import androidx.media3.datasource.okhttp.OkHttpDataSource
import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.core.database.dao.OfflineTrackDao
import com.xymusic.app.core.network.MediaHttpClient
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.feature.player.domain.PlaybackGrantRepository
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.concurrent.atomic.AtomicBoolean
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient

@UnstableApi
interface ActivePlaybackCachePort {
    val cache: Cache

    fun acquirePlaybackPin(cacheKey: String): AutoCloseable
}

@Singleton
@UnstableApi
class PlaybackCache
@Inject
constructor(
    @ApplicationContext private val context: Context,
    settingsRepository: AppSettingsRepository,
    offlineTrackDao: OfflineTrackDao,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : OfflineMediaCache,
    ActivePlaybackCachePort {
    private val evictor = AdjustableLeastRecentlyUsedCacheEvictor()
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
    private val clearMutex = Mutex()
    private val cacheDelegate =
        lazy(LazyThreadSafetyMode.SYNCHRONIZED) {
            SimpleCache(
                context.filesDir.resolve("playback-media"),
                evictor,
                StandaloneDatabaseProvider(context),
            ).also { created -> evictor.onCacheCreated(created) }
        }

    override val cache: Cache
        get() = cacheDelegate.value

    init {
        scope.launch {
            combine(
                settingsRepository.settings.map { settings ->
                    settings.cacheLimitMiB.toLong() * BYTES_PER_MIB
                },
                offlineTrackDao.observeCacheKeys().map { keys -> keys.toSet() },
            ) { maxBytes, persistentPins -> CachePolicy(maxBytes, persistentPins) }
                .distinctUntilChanged()
                .collect { policy ->
                    // Records the policy without touching the cache before first playback.
                    // If the cache is already active, trims excess whole tracks immediately.
                    evictor.updatePolicy(policy.maxBytes, policy.persistentPins)
                    if (cacheDelegate.isInitialized()) {
                        evictor.evictIfNeeded(cacheDelegate.value)
                    }
                }
        }
    }

    override fun pin(cacheKey: String) {
        evictor.pin(cacheKey)
    }

    override fun unpin(cacheKey: String) {
        evictor.unpin(cacheKey)
    }

    override fun promotePin(cacheKey: String) {
        evictor.promotePin(cacheKey)
    }

    override fun acquirePlaybackPin(cacheKey: String): AutoCloseable {
        evictor.pinActivePlayback(cacheKey, System.currentTimeMillis())
        val released = AtomicBoolean(false)
        return AutoCloseable {
            if (released.compareAndSet(false, true)) {
                evictor.unpinActivePlayback(cacheKey)
                if (cacheDelegate.isInitialized()) {
                    evictor.evictIfNeeded(cacheDelegate.value)
                }
            }
        }
    }

    override fun isFullyCached(cacheKey: String, contentLength: Long): Boolean =
        contentLength > 0 && cache.isCached(cacheKey, 0, contentLength)

    override fun cachedContentLength(cacheKey: String): Long? {
        val length = cache.getContentMetadata(cacheKey).get(ContentMetadata.KEY_CONTENT_LENGTH, C.LENGTH_UNSET.toLong())
        return length.takeIf { it > 0 }
    }

    override suspend fun remove(cacheKey: String) = withContext(ioDispatcher) {
        clearMutex.withLock {
            try {
                cache.removeResource(cacheKey)
            } finally {
                evictor.removeAllPins(cacheKey)
            }
        }
    }

    override suspend fun clear() = withContext(ioDispatcher) {
        clearMutex.withLock {
            evictor.clearPins()
            cache.keys.toList().forEach { key ->
                cache.removeResource(key)
                if (key in cache.keys) {
                    val holeSpan =
                        checkNotNull(cache.startReadWriteNonBlocking(key, 0, 1)) {
                            "Playback cache resource is still in use: $key"
                        }
                    check(holeSpan.isHoleSpan) {
                        "Playback cache resource could not be fully removed: $key"
                    }
                    cache.releaseHoleSpan(holeSpan)
                }
            }
            check(cache.keys.isEmpty()) { "Playback cache was not fully cleared" }
        }
    }

    private companion object {
        const val BYTES_PER_MIB = 1024L * 1024L
    }

    private data class CachePolicy(val maxBytes: Long, val persistentPins: Set<String>)
}

@UnstableApi
internal class AdjustableLeastRecentlyUsedCacheEvictor : CacheEvictor {
    private val entriesByKey = mutableMapOf<String, KeyEntry>()
    private var streamingSizeBytes = 0L
    private var maxBytes = Long.MAX_VALUE
    private var evictionEnabled = false
    private val persistentPinnedKeys = mutableSetOf<String>()
    private val optimisticPersistentPinnedKeys = mutableSetOf<String>()
    private val downloadPinCounts = mutableMapOf<String, Int>()
    private val activePlaybackPinCounts = mutableMapOf<String, Int>()

    /**
     * Records the desired streaming cache budget and persistent offline pins without
     * forcing cache initialization. Applied immediately if the cache already exists,
     * or by [onCacheCreated] when playback first initializes the cache.
     */
    @Synchronized
    fun updatePolicy(maxBytes: Long, persistentPins: Set<String>) {
        require(maxBytes > 0) { "Cache limit must be positive" }
        this.maxBytes = maxBytes
        persistentPinnedKeys.clear()
        persistentPinnedKeys.addAll(persistentPins)
        optimisticPersistentPinnedKeys.removeAll(persistentPins)
        evictionEnabled = true
        recomputeStreamingSizeBytes()
    }

    /** Applies the policy recorded before the cache existed and evicts down to it. */
    fun onCacheCreated(cache: Cache) {
        evictIfNeeded(cache)
    }

    fun evictIfNeeded(cache: Cache) {
        evict(cache, incomingLength = 0L, protectedKey = null)
    }

    @Synchronized
    fun clearPins() {
        persistentPinnedKeys.clear()
        optimisticPersistentPinnedKeys.clear()
        downloadPinCounts.clear()
        activePlaybackPinCounts.clear()
        recomputeStreamingSizeBytes()
    }

    @Synchronized
    fun pin(key: String) {
        downloadPinCounts[key] = (downloadPinCounts[key] ?: 0) + 1
        recomputeStreamingSizeBytes()
    }

    @Synchronized
    fun unpin(key: String) {
        val next = (downloadPinCounts[key] ?: 0) - 1
        if (next > 0) downloadPinCounts[key] = next else downloadPinCounts.remove(key)
        recomputeStreamingSizeBytes()
    }

    @Synchronized
    fun promotePin(key: String) {
        if (key !in persistentPinnedKeys) optimisticPersistentPinnedKeys += key
        recomputeStreamingSizeBytes()
    }

    @Synchronized
    fun pinActivePlayback(key: String, touchedAtMs: Long) {
        activePlaybackPinCounts[key] = (activePlaybackPinCounts[key] ?: 0) + 1
        entriesByKey[key]?.let { entry ->
            if (touchedAtMs > entry.lastTouchTimestamp) {
                entry.lastTouchTimestamp = touchedAtMs
            }
        }
    }

    @Synchronized
    fun unpinActivePlayback(key: String) {
        val next = (activePlaybackPinCounts[key] ?: 0) - 1
        if (next > 0) activePlaybackPinCounts[key] = next else activePlaybackPinCounts.remove(key)
    }

    @Synchronized
    fun removeAllPins(key: String) {
        persistentPinnedKeys -= key
        optimisticPersistentPinnedKeys -= key
        downloadPinCounts.remove(key)
        activePlaybackPinCounts.remove(key)
        recomputeStreamingSizeBytes()
    }

    override fun requiresCacheSpanTouches(): Boolean = true

    override fun onCacheInitialized() = Unit

    override fun onStartFile(cache: Cache, key: String, position: Long, length: Long) {
        val offlinePinned = synchronized(this) { isOfflinePinned(key) }
        if (offlinePinned) return
        evict(cache, incomingLength = length.coerceAtLeast(0L), protectedKey = key)
    }

    override fun onSpanAdded(cache: Cache, span: CacheSpan) {
        synchronized(this) {
            addSpanLocked(span)
        }
        evict(cache, incomingLength = 0L, protectedKey = span.key)
    }

    @Synchronized
    override fun onSpanRemoved(cache: Cache, span: CacheSpan) {
        removeSpanLocked(span)
    }

    override fun onSpanTouched(cache: Cache, oldSpan: CacheSpan, newSpan: CacheSpan) {
        synchronized(this) {
            removeSpanLocked(oldSpan)
            addSpanLocked(newSpan)
        }
        evict(cache, incomingLength = 0L, protectedKey = newSpan.key)
    }

    private fun evict(cache: Cache, incomingLength: Long, protectedKey: String?) {
        val skippedKeys = mutableSetOf<String>()
        while (true) {
            val candidate =
                synchronized(this) {
                    selectEvictionCandidateLocked(incomingLength, protectedKey, skippedKeys)
                } ?: return
            candidate.spans.forEach(cache::removeSpan)
            synchronized(this) {
                val remainingBytes = entriesByKey[candidate.key]?.totalBytes ?: 0L
                if (remainingBytes >= candidate.previousBytes) {
                    skippedKeys += candidate.key
                }
            }
        }
    }

    private fun selectEvictionCandidateLocked(
        incomingLength: Long,
        protectedKey: String?,
        skippedKeys: Set<String>,
    ): EvictionCandidate? {
        if (!evictionEnabled || streamingSizeBytes + incomingLength <= maxBytes || entriesByKey.isEmpty()) {
            return null
        }
        val victim =
            entriesByKey.values
                .asSequence()
                .filter { entry -> isEvictableLocked(entry, protectedKey, skippedKeys) }
                .minWithOrNull(compareBy<KeyEntry> { it.lastTouchTimestamp }.thenBy { it.key })
                ?: return null
        return EvictionCandidate(
            key = victim.key,
            spans = victim.spans.toList(),
            previousBytes = victim.totalBytes,
        )
    }

    private fun isEvictableLocked(entry: KeyEntry, protectedKey: String?, skippedKeys: Set<String>): Boolean =
        entry.spans.isNotEmpty() && !isProtectedFromEvictionLocked(entry.key, protectedKey, skippedKeys)

    private fun isProtectedFromEvictionLocked(key: String, protectedKey: String?, skippedKeys: Set<String>): Boolean =
        key == protectedKey || key in skippedKeys || isOfflinePinned(key) || isActivePlaybackPinned(key)

    private fun addSpanLocked(span: CacheSpan) {
        val entry = entriesByKey.getOrPut(span.key) { KeyEntry(span.key) }
        if (entry.spans.add(span)) {
            entry.totalBytes += span.length
            if (!isOfflinePinned(span.key)) {
                streamingSizeBytes += span.length
            }
        }
        if (span.lastTouchTimestamp > entry.lastTouchTimestamp) {
            entry.lastTouchTimestamp = span.lastTouchTimestamp
        }
    }

    private fun removeSpanLocked(span: CacheSpan) {
        val entry = entriesByKey[span.key] ?: return
        if (!entry.spans.remove(span)) return
        entry.totalBytes = (entry.totalBytes - span.length).coerceAtLeast(0L)
        if (!isOfflinePinned(span.key)) {
            streamingSizeBytes = (streamingSizeBytes - span.length).coerceAtLeast(0L)
        }
        if (entry.spans.isEmpty()) {
            entriesByKey.remove(span.key)
        }
    }

    private fun recomputeStreamingSizeBytes() {
        var total = 0L
        entriesByKey.values.forEach { entry ->
            if (!isOfflinePinned(entry.key)) {
                total += entry.totalBytes
            }
        }
        streamingSizeBytes = total
    }

    private fun isOfflinePinned(key: String): Boolean = key in persistentPinnedKeys ||
        key in optimisticPersistentPinnedKeys ||
        (downloadPinCounts[key] ?: 0) > 0

    private fun isActivePlaybackPinned(key: String): Boolean = (activePlaybackPinCounts[key] ?: 0) > 0

    private class KeyEntry(val key: String) {
        val spans = linkedSetOf<CacheSpan>()
        var totalBytes: Long = 0L
        var lastTouchTimestamp: Long = Long.MIN_VALUE
    }

    private data class EvictionCandidate(val key: String, val spans: List<CacheSpan>, val previousBytes: Long)
}

@UnstableApi
fun playbackDataSourceFactory(
    @MediaHttpClient mediaHttpClient: OkHttpClient,
    activePlaybackCache: ActivePlaybackCachePort,
    grantRepository: PlaybackGrantRepository,
    networkPolicy: PlaybackNetworkPolicy,
    sessionIdentityProvider: SessionIdentityProvider,
): DataSource.Factory {
    val networkFactory =
        PolicyEnforcingDataSourceFactory(
            OkHttpDataSource.Factory(mediaHttpClient),
            networkPolicy,
        )
    val lazyGrantUpstreamFactory =
        LazyGrantUpstreamDataSourceFactory(
            networkFactory = networkFactory,
            grantRepository = grantRepository,
            networkPolicy = networkPolicy,
            sessionIdentityProvider = sessionIdentityProvider,
        )
    val cacheFactory =
        deferredCacheDataSourceFactory(
            cacheProvider = { activePlaybackCache.cache },
            upstreamFactory = lazyGrantUpstreamFactory,
        )
    return SessionGuardedPlaybackDataSourceFactory(
        cacheDataSourceFactory = cacheFactory,
        activePlaybackCache = activePlaybackCache,
        sessionIdentityProvider = sessionIdentityProvider,
    )
}

@UnstableApi
internal fun deferredCacheDataSourceFactory(
    cacheProvider: () -> Cache,
    upstreamFactory: DataSource.Factory,
): DataSource.Factory = DataSource.Factory {
    CacheDataSource
        .Factory()
        .setCache(cacheProvider())
        .setUpstreamDataSourceFactory(upstreamFactory)
        .setFlags(CacheDataSource.FLAG_IGNORE_CACHE_ON_ERROR)
        .createDataSource()
}
