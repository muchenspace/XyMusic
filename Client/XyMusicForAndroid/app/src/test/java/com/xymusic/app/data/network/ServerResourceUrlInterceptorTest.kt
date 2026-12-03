package com.xymusic.app.data.network

import com.google.common.truth.Truth.assertThat
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import org.junit.Test

class ServerResourceUrlInterceptorTest {
    @Test
    fun relativeResourceUrlsUseTheApiRequestOriginAndIgnoreLegacyOss() {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setHeader("Content-Type", "application/json")
                .setBody(
                    """
                    {
                      "artwork":{"url":"/api/v1/assets/asset-1/cover-hash"},
                      "avatarUpload":{"url":"/api/v1/users/me/avatar/uploads/upload-1"},
                      "legacyOss":{"url":"/api/v1/oss/b2JqZWN0cw/cover.jpg"},
                      "playback":{"url":"/api/v1/playback/streams/session-1?ticket=abc"},
                      "external":{"url":"https://cdn.example/image.jpg"}
                    }
                    """.trimIndent(),
                ),
        )
        server.start()
        try {
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(ServerResourceUrlInterceptor())
                    .build()
            val response =
                client
                    .newCall(Request.Builder().url(server.url("/api/v1/tracks")).build())
                    .execute()
            response.use {
                val content = checkNotNull(it.body).string()
                val origin = server.url("/").toString().removeSuffix("/")
                // The body is rewritten, so the header must describe the new bytes
                // instead of being dropped.
                assertThat(it.header("Content-Length")).isEqualTo(content.toByteArray().size.toString())
                assertThat(content).contains("$origin/api/v1/assets/asset-1/cover-hash")
                assertThat(content).contains("$origin/api/v1/users/me/avatar/uploads/upload-1")
                assertThat(content).contains("$origin/api/v1/playback/streams/session-1?ticket=abc")
                assertThat(content).contains("\"/api/v1/oss/b2JqZWN0cw/cover.jpg\"")
                assertThat(content).contains("https://cdn.example/image.jpg")
                assertThat(content).doesNotContain("\"/api/v1/assets/")
                assertThat(content).doesNotContain("\"/api/v1/users/me/avatar/uploads/")
                assertThat(content).doesNotContain("\"/api/v1/playback/streams/")
            }
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun rewritesEscapedSlashesWithoutCorruptingStringText() {
        val origin = "https://music.example"
        val input = """{"url":"\/api\/v1\/assets\/asset-2\/cover","title":"track \"/api/v1/assets/quoted\" text"}"""

        val rewritten = rewriteResourceUrls(input, origin)

        assertThat(rewritten).contains("$origin/api/v1/assets/asset-2/cover")
        assertThat(rewritten).doesNotContain("$origin/api/v1/assets/quoted")
        assertThat(rewritten).contains("/api/v1/assets/quoted")
    }

    @Test
    fun malformedJsonAndNonJsonBodiesAreNotModified() {
        val origin = "https://music.example"
        val malformed = """{"broken":"""
        assertThat(rewriteResourceUrls(malformed, origin)).isEqualTo(malformed)

        val server = MockWebServer()
        val original = "/api/v1/assets/asset-1/song.flac"
        server.enqueue(MockResponse().setHeader("Content-Type", "audio/flac").setBody(original))
        server.start()
        try {
            val client =
                OkHttpClient
                    .Builder()
                    .addInterceptor(ServerResourceUrlInterceptor())
                    .build()
            client
                .newCall(Request.Builder().url(server.url("/audio")).build())
                .execute()
                .use { response -> assertThat(checkNotNull(response.body).string()).isEqualTo(original) }
        } finally {
            server.shutdown()
        }
    }
}
