package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material.icons.filled.SkipPrevious
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.XySlider
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerState
import java.util.Locale

@Composable
internal fun PlaybackControls(
    uiState: PlayerUiState,
    draggedPosition: Float?,
    onPositionChange: (Float) -> Unit,
    onPositionChangeFinished: () -> Unit,
    onTogglePlayback: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    layoutSpec: PlayerLayoutSpec,
    playbackPosition: State<Float>? = null,
) {
    val interactionPosition =
        if (playbackPosition != null) {
            rememberPlaybackInteractionPositionState(playbackPosition)
        } else {
            null
        }
    val availability = rememberPlaybackControlAvailability(uiState.player, interactionPosition)
    val horizontalPadding = layoutSpec.controlsHorizontalPadding
    val skipSize = layoutSpec.skipButtonSize
    val playSize = layoutSpec.playButtonSize

    Column(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding)
            .padding(top = layoutSpec.controlsTopPadding, bottom = layoutSpec.controlsBottomPadding),
    ) {
        PlaybackTimeline(
            player = uiState.player,
            draggedPosition = draggedPosition,
            onPositionChange = onPositionChange,
            onPositionChangeFinished = onPositionChangeFinished,
            compact = layoutSpec.compactControls,
            playbackPosition = playbackPosition,
            interactionPosition = interactionPosition,
        )
        Spacer(modifier = Modifier.height(layoutSpec.controlsSectionSpacing))
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.spacedBy(28.dp, Alignment.CenterHorizontally),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            val previousInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onPrevious,
                enabled = availability.canPrevious,
                interactionSource = previousInteraction,
                modifier = Modifier.size(skipSize).pressScale(previousInteraction, pressedScale = 0.88f),
                colors =
                IconButtonDefaults.iconButtonColors(
                    contentColor = PlayerPrimaryContent,
                    disabledContentColor = PlayerMutedContent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipPrevious,
                    contentDescription = stringResource(R.string.player_previous),
                    modifier = Modifier.size(layoutSpec.skipIconSize),
                )
            }
            val toggleInteraction = remember { MutableInteractionSource() }
            val heroSize = if (layoutSpec.compactControls) 56.dp else 66.dp
            val discColor = PlayerPrimaryContent
            val discShadow = discColor.copy(alpha = 0.30f)
            IconButton(
                onClick = onTogglePlayback,
                interactionSource = toggleInteraction,
                modifier =
                Modifier
                    .size(playSize.coerceAtLeast(heroSize))
                    .pressScale(toggleInteraction, pressedScale = 0.90f)
                    .testTag(PlayerTestTags.TogglePlayback),
                colors = IconButtonDefaults.iconButtonColors(contentColor = PlayerInverseContent),
            ) {
                Box(
                    modifier =
                    Modifier
                        .size(heroSize)
                        .shadow(
                            elevation = 10.dp,
                            shape = CircleShape,
                            ambientColor = discShadow,
                            spotColor = discShadow,
                        )
                        .clip(CircleShape)
                        .background(discColor),
                    contentAlignment = Alignment.Center,
                ) {
                    PlaybackToggleContent(
                        shouldPause = uiState.player.shouldPauseOnToggle,
                        isBuffering = uiState.player.playbackState == PlaybackState.BUFFERING,
                        iconSize = if (layoutSpec.compactControls) 30.dp else 34.dp,
                        bufferingSize = layoutSpec.bufferingSize,
                        color = PlayerInverseContent,
                    )
                }
            }
            val nextInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onNext,
                enabled = availability.canNext,
                interactionSource = nextInteraction,
                modifier = Modifier.size(skipSize).pressScale(nextInteraction, pressedScale = 0.88f),
                colors =
                IconButtonDefaults.iconButtonColors(
                    contentColor = PlayerPrimaryContent,
                    disabledContentColor = PlayerMutedContent,
                ),
            ) {
                Icon(
                    imageVector = Icons.Default.SkipNext,
                    contentDescription = stringResource(R.string.player_next),
                    modifier = Modifier.size(layoutSpec.skipIconSize),
                )
            }
        }
    }
}

@Composable
internal fun PlaybackToggleContent(
    shouldPause: Boolean,
    isBuffering: Boolean,
    iconSize: Dp,
    bufferingSize: Dp,
    color: Color,
    bufferingStrokeWidth: Dp = 3.dp,
) {
    val actionLabel = stringResource(if (shouldPause) R.string.player_pause else R.string.player_play)
    if (shouldPause && isBuffering) {
        CircularProgressIndicator(
            modifier = Modifier.size(bufferingSize).semantics { contentDescription = actionLabel },
            color = color,
            strokeWidth = bufferingStrokeWidth,
        )
    } else {
        Icon(
            imageVector = if (shouldPause) Icons.Default.Pause else Icons.Default.PlayArrow,
            contentDescription = actionLabel,
            modifier = Modifier.size(iconSize),
            tint = color,
        )
    }
}

@Composable
internal fun rememberPlaybackControlAvailability(
    player: PlayerState,
    playbackPosition: State<Float>? = null,
): PlaybackControlAvailability {
    val availability =
        remember(
            player.queue,
            player.currentQueueItemId,
            player.positionMs.takeIf { playbackPosition == null },
            player.shuffleEnabled,
            player.repeatMode,
            playbackPosition,
        ) {
            derivedStateOf {
                val currentIndex = player.queue.indexOfFirst { it.queueItemId == player.currentQueueItemId }
                val hasMultipleItems = player.queue.size > 1
                val positionMs = playbackPosition?.value?.toLong() ?: player.positionMs
                PlaybackControlAvailability(
                    canPrevious =
                    positionMs > 3_000L ||
                        (hasMultipleItems && currentIndex >= 0),
                    canNext = hasMultipleItems && currentIndex >= 0,
                )
            }
        }
    return availability.value
}

internal data class PlaybackControlAvailability(val canPrevious: Boolean, val canNext: Boolean)

@Composable
private fun PlaybackTimeline(
    player: PlayerState,
    draggedPosition: Float?,
    onPositionChange: (Float) -> Unit,
    onPositionChangeFinished: () -> Unit,
    compact: Boolean,
    playbackPosition: State<Float>?,
    interactionPosition: State<Float>?,
) {
    val duration = player.durationMs.coerceAtLeast(0)
    val visualPosition = playbackPosition ?: rememberPlaybackPositionSnapshotState(player)
    val compositionPosition = interactionPosition ?: visualPosition

    PlaybackTimelineSlider(
        durationMs = duration,
        visualPosition = visualPosition,
        interactionPosition = compositionPosition,
        draggedPosition = draggedPosition,
        onPositionChange = onPositionChange,
        onPositionChangeFinished = onPositionChangeFinished,
        compact = compact,
    )
}

@Composable
private fun PlaybackTimelineSlider(
    durationMs: Long,
    visualPosition: State<Float>,
    interactionPosition: State<Float>,
    draggedPosition: Float?,
    onPositionChange: (Float) -> Unit,
    onPositionChangeFinished: () -> Unit,
    compact: Boolean,
) {
    val sliderValue = draggedPosition ?: interactionPosition.value
    val displayedMs = sliderValue.toLong().coerceIn(0L, durationMs.coerceAtLeast(0L))
    Column(modifier = Modifier.fillMaxWidth()) {
        XySlider(
            value = sliderValue.coerceIn(0f, durationMs.coerceAtLeast(1).toFloat()),
            onValueChange = onPositionChange,
            onValueChangeFinished = onPositionChangeFinished,
            valueRange = 0f..durationMs.coerceAtLeast(1).toFloat(),
            enabled = durationMs > 0,
            compact = compact,
            thumbSize = if (compact) 7f else 9f,
            trackHeight = 4f,
            activeColor = PlayerPrimaryContent,
            inactiveColor = PlayerSubtleContent,
            visualValue = draggedPosition?.let { null } ?: visualPosition,
        )
        Row(
            modifier = Modifier.fillMaxWidth().offset(y = (-8).dp),
            horizontalArrangement = Arrangement.SpaceBetween,
        ) {
            val timeStyle =
                MaterialTheme.typography.labelSmall.copy(
                    fontSize = 11.5.sp,
                    fontWeight = FontWeight.Medium,
                    fontFeatureSettings = "tnum",
                )
            Text(
                text = formatPlaybackTime(displayedMs),
                style = timeStyle,
                color = PlayerSecondaryContent,
            )
            Text(
                text = formatPlaybackTime(durationMs),
                style = timeStyle,
                color = PlayerSecondaryContent,
            )
        }
    }
}

internal fun formatPlaybackTime(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0) / 1_000
    val hours = totalSeconds / 3_600
    val minutes = (totalSeconds % 3_600) / 60
    val seconds = totalSeconds % 60
    return if (hours > 0) {
        String.format(Locale.getDefault(), "%d:%02d:%02d", hours, minutes, seconds)
    } else {
        String.format(Locale.getDefault(), "%d:%02d", minutes, seconds)
    }
}

internal fun playbackInteractionPositionMs(positionMs: Float): Float {
    if (!positionMs.isFinite() || positionMs <= 0f) return 0f
    return (positionMs.toLong() / PLAYBACK_POSITION_INTERACTION_QUANTUM_MS) *
        PLAYBACK_POSITION_INTERACTION_QUANTUM_MS.toFloat()
}

private const val PLAYBACK_POSITION_INTERACTION_QUANTUM_MS = 1_000L
