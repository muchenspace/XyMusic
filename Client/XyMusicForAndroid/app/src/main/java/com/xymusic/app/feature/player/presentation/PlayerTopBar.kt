@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.xymusic.app.feature.player.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.NoteAdd
import androidx.compose.material.icons.automirrored.outlined.PlaylistAdd
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Pause
import androidx.compose.material.icons.outlined.FavoriteBorder
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.feature.player.domain.model.PlayerQueueItem
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun PlayerTopBar(
    item: PlayerQueueItem?,
    drawBackdrop: DrawScope.() -> Unit,
    showTrackInfo: Boolean = true,
    isFavorite: Boolean,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    playbackSpeed: Float,
    sleepTimerRemainingMs: Long?,
    onShowSpeed: () -> Unit,
    onShowSleepTimer: () -> Unit,
    layoutSpec: PlayerLayoutSpec,
    onWriteNote: (() -> Unit)? = null,
) {
    Box(
        modifier =
        Modifier
            .fillMaxWidth()
            .height(layoutSpec.topBarHeight)
            .padding(horizontal = 12.dp)
            .testTag(PlayerTestTags.TopBar),
        contentAlignment = Alignment.Center,
    ) {
        PlayerControlButton(
            icon = Icons.Default.KeyboardArrowDown,
            description = stringResource(R.string.common_back),
            onClick = onDismiss,
            iconSize = 26.dp,
            modifier = Modifier.align(Alignment.CenterStart),
        )
        PlayerTopBarTrackInfo(item = item, visible = showTrackInfo, artworkSize = layoutSpec.topBarArtworkSize)
        PlayerTopBarActions(
            onWriteNote = onWriteNote,
            isFavorite = isFavorite,
            drawBackdrop = drawBackdrop,
            onToggleFavorite = onToggleFavorite,
            onAddToPlaylist = onAddToPlaylist,
            playbackSpeed = playbackSpeed,
            sleepTimerRemainingMs = sleepTimerRemainingMs,
            onShowSpeed = onShowSpeed,
            onShowSleepTimer = onShowSleepTimer,
            spacing = layoutSpec.topBarActionSpacing / 2,
            modifier = Modifier.align(Alignment.CenterEnd),
        )
    }
}

@Composable
private fun PlayerTopBarTrackInfo(item: PlayerQueueItem?, visible: Boolean, artworkSize: Dp) {
    if (!visible) return
    if (item == null) {
        Text(
            text = stringResource(R.string.player_now_playing),
            color = PlayerPrimaryContent,
            fontWeight = FontWeight.SemiBold,
        )
        return
    }

    val artistLine = item.artistLine.ifBlank { stringResource(R.string.catalog_unknown_artist) }
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(start = 52.dp, end = 108.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaArtwork(
            url = item.artworkUrl,
            cacheKey = item.artworkCacheKey,
            contentDescription = null,
            fallbackImageRes = R.drawable.xymusic_compact,
            modifier = Modifier.size(artworkSize),
            shape = MaterialTheme.shapes.small,
        )
        Spacer(modifier = Modifier.width(10.dp))
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = item.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = PlayerPrimaryContent,
                style = MaterialTheme.typography.titleSmall,
            )
            Text(
                text = artistLine,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = PlayerSecondaryContent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
private fun PlayerTopBarActions(
    onWriteNote: (() -> Unit)?,
    isFavorite: Boolean,
    drawBackdrop: DrawScope.() -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    playbackSpeed: Float,
    sleepTimerRemainingMs: Long?,
    onShowSpeed: () -> Unit,
    onShowSleepTimer: () -> Unit,
    spacing: Dp,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(spacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        PlayerControlButton(
            icon = if (isFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
            description = stringResource(
                if (isFavorite) R.string.library_remove_favorite else R.string.library_add_favorite,
            ),
            onClick = onToggleFavorite,
            tint = if (isFavorite) MaterialTheme.xyColors.favoriteAccent else PlayerPrimaryContent,
            modifier = Modifier.testTag(PlayerTestTags.Favorite),
        )
        Box {
            PlayerControlButton(
                icon = Icons.Default.MoreHoriz,
                description = stringResource(R.string.common_more_actions),
                onClick = { menuExpanded = true },
            )
            PlayerOptionsMenu(
                onWriteNote = onWriteNote,
                expanded = menuExpanded,
                drawBackdrop = drawBackdrop,
                isFavorite = isFavorite,
                playbackSpeed = playbackSpeed,
                sleepTimerRemainingMs = sleepTimerRemainingMs,
                onDismiss = { menuExpanded = false },
                onToggleFavorite = {
                    menuExpanded = false
                    onToggleFavorite()
                },
                onAddToPlaylist = {
                    menuExpanded = false
                    onAddToPlaylist()
                },
                onShowSpeed = {
                    menuExpanded = false
                    onShowSpeed()
                },
                onShowSleepTimer = {
                    menuExpanded = false
                    onShowSleepTimer()
                },
            )
        }
    }
}

@Composable
private fun PlayerOptionsMenu(
    onWriteNote: (() -> Unit)?,
    expanded: Boolean,
    drawBackdrop: DrawScope.() -> Unit,
    isFavorite: Boolean,
    playbackSpeed: Float,
    sleepTimerRemainingMs: Long?,
    onDismiss: () -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    onShowSpeed: () -> Unit,
    onShowSleepTimer: () -> Unit,
) {
    val favoriteLabel =
        stringResource(
            if (isFavorite) R.string.library_remove_favorite else R.string.library_add_favorite,
        )
    val playbackSpeedLabel =
        stringResource(R.string.player_playback_speed) + " - " + formatPlaybackSpeed(playbackSpeed)
    val sleepTimerLabel =
        sleepTimerRemainingMs?.let { remaining ->
            stringResource(R.string.player_sleep_timer_active, sleepTimerRemainingLabel(remaining))
        } ?: stringResource(R.string.player_sleep_timer)

    DropdownMenu(
        expanded = expanded,
        onDismissRequest = onDismiss,
        modifier =
        Modifier
            .clip(MaterialTheme.shapes.medium)
            .drawBehind(drawBackdrop)
            .glassSurface(GlassKind.Group, MaterialTheme.shapes.medium),
        shape = MaterialTheme.shapes.medium,
        containerColor = Color.Transparent,
        tonalElevation = 0.dp,
        shadowElevation = 4.dp,
    ) {
        PlayerDropdownMenuItem(
            text = favoriteLabel,
            icon = if (isFavorite) Icons.Default.Favorite else Icons.Outlined.FavoriteBorder,
            onClick = onToggleFavorite,
        )
        PlayerDropdownMenuItem(
            text = stringResource(R.string.playlist_add_track),
            icon = Icons.AutoMirrored.Outlined.PlaylistAdd,
            onClick = onAddToPlaylist,
        )
        if (onWriteNote != null) {
            PlayerDropdownMenuItem(
                text = stringResource(R.string.journal_write),
                icon = Icons.AutoMirrored.Outlined.NoteAdd,
                onClick = {
                    onDismiss()
                    onWriteNote()
                },
            )
        }
        PlayerDropdownMenuItem(
            text = playbackSpeedLabel,
            icon = Icons.Default.GraphicEq,
            onClick = onShowSpeed,
        )
        PlayerDropdownMenuItem(
            text = sleepTimerLabel,
            icon = Icons.Default.Pause,
            onClick = onShowSleepTimer,
        )
    }
}

@Composable
private fun PlayerDropdownMenuItem(text: String, icon: ImageVector, onClick: () -> Unit) {
    DropdownMenuItem(
        text = { Text(text = text, style = MaterialTheme.typography.bodyLarge, color = PlayerPrimaryContent) },
        leadingIcon = {
            Icon(
                imageVector = icon,
                contentDescription = null,
                tint = PlayerPrimaryContent,
            )
        },
        onClick = onClick,
    )
}
