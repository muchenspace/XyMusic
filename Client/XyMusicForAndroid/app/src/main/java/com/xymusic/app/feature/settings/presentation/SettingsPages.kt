package com.xymusic.app.feature.settings.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.Cached
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.Dns
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.TouchApp
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.domain.settings.MobileDataPolicy
import com.xymusic.app.domain.settings.PlaybackHandoffMode

internal data class SettingsActions(
    val onEditProfile: () -> Unit,
    val onAvatarClick: () -> Unit,
    val onEditServer: () -> Unit,
    val onEditDns: () -> Unit = {},
    val onEditSecondaryLyricsMode: () -> Unit = {},
    val onReset: () -> Unit,
    val onLogoutAll: () -> Unit,
    val onLogout: () -> Unit,
)

@Composable
internal fun SettingsPageContent(
    page: SettingsPage,
    uiState: SettingsUiState,
    serverEndpoint: ServerEndpoint,
    viewModel: SettingsViewModel,
    actions: SettingsActions,
    modifier: Modifier = Modifier,
    showHeading: Boolean = false,
    compact: Boolean = false,
) {
    when (page) {
        SettingsPage.Profile ->
            ProfileSettingsPage(uiState, actions, modifier, showHeading, compact)

        SettingsPage.Server ->
            ServerSettingsPage(serverEndpoint, uiState, actions, modifier, showHeading, compact)

        SettingsPage.Playback ->
            PlaybackSettingsPage(uiState, viewModel, actions, modifier, showHeading, compact)

        SettingsPage.Account ->
            AccountSettingsPage(actions, modifier, showHeading, compact)
    }
}

@Composable
private fun ProfileSettingsPage(
    uiState: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier,
    showHeading: Boolean,
    compact: Boolean,
) {
    SettingsPageList(SettingsPage.Profile, modifier, showHeading, compact) {
        item(key = "profile") {
            ProfileSection(
                profile = uiState.profile,
                onEdit = actions.onEditProfile,
                onAvatarClick = actions.onAvatarClick,
            )
        }
    }
}

@Composable
private fun ServerSettingsPage(
    serverEndpoint: ServerEndpoint,
    uiState: SettingsUiState,
    actions: SettingsActions,
    modifier: Modifier,
    showHeading: Boolean,
    compact: Boolean,
) {
    SettingsPageList(SettingsPage.Server, modifier, showHeading, compact) {
        item(key = "server-endpoint") {
            SettingsActionItem(
                icon = Icons.Outlined.Wifi,
                title = stringResource(R.string.settings_server_endpoint),
                summary = serverEndpoint.displayValue,
                position = SettingsRowPosition.First,
                onClick = actions.onEditServer,
            )
        }
        item(key = "dns-settings") {
            val dns = uiState.settings.dnsSettings
            val summaryText = if (dns.customDnsEnabled) {
                if (dns.dohEnabled) {
                    "DoH (${dns.dohUrl})"
                } else {
                    "自定义 DNS (${dns.dnsServer})"
                }
            } else {
                "系统默认"
            }
            SettingsActionItem(
                icon = Icons.Outlined.Dns,
                title = stringResource(R.string.dns_settings_title),
                summary = summaryText,
                position = SettingsRowPosition.Last,
                onClick = actions.onEditDns,
            )
        }
    }
}

@Composable
private fun PlaybackSettingsPage(
    uiState: SettingsUiState,
    viewModel: SettingsViewModel,
    actions: SettingsActions,
    modifier: Modifier,
    showHeading: Boolean,
    compact: Boolean,
) {
    var showHandoffChoices by remember { mutableStateOf(false) }
    val handoffMode = uiState.settings.playbackHandoffMode
    if (showHandoffChoices) {
        PlaybackHandoffChoices(
            selected = handoffMode,
            onDismiss = { showHandoffChoices = false },
            onSelect = { mode ->
                showHandoffChoices = false
                viewModel.setPlaybackHandoffMode(mode)
            },
        )
    }
    SettingsPageList(SettingsPage.Playback, modifier, showHeading, compact) {
        item(key = "wifi-only") {
            SettingsToggleItem(
                icon = Icons.Outlined.Wifi,
                title = stringResource(R.string.settings_wifi_only),
                summary = stringResource(R.string.settings_wifi_only_summary),
                checked = uiState.settings.mobileDataPolicy == MobileDataPolicy.WIFI_ONLY,
                onCheckedChange = viewModel::setWifiOnly,
                position = SettingsRowPosition.First,
            )
        }
        item(key = "main-backdrop") {
            SettingsToggleItem(
                icon = Icons.Outlined.Palette,
                title = stringResource(R.string.settings_main_backdrop),
                summary = stringResource(R.string.settings_main_backdrop_summary),
                checked = uiState.settings.mainBackdropEnabled,
                onCheckedChange = viewModel::setMainBackdropEnabled,
                position = SettingsRowPosition.Middle,
            )
        }
        item(key = "lyrics-translation") {
            SettingsActionItem(
                icon = Icons.Outlined.Translate,
                title = stringResource(R.string.settings_lyrics_translation),
                summary = stringResource(uiState.settings.secondaryLyricsMode.labelRes()),
                position = SettingsRowPosition.Middle,
                onClick = actions.onEditSecondaryLyricsMode,
            )
        }
        item(key = "player-lyrics-translation-button") {
            SettingsToggleItem(
                icon = Icons.Outlined.TouchApp,
                title = stringResource(R.string.settings_player_lyrics_translation_button),
                summary = stringResource(R.string.settings_player_lyrics_translation_button_summary),
                checked = uiState.settings.showPlayerLyricsTranslationButton,
                onCheckedChange = viewModel::setShowPlayerLyricsTranslationButton,
                position = SettingsRowPosition.Middle,
            )
        }
        item(key = "cache") {
            CacheLimitRow(
                valueMiB = uiState.settings.cacheLimitMiB,
                onValueChanged = viewModel::setCacheLimitMiB,
                position = SettingsRowPosition.Last,
            )
        }
        item(key = "playback-handoff") {
            SettingsActionItem(
                icon = Icons.Outlined.Devices,
                title = stringResource(R.string.settings_playback_handoff),
                summary = stringResource(handoffMode.labelRes()),
                onClick = { showHandoffChoices = true },
            )
        }
    }
}

private fun PlaybackHandoffMode.labelRes(): Int = when (this) {
    PlaybackHandoffMode.CAPSULE -> R.string.settings_handoff_capsule
    PlaybackHandoffMode.SILENT -> R.string.settings_handoff_silent
}

@Composable
private fun PlaybackHandoffChoices(
    selected: PlaybackHandoffMode,
    onDismiss: () -> Unit,
    onSelect: (PlaybackHandoffMode) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_playback_handoff)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()).selectableGroup(),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                PlaybackHandoffMode.entries.forEach { mode ->
                    val summary = when (mode) {
                        PlaybackHandoffMode.CAPSULE -> R.string.settings_handoff_capsule_summary
                        PlaybackHandoffMode.SILENT -> R.string.settings_handoff_silent_summary
                    }
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .selectable(mode == selected, role = Role.RadioButton, onClick = { onSelect(mode) })
                            .padding(vertical = 10.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        RadioButton(selected = mode == selected, onClick = null)
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stringResource(mode.labelRes()), style = MaterialTheme.typography.bodyLarge)
                            Text(
                                text = stringResource(summary),
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant,
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
        },
    )
}

@Composable
private fun AccountSettingsPage(actions: SettingsActions, modifier: Modifier, showHeading: Boolean, compact: Boolean) {
    SettingsPageList(SettingsPage.Account, modifier, showHeading, compact) {
        item(key = "reset") {
            SettingsActionItem(
                icon = Icons.Outlined.Cached,
                title = stringResource(R.string.settings_reset),
                summary = stringResource(R.string.settings_reset_summary),
                position = SettingsRowPosition.First,
                onClick = actions.onReset,
            )
        }
        item(key = "logout-all") {
            SettingsActionItem(
                icon = Icons.AutoMirrored.Outlined.Logout,
                title = stringResource(R.string.settings_logout_all),
                summary = stringResource(R.string.settings_logout_all_summary),
                position = SettingsRowPosition.Middle,
                onClick = actions.onLogoutAll,
            )
        }
        item(key = "logout") {
            SettingsActionItem(
                icon = Icons.AutoMirrored.Outlined.Logout,
                title = stringResource(R.string.settings_logout),
                titleColor = MaterialTheme.colorScheme.error,
                iconTint = MaterialTheme.colorScheme.error,
                position = SettingsRowPosition.Last,
                showChevron = false,
                onClick = actions.onLogout,
            )
        }
    }
}

@Composable
private fun SettingsPageList(
    page: SettingsPage,
    modifier: Modifier,
    showHeading: Boolean,
    compact: Boolean,
    content: LazyListScope.() -> Unit,
) {
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding =
        PaddingValues(
            top = if (showHeading) 0.dp else 8.dp,
            bottom = if (compact) 16.dp else 48.dp,
        ),
    ) {
        if (showHeading) {
            item(key = "${page.name}-heading") {
                SettingsHeading(stringResource(page.titleRes))
            }
        }
        content()
    }
}
