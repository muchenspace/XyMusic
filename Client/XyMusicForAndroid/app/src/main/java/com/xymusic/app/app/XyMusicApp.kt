package com.xymusic.app.app

import android.content.res.Configuration
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.tooling.preview.Preview
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import com.xymusic.app.R
import com.xymusic.app.app.navigation.AuthNavigation
import com.xymusic.app.app.navigation.MainNavigation
import com.xymusic.app.core.session.AppSessionState
import com.xymusic.app.core.ui.component.LoadingState
import com.xymusic.app.core.ui.server.ServerSetupScreen
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.domain.settings.DnsSettings
import com.xymusic.app.domain.settings.ThemePreference
import com.xymusic.app.ui.theme.XyMusicTheme
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.emptyFlow

@Composable
fun XyMusicApp(
    uiState: AppUiState,
    effects: Flow<AppUiEffect>,
    onToggleTheme: () -> Unit,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
    modifier: Modifier = Modifier,
    onDnsSettingsChanged: (DnsSettings) -> Unit = {},
) {
    val snackbarHostState = remember { SnackbarHostState() }
    val switchFailureMessage = stringResource(R.string.server_switch_failed)
    val failedAttemptId = (uiState.serverSwitchState as? ServerSwitchState.Failed)?.attemptId
    val resources = LocalResources.current

    LaunchedEffect(effects, snackbarHostState, resources) {
        effects.collect { effect ->
            when (effect) {
                is AppUiEffect.ShowMessage ->
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
            }
        }
    }

    LaunchedEffect(failedAttemptId) {
        if (failedAttemptId != null) snackbarHostState.showSnackbar(switchFailureMessage)
    }

    Box(
        modifier =
        modifier
            .fillMaxSize()
            .semantics { testTagsAsResourceId = true },
    ) {
        Surface(
            modifier = Modifier.fillMaxSize(),
            color = MaterialTheme.colorScheme.background,
        ) {
            val serverEndpoint = uiState.serverEndpoint
            when {
                uiState.serverSwitchState is ServerSwitchState.Switching -> LoadingState()
                uiState.sessionState == AppSessionState.Loading && serverEndpoint == null -> LoadingState()
                serverEndpoint == null -> ServerSetupContent(onSave = onServerEndpointChanged)
                // MainActivity keeps the system splash up while the session is loading. Compose
                // the eventual auth destination behind it so the first visible auth frame is
                // not also the first composition of the form tree.
                uiState.sessionState == AppSessionState.Loading ||
                    uiState.sessionState == AppSessionState.SignedOut ->
                    AuthContent(
                        snackbarHostState = snackbarHostState,
                        serverEndpoint = serverEndpoint,
                        onServerEndpointChanged = onServerEndpointChanged,
                        dnsSettings = uiState.dnsSettings,
                        onDnsSettingsChanged = onDnsSettingsChanged,
                    )
                uiState.sessionState is AppSessionState.SignedIn ->
                    MainContent(
                        snackbarHostState = snackbarHostState,
                        isDarkTheme = uiState.themePreference == ThemePreference.DARK,
                        mainBackdropEnabled = uiState.mainBackdropEnabled,
                        onToggleTheme = onToggleTheme,
                        serverEndpoint = serverEndpoint,
                        onServerEndpointChanged = onServerEndpointChanged,
                    )
            }
        }
        // Hide the status bar in every landscape orientation across the app,
        // mirroring the player's landscape experience. Vertical layouts keep
        // the bar. Swipe-down still reveals it temporarily (transient bars).
        AppLandscapeSystemBarsEffect()
        if (uiState.serverEndpoint == null) {
            SnackbarHost(
                hostState = snackbarHostState,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

// Keep the root state switch shallow so cold-start verification only loads the selected app branch.
@Composable
private fun ServerSetupContent(onSave: (ServerEndpoint) -> Unit) {
    ServerSetupScreen(onSave = onSave)
}

/**
 * Applies the player-style immersive landscape behavior at the app root so every
 * landscape screen (playlist, album/artist detail, player, etc.) shows without
 * the status bar. Bars can still be revealed temporarily by swiping down; the
 * effect restores the previous visibility when the layout returns to portrait
 * or the app leaves composition.
 */
@Composable
private fun AppLandscapeSystemBarsEffect() {
    val view = LocalView.current
    val activity = androidx.activity.compose.LocalActivity.current as? androidx.activity.ComponentActivity
    val orientation = LocalConfiguration.current.orientation
    DisposableEffect(view, activity) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        val previousBehavior = controller?.systemBarsBehavior
        onDispose {
            controller?.show(WindowInsetsCompat.Type.statusBars())
            if (previousBehavior != null) {
                controller.systemBarsBehavior = previousBehavior
            }
        }
    }
    LaunchedEffect(view, activity, orientation) {
        val window = activity?.window
        val controller = window?.let { WindowCompat.getInsetsController(it, view) }
        if (orientation == Configuration.ORIENTATION_LANDSCAPE) {
            controller?.systemBarsBehavior =
                WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            controller?.hide(WindowInsetsCompat.Type.statusBars())
        } else {
            controller?.show(WindowInsetsCompat.Type.statusBars())
        }
    }
}

@Composable
private fun AuthContent(
    snackbarHostState: SnackbarHostState,
    serverEndpoint: ServerEndpoint,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
    dnsSettings: com.xymusic.app.domain.settings.DnsSettings,
    onDnsSettingsChanged: (com.xymusic.app.domain.settings.DnsSettings) -> Unit,
) {
    AuthNavigation(
        snackbarHostState = snackbarHostState,
        serverEndpoint = serverEndpoint,
        onServerEndpointChanged = onServerEndpointChanged,
        dnsSettings = dnsSettings,
        onDnsSettingsChanged = onDnsSettingsChanged,
    )
}

@Composable
private fun MainContent(
    snackbarHostState: SnackbarHostState,
    isDarkTheme: Boolean,
    mainBackdropEnabled: Boolean,
    onToggleTheme: () -> Unit,
    serverEndpoint: ServerEndpoint,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
) {
    MainNavigation(
        snackbarHostState = snackbarHostState,
        isDarkTheme = isDarkTheme,
        mainBackdropEnabled = mainBackdropEnabled,
        onToggleTheme = onToggleTheme,
        serverEndpoint = serverEndpoint,
        onServerEndpointChanged = onServerEndpointChanged,
    )
}

@Preview(showBackground = true)
@Composable
private fun SignedOutPreview() {
    XyMusicTheme {
        XyMusicApp(
            uiState =
            AppUiState(
                sessionState = AppSessionState.SignedOut,
                serverEndpoint = checkNotNull(ServerEndpoint.parse("localhost", "3000")),
            ),
            effects = emptyFlow(),
            onToggleTheme = {},
            onServerEndpointChanged = {},
        )
    }
}

@Preview(showBackground = true)
@Composable
private fun SignedInPreview() {
    XyMusicTheme {
        XyMusicApp(
            uiState =
            AppUiState(
                sessionState = AppSessionState.SignedIn("preview"),
                serverEndpoint = checkNotNull(ServerEndpoint.parse("localhost", "3000")),
            ),
            effects = emptyFlow(),
            onToggleTheme = {},
            onServerEndpointChanged = {},
        )
    }
}
