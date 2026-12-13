package com.xymusic.app.core.data.media.remote

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.data.network.auth.model.ArtworkDto as AuthArtworkDto
import kotlinx.serialization.json.Json
import org.junit.Test

class ArtworkDtoTest {
    @Test
    fun catalogArtworkDecodesStableResource() {
        val artwork = Json.decodeFromString<ArtworkDto>(STABLE_ARTWORK_JSON)

        assertThat(artwork.assetId).isEqualTo(ASSET_ID)
        assertThat(artwork.url).isEqualTo(STABLE_ARTWORK_URL)
        assertThat(artwork.cacheKey).isEqualTo(CACHE_KEY)
        assertThat(artwork.mimeType).isEqualTo(MIME_TYPE)
        assertThat(artwork.width).isNull()
        assertThat(artwork.height).isNull()
    }

    @Test
    fun authenticatedUserArtworkDecodesStableResource() {
        val artwork = Json.decodeFromString<AuthArtworkDto>(STABLE_ARTWORK_JSON)

        assertThat(artwork.assetId).isEqualTo(ASSET_ID)
        assertThat(artwork.url).isEqualTo(STABLE_ARTWORK_URL)
        assertThat(artwork.cacheKey).isEqualTo(CACHE_KEY)
        assertThat(artwork.mimeType).isEqualTo(MIME_TYPE)
        assertThat(artwork.width).isNull()
        assertThat(artwork.height).isNull()
    }

    private companion object {
        const val ASSET_ID = "00000000-0000-4000-8000-000000000001"
        const val STABLE_ARTWORK_URL = "/api/v1/assets/$ASSET_ID/cover-version"
        const val CACHE_KEY = "asset:cover-version"
        const val MIME_TYPE = "image/webp"
        const val STABLE_ARTWORK_JSON =
            """{"assetId":"$ASSET_ID","url":"$STABLE_ARTWORK_URL","cacheKey":"$CACHE_KEY","mimeType":"$MIME_TYPE"}"""
    }
}
