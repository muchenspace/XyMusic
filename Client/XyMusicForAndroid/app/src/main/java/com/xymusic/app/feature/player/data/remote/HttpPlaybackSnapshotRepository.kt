package com.xymusic.app.feature.player.data.remote

import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.core.common.runCatchingPreservingCancellation
import com.xymusic.app.core.data.media.CatalogLocalDataSource
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.security.TokenVault
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.core.session.SessionMutationCoordinator
import com.xymusic.app.data.network.SessionRequestContext
import com.xymusic.app.domain.server.ServerConfigRepository
import com.xymusic.app.feature.player.data.local.PlaybackSnapshotStore
import com.xymusic.app.feature.player.domain.PlaybackSnapshot
import com.xymusic.app.feature.player.domain.PlaybackSnapshotRepository
import com.xymusic.app.feature.player.domain.PlaybackSnapshotWrite
import com.xymusic.app.feature.player.domain.SnapshotOwner
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import com.xymusic.app.feature.player.domain.isValidPlayerQueue
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import java.time.Clock
import java.time.Instant
import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.withContext

@Singleton
class HttpPlaybackSnapshotRepository
@Inject
constructor(
    private val api: PlaybackSnapshotApi,
    private val store: PlaybackSnapshotStore,
    private val catalog: CatalogLocalDataSource,
    private val sessions: SessionIdentityProvider,
    private val sessionMutations: SessionMutationCoordinator,
    private val servers: ServerConfigRepository,
    private val runtime: ServerRuntimeCoordinator,
    private val tokenVault: TokenVault,
    private val clock: Clock,
    @IoDispatcher private val ioDispatcher: CoroutineDispatcher,
) : PlaybackSnapshotRepository {
    @Volatile
    private var latestRemote: Pair<SnapshotOwner, Long>? = null

    override fun activeOwner(): SnapshotOwner? {
        val identity = sessions.activeIdentity() ?: return null
        val server = servers.currentEndpoint() ?: return null
        if (!runtime.isCurrent(identity.serverGeneration)) return null
        return SnapshotOwner(server.displayValue, identity.userId, identity.sessionId, identity.serverGeneration.value)
    }

    override fun lastLocalEvent(owner: SnapshotOwner): Long = store.lastLocalEvent(owner)

    override fun latestRemoteEvent(owner: SnapshotOwner): Long =
        latestRemote?.takeIf { it.first == owner }?.second ?: 0L

    override fun markLocalEvent(owner: SnapshotOwner, occurredAtEpochMillis: Long) {
        if (owner == activeOwner()) store.markLocalEvent(owner, occurredAtEpochMillis)
    }

    override fun handledRevision(owner: SnapshotOwner): Long = store.handledRevision(owner)

    override fun handledPauseId(owner: SnapshotOwner): String? = store.handledPauseId(owner)

    override fun markHandled(owner: SnapshotOwner, revision: Long, pauseId: String) {
        if (owner == activeOwner()) store.markHandled(owner, revision, pauseId)
    }

    override suspend fun latest(owner: SnapshotOwner): PlaybackSnapshot? = withContext(ioDispatcher) {
        runCatchingPreservingCancellation {
            val context = requestContext(owner) ?: return@withContext null
            val response = api.latest(
                context = context,
                afterRevision = handledRevision(owner).takeIf { it in 1..MAX_SAFE_JSON_INTEGER },
                afterOccurredAt = lastLocalEvent(owner).takeIf { it > 0 }
                    ?.let { Instant.ofEpochMilli(it).toString() },
                excludePauseId = handledPauseId(owner)?.takeIf { value ->
                    runCatching { UUID.fromString(value).toString().equals(value, ignoreCase = true) }
                        .getOrDefault(false)
                },
            )
            if (!response.isSuccessful) {
                response.errorBody()?.close()
                return@withContext null
            }
            val dto = response.body()?.snapshot ?: return@withContext null
            if (owner != activeOwner() ||
                dto.state != SnapshotState.PAUSED.name ||
                dto.revision <= handledRevision(owner) ||
                dto.pauseId == handledPauseId(owner)
            ) {
                return@withContext null
            }
            cacheSnapshot(owner, dto)
        }.getOrNull()
    }

    private suspend fun cacheSnapshot(owner: SnapshotOwner, dto: PlaybackSnapshotDto): PlaybackSnapshot? {
        val snapshot = dto.toSnapshot()
        return sessionMutations.mutate {
            if (owner != activeOwner() || snapshot.occurredAtEpochMillis <= lastLocalEvent(owner)) return@mutate null
            // Only the catalog write is deduplicated. Build one SQL batch at a time
            // so a large handoff does not also allocate a second copy of every page.
            val cachedAt = clock.millis()
            val batches = dto.tracks.asSequence().distinctBy(TrackSummaryDto::id).chunked(CACHE_BATCH_SIZE)
            for (batch in batches) {
                if (owner != activeOwner()) return@mutate null
                catalog.mergeTrackSummaries(batch, cachedAt)
            }
            if (owner != activeOwner()) return@mutate null
            latestRemote = owner to maxOf(latestRemoteEvent(owner), snapshot.occurredAtEpochMillis)
            snapshot
        }
    }

    override suspend fun confirm(owner: SnapshotOwner, snapshot: PlaybackSnapshot, claim: Boolean): Boolean =
        withContext(ioDispatcher) {
            runCatchingPreservingCancellation {
                val context = requestContext(owner) ?: return@withContext false
                val response = api.confirm(context, ConfirmPlaybackDto(snapshot.pauseId, snapshot.revision, claim))
                response.errorBody()?.close()
                owner == activeOwner() && response.isSuccessful && response.body()?.valid == true
            }.getOrDefault(false)
        }

    override suspend fun publish(owner: SnapshotOwner, snapshot: PlaybackSnapshotWrite): SnapshotWriteResult =
        withContext(ioDispatcher) {
            runCatchingPreservingCancellation {
                val context = requestContext(owner) ?: return@withContext SnapshotWriteResult.FAILED
                val response = api.publish(
                    context,
                    PlaybackSnapshotWriteDto(
                        queueId = snapshot.queueId,
                        trackIds = snapshot.trackIds,
                        currentIndex = snapshot.currentIndex,
                        positionMs = snapshot.positionMs,
                        occurredAt = Instant.ofEpochMilli(snapshot.occurredAtEpochMillis).toString(),
                        state = snapshot.state.name,
                        pauseId = snapshot.pauseId,
                    ),
                )
                response.errorBody()?.close()
                when {
                    owner != activeOwner() -> SnapshotWriteResult.FAILED
                    response.code() == 409 -> SnapshotWriteResult.QUEUE_CONFLICT
                    response.isSuccessful -> SnapshotWriteResult.SAVED
                    else -> SnapshotWriteResult.FAILED
                }
            }.getOrDefault(SnapshotWriteResult.FAILED)
        }

    // Bind this specific login before Retrofit queues the call. A later sign-in must
    // never cause a previously captured queue to be uploaded with the new credentials.
    private fun requestContext(owner: SnapshotOwner): SessionRequestContext? {
        val identity = sessions.activeIdentity() ?: return null
        val endpoint = servers.currentEndpoint() ?: return null
        val tokens = tokenVault.read() ?: return null
        if (
            tokens.userId != owner.userId ||
            tokens.sessionId != owner.sessionId ||
            endpoint.displayValue != owner.server ||
            identity.serverGeneration.value != owner.serverGeneration ||
            owner != activeOwner()
        ) {
            return null
        }
        return SessionRequestContext(
            userId = owner.userId,
            sessionId = owner.sessionId,
            serverGeneration = identity.serverGeneration,
            serverEndpoint = endpoint,
            accessToken = tokens.accessToken,
        )
    }

    private companion object {
        const val CACHE_BATCH_SIZE = 500
        const val MAX_SAFE_JSON_INTEGER = 9_007_199_254_740_991L
    }
}

private fun PlaybackSnapshotDto.toSnapshot(): PlaybackSnapshot {
    UUID.fromString(queueId)
    UUID.fromString(pauseId)
    require(currentIndex in tracks.indices)
    val items = tracks.map { track ->
        PlayerQueueItem(
            queueItemId = UUID.randomUUID().toString(),
            trackId = track.id,
            title = track.title,
            artistNames = track.artists.map { it.name },
            albumTitle = track.album?.title,
            artworkUrl = track.artwork?.url,
            artworkCacheKey = track.artwork?.cacheKey,
            durationMs = track.durationMs,
            albumId = track.album?.id,
        )
    }
    require(isValidPlayerQueue(items, items[currentIndex].queueItemId, positionMs))
    return PlaybackSnapshot(
        revision = revision,
        sourcePlatform = sourcePlatform,
        queueId = queueId,
        tracks = items,
        currentIndex = currentIndex,
        positionMs = positionMs,
        occurredAtEpochMillis = Instant.parse(occurredAt).toEpochMilli(),
        state = SnapshotState.valueOf(state),
        pauseId = pauseId,
    )
}
