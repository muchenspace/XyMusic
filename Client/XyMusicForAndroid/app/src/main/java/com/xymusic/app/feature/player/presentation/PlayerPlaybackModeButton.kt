package com.xymusic.app.feature.player.presentation

import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.domain.model.RepeatMode

@Composable
internal fun PlayerPlaybackModeButton(
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    onClick: () -> Unit,
    showLabel: Boolean,
    modifier: Modifier = Modifier,
) {
    val visual = playbackModeVisual(shuffleEnabled, repeatMode)
    val modeDescription = stringResource(visual.labelRes)
    val actionDescription = stringResource(R.string.player_playback_mode)
    if (showLabel) {
        val interactionSource = remember { MutableInteractionSource() }
        Row(
            modifier =
            modifier
                .height(48.dp)
                .widthIn(min = 96.dp)
                .pressScale(interactionSource, pressedScale = 0.95f)
                .clip(CircleShape)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                )
                .padding(vertical = 8.dp)
                .glassSurface(GlassKind.Control, CircleShape)
                .padding(horizontal = 12.dp)
                .semantics {
                    contentDescription = actionDescription
                    stateDescription = modeDescription
                },
            horizontalArrangement = Arrangement.Center,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(
                imageVector = visual.icon,
                contentDescription = null,
                modifier = Modifier.size(17.dp),
                tint = PlayerPrimaryContent,
            )
            Text(
                text = modeDescription,
                modifier = Modifier.padding(start = 5.dp),
                color = PlayerPrimaryContent,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    } else {
        PlayerControlButton(
            icon = visual.icon,
            description = actionDescription,
            onClick = onClick,
            modifier = modifier.semantics { stateDescription = modeDescription },
        )
    }
}

private data class PlaybackModeVisual(val icon: ImageVector, @StringRes val labelRes: Int)

private fun playbackModeVisual(shuffleEnabled: Boolean, repeatMode: RepeatMode): PlaybackModeVisual =
    if (shuffleEnabled) {
        PlaybackModeVisual(Icons.Default.Shuffle, R.string.player_shuffle)
    } else {
        when (repeatMode) {
            RepeatMode.ONE -> PlaybackModeVisual(Icons.Default.RepeatOne, R.string.player_repeat_one)
            RepeatMode.ALL -> PlaybackModeVisual(Icons.Default.Repeat, R.string.player_repeat_all)
        }
    }
