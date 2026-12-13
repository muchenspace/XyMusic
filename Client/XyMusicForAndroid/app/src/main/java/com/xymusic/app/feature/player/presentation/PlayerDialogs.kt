@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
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
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun PlayerAlertDialog(
    onDismissRequest: () -> Unit,
    title: String,
    message: String,
    confirmLabel: String,
    onConfirm: () -> Unit,
) {
    AlertDialog(
        onDismissRequest = onDismissRequest,
        containerColor = MaterialTheme.colorScheme.surfaceContainerHigh,
        title = { Text(title, color = PlayerPrimaryContent) },
        text = { Text(message, color = PlayerSecondaryContent) },
        confirmButton = {
            TextButton(onClick = onConfirm) { Text(confirmLabel, color = PlayerPrimaryContent) }
        },
        dismissButton = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.common_cancel), color = PlayerSecondaryContent)
            }
        },
    )
}

@Composable
internal fun <T : Any> PlayerChoiceDialog(
    title: String,
    drawBackdrop: DrawScope.() -> Unit,
    options: List<T>,
    label: @Composable (T) -> String,
    onSelect: (T) -> Unit,
    onDismiss: () -> Unit,
    selected: T? = null,
    footer: @Composable () -> Unit = {},
) {
    Dialog(
        onDismissRequest = onDismiss,
        properties = DialogProperties(usePlatformDefaultWidth = false),
    ) {
        val shape = RoundedCornerShape(24.dp)
        Column(
            modifier =
            Modifier
                .widthIn(max = 420.dp)
                .fillMaxWidth(0.9f)
                .clip(shape)
                .drawBehind(drawBackdrop)
                .border(0.5.dp, MaterialTheme.xyColors.floatingBorder, shape)
                .verticalScroll(rememberScrollState())
                .padding(start = 16.dp, end = 16.dp, top = 10.dp, bottom = 18.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            PlayerChoiceHeader(title, onDismiss)
            BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                // Keep complete rows when the display or the user's font scale needs more room.
                val minWidth = with(LocalDensity.current) { 44.sp.toDp() } + 28.dp
                val gap = 8.dp
                val columns = when {
                    maxWidth >= minWidth * 3 + gap * 2 -> 3
                    options.size % 2 == 0 && maxWidth >= minWidth * 2 + gap -> 2
                    else -> 1
                }
                Column(
                    modifier = if (selected == null) Modifier else Modifier.selectableGroup(),
                    verticalArrangement = Arrangement.spacedBy(gap),
                ) {
                    options.chunked(columns).forEach { group ->
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(gap),
                        ) {
                            group.forEach { option ->
                                PlayerChoicePill(
                                    label = label(option),
                                    selected = selected?.let { it == option },
                                    onClick = {
                                        onSelect(option)
                                        onDismiss()
                                    },
                                    modifier = Modifier.weight(1f),
                                )
                            }
                        }
                    }
                }
            }
            footer()
        }
    }
}

@Composable
private fun PlayerChoiceHeader(title: String, onDismiss: () -> Unit) {
    val colors = MaterialTheme.xyColors
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(start = 4.dp).semantics { heading() },
            style = MaterialTheme.typography.headlineSmall,
            color = PlayerPrimaryContent,
        )
        val interaction = remember { MutableInteractionSource() }
        IconButton(
            onClick = onDismiss,
            interactionSource = interaction,
            modifier = Modifier.size(48.dp).pressScale(interaction, pressedScale = 0.88f),
        ) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.common_close),
                tint = PlayerPrimaryContent,
                modifier =
                Modifier
                    .size(32.dp)
                    .background(colors.playerGlassAction, CircleShape)
                    .border(0.5.dp, colors.floatingBorder, CircleShape)
                    .padding(7.dp),
            )
        }
    }
}

@Composable
private fun PlayerChoicePill(label: String, selected: Boolean?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val colors = MaterialTheme.xyColors
    val checked = selected == true
    val foreground = if (checked) MaterialTheme.colorScheme.background else PlayerPrimaryContent
    val fill = if (checked) PlayerPrimaryContent.copy(alpha = 0.90f) else colors.playerGlassAction
    // Timer presets start a new countdown; unlike speeds they are not persistent selections.
    val action =
        if (selected == null) {
            Modifier.clickable(interaction, LocalIndication.current, role = Role.Button, onClick = onClick)
        } else {
            Modifier.selectable(
                selected = selected,
                interactionSource = interaction,
                indication = LocalIndication.current,
                role = Role.RadioButton,
                onClick = onClick,
            )
        }
    Row(
        modifier =
        modifier
            .pressScale(interaction)
            .clip(CircleShape)
            .background(fill)
            .border(0.5.dp, colors.floatingBorder, CircleShape)
            .then(action)
            .heightIn(min = 48.dp)
            .padding(horizontal = 4.dp, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(4.dp, Alignment.CenterHorizontally),
    ) {
        if (checked) {
            Icon(Icons.Default.Check, contentDescription = null, tint = foreground, modifier = Modifier.size(16.dp))
        }
        Text(
            text = label,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = if (checked) FontWeight.Bold else FontWeight.SemiBold,
            color = foreground,
        )
    }
}

@Composable
internal fun PlayerSleepTimerStatus(remaining: String, onStop: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(start = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = remaining,
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodyMedium,
            color = PlayerSecondaryContent,
        )
        TextButton(onClick = onStop) {
            Text(stringResource(R.string.player_sleep_timer_off), color = PlayerPrimaryContent)
        }
    }
}

@Composable
internal fun sleepTimerRemainingLabel(remainingMs: Long): String =
    stringResource(R.string.player_sleep_timer_remaining, ((remainingMs + 59_999L) / 60_000L).coerceAtLeast(1L))

internal fun formatPlaybackSpeed(speed: Float): String = if (speed % 1f == 0f) "${speed.toInt()}.0x" else "${speed}x"

internal val PLAYBACK_SPEED_OPTIONS = listOf(0.5f, 0.75f, 1f, 1.25f, 1.5f, 2f)
internal val SLEEP_TIMER_MINUTE_OPTIONS = listOf(15, 30, 60)

internal object PlayerTestTags {
    const val MiniBar = "player_mini_bar"
    const val TogglePlayback = "player_toggle_playback"
    const val OpenPlayer = "player_open_fullscreen"
    const val ArtworkPlaceholder = "player_artwork_placeholder"
    const val ArtworkImage = "player_artwork_image"
    const val Next = "player_next"
    const val Previous = "player_previous"
    const val Favorite = "player_favorite"
    const val ContentPager = "player_content_pager"
    const val LyricsList = "player_lyrics_list"
    const val ToggleLyricsTranslation = "player_toggle_lyrics_translation"
    fun lyricLine(index: Int): String = "player_lyric_$index"
    const val TopBar = "player_top_bar"
    const val LandscapeArtworkPane = "player_landscape_artwork_pane"
    const val LandscapeArtwork = "player_landscape_artwork"
    const val LandscapeLyricsPane = "player_landscape_lyrics_pane"
    const val LandscapeTrackHeader = "player_landscape_track_header"
    const val LandscapePlaybackBar = "player_landscape_playback_bar"
    const val LandscapeTimeline = "player_landscape_timeline"
    const val LandscapeTime = "player_landscape_time"
    const val LandscapeTransport = "player_landscape_transport"
    const val QueueContent = "player_queue_content"
}
