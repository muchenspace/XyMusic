package com.xymusic.app.data.network

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.network.ServerSynchronizedClock
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class ServerClockSyncInterceptorTest {
    @Test
    fun synchronizesClockFromValidHttpDateHeader() {
        val localNow = Instant.parse("2026-01-01T00:00:00Z")
        val clock = ServerSynchronizedClock(Clock.fixed(localNow, ZoneOffset.UTC))
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Date", "Thu, 01 Jan 2026 00:02:00 GMT")
                .setBody("{}"),
        )
        server.start()
        try {
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(ServerClockSyncInterceptor(clock))
                    .build()

            client
                .newCall(Request.Builder().url(server.url("/api/v1/health")).build())
                .execute()
                .use { response -> assertThat(response.isSuccessful).isTrue() }

            assertThat(clock.millis()).isEqualTo(Instant.parse("2026-01-01T00:02:00Z").toEpochMilli())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun ignoresMissingOrMalformedDateHeaders() {
        val localNow = Instant.parse("2026-01-01T00:00:00Z")
        val clock = ServerSynchronizedClock(Clock.fixed(localNow, ZoneOffset.UTC))
        val server = MockWebServer()
        server.enqueue(MockResponse().setBody("{}"))
        server.enqueue(MockResponse().setHeader("Date", "not-a-valid-date").setBody("{}"))
        server.start()
        try {
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(ServerClockSyncInterceptor(clock))
                    .build()

            repeat(2) {
                client
                    .newCall(Request.Builder().url(server.url("/api/v1/health")).build())
                    .execute()
                    .use { response -> assertThat(response.isSuccessful).isTrue() }
            }

            assertThat(clock.millis()).isEqualTo(localNow.toEpochMilli())
        } finally {
            server.shutdown()
        }
    }
}
