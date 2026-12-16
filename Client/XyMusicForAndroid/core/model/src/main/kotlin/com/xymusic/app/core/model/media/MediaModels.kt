package com.xymusic.app.core.model.media

data class Artwork(
    val assetId: String,
    val url: String,
    val cacheKey: String,
    val mimeType: String,
    val width: Int?,
    val height: Int?,
)

data class Artist(val id: String, val name: String, val artwork: Artwork?, val description: String?)

data class ArtistReference(val id: String, val name: String)

data class Album(
    val id: String,
    val title: String,
    val artists: List<ArtistReference>,
    val cover: Artwork?,
    val releaseDateEpochMillis: Long?,
    val trackCount: Int,
    val description: String?,
)

data class AlbumReference(val id: String, val title: String)

data class Track(
    val id: String,
    val title: String,
    val artists: List<ArtistReference>,
    val album: AlbumReference?,
    val artwork: Artwork?,
    val durationMs: Long,
    val trackNumber: Int?,
    val discNumber: Int,
    val publishedAtEpochMillis: Long,
)

data class Lyrics(
    val id: String,
    val trackId: String,
    val language: String,
    val format: LyricsFormat,
    val timing: LyricsTiming,
    val offsetTenths: Long,
    val content: String,
    val trackVersion: Long,
    val updatedAtEpochMillis: Long,
    val isDefault: Boolean = false,
    val translation: String? = null,
    val romanization: String? = null,
)

data class TrackDetail(val track: Track, val lyrics: List<Lyrics>)

enum class LyricsFormat {
    LRC,
    PLAIN,
    ;

    companion object {
        fun fromWireValue(value: String): LyricsFormat = when (value) {
            "LRC" -> LRC
            "PLAIN" -> PLAIN
            else -> throw IllegalArgumentException("Unknown lyrics format: $value")
        }
    }
}

enum class LyricsTiming {
    LINE,
    WORD,
    ;

    companion object {
        fun fromWireValue(value: String): LyricsTiming = when (value) {
            "LINE" -> LINE
            "WORD" -> WORD
            else -> throw IllegalArgumentException("Unknown lyrics timing: $value")
        }
    }
}
