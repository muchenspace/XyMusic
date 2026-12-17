package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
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
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.DefaultShadowColor
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.XyMarqueeText
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.ui.theme.XyMotion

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
            val artworkSize = minOf(maxHeight - 40.dp, maxWidth * 0.50f, 520.dp).coerceAtLeast(160.dp)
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
                    stackActions = true,
                )
            }
        } else {
            val compactLayout = maxHeight < 360.dp
            val artworkSize =
                if (compactLayout) {
                    minOf(
                        maxWidth - 44.dp,
                        (maxHeight - 90.dp).coerceAtLeast(56.dp),
                        260.dp,
                    )
                } else {
                    minOf(maxWidth - 44.dp, maxHeight * 0.68f, 560.dp).coerceAtLeast(140.dp)
                }
            Column(
                modifier =
                Modifier
                    .fillMaxSize()
                    .padding(horizontal = 22.dp, vertical = if (compactLayout) 4.dp else 8.dp),
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                Spacer(modifier = Modifier.weight(1f))
                PlayerArtwork(
                    item = item,
                    isPlaying = isPlaying,
                    shadowTint = artworkShadowTint,
                    modifier = Modifier.size(artworkSize),
                )
                Spacer(modifier = Modifier.height(if (compactLayout) 12.dp else 28.dp))
                ArtworkDetails(
                    item = item,
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                    onAddToPlaylist = onAddToPlaylist,
                    modifier = Modifier.fillMaxWidth().padding(start = 8.dp),
                    compact = compactLayout,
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
    stackActions: Boolean = false,
    compact: Boolean = false,
) {
    val detailsMotion = LocalHandoffTransition.current?.details ?: Modifier
    val actions: @Composable () -> Unit = {
        Row(verticalAlignment = Alignment.CenterVertically) {
            PlayerPlaybackModeButton(
                shuffleEnabled = shuffleEnabled,
                repeatMode = repeatMode,
                onClick = onCyclePlaybackMode,
                showLabel = false,
            )
            PlayerControlButton(
                icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
                description = stringResource(R.string.playlist_add_track),
                onClick = onAddToPlaylist,
                iconSize = 26.dp,
            )
        }
    }
    if (stackActions) {
        Column(modifier.then(detailsMotion), verticalArrangement = Arrangement.spacedBy(16.dp)) {
            PlayerTrackDetails(item, compact = false)
            actions()
        }
    } else {
        Row(
            modifier = modifier.then(detailsMotion),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            PlayerTrackDetails(item, compact, modifier = Modifier.weight(1f))
            actions()
        }
    }
}

@Composable
private fun PlayerTrackDetails(item: PlayerQueueItem, compact: Boolean, modifier: Modifier = Modifier) {
    val artist = item.artistLine.ifBlank { stringResource(R.string.catalog_unknown_artist) }
    val album = item.albumTitle?.takeIf { it.isNotBlank() && it != artist }
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(4.dp)) {
        XyMarqueeText(
            text = item.title,
            color = PlayerPrimaryContent,
            style = if (compact) {
                MaterialTheme.typography.headlineSmall
            } else {
                MaterialTheme.typography.headlineMedium.copy(fontSize = 24.sp, lineHeight = 30.sp)
            },
        )
        Text(
            text = if (album == null) artist else "$artist · $album",
            color = PlayerSecondaryContent,
            style = MaterialTheme.typography.bodyMedium,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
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
    val artworkShape = MaterialTheme.shapes.large
    val artworkScale =
        animateFloatAsState(
            targetValue = if (isPlaying) 1f else PAUSED_ARTWORK_SCALE,
            animationSpec = XyMotion.InteractiveSpring,
            label = "playerArtworkScale",
        )
    val artworkElevation = animateDpAsState(
        targetValue = if (isPlaying) 16.dp else 8.dp,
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

private const val PAUSED_ARTWORK_SCALE = 0.96f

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
                .glassSurface(GlassKind.Group),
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
