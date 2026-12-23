package com.xymusic.app.feature.player.domain

import kotlinx.coroutines.flow.Flow

interface PlaybackNetworkAvailability {
    /** A new default network is available and the user's streaming policy permits it. */
    val available: Flow<Unit>
}
