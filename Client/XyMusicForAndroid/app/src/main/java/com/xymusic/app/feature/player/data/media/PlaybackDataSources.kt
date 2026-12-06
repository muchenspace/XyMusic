package com.xymusic.app.feature.player.data.media

import android.net.Uri
import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import com.xymusic.app.core.session.ActiveSessionIdentity
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.feature.player.adapter.media3.PlaybackMediaUri
import com.xymusic.app.feature.player.domain.PlaybackGrant
import com.xymusic.app.feature.player.domain.PlaybackGrantRepository
import com.xymusic.app.feature.player.domain.PlayerResult
import java.io.IOException
import java.io.InterruptedIOException
import kotlinx.coroutines.runBlocking

/**
 * Outermost playback DataSource decorator.
 * Enforces an active session identity, restricts opens to canonical xymusic://track/<uuid>
 * URIs, attaches the stable per-track cache key, and pins the track against eviction while open.
 */
@UnstableApi
class SessionGuardedPlaybackDataSourceFactory(
    private val cacheDataSourceFactory: DataSource.Factory,
    private val activePlaybackCache: ActivePlaybackCachePort,
    private val sessionIdentityProvider: SessionIdentityProvider,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = SessionGuardedPlaybackDataSource(
        cacheDataSourceFactory = cacheDataSourceFactory,
        activePlaybackCache = activePlaybackCache,
        sessionIdentityProvider = sessionIdentityProvider,
    )
}

@UnstableApi
private class SessionGuardedPlaybackDataSource(
    private val cacheDataSourceFactory: DataSource.Factory,
    private val activePlaybackCache: ActivePlaybackCachePort,
    private val sessionIdentityProvider: SessionIdentityProvider,
) : DataSource {
    private val transferListeners = mutableListOf<TransferListener>()
    private var delegate: DataSource? = null
    private var activePlaybackPin: AutoCloseable? = null
    private var stableUri: Uri? = null
    private var boundIdentity: ActiveSessionIdentity? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        delegate?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val identity = sessionIdentityProvider.activeIdentity()
            ?: throw IOException("Playback session is unavailable")
        closeCurrent()
        val trackId =
            runCatching { PlaybackMediaUri.trackId(dataSpec.uri) }
                .getOrElse { failure -> throw IOException("Unsupported playback media URI", failure) }
        val cacheKey = PlaybackCacheKeys.forTrack(trackId)
        stableUri = dataSpec.uri
        boundIdentity = identity
        return try {
            requireCurrentIdentity(identity)
            activePlaybackPin = activePlaybackCache.acquirePlaybackPin(cacheKey)
            val cacheSpec = dataSpec.buildUpon().setKey(cacheKey).build()
            val candidate =
                cacheDataSourceFactory.createDataSource().also { source ->
                    transferListeners.forEach(source::addTransferListener)
                }
            delegate = candidate
            val openedLength = candidate.open(cacheSpec)
            requireCurrentIdentity(identity)
            openedLength
        } catch (failure: Exception) {
            closeCurrent()
            stableUri = null
            boundIdentity = null
            throw failure
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        requireCurrentIdentity(boundIdentity ?: throw IOException("Playback data source is not open"))
        if (length == 0) return 0
        return requireNotNull(delegate).read(buffer, offset, length)
    }

    override fun getUri(): Uri? = stableUri

    override fun getResponseHeaders(): Map<String, List<String>> = delegate?.responseHeaders ?: emptyMap()

    override fun close() {
        closeCurrent()
        stableUri = null
        boundIdentity = null
    }

    private fun requireCurrentIdentity(expectedIdentity: ActiveSessionIdentity) {
        if (sessionIdentityProvider.activeIdentity() != expectedIdentity) {
            throw IOException("Playback session changed")
        }
    }

    private fun closeCurrent() {
        runCatching { delegate?.close() }
        delegate = null
        runCatching { activePlaybackPin?.close() }
        activePlaybackPin = null
    }
}

/**
 * Upstream DataSource placed behind Media3 CacheDataSource.
 * Invoked only on cache misses: enforces streaming network policy, resolves a valid playback
 * grant on demand, transparently refreshes once on expired-ticket HTTP errors, and keeps
 * temporary ticket URLs out of SimpleCache metadata by exposing only the canonical track URI.
 */
@UnstableApi
class LazyGrantUpstreamDataSourceFactory(
    private val networkFactory: DataSource.Factory,
    private val grantRepository: PlaybackGrantRepository,
    private val networkPolicy: PlaybackNetworkPolicy,
    private val sessionIdentityProvider: SessionIdentityProvider,
) : DataSource.Factory {
    override fun createDataSource(): DataSource = LazyGrantUpstreamDataSource(
        networkFactory = networkFactory,
        grantRepository = grantRepository,
        networkPolicy = networkPolicy,
        sessionIdentityProvider = sessionIdentityProvider,
    )
}

@UnstableApi
private class LazyGrantUpstreamDataSource(
    private val networkFactory: DataSource.Factory,
    private val grantRepository: PlaybackGrantRepository,
    private val networkPolicy: PlaybackNetworkPolicy,
    private val sessionIdentityProvider: SessionIdentityProvider,
) : DataSource {
    private val transferListeners = mutableListOf<TransferListener>()
    private var upstream: DataSource? = null
    private var canonicalUri: Uri? = null
    private var boundIdentity: ActiveSessionIdentity? = null

    override fun addTransferListener(transferListener: TransferListener) {
        transferListeners += transferListener
        upstream?.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        val identity = sessionIdentityProvider.activeIdentity()
            ?: throw IOException("Playback session is unavailable")
        closeUpstream()
        val trackId = resolveTrackId(dataSpec) ?: throw IOException("Unsupported playback media URI")
        canonicalUri = PlaybackMediaUri.forTrack(trackId)
        boundIdentity = identity
        return try {
            openWithAutomaticGrantRefresh(dataSpec, identity, trackId)
        } catch (failure: Exception) {
            closeUpstream()
            canonicalUri = null
            boundIdentity = null
            throw failure
        }
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        requireCurrentIdentity(boundIdentity ?: throw IOException("Playback upstream source is not open"))
        if (length == 0) return 0
        return requireNotNull(upstream).read(buffer, offset, length)
    }

    override fun getUri(): Uri? = canonicalUri

    override fun getResponseHeaders(): Map<String, List<String>> = upstream?.responseHeaders ?: emptyMap()

    override fun close() {
        closeUpstream()
        canonicalUri = null
        boundIdentity = null
    }

    private fun openWithAutomaticGrantRefresh(
        dataSpec: DataSpec,
        identity: ActiveSessionIdentity,
        trackId: String,
    ): Long = try {
        openWithGrant(dataSpec, identity, trackId, forceRefresh = false)
    } catch (httpError: HttpDataSource.InvalidResponseCodeException) {
        if (httpError.responseCode !in EXPIRED_GRANT_HTTP_STATUS_CODES) throw httpError
        closeUpstream()
        openWithGrant(dataSpec, identity, trackId, forceRefresh = true)
    }

    private fun openWithGrant(
        dataSpec: DataSpec,
        identity: ActiveSessionIdentity,
        trackId: String,
        forceRefresh: Boolean,
    ): Long {
        requireCurrentIdentity(identity)
        networkPolicy.requireStreamingAllowed()
        val grant = resolveGrantBlocking(trackId, forceRefresh)
        requireCurrentIdentity(identity)
        val authorizedSpec = dataSpec.buildUpon().setUri(Uri.parse(grant.streamUrl)).build()
        val candidate =
            networkFactory.createDataSource().also { source ->
                transferListeners.forEach(source::addTransferListener)
            }
        upstream = candidate
        val openedLength = candidate.open(authorizedSpec)
        requireCurrentIdentity(identity)
        return openedLength
    }

    private fun resolveGrantBlocking(trackId: String, forceRefresh: Boolean): PlaybackGrant {
        if (Thread.currentThread().isInterrupted) {
            throw InterruptedIOException("Playback grant resolution cancelled")
        }
        return try {
            runBlocking {
                when (val result = grantRepository.get(trackId = trackId, forceRefresh = forceRefresh)) {
                    is PlayerResult.Success -> result.value
                    is PlayerResult.Failure -> throw IOException("Playback grant is unavailable")
                }
            }
        } catch (interrupted: InterruptedException) {
            Thread.currentThread().interrupt()
            throw InterruptedIOException("Playback grant resolution interrupted").apply { initCause(interrupted) }
        }
    }

    private fun resolveTrackId(dataSpec: DataSpec): String? =
        PlaybackCacheKeys.trackId(dataSpec.key) ?: runCatching { PlaybackMediaUri.trackId(dataSpec.uri) }.getOrNull()

    private fun requireCurrentIdentity(expectedIdentity: ActiveSessionIdentity) {
        if (sessionIdentityProvider.activeIdentity() != expectedIdentity) {
            throw IOException("Playback session changed")
        }
    }

    private fun closeUpstream() {
        runCatching { upstream?.close() }
        upstream = null
    }

    private companion object {
        val EXPIRED_GRANT_HTTP_STATUS_CODES = setOf(401, 403, 404, 410)
    }
}
