package com.xymusic.app.app.di

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.support.InMemoryServerConfigRepository
import org.junit.Test

class NetworkModuleTest {
    @Test
    fun saturatedApiQueueCannotBlockTokenRefreshOrMedia() {
        val api = NetworkModule.baseClientBuilder().build()
        val auth = NetworkModule.baseClientBuilder().build()
        val media = NetworkModule.baseClientBuilder().build()
        assertThat(api.connectionPool).isSameInstanceAs(auth.connectionPool)
        assertThat(api.connectionPool).isSameInstanceAs(media.connectionPool)
        assertThat(api.dispatcher).isNotSameInstanceAs(auth.dispatcher)
        assertThat(api.dispatcher).isNotSameInstanceAs(media.dispatcher)
        assertThat(auth.dispatcher).isNotSameInstanceAs(media.dispatcher)
    }

    @Test
    fun networkLayerCanInitializeBeforeServerSetup() {
        val baseUrl =
            NetworkModule.provideApiBaseUrl(
                InMemoryServerConfigRepository(initialEndpoint = null),
            )

        assertThat(baseUrl.toString()).isEqualTo("https://localhost/")
    }
}
