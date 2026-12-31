package com.xymusic.app.data.network.dns

import com.xymusic.app.data.network.NetworkEventLogger
import com.xymusic.app.domain.server.isIpAddress
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.DnsSettings
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.ExecutionException
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.launch
import okhttp3.Dns
import okhttp3.HttpUrl
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull
import okhttp3.OkHttpClient
import okhttp3.dnsoverhttps.DnsOverHttps

class AppDns(
    appSettingsRepository: AppSettingsRepository,
    ioDispatcher: CoroutineDispatcher,
    private val systemDns: Dns = Dns.SYSTEM,
    networkChanges: Flow<Unit> = emptyFlow(),
    private val onRoutesChanged: () -> Unit = {},
    private val logger: NetworkEventLogger = NetworkEventLogger {},
) : Dns {
    @Volatile
    private var resolver = Resolver(DnsSettings())

    // Reuse a single bootstrap client/pool/dispatcher across all DoH instances so network or
    // settings changes never leak OkHttp threads or connection pools.
    private val bootstrapClient: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .dns(systemDns)
            .callTimeout(5, TimeUnit.SECONDS)
            .connectTimeout(5, TimeUnit.SECONDS)
            .readTimeout(5, TimeUnit.SECONDS)
            .build()
    }

    init {
        val scope = CoroutineScope(SupervisorJob() + ioDispatcher)
        scope.launch {
            appSettingsRepository.settings.collect { updateSettings(it.dnsSettings) }
        }
        scope.launch { networkChanges.collect { clearCache() } }
    }

    @Synchronized
    fun updateSettings(settings: DnsSettings) {
        if (settings == resolver.settings) return
        resolver = Resolver(settings)
        onRoutesChanged()
    }

    @Synchronized
    fun clearCache() {
        resolver = Resolver(resolver.settings)
        onRoutesChanged()
    }

    override fun lookup(hostname: String): List<InetAddress> {
        if (hostname.isBlank()) throw UnknownHostException("Hostname cannot be blank")
        if (isIpAddress(hostname)) return listOf(InetAddress.getByName(hostname))
        return resolver.lookup(hostname)
    }

    // In-flight queries and the DoH transport belong to the same network and settings snapshot.
    // A late answer from an old network can only populate that snapshot's cache.
    private inner class Resolver(val settings: DnsSettings) {
        private val cache = LinkedHashMap<String, CachedDnsRecord>(16, 0.75f, true)
        private val inFlight = mutableMapOf<String, FutureTask<List<InetAddress>>>()
        private val dohUrl by lazy { settings.dohUrl.trim().toHttpUrlOrNull() }
        private val doh by lazy { dohUrl?.let { createDoh(it, settings) } }

        fun lookup(hostname: String): List<InetAddress> {
            val task = synchronized(cache) {
                val cached = cache[hostname]
                if (cached != null && System.nanoTime() - cached.createdNanos < CACHE_TTL_NANOS) {
                    return cached.addresses
                }
                inFlight.getOrPut(hostname) { FutureTask { resolve(hostname) } }
            }
            // FutureTask runs once. Concurrent requests also share a failure, preventing a
            // burst of retries through every fallback resolver when the network is down.
            task.run()
            return try {
                task.get()
            } catch (failure: InterruptedException) {
                Thread.currentThread().interrupt()
                throw UnknownHostException(hostname).apply { initCause(failure) }
            } catch (failure: ExecutionException) {
                throw failure.cause ?: failure
            } finally {
                if (task.isDone) synchronized(cache) { inFlight.remove(hostname, task) }
            }
        }

        private fun resolve(hostname: String): List<InetAddress> {
            val addresses = if (settings.customDnsEnabled) {
                customLookup(hostname) ?: systemDns.lookup(hostname)
            } else {
                systemDns.lookup(hostname)
            }
            if (addresses.isEmpty()) throw UnknownHostException("Unable to resolve host: $hostname")
            if (!settings.disableDnsCache) {
                synchronized(cache) {
                    cache[hostname] = CachedDnsRecord(addresses, System.nanoTime())
                    if (cache.size > MAX_CACHED_HOSTS) cache.remove(cache.keys.first())
                }
            }
            return addresses
        }

        private fun customLookup(hostname: String): List<InetAddress>? {
            if (settings.dohEnabled && !hostname.equals(dohUrl?.host, ignoreCase = true)) {
                val addresses = try {
                    doh?.lookup(hostname)
                } catch (failure: Exception) {
                    logger.log("DoH lookup failed for $hostname: ${failure.javaClass.simpleName}: ${failure.message}")
                    null
                }
                if (!addresses.isNullOrEmpty()) return addresses
            }
            return tryResolveUdp(hostname, settings.dnsServer)
        }
    }

    private fun createDoh(httpUrl: HttpUrl, settings: DnsSettings): DnsOverHttps? {
        val bootstrapIps = mutableListOf<InetAddress>()
        if (httpUrl.host.contains("alidns")) {
            DnsSettings.ALIYUN_DNS_SERVERS.forEach { ip ->
                runCatching { InetAddress.getByName(ip) }.getOrNull()?.let { bootstrapIps.add(it) }
            }
        }
        val customIp = settings.dnsServer.trim()
        if (isIpAddress(customIp)) {
            runCatching { InetAddress.getByName(customIp) }.getOrNull()?.let {
                if (!bootstrapIps.contains(it)) bootstrapIps.add(it)
            }
        }

        val builder = DnsOverHttps.Builder()
            .client(bootstrapClient)
            .url(httpUrl)
            .includeIPv6(true)

        if (bootstrapIps.isNotEmpty()) {
            builder.bootstrapDnsHosts(bootstrapIps)
        }

        return try {
            builder.build()
        } catch (failure: Exception) {
            logger.log(
                "DoH client setup failed for ${httpUrl.host}: ${failure.javaClass.simpleName}: ${failure.message}",
            )
            null
        }
    }

    private fun tryResolveUdp(hostname: String, dnsServers: String): List<InetAddress>? {
        val servers = dnsServers.split(',', ';', ' ')
            .map { it.trim() }
            .filter { isIpAddress(it) }

        for (serverIp in servers) {
            try {
                val result = UdpDnsResolver.resolve(hostname, serverIp)
                if (result.isNotEmpty()) {
                    return result
                }
            } catch (failure: Exception) {
                logger.log(
                    "UDP DNS lookup failed for $hostname via $serverIp: " +
                        "${failure.javaClass.simpleName}: ${failure.message}",
                )
            }
        }
        return null
    }

    private data class CachedDnsRecord(val addresses: List<InetAddress>, val createdNanos: Long)

    private companion object {
        const val MAX_CACHED_HOSTS = 128
        val CACHE_TTL_NANOS = TimeUnit.MINUTES.toNanos(5)
    }
}
