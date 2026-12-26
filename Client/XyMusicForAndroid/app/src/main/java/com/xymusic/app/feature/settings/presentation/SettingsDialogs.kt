package com.xymusic.app.feature.settings.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Gradient
import androidx.compose.material.icons.outlined.Notifications
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.RecordVoiceOver
import androidx.compose.material.icons.outlined.SubtitlesOff
import androidx.compose.material.icons.outlined.Sync
import androidx.compose.material.icons.outlined.Translate
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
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
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.error
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.component.glassButtonColors
import com.xymusic.app.core.ui.component.glassFieldColors
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.layout.isWideLandscape
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.domain.settings.PlayerBackdropMode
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
        val compact = isCompactLandscape(maxWidth, maxHeight)
        val wide = compact || isWideLandscape(maxWidth, maxHeight)
        GlassDialog(
            onDismissRequest = onDismiss,
            title = stringResource(R.string.settings_edit_profile),
            maxWidth = if (wide) 720.dp else 480.dp,
            actions = {
                TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
                Button(
                    onClick = { onSave(displayName, bio) },
                    enabled = displayName.isNotBlank(),
                    modifier = Modifier.testTag(SettingsDialogTestTags.Confirm),
                    shape = MaterialTheme.shapes.small,
                    colors = glassButtonColors(),
                ) {
                    Text(stringResource(R.string.common_confirm))
                }
            },
        ) {
            if (wide) {
                Row(
                    modifier = Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.medium),
                ) {
                    DisplayNameField(displayName, { displayName = it }, Modifier.weight(1f))
                    BioField(
                        value = bio,
                        onValueChange = { bio = it },
                        minLines = if (compact) 2 else 3,
                        maxLines = if (compact) 3 else 5,
                        modifier = Modifier.weight(1f),
                    )
                }
            } else {
                DisplayNameField(displayName, { displayName = it })
                BioField(
                    value = bio,
                    onValueChange = { bio = it },
                    minLines = 3,
                    maxLines = 6,
                    modifier = Modifier.padding(top = MaterialTheme.spacing.compact),
                )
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
    GlassDialog(
        onDismissRequest = onDismiss,
        title = title,
        actions = {
            TextButton(onClick = onDismiss) { Text(stringResource(R.string.common_cancel)) }
            TextButton(onClick = onConfirm, modifier = Modifier.testTag(SettingsDialogTestTags.Confirm)) {
                Text(confirmLabel, color = MaterialTheme.colorScheme.error)
            }
        },
    ) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

internal fun PlayerBackdropMode.labelRes(): Int = when (this) {
    PlayerBackdropMode.THEME -> R.string.settings_player_backdrop_theme
    PlayerBackdropMode.STATIC -> R.string.settings_player_backdrop_static
    PlayerBackdropMode.DYNAMIC -> R.string.settings_player_backdrop_dynamic
}

@Composable
internal fun PlayerBackdropDialog(
    selected: PlayerBackdropMode,
    picker: BackdropPicker,
    onDismiss: () -> Unit,
    onSelect: (PlayerBackdropMode) -> Unit,
) {
    val saving = picker as? BackdropPicker.Saving
    GlassDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_player_backdrop),
        fillWindow = true,
    ) {
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
        ) {
            PlayerBackdropMode.entries.forEach { mode ->
                val (icon, summary) = when (mode) {
                    PlayerBackdropMode.THEME ->
                        Icons.Outlined.Palette to R.string.settings_player_backdrop_theme_summary
                    PlayerBackdropMode.STATIC ->
                        Icons.Outlined.Gradient to R.string.settings_player_backdrop_static_summary
                    PlayerBackdropMode.DYNAMIC ->
                        Icons.Outlined.AutoAwesome to R.string.settings_player_backdrop_dynamic_summary
                }
                SettingsChoice(
                    title = stringResource(mode.labelRes()),
                    summary = stringResource(summary),
                    icon = icon,
                    selected = (saving?.mode ?: selected) == mode,
                    enabled = saving == null,
                    onClick = { onSelect(mode) },
                )
            }
            if (picker == BackdropPicker.Failed) {
                val message = stringResource(R.string.settings_save_failed)
                Text(
                    message,
                    modifier = Modifier.semantics { error(message) },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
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
    GlassDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_playback_handoff),
        subtitle = stringResource(R.string.settings_handoff_condition),
    ) {
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
        ) {
            PlaybackHandoffMode.entries.forEach { mode ->
                val (icon, summary) = when (mode) {
                    PlaybackHandoffMode.CAPSULE ->
                        Icons.Outlined.Notifications to R.string.settings_handoff_capsule_summary
                    PlaybackHandoffMode.SILENT ->
                        Icons.Outlined.Sync to R.string.settings_handoff_silent_summary
                }
                SettingsChoice(
                    title = stringResource(mode.labelRes()),
                    summary = stringResource(summary),
                    icon = icon,
                    selected = selected == mode,
                    onClick = { onSelect(mode) },
                )
            }
        }
    }
}

@Composable
internal fun SecondaryLyricsModeDialog(
    selected: SecondaryLyricsMode,
    onDismiss: () -> Unit,
    onSelect: (SecondaryLyricsMode) -> Unit,
) {
    GlassDialog(
        onDismissRequest = onDismiss,
        title = stringResource(R.string.settings_lyrics_translation),
    ) {
        Column(
            modifier = Modifier.selectableGroup(),
            verticalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.extraSmall),
        ) {
            SecondaryLyricsMode.entries.forEach { mode ->
                val icon = when (mode) {
                    SecondaryLyricsMode.TRANSLATION -> Icons.Outlined.Translate
                    SecondaryLyricsMode.ROMANIZATION -> Icons.Outlined.RecordVoiceOver
                    SecondaryLyricsMode.OFF -> Icons.Outlined.SubtitlesOff
                }
                SettingsChoice(
                    title = stringResource(mode.labelRes()),
                    summary = stringResource(mode.descriptionRes()),
                    icon = icon,
                    selected = selected == mode,
                    onClick = { onSelect(mode) },
                )
            }
        }
    }
}

@Composable
private fun SettingsChoice(
    title: String,
    summary: String,
    icon: ImageVector,
    selected: Boolean,
    enabled: Boolean = true,
    onClick: () -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val accent = if (selected) colors.onSurface else colors.onSurfaceVariant
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .selectable(selected = selected, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = 4.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.compact),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = icon,
            contentDescription = null,
            tint = accent,
            modifier = Modifier.size(22.dp),
        )
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(
                    text = title,
                    modifier = Modifier.weight(1f),
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
                    color = colors.onSurface,
                )
                Box(Modifier.size(20.dp)) {
                    if (selected) {
                        Icon(
                            imageVector = Icons.Default.Check,
                            contentDescription = null,
                            tint = colors.onSurface,
                            modifier = Modifier.fillMaxSize(),
                        )
                    }
                }
            }
            Text(
                text = summary,
                style = MaterialTheme.typography.bodySmall,
                color = colors.onSurfaceVariant,
            )
        }
    }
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
        colors = glassFieldColors(),
        shape = MaterialTheme.shapes.small,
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
        colors = glassFieldColors(),
        shape = MaterialTheme.shapes.small,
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
