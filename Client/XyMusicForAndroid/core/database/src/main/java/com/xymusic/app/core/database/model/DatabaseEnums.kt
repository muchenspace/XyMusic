package com.xymusic.app.core.database.model

enum class ArtistCreditRole {
    PRIMARY,
    FEATURED,
    COMPOSER,
    LYRICIST,
    PRODUCER,
}

enum class CatalogItemType {
    TRACK,
    ARTIST,
    ALBUM,
}

enum class SyncOperationType {
    ADD_FAVORITE,
    REMOVE_FAVORITE,
    RECORD_PLAYBACK,
}

enum class SyncTargetType {
    FAVORITE,
    PLAYBACK_HISTORY,
}

enum class SyncOperationStatus {
    PENDING,
    RUNNING,
    FAILED,
    CONFLICT,
}
