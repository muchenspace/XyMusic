package com.xymusic.app.domain.artwork

/** The adapter obtains the visible pixels and runs the pure analyzer off the UI thread.
 * Only a decoded image without any visible pixels returns null. I/O and decode failures throw.
 */
fun interface ArtworkPaletteExtractor {
    suspend fun extract(url: String, cacheKey: String?): ArtworkPalette?
}
