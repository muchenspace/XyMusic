package com.xymusic.app.feature.player.data.media

import androidx.media3.common.util.UnstableApi
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.TransferListener
import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.data.network.DefaultNetworkMonitor
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.feature.player.domain.PlaybackNetworkAvailability
import java.io.IOException
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

@Singleton
class PlaybackNetworkPolicy
@Inject
constructor(
    private val networkMonitor: DefaultNetworkMonitor,
    settingsRepository: AppSettingsRepository,
    @IoDispatcher ioDispatcher: CoroutineDispatcher,
) : PlaybackNetworkAvailability {
    @Volatile
    private var mobileDataPolicy: MobileDataPolicy? = null

    override val available = networkMonitor.available.filter {
        isStreamingAllowed(mobileDataPolicy, networkMonitor.isMetered())
    }

    init {
        CoroutineScope(SupervisorJob() + ioDispatcher).launch {
            settingsRepository.settings
                .map { it.mobileDataPolicy }
                .distinctUntilChanged()
                .collect { mobileDataPolicy = it }
        }
    }

    fun requireStreamingAllowed() {
        if (!isStreamingAllowed(mobileDataPolicy, networkMonitor.isMetered())) {
            throw IOException("Streaming on the active network is disabled by user settings")
        }
    }
}

internal fun isStreamingAllowed(policy: MobileDataPolicy?, isActiveNetworkMetered: Boolean): Boolean =
    !isActiveNetworkMetered || policy == MobileDataPolicy.ALLOW_STREAMING

@UnstableApi
class PolicyEnforcingDataSourceFactory(
    private val delegate: DataSource.Factory,
    private val networkPolicy: PlaybackNetworkPolicy,
    private val transferListeners: List<TransferListener> = emptyList(),
) : DataSource.Factory {
    override fun createDataSource(): DataSource = PolicyEnforcingDataSource(
        delegate.createDataSource().also { source -> transferListeners.forEach(source::addTransferListener) },
        networkPolicy::requireStreamingAllowed,
    )
}

@UnstableApi
internal class PolicyEnforcingDataSource(
    private val delegate: DataSource,
    private val requireStreamingAllowed: () -> Unit,
) : DataSource {
    override fun addTransferListener(transferListener: TransferListener) {
        delegate.addTransferListener(transferListener)
    }

    override fun open(dataSpec: DataSpec): Long {
        requireStreamingAllowed()
        return delegate.open(dataSpec)
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        requireStreamingAllowed()
        return delegate.read(buffer, offset, length)
    }

    override fun getUri() = delegate.getUri()

    override fun getResponseHeaders(): Map<String, List<String>> = delegate.getResponseHeaders()

    override fun close() = delegate.close()
}
