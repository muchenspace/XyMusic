package com.xymusic.app.domain.session

import kotlinx.coroutines.flow.StateFlow

interface AppSessionProvider {
    val sessionState: StateFlow<AppSessionState>

    suspend fun restoreSession()
}
