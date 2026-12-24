package com.xymusic.app.app

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.common.DefaultDispatcher
import com.xymusic.app.core.common.runCatchingPreservingCancellation
import com.xymusic.app.domain.server.ServerConfigUseCases
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.domain.server.ServerSwitchCoordinator
import com.xymusic.app.domain.session.AppSessionProvider
import com.xymusic.app.domain.settings.AppSettingsUseCases
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@HiltViewModel
class AppViewModel
@Inject
constructor(
    private val sessionProvider: Lazy<AppSessionProvider>,
    private val appSettingsUseCases: Lazy<AppSettingsUseCases>,
    private val serverConfigUseCases: Lazy<ServerConfigUseCases>,
    private val serverSwitchCoordinator: Lazy<ServerSwitchCoordinator>,
    @DefaultDispatcher private val defaultDispatcher: CoroutineDispatcher = Dispatchers.Default,
) : ViewModel() {
    private val mutableEffects = MutableSharedFlow<AppUiEffect>(extraBufferCapacity = 1)
    val effects = mutableEffects.asSharedFlow()

    private val mutableUiState = MutableStateFlow(AppUiState())
    val uiState = mutableUiState.asStateFlow()

    init {
        // Load the server alongside the first composition. Session dependencies must be
        // resolved only after the persisted endpoint is known.
        viewModelScope.launch(defaultDispatcher) {
            val serverConfig = serverConfigUseCases.get()
            serverConfig.load()
            val session = sessionProvider.get()
            launch {
                combine(
                    session.sessionState,
                    appSettingsUseCases.get().settings,
                    serverConfig.endpoint,
                    serverSwitchCoordinator.get().state,
                ) { sessionState, appSettings, serverEndpoint, serverSwitchState ->
                    AppUiState(
                        sessionState = sessionState,
                        themePreference = appSettings.theme,
                        mainBackdropEnabled = appSettings.mainBackdropEnabled,
                        serverEndpoint = serverEndpoint,
                        serverSwitchState = serverSwitchState,
                        dnsSettings = appSettings.dnsSettings,
                    )
                }.collect { state -> mutableUiState.value = state }
            }
            session.restoreSession()
        }
    }

    fun updateDnsSettings(dnsSettings: com.xymusic.app.domain.settings.DnsSettings) {
        viewModelScope.launch {
            runCatchingPreservingCancellation {
                withContext(defaultDispatcher) {
                    appSettingsUseCases.get().mutate { settings ->
                        settings.copy(dnsSettings = dnsSettings)
                    }
                }
            }.fold(
                onSuccess = {
                    mutableEffects.emit(AppUiEffect.ShowMessage(R.string.dns_settings_saved))
                },
                onFailure = {
                    mutableEffects.emit(AppUiEffect.ShowMessage(R.string.dns_settings_save_failed))
                },
            )
        }
    }

    fun toggleTheme() {
        viewModelScope.launch {
            runCatchingPreservingCancellation {
                withContext(defaultDispatcher) {
                    appSettingsUseCases.get().mutate { settings ->
                        settings.copy(theme = settings.theme.toggled())
                    }
                }
            }.onFailure {
                mutableEffects.emit(AppUiEffect.ShowMessage(R.string.settings_save_failed))
            }
        }
    }

    fun setServerEndpoint(endpoint: ServerEndpoint) {
        viewModelScope.launch {
            withContext(defaultDispatcher) {
                if (serverConfigUseCases.get().currentEndpoint() == endpoint) return@withContext
                serverSwitchCoordinator.get().switchTo(endpoint)
            }
        }
    }
}

sealed interface AppUiEffect {
    data class ShowMessage(val messageRes: Int) : AppUiEffect
}
