package com.xymusic.app.feature.library.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items as gridItems
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material.icons.filled.ChevronRight
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.EmptyState
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.playlist.domain.model.PlaylistSummary
import com.xymusic.app.ui.theme.spacing
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun LibraryOverview(
    playlists: List<PlaylistSummary>,
    onTabSelected: (LibraryTab) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onCreatePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    wideLandscape: Boolean = false,
) {
    if (wideLandscape) {
        LandscapeLibraryOverview(
            playlists = playlists,
            onTabSelected = onTabSelected,
            onPlaylistClick = onPlaylistClick,
            onCreatePlaylist = onCreatePlaylist,
            modifier = modifier,
        )
        return
    }
    LazyColumn(
        modifier = modifier.fillMaxSize(),
        contentPadding =
        PaddingValues(
            start = MaterialTheme.spacing.contentPadding,
            end = MaterialTheme.spacing.contentPadding,
            top = 8.dp,
            bottom = 32.dp,
        ),
        verticalArrangement = Arrangement.spacedBy(0.dp),
    ) {
        item(key = "library-categories") {
            LibraryCategories(onTabSelected = onTabSelected)
        }
        item(key = "recent-title") {
            Text(
                text = stringResource(R.string.library_recently_added),
                modifier = Modifier.padding(top = 22.dp, bottom = 12.dp),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
        }
        if (playlists.isEmpty()) {
            item(key = "recent-empty") {
                EmptyState(
                    title = stringResource(R.string.playlist_empty_title),
                    message = stringResource(R.string.playlist_empty_message),
                    icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    actionLabel = stringResource(R.string.playlist_create),
                    onAction = onCreatePlaylist,
                )
            }
        } else {
            items(
                count = (playlists.size + 1) / 2,
                key = { row -> "playlist-row-$row" },
                contentType = { "playlist-overview-row" },
            ) { row ->
                val firstIndex = row * 2
                Row(
                    modifier = Modifier.fillMaxWidth().padding(bottom = 18.dp),
                    horizontalArrangement = Arrangement.spacedBy(14.dp),
                ) {
                    LibraryPlaylistTile(
                        playlist = playlists[firstIndex],
                        onClick = { onPlaylistClick(playlists[firstIndex].id) },
                        modifier = Modifier.weight(1f),
                    )
                    val second = playlists.getOrNull(firstIndex + 1)
                    if (second != null) {
                        LibraryPlaylistTile(
                            playlist = second,
                            onClick = { onPlaylistClick(second.id) },
                            modifier = Modifier.weight(1f),
                        )
                    } else {
                        Spacer(modifier = Modifier.weight(1f))
                    }
                }
            }
        }
    }
}

@Composable
private fun LandscapeLibraryOverview(
    playlists: List<PlaylistSummary>,
    onTabSelected: (LibraryTab) -> Unit,
    onPlaylistClick: (String) -> Unit,
    onCreatePlaylist: () -> Unit,
    modifier: Modifier = Modifier,
) {
    LazyVerticalGrid(
        columns = GridCells.Adaptive(160.dp),
        modifier = modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 8.dp, bottom = 24.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "library-categories", span = { GridItemSpan(maxLineSpan) }) {
            LibraryCategories(onTabSelected = onTabSelected, columns = 4)
        }
        item(key = "recent-title", span = { GridItemSpan(maxLineSpan) }) {
            Text(
                text = stringResource(R.string.library_recently_added),
                modifier = Modifier.padding(top = 4.dp),
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.Bold,
            )
        }
        if (playlists.isEmpty()) {
            item(key = "recent-empty", span = { GridItemSpan(maxLineSpan) }) {
                EmptyState(
                    title = stringResource(R.string.playlist_empty_title),
                    message = stringResource(R.string.playlist_empty_message),
                    icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                    actionLabel = stringResource(R.string.playlist_create),
                    onAction = onCreatePlaylist,
                )
            }
        } else {
            gridItems(
                items = playlists,
                key = PlaylistSummary::id,
                contentType = { "playlist" },
            ) { playlist ->
                LibraryPlaylistTile(
                    playlist = playlist,
                    onClick = { onPlaylistClick(playlist.id) },
                    modifier = Modifier.fillMaxWidth(),
                )
            }
        }
    }
}

@Composable
internal fun LibraryCategories(
    onTabSelected: (LibraryTab) -> Unit,
    modifier: Modifier = Modifier,
    columns: Int = 1,
    itemModifier: (LibraryTab) -> Modifier = { Modifier },
) {
    val spacing = MaterialTheme.spacing
    BoxWithConstraints(
        modifier = modifier.fillMaxWidth().glassSurface(shape = MaterialTheme.shapes.large).padding(spacing.groupInset),
    ) {
        val minimumWidth = with(LocalDensity.current) { 56.sp.toDp() } + 12.dp
        val across = when {
            columns >= 4 && maxWidth >= minimumWidth * 4 -> 4
            columns >= 2 && maxWidth >= minimumWidth * 2 -> 2
            else -> 1
        }
        LibraryCategoryRows(across, onTabSelected, itemModifier)
    }
}

@Composable
private fun LibraryCategoryRows(
    columns: Int,
    onTabSelected: (LibraryTab) -> Unit,
    itemModifier: (LibraryTab) -> Modifier,
) {
    val compact = columns > 1
    Column {
        LibraryTab.entries.chunked(columns).forEachIndexed { index, tabs ->
            if (index > 0) {
                HorizontalDivider(
                    modifier = Modifier.padding(start = if (compact) 8.dp else 44.dp, end = 10.dp),
                    color = MaterialTheme.xyColors.glass.edge,
                    thickness = 0.5.dp,
                )
            }
            Row(Modifier.fillMaxWidth()) {
                tabs.forEach { tab ->
                    val entry = itemModifier(tab)
                        .weight(1f)
                        .clip(MaterialTheme.shapes.medium)
                        .clickable(role = Role.Button) { onTabSelected(tab) }
                        .padding(horizontal = if (compact) 4.dp else 10.dp, vertical = 12.dp)
                    if (compact) {
                        Column(
                            modifier = entry,
                            horizontalAlignment = Alignment.CenterHorizontally,
                            verticalArrangement = Arrangement.spacedBy(7.dp),
                        ) {
                            Icon(
                                imageVector = tab.icon(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Text(
                                text = stringResource(tab.labelRes()),
                                style = MaterialTheme.typography.bodySmall,
                                fontWeight = FontWeight.Medium,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                            )
                        }
                    } else {
                        Row(modifier = entry, verticalAlignment = Alignment.CenterVertically) {
                            Icon(
                                imageVector = tab.icon(),
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.primary,
                                modifier = Modifier.size(22.dp),
                            )
                            Spacer(Modifier.width(12.dp))
                            Text(
                                text = stringResource(tab.labelRes()),
                                modifier = Modifier.weight(1f),
                                style = MaterialTheme.typography.bodyLarge,
                            )
                            Icon(
                                imageVector = Icons.Default.ChevronRight,
                                contentDescription = null,
                                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                                modifier = Modifier.size(18.dp),
                            )
                        }
                    }
                }
            }
        }
    }
}

@Composable
internal fun LibraryPlaylistTile(playlist: PlaylistSummary, onClick: () -> Unit, modifier: Modifier = Modifier) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier =
        modifier
            .pressScale(interactionSource, pressedScale = 0.965f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        MediaArtwork(
            url = playlist.cover?.url,
            cacheKey = playlist.cover?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.AutoMirrored.Outlined.PlaylistPlay,
            shape = MaterialTheme.shapes.medium,
            elevation = 6.dp,
            ambientShadowColor = LIBRARY_TILE_AMBIENT_SHADOW,
            spotShadowColor = LIBRARY_TILE_SPOT_SHADOW,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        Spacer(modifier = Modifier.height(8.dp))
        Text(
            text = playlist.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.playlist_track_count, playlist.trackCount),
            maxLines = 1,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

private val LIBRARY_TILE_AMBIENT_SHADOW = Color(0x380E172A)
private val LIBRARY_TILE_SPOT_SHADOW = Color(0x540E172A)
