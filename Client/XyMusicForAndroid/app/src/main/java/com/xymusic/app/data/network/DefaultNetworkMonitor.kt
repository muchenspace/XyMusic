package com.xymusic.app.data.network

import android.content.Context
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.os.SystemClock
import com.xymusic.app.core.common.IoDispatcher
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.launch

@Singleton
class DefaultNetworkMonitor
@Inject
constructor(
    @ApplicationContext context: Context,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
) {
    private val connectivityManager =
        context.getSystemService(ConnectivityManager::class.java)
    private val scope = CoroutineScope(SupervisorJob() + ioDispatcher)

    @Volatile
    private var activeNetworkState: ActiveNetworkState? = null

    @Volatile
    private var fallbackMetered: FallbackMeteredSample? = null

    private val mutableChanges =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val changes = mutableChanges.asSharedFlow()
    private val mutableAvailable =
        MutableSharedFlow<Unit>(extraBufferCapacity = 1, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val available = mutableAvailable.asSharedFlow()

    private val networkCallback =
        object : ConnectivityManager.NetworkCallback() {
            override fun onAvailable(network: Network) {
                if (activeNetworkState?.network == network) return
                fallbackMetered = null
                activeNetworkState = ActiveNetworkState(network, isMetered = null)
                mutableChanges.tryEmit(Unit)
            }

            override fun onCapabilitiesChanged(network: Network, networkCapabilities: NetworkCapabilities) {
                val previous = activeNetworkState ?: return
                if (previous.network != network) return
                val metered = !networkCapabilities.hasCapability(NetworkCapabilities.NET_CAPABILITY_NOT_METERED)
                if (previous.isMetered == metered) return
                activeNetworkState = ActiveNetworkState(network, metered)
                if (previous.isMetered == null || !metered) mutableAvailable.tryEmit(Unit)
            }

            override fun onLost(network: Network) {
                if (activeNetworkState?.network == network) {
                    activeNetworkState = ActiveNetworkState(network = null, isMetered = true)
                    mutableChanges.tryEmit(Unit)
                }
            }
        }

    init {
        // One process-wide callback for DNS routing and the streaming policy. Registration
        // crosses Binder and must stay off the startup and service creation threads.
        scope.launch {
            try {
                connectivityManager.registerDefaultNetworkCallback(networkCallback)
            } catch (_: RuntimeException) {
                // The platform can reject callbacks. Metering still uses the bounded fallback.
            }
        }
    }

    fun isMetered(): Boolean = activeNetworkState?.isMetered ?: resolveFallbackMetered()

    private fun resolveFallbackMetered(): Boolean {
        val now = SystemClock.elapsedRealtime()
        val cached = fallbackMetered
        if (cached != null && now - cached.sampledAtElapsedRealtimeMs < FALLBACK_SAMPLE_TTL_MS) {
            return cached.isMetered
        }
        val isMetered = connectivityManager.isActiveNetworkMetered
        fallbackMetered = FallbackMeteredSample(isMetered, now)
        return isMetered
    }

    private data class FallbackMeteredSample(val isMetered: Boolean, val sampledAtElapsedRealtimeMs: Long)

    private companion object {
        const val FALLBACK_SAMPLE_TTL_MS = 1_000L
    }
}

private data class ActiveNetworkState(val network: Network?, val isMetered: Boolean?)
