package com.xymusic.app.core.ui.component

import coil3.size.Dimension
import coil3.size.Size
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.data.network.artworkVariant
import org.junit.Test

class MediaArtworkTest {
    @Test
    fun artworkCacheKeyIgnoresMissingValuesAndPreservesContentIdentity() {
        assertThat(stableArtworkCacheKey(null)).isNull()
        assertThat(stableArtworkCacheKey("   ")).isNull()
        assertThat(stableArtworkCacheKey("artwork:asset-1:generation-2"))
            .isEqualTo("artwork:asset-1:generation-2")
    }

    @Test
    fun artworkVariantUsesResolvedPixelsAndKeepsCachesSeparateBySize() {
        val source = "https://music.example/api/v1/assets/asset-1/version-2"

        val thumbnail = checkNotNull(artworkVariant(source, Size(72, 128)))
        val cover = checkNotNull(artworkVariant(source, Size(401, 400)))
        val largeCover = checkNotNull(artworkVariant(source, Size(768, 800)))

        assertThat(thumbnail.url).isEqualTo("$source?size=128")
        assertThat(cover.url).isEqualTo("$source?size=512")
        assertThat(largeCover.url).isEqualTo("$source?size=1024")
        assertThat(thumbnail.cacheKey("artwork:asset-1:version-2"))
            .isNotEqualTo(cover.cacheKey("artwork:asset-1:version-2"))
        assertThat(artworkVariant(source, Size(1025, 1025))).isNull()
        assertThat(artworkVariant(source, Size.ORIGINAL)).isNull()
        assertThat(artworkVariant(source, Size(128, Dimension.Undefined))).isNull()
    }

    @Test
    fun artworkVariantLeavesNonAssetAndExistingQueryUrlsUntouched() {
        val source = "https://music.example/api/v1/assets/asset-1/version-2"
        val size = Size(128, 128)

        assertThat(artworkVariant("$source?key=existing", size)).isNull()
        assertThat(artworkVariant("$source#fragment", size)).isNull()
        assertThat(artworkVariant("$source/extra", size)).isNull()
        assertThat(artworkVariant("https://music.example/cover.webp", size)).isNull()
    }
}
