package com.xymusic.app.feature.playlist.presentation

import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassButtonColors
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.media.CatalogArtworkUi
import com.xymusic.app.ui.theme.spacing

@Composable
internal fun PlaylistHeader(
    detail: PlaylistDetailUi,
    onPlayAll: () -> Unit,
    onEdit: () -> Unit,
    playAllEnabled: Boolean,
    modifier: Modifier = Modifier,
    landscape: Boolean = false,
) {
    BoxWithConstraints(modifier = modifier.fillMaxWidth()) {
        val inset = MaterialTheme.spacing.contentPadding
        val compact = landscape && maxHeight < 360.dp
        val coverSize = when {
            compact -> 76.dp
            landscape -> minOf(180.dp, maxHeight * 0.44f)
            else -> minOf(202.dp, maxWidth * 0.56f)
        }
        val compactControls = landscape || maxWidth < 340.dp
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .then(if (landscape) Modifier.verticalScroll(rememberScrollState()) else Modifier)
                .padding(if (compact) 10.dp else inset),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(if (compact) 5.dp else 10.dp),
        ) {
            PlaylistMetadata(detail.cover, detail.name, detail.description, coverSize, compact, landscape)
            PlaylistHeaderActionRow(
                onEdit = onEdit,
                onPlayAll = onPlayAll,
                playAllEnabled = playAllEnabled,
                compact = compactControls,
                modifier = Modifier.fillMaxWidth().padding(top = 2.dp),
            )
        }
    }
}

// Paging changes the detail's entries but not these display fields.
@Composable
private fun PlaylistMetadata(
    cover: CatalogArtworkUi?,
    name: String,
    description: String?,
    coverSize: Dp,
    compact: Boolean,
    landscape: Boolean,
) {
    MediaArtwork(
        url = cover?.url,
        cacheKey = cover?.cacheKey,
        contentDescription = null,
        fallbackIcon = Icons.AutoMirrored.Outlined.PlaylistPlay,
        shape = if (compact) MaterialTheme.shapes.small else MaterialTheme.shapes.medium,
        modifier = Modifier.size(coverSize),
    )
    Text(
        text = name,
        modifier = Modifier.fillMaxWidth(),
        maxLines = if (landscape) 1 else 2,
        overflow = TextOverflow.Ellipsis,
        style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.Bold,
        color = MaterialTheme.colorScheme.onSurface,
        textAlign = TextAlign.Center,
    )
    description?.takeIf(String::isNotBlank)?.let { text ->
        Text(
            text = text,
            textAlign = TextAlign.Center,
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = if (compact) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium,
            maxLines = 2,
            overflow = TextOverflow.Ellipsis,
        )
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
    val buttonHeight = if (compact) 44.dp else 48.dp
    val buttonShape = MaterialTheme.shapes.small
    val contentPadding = if (compact) PaddingValues(horizontal = 6.dp) else ButtonDefaults.ContentPadding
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
                .pressScale(editInteraction)
                .glassSurface(GlassKind.Control, buttonShape),
            colors =
            ButtonDefaults.filledTonalButtonColors(
                containerColor = Color.Transparent,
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
            colors = glassButtonColors(),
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
