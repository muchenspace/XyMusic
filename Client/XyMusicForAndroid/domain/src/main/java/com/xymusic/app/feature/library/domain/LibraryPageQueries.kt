package com.xymusic.app.feature.library.domain

import kotlinx.coroutines.flow.Flow

/** The caller selects the page representation. Query inputs remain domain types. */
interface LibraryPageQueries<TrackPage, PlaybackHistoryItemPage> {
    fun favoriteTracks(): Flow<TrackPage>

    fun playbackHistory(): Flow<PlaybackHistoryItemPage>
}
