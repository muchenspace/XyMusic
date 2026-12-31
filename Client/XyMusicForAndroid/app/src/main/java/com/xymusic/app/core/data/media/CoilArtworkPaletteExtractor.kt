package com.xymusic.app.core.data.media

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import androidx.core.graphics.createBitmap
import coil3.SingletonImageLoader
import coil3.request.ErrorResult
import coil3.request.ImageRequest
import coil3.request.ImageResult
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.size.Scale
import coil3.toBitmap
import com.xymusic.app.domain.artwork.ARTWORK_SAMPLE_EDGE
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkPaletteExtractor
import com.xymusic.app.domain.artwork.analyzeArtwork
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive

/** Called on the use case's background dispatcher. Coil owns its decoded source bitmap. */
internal class CoilArtworkPaletteExtractor(
    private val context: Context,
    private val execute: suspend (ImageRequest) -> ImageResult = { SingletonImageLoader.get(context).execute(it) },
) : ArtworkPaletteExtractor {
    override suspend fun extract(url: String, cacheKey: String?): ArtworkPalette? {
        val request = ImageRequest.Builder(context)
            .data(url)
            .size(SOURCE_EDGE)
            .scale(Scale.FIT)
            .allowHardware(false)
            .apply {
                if (cacheKey != null) {
                    memoryCacheKey("$cacheKey:ambient-$SOURCE_EDGE")
                    diskCacheKey(cacheKey)
                }
            }.build()
        val bitmap = when (val result = execute(request)) {
            is SuccessResult -> result.image.toBitmap()
            is ErrorResult -> throw result.throwable
        }
        currentCoroutineContext().ensureActive()
        val pixels = sampleCover(bitmap)
        currentCoroutineContext().ensureActive()
        return analyzeArtwork(pixels, ARTWORK_SAMPLE_EDGE)
    }

    private fun sampleCover(bitmap: Bitmap): IntArray {
        val edge = ARTWORK_SAMPLE_EDGE
        val size = minOf(bitmap.width, bitmap.height)
        val x = (bitmap.width - size) / 2
        val y = (bitmap.height - size) / 2
        val sample = createBitmap(edge, edge)
        return try {
            Canvas(sample).drawBitmap(
                bitmap,
                Rect(x, y, x + size, y + size),
                Rect(0, 0, edge, edge),
                Paint(Paint.FILTER_BITMAP_FLAG),
            )
            IntArray(edge * edge).also { sample.getPixels(it, 0, edge, 0, 0, edge, edge) }
        } finally {
            sample.recycle()
        }
    }

    private companion object {
        const val SOURCE_EDGE = 128
    }
}
