package com.xymusic.app.feature.settings.presentation

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xymusic.app.R
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.layout.isWideLandscape
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.domain.settings.SecondaryLyricsMode
import com.xymusic.app.feature.settings.domain.model.UserProfile
import com.xymusic.app.ui.theme.spacing

internal object SettingsDialogTestTags {
    const val DisplayName = "settings_dialog_display_name"
    const val Bio = "settings_dialog_bio"
    const val Confirm = "settings_dialog_confirm"
}

@Composable
internal fun EditProfileDialog(profile: UserProfile, onDismiss: () -> Unit, onSave: (String, String?) -> Unit) {
    var displayName by remember(profile.id) { mutableStateOf(profile.displayName) }
    var bio by remember(profile.id) { mutableStateOf(profile.bio.orEmpty()) }
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wideLandscape = isWideLandscape(maxWidth, maxHeight)
        val compactLandscape = isCompactLandscape(maxWidth, maxHeight)
        if (compactLandscape) {
            CompactEditProfileDialog(
                displayName = displayName,
                onDisplayNameChange = { displayName = it },
                bio = bio,
                onBioChange = { bio = it },
                onDismiss = onDismiss,
                onSave = { onSave(displayName, bio) },
            )
        } else {
            AlertDialog(
                onDismissRequest = onDismiss,
                title = { Text(stringResource(R.string.settings_edit_profile)) },
                text = {
                    if (wideLandscape) {
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .verticalScroll(rememberScrollState())
                                .imePadding(),
                            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
                        ) {
                            DisplayNameField(
                                value = displayName,
                                onValueChange = { displayName = it },
                                modifier = Modifier.weight(1f),
                            )
                            BioField(
                                value = bio,
                                onValueChange = { bio = it },
                                minLines = 3,
                                maxLines = 5,
                                modifier = Modifier.weight(1f),
                            )
                        }
                    } else {
                        Column(
                            modifier =
                            Modifier
                                .verticalScroll(rememberScrollState())
                                .imePadding(),
                            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
                        ) {
                            DisplayNameField(
                                value = displayName,
                                onValueChange = { displayName = it },
                            )
                            BioField(
                                value = bio,
                                onValueChange = { bio = it },
                                minLines = 3,
                                maxLines = 6,
                            )
                        }
                    }
                },
                confirmButton = {
                    TextButton(
                        onClick = { onSave(displayName, bio) },
                        enabled = displayName.isNotBlank(),
                        modifier = Modifier.testTag(SettingsDialogTestTags.Confirm),
                    ) { Text(stringResource(R.string.common_confirm)) }
                },
                dismissButton = {
                    TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                },
                modifier = Modifier.widthIn(max = if (wideLandscape) 720.dp else 560.dp),
            )
        }
    }
}

@Composable
private fun CompactEditProfileDialog(
    displayName: String,
    onDisplayNameChange: (String) -> Unit,
    bio: String,
    onBioChange: (String) -> Unit,
    onDismiss: () -> Unit,
    onSave: () -> Unit,
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties =
        DialogProperties(
            usePlatformDefaultWidth = false,
            decorFitsSystemWindows = false,
        ),
    ) {
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .safeDrawingPadding()
                .imePadding()
                .padding(horizontal = 48.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            Surface(
                modifier = Modifier.widthIn(max = 720.dp).fillMaxWidth().fillMaxHeight(),
                shape = MaterialTheme.shapes.extraLarge,
                tonalElevation = 6.dp,
            ) {
                Column(
                    modifier =
                    Modifier
                        .fillMaxSize()
                        .verticalScroll(rememberScrollState())
                        .padding(horizontal = 24.dp, vertical = 14.dp),
                    verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.small),
                ) {
                    Text(
                        text = stringResource(R.string.settings_edit_profile),
                        style = MaterialTheme.typography.headlineSmall,
                    )
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
                    ) {
                        DisplayNameField(
                            value = displayName,
                            onValueChange = onDisplayNameChange,
                            modifier = Modifier.weight(1f),
                        )
                        BioField(
                            value = bio,
                            onValueChange = onBioChange,
                            minLines = 2,
                            maxLines = 3,
                            modifier = Modifier.weight(1f),
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.End,
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        TextButton(onClick = onDismiss) {
                            Text(stringResource(R.string.common_cancel))
                        }
                        TextButton(
                            onClick = onSave,
                            enabled = displayName.isNotBlank(),
                            modifier = Modifier.testTag(SettingsDialogTestTags.Confirm),
                        ) {
                            Text(stringResource(R.string.common_confirm))
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun ConfirmationDialog(
    title: String,
    message: String,
    confirmLabel: String,
    onDismiss: () -> Unit,
    onConfirm: () -> Unit,
) {
    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val wideLandscape = isWideLandscape(maxWidth, maxHeight)
        AlertDialog(
            onDismissRequest = onDismiss,
            title = { Text(title) },
            text = {
                Column(modifier = Modifier.verticalScroll(rememberScrollState())) {
                    Text(message)
                }
            },
            confirmButton = {
                TextButton(
                    onClick = onConfirm,
                    modifier = Modifier.testTag(SettingsDialogTestTags.Confirm),
                ) {
                    Text(confirmLabel)
                }
            },
            dismissButton = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            },
            modifier = Modifier.widthIn(max = if (wideLandscape) 640.dp else 560.dp),
        )
    }
}

internal fun PlaybackHandoffMode.labelRes(): Int = when (this) {
    PlaybackHandoffMode.CAPSULE -> R.string.settings_handoff_capsule
    PlaybackHandoffMode.SILENT -> R.string.settings_handoff_silent
}

@Composable
internal fun PlaybackHandoffDialog(
    selected: PlaybackHandoffMode,
    onDismiss: () -> Unit,
    onSelect: (PlaybackHandoffMode) -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        Surface(
            modifier = Modifier.padding(16.dp).widthIn(max = 420.dp).fillMaxWidth(),
            shape = RoundedCornerShape(24.dp),
            color = colors.surfaceContainer,
            border = BorderStroke(0.5.dp, colors.outlineVariant),
        ) {
            Column(
                modifier =
                Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 18.dp),
            ) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = stringResource(R.string.settings_playback_handoff),
                        modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
                        style = MaterialTheme.typography.headlineSmall,
                        color = colors.onSurface,
                    )
                    IconButton(onClick = onDismiss, modifier = Modifier.size(48.dp)) {
                        Icon(
                            imageVector = Icons.Default.Close,
                            contentDescription = stringResource(R.string.common_close),
                            tint = colors.onSurface,
                            modifier =
                            Modifier
                                .size(32.dp)
                                .background(colors.surfaceContainerHighest, CircleShape)
                                .padding(7.dp),
                        )
                    }
                }
                Text(
                    text = stringResource(R.string.settings_handoff_condition),
                    modifier = Modifier.padding(start = 4.dp, end = 4.dp, top = 2.dp, bottom = 16.dp),
                    style = MaterialTheme.typography.bodyMedium,
                    color = colors.onSurface.copy(alpha = 0.76f),
                )
                Column(
                    modifier = Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                ) {
                    PlaybackHandoffMode.entries.forEach { mode ->
                        PlaybackHandoffOption(mode, selected = mode == selected, onClick = { onSelect(mode) })
                    }
                }
            }
        }
    }
}

@Composable
private fun PlaybackHandoffOption(mode: PlaybackHandoffMode, selected: Boolean, onClick: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val shape = RoundedCornerShape(16.dp)
    val foreground = if (selected) colors.onPrimaryContainer else colors.onSurface
    val border = if (selected) BorderStroke(1.5.dp, colors.primary) else BorderStroke(0.5.dp, colors.outlineVariant)
    val (icon, summary) = when (mode) {
        PlaybackHandoffMode.CAPSULE -> Icons.Outlined.Notifications to R.string.settings_handoff_capsule_summary
        PlaybackHandoffMode.SILENT -> Icons.Outlined.Sync to R.string.settings_handoff_silent_summary
    }
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clip(shape)
            .background(if (selected) colors.primaryContainer else colors.surfaceContainerLow)
            .border(border, shape)
            .selectable(selected = selected, role = Role.RadioButton, onClick = onClick)
            .padding(14.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = if (selected) colors.primary else colors.onSurfaceVariant,
            modifier = Modifier.size(24.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = stringResource(mode.labelRes()),
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleMedium,
                    color = foreground,
                )
                if (selected) {
                    Icon(
                        imageVector = Icons.Default.Check,
                        contentDescription = null,
                        tint = colors.onPrimary,
                        modifier = Modifier.size(20.dp).background(colors.primary, CircleShape).padding(3.dp),
                    )
                }
            }
            Text(
                text = stringResource(summary),
                style = MaterialTheme.typography.bodyMedium,
                color = foreground.copy(alpha = 0.76f),
            )
        }
    }
}

@Composable
internal fun SecondaryLyricsModeDialog(
    selected: SecondaryLyricsMode,
    onDismiss: () -> Unit,
    onSelect: (SecondaryLyricsMode) -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(R.string.settings_lyrics_translation)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                SecondaryLyricsMode.entries.forEach { option ->
                    Row(
                        modifier =
                        Modifier
                            .fillMaxWidth()
                            .selectable(
                                selected = option == selected,
                                onClick = { onSelect(option) },
                                role = Role.RadioButton,
                            )
                            .padding(vertical = 8.dp),
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                    ) {
                        RadioButton(
                            selected = option == selected,
                            onClick = null,
                        )
                        Column(modifier = Modifier.weight(1f)) {
                            Text(
                                text = stringResource(option.labelRes()),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Text(
                                text = stringResource(option.descriptionRes()),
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

internal fun SecondaryLyricsMode.labelRes(): Int = when (this) {
    SecondaryLyricsMode.TRANSLATION -> R.string.settings_lyrics_secondary_mode_translation
    SecondaryLyricsMode.ROMANIZATION -> R.string.settings_lyrics_secondary_mode_romanization
    SecondaryLyricsMode.OFF -> R.string.settings_lyrics_secondary_mode_off
}

private fun SecondaryLyricsMode.descriptionRes(): Int = when (this) {
    SecondaryLyricsMode.TRANSLATION -> R.string.settings_lyrics_secondary_mode_translation_summary
    SecondaryLyricsMode.ROMANIZATION -> R.string.settings_lyrics_secondary_mode_romanization_summary
    SecondaryLyricsMode.OFF -> R.string.settings_lyrics_secondary_mode_off_summary
}

@Composable
private fun DisplayNameField(value: String, onValueChange: (String) -> Unit, modifier: Modifier = Modifier) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 64) onValueChange(it) },
        modifier =
        modifier
            .fillMaxWidth()
            .testTag(SettingsDialogTestTags.DisplayName),
        label = { Text(stringResource(R.string.settings_display_name)) },
        singleLine = true,
    )
}

@Composable
private fun BioField(
    value: String,
    onValueChange: (String) -> Unit,
    minLines: Int,
    maxLines: Int,
    modifier: Modifier = Modifier,
) {
    OutlinedTextField(
        value = value,
        onValueChange = { if (it.length <= 500) onValueChange(it) },
        modifier =
        modifier
            .fillMaxWidth()
            .testTag(SettingsDialogTestTags.Bio),
        label = { Text(stringResource(R.string.settings_bio)) },
        minLines = minLines,
        maxLines = maxLines,
    )
}
