package com.xymusic.app.domain.artwork

const val ARTWORK_SAMPLE_EDGE = 64
internal const val MAX_ARTWORK_COLORS = 3

/** An unpremultiplied sRGB value independent of Android and Compose. */
@JvmInline
value class Rgb(val packed: Int) {
    init {
        require(packed in 0..0xffffff) { "Invalid sRGB" }
    }

    val red: Int get() = packed ushr 16
    val green: Int get() = (packed ushr 8) and 255
    val blue: Int get() = packed and 255
}

data class ArtworkSwatch(val color: Rgb, val weight: Double) {
    init {
        require(weight > 0.0 && weight <= 1.0) { "Invalid artwork weight" }
    }
}

/** A bounded value object. Missing accents have no weight and no invented hue. */
data class ArtworkPalette(
    val dominant: ArtworkSwatch,
    val secondary: ArtworkSwatch? = null,
    val accent: ArtworkSwatch? = null,
) {
    init {
        val second = secondary?.weight ?: 0.0
        val third = accent?.weight ?: 0.0
        require(dominant.weight >= second && second >= third) { "Unsorted artwork weights" }
        require(kotlin.math.abs(dominant.weight + second + third - 1.0) <= 1e-6) { "Weights must sum to one" }
    }
}
