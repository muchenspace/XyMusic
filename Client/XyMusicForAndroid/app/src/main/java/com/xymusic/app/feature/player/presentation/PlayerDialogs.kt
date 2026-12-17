package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.LocalIndication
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
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.glassSurface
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
    GlassDialog(
        onDismissRequest = onDismissRequest,
        title = title,
        actions = {
            TextButton(onClick = onDismissRequest) {
                Text(stringResource(R.string.common_cancel), color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            TextButton(onClick = onConfirm) { Text(confirmLabel, color = MaterialTheme.colorScheme.error) }
        },
    ) {
        Text(message, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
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
    GlassDialog(
        onDismissRequest = onDismiss,
        title = title,
        drawBackdrop = drawBackdrop,
    ) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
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
private fun PlayerChoicePill(label: String, selected: Boolean?, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interaction = remember { MutableInteractionSource() }
    val colors = MaterialTheme.colorScheme
    val checked = selected == true
    val foreground = if (checked) colors.onPrimaryContainer else colors.onSurface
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
            .glassSurface(
                kind = if (checked) GlassKind.Selection else GlassKind.Control,
                shape = CircleShape,
                tint = if (checked) colors.primaryContainer else MaterialTheme.xyColors.glass.control,
            )
            .then(if (checked) Modifier.border(1.dp, colors.primary, CircleShape) else Modifier)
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
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        TextButton(onClick = onStop) {
            Text(stringResource(R.string.player_sleep_timer_off))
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
