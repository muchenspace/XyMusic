package com.xymusic.app.domain.artwork

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive

sealed interface ArtworkPaletteResult {
    data class Ready(val palette: ArtworkPalette) : ArtworkPaletteResult
    data object Empty : ArtworkPaletteResult
    data class Failed(val cause: Exception) : ArtworkPaletteResult
    data object Cancelled : ArtworkPaletteResult
}

/** Shared by playback and handoff. A task lives exactly as long as its last subscriber. */
class ArtworkPaletteUseCases(private val extractor: ArtworkPaletteExtractor, dispatcher: CoroutineDispatcher) {
    private val scope = CoroutineScope(dispatcher + SupervisorJob())
    private val lock = Any()
    private val cache = LinkedHashMap<String, ArtworkPaletteResult>(16, 0.75f, true)
    private val pending = mutableMapOf<String, Request>()

    suspend fun load(artworkUrl: String?, cacheKey: String?): ArtworkPaletteResult {
        currentCoroutineContext().ensureActive()
        val url = artworkUrl?.trim()?.takeIf(String::isNotEmpty) ?: return ArtworkPaletteResult.Empty
        val stableKey = cacheKey?.trim()?.takeIf(String::isNotEmpty)
        val key = stableKey ?: url
        val request = synchronized(lock) {
            cache[key]?.let { return it }
            pending.getOrPut(key) {
                Request(scope.async(start = CoroutineStart.LAZY) { extract(url, stableKey) })
            }.also { it.users++ }
        }
        return try {
            val result = request.task.await()
            synchronized(lock) {
                if (pending[key] !== request) return ArtworkPaletteResult.Cancelled
                if (result is ArtworkPaletteResult.Ready || result == ArtworkPaletteResult.Empty) {
                    cache[key] = result
                    if (cache.size > CACHE_CAPACITY) cache.remove(cache.keys.first())
                }
            }
            result
        } catch (cancelled: CancellationException) {
            // A server change cancels the shared job. Cancellation of this caller must still propagate.
            if (!currentCoroutineContext().isActive) throw cancelled
            ArtworkPaletteResult.Cancelled
        } finally {
            val last = synchronized(lock) {
                request.users--
                request.users == 0 && pending.remove(key, request)
            }
            if (last) request.task.cancel()
        }
    }

    /** Detach under the lock first. A late completion cannot repopulate the next server's cache. */
    fun clear() {
        val requests = synchronized(lock) {
            cache.clear()
            pending.values.toList().also { pending.clear() }
        }
        requests.forEach { it.task.cancel() }
    }

    private suspend fun extract(url: String, cacheKey: String?): ArtworkPaletteResult = try {
        val palette = extractor.extract(url, cacheKey)
        if (palette == null) ArtworkPaletteResult.Empty else ArtworkPaletteResult.Ready(palette)
    } catch (cancelled: CancellationException) {
        throw cancelled
    } catch (failure: Exception) {
        ArtworkPaletteResult.Failed(failure)
    }

    private class Request(val task: Deferred<ArtworkPaletteResult>, var users: Int = 0)

    private companion object {
        const val CACHE_CAPACITY = 256
    }
}
