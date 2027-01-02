package com.xymusic.app.feature.library.presentation

import androidx.annotation.StringRes
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.KeyboardArrowRight
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Tab
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.TabIndicator
import com.xymusic.app.feature.library.domain.ListeningRank
import com.xymusic.app.feature.library.domain.ListeningSummary
import com.xymusic.app.feature.library.domain.MemoryTrack

internal enum class MemoryRanking(@StringRes val title: Int) {
    Tracks(R.string.memory_top_tracks),
    Artists(R.string.memory_top_artists),
    Albums(R.string.memory_top_albums),
}

internal fun LazyListScope.memoryRankings(
    summary: ListeningSummary,
    selected: MemoryRanking,
    onSelect: (MemoryRanking) -> Unit,
    onArtistClick: (String) -> Unit,
    onAlbumClick: (String) -> Unit,
    trackContent: @Composable (Int, MemoryTrack) -> Unit,
) {
    item(key = "rank-tabs", contentType = "tabs") { RankingTabs(selected, onSelect) }
    if (selected == MemoryRanking.Tracks) {
        if (summary.tracks.isEmpty()) emptyRanking()
        itemsIndexed(
            summary.tracks,
            key = { _, entry -> "top-track:${entry.track.id}" },
            contentType = { _, _ -> "top-track" },
        ) { index, entry -> trackContent(index + 1, entry) }
        return
    }
    val artists = selected == MemoryRanking.Artists
    val rows = if (artists) summary.artists else summary.albums
    if (rows.isEmpty()) emptyRanking()
    itemsIndexed(
        rows,
        key = { _, rank -> "rank:${selected.name}:${rank.id}" },
        contentType = { _, _ -> "rank" },
    ) { index, rank ->
        RankedMediaRow(index + 1, rank, artists, if (artists) onArtistClick else onAlbumClick)
    }
}

private fun LazyListScope.emptyRanking() {
    item(key = "rank-empty", contentType = "empty") {
        Text(stringResource(R.string.memory_empty), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun RankingTabs(selected: MemoryRanking, onSelect: (MemoryRanking) -> Unit) {
    Box(Modifier.fillMaxWidth()) {
        TabIndicator(selected.ordinal, MemoryRanking.entries.size, Modifier.matchParentSize())
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            MemoryRanking.entries.forEach { tab ->
                Tab(
                    selected = tab == selected,
                    onClick = { onSelect(tab) },
                    modifier = Modifier.weight(1f),
                    selectedContentColor = MaterialTheme.colorScheme.onSurface,
                    unselectedContentColor = MaterialTheme.colorScheme.onSurfaceVariant,
                ) {
                    Text(
                        stringResource(tab.title),
                        modifier = Modifier.padding(vertical = 14.dp),
                        style = MaterialTheme.typography.labelLarge,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}

@Composable
internal fun RankNumber(place: Int) {
    Text(
        place.toString(),
        Modifier.width(22.dp),
        color = if (place <= 3) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
        style = MaterialTheme.typography.labelLarge,
        textAlign = TextAlign.Center,
    )
}

@Composable
private fun RankedMediaRow(place: Int, rank: ListeningRank, artist: Boolean, onOpen: (String) -> Unit) {
    Row(
        Modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(role = Role.Button) { onOpen(rank.id) }
            .padding(vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp),
    ) {
        RankNumber(place)
        MediaArtwork(
            url = rank.artwork?.url,
            cacheKey = rank.artwork?.cacheKey,
            contentDescription = null,
            modifier = Modifier.size(44.dp),
            shape = if (artist) CircleShape else MaterialTheme.shapes.small,
            fallbackIcon = if (artist) Icons.Outlined.Person else Icons.Outlined.Album,
        )
        Text(rank.name, Modifier.weight(1f), maxLines = 1, overflow = TextOverflow.Ellipsis)
        Text(
            stringResource(R.string.memory_times, rank.plays),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
        Icon(
            Icons.AutoMirrored.Filled.KeyboardArrowRight,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(18.dp),
        )
    }
}
