package com.xymusic.app.app

import androidx.compose.runtime.Immutable
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.domain.server.ServerSwitchState
import com.xymusic.app.domain.session.AppSessionState
import com.xymusic.app.domain.settings.DnsSettings
import com.xymusic.app.domain.settings.ThemePreference

@Immutable
data class AppUiState(
    val sessionState: AppSessionState = AppSessionState.Loading,
    val themePreference: ThemePreference = ThemePreference.LIGHT,
    val mainBackdropEnabled: Boolean = false,
    val serverEndpoint: ServerEndpoint? = null,
    val serverSwitchState: ServerSwitchState = ServerSwitchState.Idle,
    val dnsSettings: DnsSettings = DnsSettings(),
)
