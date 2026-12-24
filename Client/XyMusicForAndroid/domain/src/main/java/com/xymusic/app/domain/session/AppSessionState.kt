package com.xymusic.app.domain.session

sealed interface AppSessionState {
    data object Loading : AppSessionState

    data object SignedOut : AppSessionState

    data class SignedIn(val userId: String) : AppSessionState
}
