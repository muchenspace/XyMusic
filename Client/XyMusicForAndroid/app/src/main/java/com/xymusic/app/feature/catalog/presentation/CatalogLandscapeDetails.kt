package com.xymusic.app.feature.catalog.presentation

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.paging.PagingData
import androidx.paging.compose.LazyPagingItems
import androidx.paging.compose.collectAsLazyPagingItems
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.media.CachedCatalogBanner
import com.xymusic.app.core.ui.media.CatalogAlbumRow
import com.xymusic.app.core.ui.media.CatalogAlbumUi
import com.xymusic.app.core.ui.media.CatalogArtistLinks
import com.xymusic.app.core.ui.media.CatalogPagedList
import com.xymusic.app.core.ui.media.CatalogTrackRow
import com.xymusic.app.core.ui.media.CatalogTrackUi
import kotlinx.coroutines.flow.Flow

internal object CatalogDetailTestTags {
    const val AlbumLandscapeInfo = "catalog-album-landscape-info"
    const val AlbumTracksList = "catalog-album-tracks-list"
    const val ArtistTracksList = "catalog-artist-tracks-list"
    const val ArtistLandscapeInfo = "catalog-artist-landscape-info"
    const val LandscapeContent = "catalog-landscape-content"

    fun artistTab(tab: ArtistDetailTab): String = "catalog-artist-tab-${tab.name}"

    fun track(trackId: String): String = "catalog-landscape-track-$trackId"

    fun album(albumId: String): String = "catalog-landscape-album-$albumId"
}

@Composable
internal fun AlbumLandscapeDetail(
    detail: CatalogAlbumDetailUi,
    tracks: LazyPagingItems<CatalogTrackUi>,
    isRefreshing: Boolean,
    refreshFailed: Boolean,
    compactLandscape: Boolean,
    viewportHeight: Dp,
    onArtistClick: (String) -> Unit,
    onTrackMore: (String) -> Unit,
    modifier: Modifier = Modifier,
    onTrackPlay: ((List<CatalogTrackUi>, CatalogTrackUi) -> Unit)? = null,
) {
    val loadedTracks = tracks.itemSnapshotList.items
    Column(modifier = modifier) {
        if (isRefreshing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (refreshFailed) CachedCatalogBanner()
        Row(modifier = Modifier.fillMaxSize()) {
            AlbumLandscapeInfoPane(
                detail = detail,
                viewportHeight = viewportHeight,
                onArtistClick = onArtistClick,
                modifier =
                Modifier
                    .weight(0.4f)
                    .fillMaxHeight()
                    .testTag(CatalogDetailTestTags.AlbumLandscapeInfo),
            )
            CatalogPagedList(
                items = tracks,
                emptyTitle = stringResource(R.string.catalog_tracks_empty_title),
                emptyMessage = stringResource(R.string.catalog_tracks_empty_message),
                emptyIcon = Icons.Outlined.MusicNote,
                itemKey = CatalogTrackUi::id,
                itemContent = { track ->
                    CatalogTrackRow(
                        track = track,
                        compact = compactLandscape,
                        onClick = { onTrackPlay?.invoke(loadedTracks, track) },
                        showArtwork = false,
                        onPlayClick =
                        onTrackPlay?.let { play ->
                            { play(loadedTracks, track) }
                        },
                        onMoreClick = { onTrackMore(track.id) },
                        modifier = Modifier.testTag(CatalogDetailTestTags.track(track.id)),
                    )
                },
                modifier =
                Modifier
                    .weight(0.6f)
                    .fillMaxHeight()
                    .testTag(CatalogDetailTestTags.LandscapeContent),
            )
        }
    }
}

@Composable
internal fun ArtistLandscapeDetail(
    detail: CatalogArtistDetailUi,
    selectedTab: ArtistDetailTab,
    onTabSelected: (ArtistDetailTab) -> Unit,
    isRefreshing: Boolean,
    refreshFailed: Boolean,
    viewportHeight: Dp,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    Column(modifier = modifier) {
        if (isRefreshing) {
            LinearProgressIndicator(
                modifier = Modifier.fillMaxWidth(),
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        if (refreshFailed) CachedCatalogBanner()
        Row(modifier = Modifier.fillMaxSize()) {
            ArtistLandscapeInfoPane(
                detail = detail,
                viewportHeight = viewportHeight,
                modifier =
                Modifier
                    .weight(0.4f)
                    .fillMaxHeight()
                    .testTag(CatalogDetailTestTags.ArtistLandscapeInfo),
            )
            Column(
                modifier =
                Modifier
                    .weight(0.6f)
                    .fillMaxHeight()
                    .testTag(CatalogDetailTestTags.LandscapeContent),
            ) {
                ArtistDetailTabs(
                    modifier = Modifier.padding(start = 16.dp, end = 16.dp, top = 8.dp),
                    selectedTab = selectedTab,
                    onTabSelected = onTabSelected,
                )
                content()
            }
        }
    }
}

@Composable
internal fun ArtistLandscapeCollection(
    selectedTab: ArtistDetailTab,
    albums: Flow<PagingData<CatalogAlbumUi>>,
    tracks: Flow<PagingData<CatalogTrackUi>>,
    compactLandscape: Boolean,
    onAlbumClick: (String) -> Unit,
    onTrackMore: (String) -> Unit,
    onTrackPlay: ((List<CatalogTrackUi>, CatalogTrackUi) -> Unit)?,
    onActiveRefreshChanged: ((() -> Unit)?) -> Unit = {},
) {
    when (selectedTab) {
        ArtistDetailTab.Albums -> {
            val pagingItems = albums.collectAsLazyPagingItems()
            SideEffect { onActiveRefreshChanged(pagingItems::refresh) }
            ArtistLandscapeAlbums(
                albums = pagingItems,
                compactLandscape = compactLandscape,
                onAlbumClick = onAlbumClick,
            )
        }

        ArtistDetailTab.Tracks -> {
            val pagingItems = tracks.collectAsLazyPagingItems()
            SideEffect { onActiveRefreshChanged(pagingItems::refresh) }
            ArtistLandscapeTracks(
                tracks = pagingItems,
                compactLandscape = compactLandscape,
                onTrackMore = onTrackMore,
                onTrackPlay = onTrackPlay,
            )
        }
    }
}

@Composable
private fun ArtistLandscapeAlbums(
    albums: LazyPagingItems<CatalogAlbumUi>,
    compactLandscape: Boolean,
    onAlbumClick: (String) -> Unit,
) {
    CatalogPagedList(
        items = albums,
        emptyTitle = stringResource(R.string.catalog_albums_empty_title),
        emptyMessage = stringResource(R.string.catalog_albums_empty_message),
        emptyIcon = Icons.Outlined.Album,
        itemKey = CatalogAlbumUi::id,
        itemContent = { album ->
            CatalogAlbumRow(
                album = album,
                onClick = { onAlbumClick(album.id) },
                compact = compactLandscape,
                modifier = Modifier.testTag(CatalogDetailTestTags.album(album.id)),
            )
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun ArtistLandscapeTracks(
    tracks: LazyPagingItems<CatalogTrackUi>,
    compactLandscape: Boolean,
    onTrackMore: (String) -> Unit,
    onTrackPlay: ((List<CatalogTrackUi>, CatalogTrackUi) -> Unit)?,
) {
    val loadedTracks = tracks.itemSnapshotList.items
    CatalogPagedList(
        items = tracks,
        emptyTitle = stringResource(R.string.catalog_tracks_empty_title),
        emptyMessage = stringResource(R.string.catalog_tracks_empty_message),
        emptyIcon = Icons.Outlined.MusicNote,
        itemKey = CatalogTrackUi::id,
        itemContent = { track ->
            val rowModifier = Modifier.testTag(CatalogDetailTestTags.track(track.id))
            CatalogTrackRow(
                track = track,
                compact = compactLandscape,
                onClick = { onTrackPlay?.invoke(loadedTracks, track) },
                onPlayClick =
                onTrackPlay?.let { play ->
                    { play(loadedTracks, track) }
                },
                onMoreClick = { onTrackMore(track.id) },
                modifier = rowModifier,
            )
        },
        modifier = Modifier.fillMaxSize(),
    )
}

@Composable
private fun AlbumLandscapeInfoPane(
    detail: CatalogAlbumDetailUi,
    viewportHeight: Dp,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    val album = detail.album
    val shortViewport = viewportHeight < 360.dp
    val artworkSize = if (shortViewport) 104.dp else 148.dp
    Column(
        modifier =
        modifier
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
            .verticalScroll(rememberScrollState())
            .padding(if (shortViewport) 10.dp else 16.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (shortViewport) 4.dp else 7.dp),
    ) {
        MediaArtwork(
            url = album.cover?.url,
            cacheKey = album.cover?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.Outlined.Album,
            shape = MaterialTheme.shapes.medium,
            modifier = Modifier.size(artworkSize),
        )
        Text(
            text = album.title,
            modifier = Modifier.fillMaxWidth(),
            maxLines = if (shortViewport) 1 else 2,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        CatalogArtistLinks(
            artists = album.artists,
            onArtistClick = onArtistClick,
        )
        Text(
            text =
            listOfNotNull(
                album.releaseDate,
                stringResource(R.string.catalog_track_count, album.trackCount),
            ).joinToString(" \u00b7 "),
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text =
            detail.description?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.catalog_no_description),
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = if (shortViewport) 2 else 3,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
private fun ArtistLandscapeInfoPane(detail: CatalogArtistDetailUi, viewportHeight: Dp, modifier: Modifier = Modifier) {
    val shortViewport = viewportHeight < 360.dp
    val artworkSize = if (shortViewport) 112.dp else 160.dp
    Column(
        modifier =
        modifier
            .padding(start = 16.dp, top = 8.dp, bottom = 8.dp)
            .verticalScroll(rememberScrollState())
            .padding(if (shortViewport) 10.dp else 18.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(if (shortViewport) 6.dp else 10.dp),
    ) {
        MediaArtwork(
            url = detail.artist.artwork?.url,
            cacheKey = detail.artist.artwork?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.Outlined.Person,
            shape = CircleShape,
            modifier = Modifier.size(artworkSize),
        )
        Text(
            text = detail.artist.name,
            modifier = Modifier.fillMaxWidth(),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            textAlign = TextAlign.Center,
            style = MaterialTheme.typography.titleLarge,
            fontWeight = FontWeight.Bold,
        )
        Text(
            text =
            detail.description?.takeIf(String::isNotBlank)
                ?: stringResource(R.string.catalog_no_description),
            modifier = Modifier.fillMaxWidth(),
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
            textAlign = TextAlign.Center,
            maxLines = if (shortViewport) 2 else 4,
            overflow = TextOverflow.Ellipsis,
        )
    }
}
