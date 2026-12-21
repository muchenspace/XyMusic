package com.xymusic.app.data.network

import coil3.intercept.Interceptor
import coil3.request.ImageResult
import coil3.size.Dimension
import coil3.size.Size
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal object ArtworkSizeInterceptor : Interceptor {
    override suspend fun intercept(chain: Interceptor.Chain): ImageResult {
        val request = chain.request
        val source = request.data as? String ?: return chain.proceed()
        val variant = artworkVariant(source, chain.size) ?: return chain.proceed()
        val resized = request.newBuilder()
            .data(variant.url)
            .memoryCacheKey(request.memoryCacheKey?.let(variant::cacheKey))
            .diskCacheKey(request.diskCacheKey?.let(variant::cacheKey))
            .build()
        return chain.withRequest(resized).proceed()
    }
}

internal data class ArtworkVariant(val url: String, val edge: Int) {
    fun cacheKey(base: String): String = "$base:artwork-size-$edge"
}

internal fun artworkVariant(source: String, size: Size): ArtworkVariant? {
    if ("/api/v1/assets/" !in source) return null
    val width = (size.width as? Dimension.Pixels)?.px ?: return null
    val height = (size.height as? Dimension.Pixels)?.px ?: return null
    val requestedEdge = maxOf(width, height)
    val edge = ARTWORK_VARIANT_EDGES.firstOrNull { it >= requestedEdge } ?: return null
    val url = source.toHttpUrlOrNull() ?: return null
    if (url.query != null || url.fragment != null) return null
    val path = url.pathSegments
    if (path.size != 5 || path[0] != "api" || path[1] != "v1" || path[2] != "assets" ||
        path[3].isBlank() || path[4].isBlank()
    ) return null
    return ArtworkVariant(url.newBuilder().addQueryParameter("size", edge.toString()).build().toString(), edge)
}

private val ARTWORK_VARIANT_EDGES = intArrayOf(128, 256, 512, 1024)
