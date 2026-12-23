package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.XyMarqueeText
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

internal val PlayerMiniBarHeight = 68.dp
internal val CompactPlayerMiniBarHeight = 52.dp

@Composable
fun PlayerMiniBar(
    uiState: PlayerUiState,
    ambientPalette: ArtworkAmbientPalette?,
    onOpenPlayer: () -> Unit,
    onTogglePlayback: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    playbackPosition: State<Float>? = null,
    compact: Boolean = false,
) {
    val current = uiState.player.currentItem ?: return
    val displayedPlaybackPosition =
        playbackPosition ?: rememberPlaybackPositionSnapshotState(uiState.player)
    val metrics = playerMiniBarMetrics(compact)
    val capsuleInteraction = remember { MutableInteractionSource() }
    val theme = MaterialTheme.xyColors
    val surface = lerp(theme.floatingSurface, resolveMiniBarCapsuleSurface(theme, ambientPalette), 0.2f)

    Box(
        modifier =
        modifier
            .fillMaxWidth()
            .height(metrics.barHeight)
            .testTag(PlayerTestTags.MiniBar)
            .clickable(
                interactionSource = capsuleInteraction,
                indication = null,
                role = Role.Button,
                onClick = onOpenPlayer,
            )
            .padding(
                start = metrics.horizontalInset,
                end = metrics.horizontalInset,
                top = metrics.topInset,
                bottom = metrics.bottomInset,
            ),
    ) {
        PlayerMiniBarContent(
            item = current,
            shouldPause = uiState.player.shouldPauseOnToggle,
            isBuffering = uiState.player.playbackState == PlaybackState.BUFFERING,
            positionMs = displayedPlaybackPosition,
            durationMs = uiState.player.durationMs,
            metrics = metrics,
            onOpenPlayer = onOpenPlayer,
            onTogglePlayback = onTogglePlayback,
            onNext = onNext,
            modifier =
            Modifier
                .fillMaxSize()
                .pressScale(capsuleInteraction, pressedScale = 0.985f)
                .playbackSurface(surface, if (compact) MaterialTheme.shapes.medium else MaterialTheme.shapes.large),
        )
    }
}

@Composable
private fun Modifier.playbackSurface(color: Color, shape: Shape): Modifier {
    val surface = animateColorAsState(
        targetValue = color,
        animationSpec = MiniBarColorAnimationSpec,
        label = "capsuleSurface",
    )
    return glassSurface(GlassKind.Floating, shape, tint = Color.Transparent)
        .drawBehind { drawRect(surface.value) }
}

@Composable
internal fun Modifier.playbackCapsuleGlass(palette: ArtworkAmbientPalette?): Modifier {
    val surface = resolveMiniBarCapsuleSurface(MaterialTheme.xyColors, palette)
    val start = animateColorAsState(
        targetValue = palette?.primary ?: Color.Transparent,
        animationSpec = MiniBarColorAnimationSpec,
        label = "capsuleGlowStart",
    )
    val end = animateColorAsState(
        targetValue = palette?.secondary ?: Color.Transparent,
        animationSpec = MiniBarColorAnimationSpec,
        label = "capsuleGlowEnd",
    )
    return playbackSurface(surface, MaterialTheme.shapes.large)
        .drawWithCache {
            // Use a fixed aspect ratio for the two pools of light, even in landscape.
            val width = size.height * 3f
            val layer = Size(width, size.height)
            val startColor = start.value
            val endColor = end.value
            val left = Brush.radialGradient(
                listOf(startColor.copy(alpha = startColor.alpha * 0.23f), startColor.copy(alpha = 0f)),
                center = Offset(width * 0.14f, size.height * 1.1f),
                radius = (size.height * 1.35f).coerceAtLeast(1f),
            )
            val right = Brush.radialGradient(
                listOf(endColor.copy(alpha = endColor.alpha * 0.18f), endColor.copy(alpha = 0f)),
                center = Offset(width * 0.88f, -size.height * 0.15f),
                radius = (size.height * 1.5f).coerceAtLeast(1f),
            )
            onDrawBehind {
                if (width > 0f) {
                    scale(scaleX = size.width / width, scaleY = 1f, pivot = Offset.Zero) {
                        drawRect(left, size = layer)
                        drawRect(right, size = layer)
                    }
                }
            }
        }
}

@Composable
private fun PlayerMiniBarContent(
    item: PlayerQueueItem,
    shouldPause: Boolean,
    isBuffering: Boolean,
    positionMs: State<Float>,
    durationMs: Long,
    metrics: PlayerMiniBarMetrics,
    onOpenPlayer: () -> Unit,
    onTogglePlayback: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Row(
        modifier = modifier.padding(start = metrics.artworkInset, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaArtwork(
            url = item.artworkUrl,
            cacheKey = item.artworkCacheKey,
            contentDescription = null,
            fallbackImageRes = R.drawable.xymusic_compact,
            shape = MaterialTheme.shapes.small,
            modifier = Modifier.size(metrics.artworkSize),
            imageModifier = Modifier.testTag(PlayerTestTags.ArtworkImage),
            fallbackModifier = Modifier.testTag(PlayerTestTags.ArtworkPlaceholder),
        )
        Spacer(modifier = Modifier.width(8.dp))
        MiniBarTrackInfo(
            title = item.title,
            artistLine = item.artistLine.ifBlank { stringResource(R.string.catalog_unknown_artist) },
            positionMs = positionMs,
            durationMs = durationMs,
            onOpenPlayer = onOpenPlayer,
            modifier = Modifier.weight(1f),
        )
        Spacer(modifier = Modifier.width(8.dp))
        MiniBarPlaybackButton(
            shouldPause = shouldPause,
            isBuffering = isBuffering,
            metrics = metrics,
            onClick = onTogglePlayback,
        )
        MiniBarNextButton(metrics = metrics, onClick = onNext)
    }
}

@Composable
private fun MiniBarTrackInfo(
    title: String,
    artistLine: String,
    positionMs: State<Float>,
    durationMs: Long,
    onOpenPlayer: () -> Unit,
    modifier: Modifier = Modifier,
) {
    Column(
        modifier =
        modifier
            .testTag(PlayerTestTags.OpenPlayer)
            .clickable(role = Role.Button, onClick = onOpenPlayer),
    ) {
        XyMarqueeText(
            text = title,
            style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = artistLine,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.labelMedium,
            fontWeight = FontWeight.Normal,
        )
        MiniBarProgress(
            positionMs = positionMs,
            durationMs = durationMs,
            modifier = Modifier.padding(top = 3.dp),
        )
    }
}

@Composable
private fun MiniBarPlaybackButton(
    shouldPause: Boolean,
    isBuffering: Boolean,
    metrics: PlayerMiniBarMetrics,
    onClick: () -> Unit,
) {
    val interactionSource = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier =
        Modifier
            .size(metrics.controlSize)
            .pressScale(interactionSource, pressedScale = 0.88f)
            .testTag(PlayerTestTags.TogglePlayback),
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    ) {
        PlaybackToggleContent(
            shouldPause = shouldPause,
            isBuffering = isBuffering,
            iconSize = metrics.toggleIconSize,
            bufferingSize = 18.dp,
            color = MaterialTheme.colorScheme.onSurface,
            bufferingStrokeWidth = 2.dp,
        )
    }
}

@Composable
private fun MiniBarNextButton(metrics: PlayerMiniBarMetrics, onClick: () -> Unit) {
    val interactionSource = remember { MutableInteractionSource() }
    IconButton(
        onClick = onClick,
        interactionSource = interactionSource,
        modifier =
        Modifier
            .size(metrics.controlSize)
            .pressScale(interactionSource, pressedScale = 0.88f)
            .testTag(PlayerTestTags.Next),
        colors =
        IconButtonDefaults.iconButtonColors(
            contentColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.82f),
        ),
    ) {
        Icon(
            imageVector = Icons.Default.SkipNext,
            contentDescription = stringResource(R.string.player_next),
            modifier = Modifier.size(metrics.nextIconSize),
        )
    }
}

@Composable
private fun MiniBarProgress(positionMs: State<Float>, durationMs: Long, modifier: Modifier = Modifier) {
    val progressColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.65f)
    val trackColor = MaterialTheme.xyColors.glass.track
    Canvas(
        modifier =
        modifier
            .fillMaxWidth()
            .height(2.dp),
    ) {
        val radius = CornerRadius(size.height / 2)
        drawRoundRect(trackColor, cornerRadius = radius)
        val progress = normalizedPlaybackProgress(positionMs = positionMs.value, durationMs = durationMs)
        if (progress > 0f) {
            drawRoundRect(
                color = progressColor,
                cornerRadius = radius,
                size = size.copy(width = size.width * progress),
            )
        }
    }
}

private fun playerMiniBarMetrics(compact: Boolean): PlayerMiniBarMetrics = if (compact) {
    PlayerMiniBarMetrics(
        barHeight = CompactPlayerMiniBarHeight,
        horizontalInset = 10.dp,
        topInset = 1.dp,
        bottomInset = 3.dp,
        artworkSize = 40.dp,
        artworkInset = 7.dp,
        controlSize = 40.dp,
        toggleIconSize = 27.dp,
        nextIconSize = 22.dp,
    )
} else {
    PlayerMiniBarMetrics(
        barHeight = PlayerMiniBarHeight,
        horizontalInset = 16.dp,
        topInset = 6.dp,
        bottomInset = 2.dp,
        artworkSize = 40.dp,
        artworkInset = 10.dp,
        controlSize = 48.dp,
        toggleIconSize = 30.dp,
        nextIconSize = 24.dp,
    )
}

private val MiniBarColorAnimationSpec =
    tween<Color>(
        durationMillis = XyMotion.Emphasized,
        easing = XyMotion.EaseOutQuart,
    )

private data class PlayerMiniBarMetrics(
    val barHeight: Dp,
    val horizontalInset: Dp,
    val topInset: Dp,
    val bottomInset: Dp,
    val artworkSize: Dp,
    val artworkInset: Dp,
    val controlSize: Dp,
    val toggleIconSize: Dp,
    val nextIconSize: Dp,
)
