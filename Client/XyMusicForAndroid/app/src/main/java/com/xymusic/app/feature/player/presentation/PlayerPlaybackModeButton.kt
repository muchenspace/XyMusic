package com.xymusic.app.feature.player.presentation

import androidx.annotation.StringRes
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Repeat
import androidx.compose.material.icons.filled.RepeatOne
import androidx.compose.material.icons.filled.Shuffle
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.ui.theme.xyColors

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
    val interactionSource = remember { MutableInteractionSource() }
    if (showLabel) {
        Row(
            modifier =
            modifier
                .height(48.dp)
                .widthIn(min = 112.dp)
                .pressScale(interactionSource, pressedScale = 0.95f)
                .clip(RoundedCornerShape(21.dp))
                .background(MaterialTheme.xyColors.playerGlassAction)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    onClick = onClick,
                )
                .padding(horizontal = 16.dp)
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
                modifier = Modifier.size(21.dp),
                tint = PlayerPrimaryContent,
            )
            Text(
                text = stringResource(visual.labelRes),
                modifier = Modifier.padding(start = 7.dp),
                color = PlayerPrimaryContent,
                style = MaterialTheme.typography.labelMedium,
            )
        }
    } else {
        val xyColors = MaterialTheme.xyColors
        val rimColor = Color.White.copy(alpha = if (xyColors.isLight) 0.55f else 0.14f)
        IconButton(
            onClick = {
                onClick()
            },
            interactionSource = interactionSource,
            modifier =
            modifier
                .size(48.dp)
                .pressScale(interactionSource, pressedScale = 0.9f)
                .semantics {
                    contentDescription = actionDescription
                    stateDescription = modeDescription
                },
        ) {
            Box(
                modifier =
                Modifier
                    .size(42.dp)
                    .clip(CircleShape)
                    .background(xyColors.playerGlassAction)
                    .border(0.5.dp, rimColor, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = visual.icon,
                    contentDescription = null,
                    tint = PlayerPrimaryContent,
                    modifier = Modifier.size(21.dp),
                )
            }
        }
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
