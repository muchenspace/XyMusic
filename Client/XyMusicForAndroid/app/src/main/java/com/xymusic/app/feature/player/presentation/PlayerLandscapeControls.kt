package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import com.xymusic.app.feature.player.domain.model.PlayerState

@Composable
internal fun LandscapeTransportControls(
    player: PlayerState,
    onTogglePlayback: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    playbackPosition: State<Float>? = null,
    layoutSpec: PlayerLayoutSpec,
) {
    val interactionPosition =
        if (playbackPosition != null) {
            rememberPlaybackInteractionPositionState(playbackPosition)
        } else {
            null
        }
    PlayerTransport(
        player = player,
        availability = rememberPlaybackControlAvailability(player, interactionPosition),
        onTogglePlayback = onTogglePlayback,
        onPrevious = onPrevious,
        onNext = onNext,
        layoutSpec = layoutSpec,
        landscape = true,
        modifier = modifier.height(layoutSpec.landscapeTransportHeight)
            .then(LocalPlayerExpansion.current?.controls ?: Modifier)
            .testTag(PlayerTestTags.LandscapeTransport),
    )
}
