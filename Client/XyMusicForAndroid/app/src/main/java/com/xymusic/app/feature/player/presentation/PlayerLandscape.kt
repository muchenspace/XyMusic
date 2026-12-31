package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.model.player.PlayerQueueItem

@Composable
internal fun LandscapeNowPlayingContent(
    item: PlayerQueueItem,
    uiState: PlayerUiState,
    playbackPosition: State<Float>,
    onSeek: (Long) -> Unit,
    onTogglePlayback: () -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    availableWidth: Dp,
    availableHeight: Dp,
    modifier: Modifier = Modifier,
    artworkShadowTint: State<Color> = UnspecifiedColorState,
    leftPaneModifier: Modifier = Modifier,
    onToggleLyricsTranslation: () -> Unit = {},
    onWriteNote: (() -> Unit)? = null,
) {
    val contentWidth = (availableWidth - 56.dp - 28.dp).coerceAtLeast(0.dp)
    val contentHeight = (availableHeight - 16.dp).coerceAtLeast(0.dp)
    val leftPaneWidth = contentWidth * (0.9f / 2.0f)
    val rightPaneWidth = contentWidth * (1.1f / 2.0f)
    val layoutSpec = playerLayoutSpec(leftPaneWidth, contentHeight)
    val controlsHeight = layoutSpec.landscapeTransportHeight
    val sectionSpacing = layoutSpec.landscapeSectionSpacing
    val availableArtworkHeight = (contentHeight - controlsHeight - sectionSpacing).coerceAtLeast(0.dp)
    val artworkSize = minOf(leftPaneWidth, availableArtworkHeight, 400.dp)
    Box(modifier = modifier) {
        Row(
            modifier = Modifier.fillMaxSize().padding(horizontal = 28.dp, vertical = 8.dp),
            horizontalArrangement = Arrangement.spacedBy(28.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Box(
                modifier =
                Modifier
                    .weight(0.9f)
                    .fillMaxHeight()
                    .testTag(PlayerTestTags.LandscapeArtworkPane)
                    .then(leftPaneModifier),
                contentAlignment = Alignment.CenterStart,
            ) {
                Column(
                    modifier = Modifier.width(artworkSize),
                    horizontalAlignment = Alignment.Start,
                ) {
                    PlayerArtwork(
                        item = item,
                        isPlaying = uiState.player.shouldPauseOnToggle,
                        shadowTint = artworkShadowTint,
                        modifier = Modifier.size(artworkSize).testTag(PlayerTestTags.LandscapeArtwork),
                    )
                    Spacer(modifier = Modifier.height(sectionSpacing))
                    LandscapeTransportControls(
                        player = uiState.player,
                        playbackPosition = playbackPosition,
                        onTogglePlayback = onTogglePlayback,
                        onPrevious = onPrevious,
                        onNext = onNext,
                        layoutSpec = layoutSpec,
                        modifier = Modifier.fillMaxWidth(),
                    )
                }
                if (onWriteNote != null) {
                    PlayerControlButton(
                        icon = Icons.AutoMirrored.Outlined.NoteAdd,
                        description = stringResource(R.string.journal_write),
                        onClick = onWriteNote,
                        modifier = Modifier.align(Alignment.TopEnd),
                    )
                }
            }
            Box(
                modifier =
                Modifier
                    .weight(1.1f)
                    .fillMaxHeight()
                    .then(LocalPlayerExpansion.current?.details ?: Modifier)
                    .testTag(PlayerTestTags.LandscapeLyricsPane),
            ) {
                LyricsContent(
                    uiState = uiState,
                    onSeek = onSeek,
                    playbackPosition = playbackPosition,
                    centerActiveLine = true,
                    onToggleLyricsTranslation = onToggleLyricsTranslation,
                    paneWidth = rightPaneWidth,
                    paneHeight = contentHeight,
                    modifier = Modifier.fillMaxSize(),
                )
            }
        }
    }
}
