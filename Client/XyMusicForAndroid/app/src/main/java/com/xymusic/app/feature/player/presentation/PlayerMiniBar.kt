package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.SkipNext
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.graphics.Color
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
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.XyMarqueeText
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.feature.player.domain.model.PlaybackState
import com.xymusic.app.ui.theme.XyColors
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

internal val PlayerMiniBarHeight = 64.dp
internal val CompactPlayerMiniBarHeight = 52.dp

@Composable
fun PlayerMiniBar(
    uiState: PlayerUiState,
    onOpenPlayer: () -> Unit,
    onTogglePlayback: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    playbackPosition: State<Float>? = null,
    compact: Boolean = false,
) {
    val current = uiState.player.currentItem ?: return
    val colorScheme = MaterialTheme.colorScheme
    val xyColors = MaterialTheme.xyColors
    val displayedPlaybackPosition =
        playbackPosition ?: rememberPlaybackPositionSnapshotState(uiState.player)
    val metrics = playerMiniBarMetrics(compact)
    val artistLine =
        current.artistLine.ifBlank {
            stringResource(R.string.catalog_unknown_artist)
        }
    val ambientPalette = rememberArtworkAmbientPalette(current.artworkUrl, current.artworkCacheKey)
    val capsuleColor by animateColorAsState(
        targetValue = resolveMiniBarCapsuleColor(xyColors, ambientPalette),
        animationSpec = MiniBarColorAnimationSpec,
        label = "miniBarCapsuleColor",
    )
    val shadowTint by animateColorAsState(
        targetValue = resolveMiniBarShadowColor(xyColors, colorScheme.onSurface, ambientPalette),
        animationSpec = MiniBarColorAnimationSpec,
        label = "miniBarShadowTint",
    )
    val capsuleShape = RoundedCornerShape(metrics.capsuleCornerRadius)
    val capsuleInteraction = remember { MutableInteractionSource() }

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
            .padding(horizontal = metrics.horizontalInset, vertical = metrics.verticalInset),
    ) {
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .pressScale(capsuleInteraction, pressedScale = 0.985f)
                .shadow(
                    elevation = metrics.capsuleElevation,
                    shape = capsuleShape,
                    ambientColor = shadowTint,
                    spotColor = shadowTint,
                )
                .clip(capsuleShape)
                .background(capsuleColor)
                .border(width = 0.5.dp, color = xyColors.floatingBorder, shape = capsuleShape),
        ) {
            PlayerMiniBarContent(
                title = current.title,
                artistLine = artistLine,
                artworkUrl = current.artworkUrl,
                artworkCacheKey = current.artworkCacheKey,
                shouldPause = uiState.player.shouldPauseOnToggle,
                isBuffering = uiState.player.playbackState == PlaybackState.BUFFERING,
                metrics = metrics,
                onOpenPlayer = onOpenPlayer,
                onTogglePlayback = onTogglePlayback,
                onNext = onNext,
            )
            MiniBarProgress(
                positionMs = displayedPlaybackPosition,
                durationMs = uiState.player.durationMs,
                horizontalPadding = metrics.progressHorizontalInset,
                modifier = Modifier.align(Alignment.BottomCenter),
            )
        }
    }
}

@Composable
private fun PlayerMiniBarContent(
    title: String,
    artistLine: String,
    artworkUrl: String?,
    artworkCacheKey: String?,
    shouldPause: Boolean,
    isBuffering: Boolean,
    metrics: PlayerMiniBarMetrics,
    onOpenPlayer: () -> Unit,
    onTogglePlayback: () -> Unit,
    onNext: () -> Unit,
) {
    Row(
        modifier =
        Modifier
            .fillMaxSize()
            .padding(
                start = 8.dp,
                end = 4.dp,
                top = metrics.contentTopPadding,
                bottom = metrics.contentBottomPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaArtwork(
            url = artworkUrl,
            cacheKey = artworkCacheKey,
            contentDescription = null,
            fallbackImageRes = R.drawable.xymusic_compact,
            shape = RoundedCornerShape(metrics.artworkCornerRadius),
            elevation = 2.dp,
            modifier = Modifier.size(metrics.artworkSize),
            imageModifier = Modifier.testTag(PlayerTestTags.ArtworkImage),
            fallbackModifier = Modifier.testTag(PlayerTestTags.ArtworkPlaceholder),
        )
        Spacer(modifier = Modifier.width(metrics.artworkGap))
        MiniBarTrackInfo(
            title = title,
            artistLine = artistLine,
            onOpenPlayer = onOpenPlayer,
            modifier = Modifier.weight(1f),
        )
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
            style = MaterialTheme.typography.titleSmall.copy(fontWeight = FontWeight.SemiBold),
            color = MaterialTheme.colorScheme.onSurface,
        )
        Text(
            text = artistLine,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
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
            bufferingSize = 20.dp,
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
        colors = IconButtonDefaults.iconButtonColors(contentColor = MaterialTheme.colorScheme.onSurface),
    ) {
        Icon(
            imageVector = Icons.Default.SkipNext,
            contentDescription = stringResource(R.string.player_next),
            modifier = Modifier.size(metrics.nextIconSize),
        )
    }
}

@Composable
private fun MiniBarProgress(
    positionMs: State<Float>,
    durationMs: Long,
    horizontalPadding: Dp,
    modifier: Modifier = Modifier,
) {
    val trackColor = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.08f)
    val progressColor = MaterialTheme.colorScheme.primary.copy(alpha = 0.85f)
    Canvas(
        modifier =
        modifier
            .fillMaxWidth()
            .padding(horizontal = horizontalPadding, vertical = 2.dp)
            .height(2.dp),
    ) {
        val cornerRadius = CornerRadius(size.height / 2f, size.height / 2f)
        drawRoundRect(
            color = trackColor,
            cornerRadius = cornerRadius,
        )
        val progress = normalizedPlaybackProgress(positionMs = positionMs.value, durationMs = durationMs)
        if (progress > 0f) {
            drawRoundRect(
                color = progressColor,
                size = size.copy(width = (size.width * progress).coerceAtLeast(size.height)),
                cornerRadius = cornerRadius,
            )
        }
    }
}

private fun resolveMiniBarCapsuleColor(xyColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color {
    val base = xyColors.floatingSurface
    if (ambientPalette == null) return base
    return if (xyColors.isLight) {
        val pastelTint = lerp(Color.White, ambientPalette.highlight, 0.24f)
        lerp(base, pastelTint, 0.34f).copy(alpha = base.alpha)
    } else {
        lerp(base, ambientPalette.primary, 0.16f).copy(alpha = base.alpha)
    }
}

private fun resolveMiniBarShadowColor(
    xyColors: XyColors,
    fallbackColor: Color,
    ambientPalette: ArtworkAmbientPalette?,
): Color {
    val tint = ambientPalette?.primary ?: fallbackColor
    return if (xyColors.isLight) {
        tint.copy(alpha = 0.28f)
    } else {
        tint.copy(alpha = 0.42f)
    }
}

private fun playerMiniBarMetrics(compact: Boolean): PlayerMiniBarMetrics = if (compact) {
    PlayerMiniBarMetrics(
        barHeight = CompactPlayerMiniBarHeight,
        horizontalInset = 10.dp,
        verticalInset = 2.dp,
        capsuleCornerRadius = 15.dp,
        capsuleElevation = 8.dp,
        progressHorizontalInset = 14.dp,
        artworkSize = 40.dp,
        artworkCornerRadius = 9.dp,
        artworkGap = 8.dp,
        contentTopPadding = 3.dp,
        contentBottomPadding = 5.dp,
        controlSize = 40.dp,
        toggleIconSize = 25.dp,
        nextIconSize = 24.dp,
    )
} else {
    PlayerMiniBarMetrics(
        barHeight = PlayerMiniBarHeight,
        horizontalInset = 12.dp,
        verticalInset = 3.dp,
        capsuleCornerRadius = 18.dp,
        capsuleElevation = 11.dp,
        progressHorizontalInset = 16.dp,
        artworkSize = 44.dp,
        artworkCornerRadius = 11.dp,
        artworkGap = 11.dp,
        contentTopPadding = 6.dp,
        contentBottomPadding = 8.dp,
        controlSize = 44.dp,
        toggleIconSize = 27.dp,
        nextIconSize = 26.dp,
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
    val verticalInset: Dp,
    val capsuleCornerRadius: Dp,
    val capsuleElevation: Dp,
    val progressHorizontalInset: Dp,
    val artworkSize: Dp,
    val artworkCornerRadius: Dp,
    val artworkGap: Dp,
    val contentTopPadding: Dp,
    val contentBottomPadding: Dp,
    val controlSize: Dp,
    val toggleIconSize: Dp,
    val nextIconSize: Dp,
)
