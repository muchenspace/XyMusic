package com.xymusic.app.feature.playlist.presentation

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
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
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.CompositingStrategy
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.ui.theme.LocalMainBackdropActive
import com.xymusic.app.ui.theme.xyColors

@Composable
private fun PlaylistCover(detail: PlaylistDetailUi, landscape: Boolean) {
    val background = MaterialTheme.colorScheme.background
    val fade = remember(background, landscape) {
        if (landscape) {
            Brush.verticalGradient(
                0f to background.copy(alpha = 0.08f),
                0.36f to background.copy(alpha = 0.16f),
                0.7f to background.copy(alpha = 0.88f),
                1f to background,
            )
        } else {
            Brush.verticalGradient(
                0f to Color.Transparent,
                0.48f to Color.Transparent,
                0.72f to background.copy(alpha = 0.82f),
                1f to background,
            )
        }
    }
    // Fade just the cover into the shared backdrop, keeping the title and controls opaque.
    val revealBackdrop = LocalMainBackdropActive.current
    val layer = if (revealBackdrop) {
        Modifier.graphicsLayer(compositingStrategy = CompositingStrategy.Offscreen)
    } else {
        Modifier
    }
    MediaArtwork(
        url = detail.cover?.url,
        cacheKey = detail.cover?.cacheKey,
        contentDescription = null,
        fallbackIcon = Icons.AutoMirrored.Outlined.PlaylistPlay,
        modifier =
        Modifier
            .fillMaxSize()
            .then(layer)
            .drawWithContent {
                drawContent()
                drawRect(fade, blendMode = if (revealBackdrop) BlendMode.DstOut else BlendMode.SrcOver)
            },
        shape = RectangleShape,
        contentScale = ContentScale.Crop,
    )
}

@Composable
internal fun PlaylistHeader(
    detail: PlaylistDetailUi,
    onPlayAll: () -> Unit,
    onEdit: () -> Unit,
    playAllEnabled: Boolean,
) {
    Box(
        modifier =
        Modifier
            .fillMaxWidth()
            .height(510.dp),
    ) {
        PlaylistCover(detail, landscape = false)
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(horizontal = 24.dp, vertical = 22.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            Text(
                text = detail.name,
                modifier = Modifier.fillMaxWidth(),
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            detail.description?.takeIf(String::isNotBlank)?.let { description ->
                Text(
                    text = description,
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text =
                stringResource(
                    R.string.playlist_summary_line,
                    detail.trackCount,
                    stringResource(detail.visibility.labelRes()),
                ),
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodyMedium,
            )
            PlaylistHeaderActionRow(
                onEdit = onEdit,
                onPlayAll = onPlayAll,
                playAllEnabled = playAllEnabled,
                compact = false,
                modifier = Modifier.fillMaxWidth().padding(top = 4.dp),
            )
        }
    }
}

@Composable
internal fun PlaylistLandscapeHeader(
    detail: PlaylistDetailUi,
    onPlayAll: () -> Unit,
    onEdit: () -> Unit,
    playAllEnabled: Boolean,
    modifier: Modifier = Modifier,
) {
    Box(modifier = modifier) {
        PlaylistCover(detail, landscape = true)
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .align(Alignment.BottomCenter)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = detail.name,
                modifier = Modifier.fillMaxWidth(),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            detail.description?.takeIf(String::isNotBlank)?.let { description ->
                Text(
                    text = description,
                    modifier = Modifier.fillMaxWidth(),
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodySmall,
                    maxLines = 2,
                    overflow = TextOverflow.Ellipsis,
                )
            }
            Text(
                text =
                stringResource(
                    R.string.playlist_summary_line,
                    detail.trackCount,
                    stringResource(detail.visibility.labelRes()),
                ),
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.labelMedium,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
            PlaylistHeaderActionRow(
                onEdit = onEdit,
                onPlayAll = onPlayAll,
                playAllEnabled = playAllEnabled,
                compact = true,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
    }
}

@Composable
private fun PlaylistHeaderActionRow(
    onEdit: () -> Unit,
    onPlayAll: () -> Unit,
    playAllEnabled: Boolean,
    compact: Boolean,
    modifier: Modifier = Modifier,
) {
    val buttonHeight = if (compact) 42.dp else 52.dp
    val buttonShape = RoundedCornerShape(if (compact) 21.dp else 26.dp)
    val contentPadding = if (compact) PaddingValues(horizontal = 12.dp) else ButtonDefaults.ContentPadding
    val editInteraction = remember { MutableInteractionSource() }
    val playAllInteraction = remember { MutableInteractionSource() }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        FilledTonalButton(
            onClick = onEdit,
            interactionSource = editInteraction,
            shape = buttonShape,
            contentPadding = contentPadding,
            modifier =
            Modifier
                .weight(1f)
                .height(buttonHeight)
                .pressScale(editInteraction, pressedScale = 0.96f),
            colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = MaterialTheme.xyColors.floatingSurface,
                contentColor = MaterialTheme.colorScheme.onSurface,
            ),
        ) {
            Icon(
                Icons.Default.Edit,
                contentDescription = null,
                modifier = Modifier.size(if (compact) 18.dp else 20.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                stringResource(R.string.playlist_edit),
                maxLines = 1,
                fontWeight = FontWeight.SemiBold,
            )
        }
        Button(
            onClick = onPlayAll,
            enabled = playAllEnabled,
            interactionSource = playAllInteraction,
            shape = buttonShape,
            contentPadding = contentPadding,
            modifier =
            Modifier
                .weight(1f)
                .height(buttonHeight)
                .pressScale(playAllInteraction, pressedScale = 0.96f),
            colors =
            ButtonDefaults.buttonColors(
                containerColor = MaterialTheme.colorScheme.primary,
                contentColor = MaterialTheme.colorScheme.onPrimary,
            ),
        ) {
            Icon(
                Icons.Default.PlayArrow,
                contentDescription = null,
                modifier = Modifier.size(if (compact) 20.dp else 22.dp),
            )
            Spacer(modifier = Modifier.width(6.dp))
            Text(
                stringResource(R.string.playlist_play_all),
                maxLines = 1,
                fontWeight = FontWeight.Bold,
            )
        }
    }
}
