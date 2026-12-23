package com.xymusic.app.data.network.dns

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.domain.settings.AppSettingsRepository
import com.xymusic.app.domain.settings.DnsSettings
import java.net.InetAddress
import java.net.UnknownHostException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import okhttp3.Dns
import org.junit.Assert.assertThrows
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class AppDnsTest {
    private val testDispatcher = UnconfinedTestDispatcher()

    @Test
    fun ipLiteralsAreReturnedDirectlyWithoutDnsQuery() {
        val appDns = createAppDns(FakeAppSettingsRepository())

        val result = appDns.lookup("192.168.1.1")

        assertThat(result).hasSize(1)
        assertThat(result[0].hostAddress).isEqualTo("192.168.1.1")
    }

    @Test
    fun blankHostnameThrowsUnknownHostException() {
        val appDns = createAppDns(FakeAppSettingsRepository())

        assertThrows(UnknownHostException::class.java) {
            appDns.lookup("   ")
        }
    }

    @Test
    fun customDnsDisabledDelegatesDirectlyToSystemDns() {
        val systemCallCount = AtomicInteger(0)
        val mockSystemDns = Dns { hostname ->
            systemCallCount.incrementAndGet()
            listOf(InetAddress.getByName("10.0.0.1"))
        }

        val repository = FakeAppSettingsRepository(
            AppSettings(
                dnsSettings = DnsSettings(customDnsEnabled = false),
            ),
        )
        val appDns = createAppDns(repository, systemDns = mockSystemDns)

        val result = appDns.lookup("music.local")

        assertThat(result).hasSize(1)
        assertThat(result[0].hostAddress).isEqualTo("10.0.0.1")
        assertThat(systemCallCount.get()).isEqualTo(1)
    }

    @Test
    fun dnsCacheCachesSuccessfulLookupWhenNotDisabled() {
        val systemCallCount = AtomicInteger(0)
        val mockSystemDns = Dns {
            systemCallCount.incrementAndGet()
            listOf(InetAddress.getByName("10.0.0.2"))
        }

        val repository = FakeAppSettingsRepository(
            AppSettings(
                dnsSettings = DnsSettings(
                    customDnsEnabled = false,
                    disableDnsCache = false,
                ),
            ),
        )
        val appDns = createAppDns(repository, systemDns = mockSystemDns)

        // First lookup hits DNS
        val result1 = appDns.lookup("cache.test")
        // Second lookup hits cache
        val result2 = appDns.lookup("cache.test")

        assertThat(result1).isEqualTo(result2)
        assertThat(systemCallCount.get()).isEqualTo(1)
    }

    @Test
    fun disableDnsCacheBypassesCacheOnEveryLookup() {
        val systemCallCount = AtomicInteger(0)
        val mockSystemDns = Dns {
            systemCallCount.incrementAndGet()
            listOf(InetAddress.getByName("10.0.0.3"))
        }

        val repository = FakeAppSettingsRepository(
            AppSettings(
                dnsSettings = DnsSettings(
                    customDnsEnabled = false,
                    disableDnsCache = true,
                ),
            ),
        )
        val appDns = createAppDns(repository, systemDns = mockSystemDns)

        appDns.lookup("nocache.test")
        appDns.lookup("nocache.test")

        assertThat(systemCallCount.get()).isEqualTo(2)
    }

    @Test
    fun settingsChangeInvalidatesCachedHostsButUnrelatedSettingsDoNot() {
        val calls = AtomicInteger()
        val settings = DnsSettings(customDnsEnabled = false)
        val dns = createAppDns(FakeAppSettingsRepository(AppSettings(dnsSettings = settings))) {
            listOf(InetAddress.getByName("10.0.0.${calls.incrementAndGet()}"))
        }

        val first = dns.lookup("server.test")
        dns.updateSettings(settings.copy())
        assertThat(dns.lookup("server.test")).isEqualTo(first)
        dns.updateSettings(settings.copy(dnsServer = "10.0.0.9"))
        assertThat(dns.lookup("server.test")).isNotEqualTo(first)
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test
    fun lateAnswerCannotRepopulateCacheAfterNetworkSwitch() {
        val started = CountDownLatch(1)
        val release = CountDownLatch(1)
        val calls = AtomicInteger()
        val changes = MutableSharedFlow<Unit>(extraBufferCapacity = 1)
        val dns = AppDns(
            appSettingsRepository = FakeAppSettingsRepository(AppSettings(dnsSettings = DnsSettings(false))),
            ioDispatcher = testDispatcher,
            networkChanges = changes,
            systemDns = Dns {
                val index = calls.incrementAndGet()
                if (index == 1) {
                    started.countDown()
                    check(release.await(5, TimeUnit.SECONDS))
                }
                listOf(InetAddress.getByName("10.0.0.$index"))
            },
        )
        val old = FutureTask { dns.lookup("server.test") }
        thread { old.run() }
        try {
            assertThat(started.await(5, TimeUnit.SECONDS)).isTrue()
            assertThat(changes.tryEmit(Unit)).isTrue()
            assertThat(dns.lookup("server.test").single().hostAddress).isEqualTo("10.0.0.2")
        } finally {
            release.countDown()
        }
        old.get(5, TimeUnit.SECONDS)
        assertThat(dns.lookup("server.test").single().hostAddress).isEqualTo("10.0.0.2")
        assertThat(calls.get()).isEqualTo(2)
    }

    @Test
    fun failedQueryCanBeRetriedOnNextRequest() {
        val calls = AtomicInteger()
        val dns = createAppDns(FakeAppSettingsRepository(AppSettings(dnsSettings = DnsSettings(false)))) {
            if (calls.incrementAndGet() == 1) throw UnknownHostException(it)
            listOf(InetAddress.getByName("10.0.0.2"))
        }
        assertThrows(UnknownHostException::class.java) { dns.lookup("server.test") }
        assertThat(dns.lookup("server.test").single().hostAddress).isEqualTo("10.0.0.2")
    }

    private fun createAppDns(repository: AppSettingsRepository, systemDns: Dns = Dns.SYSTEM): AppDns = AppDns(
        appSettingsRepository = repository,
        ioDispatcher = testDispatcher,
        systemDns = systemDns,
    )

    private class FakeAppSettingsRepository(initial: AppSettings = AppSettings()) : AppSettingsRepository {
        private val state = MutableStateFlow(initial)
        override val settings: Flow<AppSettings> = state

        override suspend fun update(settings: AppSettings) {
            state.value = settings
        }

        override suspend fun mutate(transform: (AppSettings) -> AppSettings) {
            state.value = transform(state.value)
        }

        override suspend fun reset() {
            state.value = AppSettings()
        }
    }
}
