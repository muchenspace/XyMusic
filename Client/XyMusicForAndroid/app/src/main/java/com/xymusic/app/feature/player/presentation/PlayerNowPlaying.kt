package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun NowPlayingContent(
    item: PlayerQueueItem,
    isPlaying: Boolean,
    artworkShadowTint: State<Color>,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    onCyclePlaybackMode: () -> Unit,
    onAddToPlaylist: () -> Unit,
    wideLayout: Boolean,
    modifier: Modifier = Modifier,
) {
    BoxWithConstraints(modifier = modifier) {
        if (wideLayout) {
            val artworkSize = minOf(maxHeight - 24.dp, maxWidth * 0.58f, 520.dp).coerceAtLeast(160.dp)
            Row(
                modifier = Modifier.fillMaxSize().padding(horizontal = 44.dp, vertical = 20.dp),
                horizontalArrangement = Arrangement.spacedBy(36.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                PlayerArtwork(
                    item = item,
                    isPlaying = isPlaying,
                    shadowTint = artworkShadowTint,
                    modifier = Modifier.size(artworkSize),
                )
                ArtworkDetails(
                    item = item,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.weight(1f),
                )
            }
        } else {
            val compactLayout = maxHeight < 360.dp
            val artworkSize =
                if (compactLayout) {
                    minOf(
                        maxWidth - 48.dp,
                        (maxHeight - 116.dp).coerceAtLeast(72.dp),
                        260.dp,
                    )
                } else {
                    minOf(maxWidth - 32.dp, maxHeight * 0.66f, 560.dp).coerceAtLeast(140.dp)
                }
            Column(
                modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 24.dp, vertical = if (compactLayout) 4.dp else 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.weight(1f))
                PlayerArtwork(
                    item = item,
                    isPlaying = isPlaying,
                    shadowTint = artworkShadowTint,
                    modifier = Modifier.size(artworkSize),
                )
                Spacer(modifier = Modifier.height(if (compactLayout) 8.dp else 18.dp))
                ArtworkDetails(
                    item = item,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxWidth(),
                    centered = true,
                )
                Spacer(modifier = Modifier.weight(0.9f))
            }
        }
    }
}

@Composable
private fun ArtworkDetails(
    item: PlayerQueueItem,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    onCyclePlaybackMode: () -> Unit,
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    centered: Boolean = false,
) {
    val detailsMotion = LocalHandoffTransition.current?.details ?: Modifier
    Column(
        modifier = modifier.then(detailsMotion),
        horizontalAlignment = if (centered) Alignment.CenterHorizontally else Alignment.Start,
    ) {
        Text(
            text = item.artistLine.ifBlank {
                stringResource(R.string.catalog_unknown_artist)
            },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = PlayerSecondaryContent,
            style = MaterialTheme.typography.bodyLarge,
            textAlign = if (centered) TextAlign.Center else TextAlign.Start,
        )
        item.albumTitle?.takeIf(String::isNotBlank)?.let { album ->
            Text(
                text = album,
                modifier = Modifier.padding(top = 3.dp),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = PlayerMutedContent,
                style = MaterialTheme.typography.bodySmall,
                textAlign = if (centered) TextAlign.Center else TextAlign.Start,
            )
        }
        Row(
            modifier = Modifier.padding(top = 14.dp),
            horizontalArrangement = Arrangement.spacedBy(14.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PlayerPlaybackModeButton(
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                onClick = onCyclePlaybackMode,
                showLabel = false,
            )
            val xyColors = MaterialTheme.xyColors
            val rimColor = Color.White.copy(alpha = if (xyColors.isLight) 0.55f else 0.14f)
            val addPlaylistInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onAddToPlaylist,
                interactionSource = addPlaylistInteraction,
                modifier =
                Modifier
                    .size(48.dp)
                    .pressScale(addPlaylistInteraction, pressedScale = 0.9f),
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
                        imageVector = Icons.AutoMirrored.Outlined.PlaylistAdd,
                        contentDescription = stringResource(R.string.playlist_add_track),
                        tint = PlayerPrimaryContent,
                        modifier = Modifier.size(21.dp),
                    )
                }
            }
        }
    }
}

@Composable
internal fun PlayerArtwork(
    item: PlayerQueueItem,
    modifier: Modifier = Modifier,
    isPlaying: Boolean = true,
    shadowTint: State<Color> = UnspecifiedColorState,
) {
    val handoff = LocalHandoffTransition.current
    val handoffTarget = handoff?.takeIf { it.offer.trackId == item.trackId }?.playerCover ?: Modifier
    val artworkShape = remember { RoundedCornerShape(22.dp) }
    val artworkScale =
        animateFloatAsState(
            targetValue = if (isPlaying) 1f else PAUSED_ARTWORK_SCALE,
            animationSpec = XyMotion.InteractiveSpring,
            label = "playerArtworkScale",
        )
    val artworkElevation = animateDpAsState(
        targetValue = if (isPlaying) 26.dp else 10.dp,
        animationSpec = tween(durationMillis = XyMotion.Emphasized, easing = XyMotion.EaseOutQuart),
        label = "playerArtworkElevation",
    )
    Box(
        modifier = modifier.aspectRatio(1f).then(handoffTarget),
        contentAlignment = Alignment.Center,
    ) {
        MediaArtwork(
            url = item.artworkUrl,
            cacheKey = item.artworkCacheKey,
            contentDescription = item.title,
            fallbackImageRes = R.drawable.xymusic_compact,
            modifier =
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    val scale = artworkScale.value
                    scaleX = scale
                    scaleY = scale
                    shadowElevation = artworkElevation.value.toPx()
                    shape = artworkShape
                    val tint = shadowTint.value
                    val resolvedTint = if (tint != Color.Unspecified) tint else DefaultShadowColor
                    ambientShadowColor = resolvedTint
                    spotShadowColor = resolvedTint
                },
            shape = artworkShape,
            imageModifier = Modifier.testTag(PlayerTestTags.ArtworkImage),
            fallbackModifier = Modifier.testTag(PlayerTestTags.ArtworkPlaceholder),
        )
    }
}

internal val UnspecifiedColorState: State<Color> = object : State<Color> {
    override val value: Color = Color.Unspecified
}

private const val PAUSED_ARTWORK_SCALE = 0.94f

@Composable
internal fun EmptyPlayer(modifier: Modifier = Modifier) {
    Column(
        modifier = modifier.fillMaxWidth().padding(32.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier =
            Modifier
                .size(84.dp)
                .clip(RoundedCornerShape(24.dp))
                .background(PlayerSubtleContent),
            contentAlignment = Alignment.Center,
        ) {
            Icon(
                imageVector = Icons.Outlined.MusicNote,
                contentDescription = null,
                modifier = Modifier.size(40.dp),
                tint = PlayerSecondaryContent,
            )
        }
        Text(
            text = stringResource(R.string.player_empty_title),
            modifier = Modifier.padding(top = 20.dp),
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
            color = PlayerPrimaryContent,
        )
        Text(
            text = stringResource(R.string.player_empty_message),
            modifier = Modifier.padding(top = 8.dp),
            textAlign = TextAlign.Center,
            color = PlayerSecondaryContent,
            style = MaterialTheme.typography.bodyMedium,
        )
    }
}
