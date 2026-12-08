package com.xymusic.app.core.ui.component

import android.content.Context
import android.content.res.Resources
import android.util.LruCache
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalResources
import androidx.core.graphics.drawable.toBitmap
import androidx.palette.graphics.Palette
import coil3.SingletonImageLoader
import coil3.asDrawable
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import com.xymusic.app.core.common.runCatchingPreservingCancellation
import com.xymusic.app.ui.theme.ColorSwatchSample
import com.xymusic.app.ui.theme.selectPerceptualAmbientPalette
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

@Immutable
data class ArtworkAmbientPalette(val primary: Color, val secondary: Color, val highlight: Color)

@Composable
fun rememberArtworkAmbientColor(artworkUrl: String?, cacheKey: String?): Color? =
    rememberArtworkAmbientPalette(artworkUrl, cacheKey)?.primary

@Composable
fun rememberArtworkAmbientPalette(artworkUrl: String?, cacheKey: String?): ArtworkAmbientPalette? {
    val context = LocalContext.current
    val resources = LocalResources.current
    val artworkIdentity = remember(artworkUrl, cacheKey) {
        if (artworkUrl.isNullOrBlank()) null else (stableArtworkCacheKey(cacheKey) ?: artworkUrl)
    }
    val initialCached = remember(artworkIdentity) {
        artworkIdentity?.let { cachedArtworkAmbientPalette(it) }
    }
    val state =
        produceState<ArtworkAmbientPalette?>(
            initialValue = initialCached,
            key1 = artworkUrl,
            key2 = cacheKey,
            key3 = resources,
        ) {
            if (artworkUrl.isNullOrBlank()) {
                value = null
            } else {
                val identity = stableArtworkCacheKey(cacheKey) ?: artworkUrl
                // `produceState` keeps its backing state across key changes. Always resolve the
                // new identity instead of treating the previous track's palette as a cache hit.
                // The assignment happens after the suspend load completes, so the old palette
                // remains visible while the next one is decoded and avoids a fallback-color flash.
                value = cachedArtworkAmbientPalette(identity)
                    ?: extractArtworkAmbientColor(
                        artworkUrl = artworkUrl,
                        cacheKey = cacheKey,
                        artworkIdentity = identity,
                        context = context,
                        resources = resources,
                    )
            }
        }
    return state.value
}

internal suspend fun extractArtworkAmbientColor(
    artworkUrl: String,
    cacheKey: String?,
    artworkIdentity: String,
    context: Context,
    resources: Resources,
    executeImageRequest: suspend (ImageRequest) -> ImageResult = { request ->
        SingletonImageLoader.get(context).execute(request)
    },
): ArtworkAmbientPalette? = runCatchingPreservingCancellation {
    val bitmap =
        withContext(Dispatchers.IO) {
            val request =
                ImageRequest
                    .Builder(context)
                    .data(artworkUrl)
                    // Keep the small palette request separate from the full-size artwork entry.
                    .applyAmbientArtworkCacheKey(cacheKey)
                    .size(128)
                    .allowHardware(false)
                    .build()
            val result = executeImageRequest(request)
            if (result is SuccessResult) {
                result.image.asDrawable(resources).toBitmap(128, 128)
            } else {
                null
            }
        }
    bitmap?.let { artworkBitmap ->
        withContext(Dispatchers.Default) {
            val palette =
                Palette
                    .from(artworkBitmap)
                    .maximumColorCount(AMBIENT_PALETTE_COLOR_COUNT)
                    .clearFilters()
                    .generate()
            val selected =
                selectPerceptualAmbientPalette(
                    palette.swatches.map { swatch ->
                        ColorSwatchSample(
                            color = Color(swatch.rgb),
                            population = swatch.population,
                        )
                    },
                )
            val resolved =
                selected?.let { colors ->
                    ArtworkAmbientPalette(
                        primary = colors.primary,
                        secondary = colors.secondary,
                        highlight = colors.highlight,
                    )
                } ?: palette.dominantSwatch?.let { swatch ->
                    val fallback = Color(swatch.rgb)
                    ArtworkAmbientPalette(primary = fallback, secondary = fallback, highlight = fallback)
                }
            resolved?.also { colors -> cacheArtworkAmbientPalette(artworkIdentity, colors) }
        }
    }
}.getOrNull()

private const val AMBIENT_PALETTE_COLOR_COUNT = 24

// Sized for a full listening session: a small cache made fast track skipping
// re-decode and re-quantize the same artwork.
private val artworkAmbientPaletteCache = LruCache<String, ArtworkAmbientPalette>(256)

private fun cachedArtworkAmbientPalette(key: String): ArtworkAmbientPalette? =
    synchronized(artworkAmbientPaletteCache) {
        artworkAmbientPaletteCache[key]
    }

private fun cacheArtworkAmbientPalette(key: String, colors: ArtworkAmbientPalette) {
    synchronized(artworkAmbientPaletteCache) {
        artworkAmbientPaletteCache.put(key, colors)
    }
}

internal fun clearArtworkAmbientPaletteCache() {
    synchronized(artworkAmbientPaletteCache) {
        artworkAmbientPaletteCache.evictAll()
    }
}

internal fun cachedArtworkAmbientPaletteForTest(key: String): ArtworkAmbientPalette? = cachedArtworkAmbientPalette(key)

internal fun cacheArtworkAmbientPaletteForTest(key: String, colors: ArtworkAmbientPalette) {
    cacheArtworkAmbientPalette(key, colors)
}

internal fun clearArtworkAmbientPaletteCacheForTest() {
    clearArtworkAmbientPaletteCache()
}

private fun ImageRequest.Builder.applyAmbientArtworkCacheKey(cacheKey: String?): ImageRequest.Builder = apply {
    stableArtworkCacheKey(cacheKey)?.let { stableKey ->
        memoryCacheKey("$stableKey:ambient-128")
        // Reuse the encoded disk entry; only the decoded memory entry needs a distinct size key.
        diskCacheKey(stableKey)
    }
}
