package com.xymusic.app.core.ui.media

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.LocalIndication
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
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
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CloudOff
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Person
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.EmptyState
import com.xymusic.app.core.ui.component.ErrorState
import com.xymusic.app.core.ui.component.LoadingState
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.ui.theme.spacing
import kotlin.math.PI
import kotlin.math.sin

internal enum class TrackPlayback { Inactive, Current, Playing }

@Composable
internal fun CatalogTrackRow(
    track: CatalogTrackUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    showArtwork: Boolean = true,
    showAlbum: Boolean = true,
    playback: TrackPlayback = TrackPlayback.Inactive,
    contentPadding: PaddingValues = PaddingValues(start = 10.dp, end = 4.dp, top = 8.dp, bottom = 8.dp),
    onPlayClick: (() -> Unit)? = null,
    onMoreClick: (() -> Unit)? = null,
) {
    val playDescription = stringResource(R.string.player_play_track, track.title)
    val artistLine =
        track.artistNames().ifBlank {
            stringResource(R.string.catalog_unknown_artist)
        }
    val album = track.album?.title?.takeIf { showAlbum && it.isNotBlank() }
    val isActive = playback != TrackPlayback.Inactive
    val playingLabel = if (playback == TrackPlayback.Playing) stringResource(R.string.player_now_playing) else null
    val titleColor = MaterialTheme.colorScheme.onSurface
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .semantics {
                if (onPlayClick != null) contentDescription = playDescription
                if (isActive) selected = true
                if (playingLabel != null) stateDescription = playingLabel
            }
            .clickable(
                role = Role.Button,
                onClick = onPlayClick ?: onClick,
            )
            .padding(contentPadding),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (showArtwork) {
            CatalogArtwork(
                artwork = track.artwork,
                fallbackIcon = Icons.Outlined.MusicNote,
                size = MaterialTheme.spacing.artworkList,
                shape = MaterialTheme.shapes.small,
            )
            Spacer(modifier = Modifier.width(12.dp))
        }
        Column(
            modifier = Modifier.weight(1f),
            verticalArrangement = Arrangement.spacedBy(2.dp),
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(5.dp),
            ) {
                if (isActive) {
                    TrackPlaybackIndicator(playing = playback == TrackPlayback.Playing, color = titleColor)
                }
                Text(
                    text = track.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodyLarge,
                    fontWeight = if (isActive) FontWeight.Bold else FontWeight.Medium,
                    color = titleColor,
                )
            }
            Text(
                text = remember(artistLine, album) { if (album == null) artistLine else "$artistLine · $album" },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        onMoreClick?.let { more ->
            IconButton(onClick = more, modifier = Modifier.size(44.dp)) {
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = stringResource(R.string.common_more_actions),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.size(20.dp),
                )
            }
        }
    }
}

@Composable
private fun TrackPlaybackIndicator(playing: Boolean, color: Color) {
    val phase = if (playing) {
        rememberInfiniteTransition(label = "trackPlayback").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(animation = tween(1_500, easing = LinearEasing)),
            label = "equalizerPhase",
        )
    } else {
        null
    }
    Canvas(Modifier.size(14.dp).graphicsLayer()) {
        val angle = phase?.value ?: 0f
        val step = size.width / 4
        repeat(4) { index ->
            val x = (index + 0.5f) * step
            val wave = sin(angle * (2 + index % 2) + index * 2f)
            val halfHeight = size.height * (0.25f + wave * 0.14f)
            drawLine(
                color = color,
                start = Offset(x, center.y - halfHeight),
                end = Offset(x, center.y + halfHeight),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}

@Composable
internal fun CatalogAlbumRow(album: CatalogAlbumUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = MaterialTheme.spacing.listRowPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CatalogArtwork(
            artwork = album.cover,
            fallbackIcon = Icons.Outlined.Album,
            size = 62.dp,
            shape = MaterialTheme.shapes.medium,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            Text(
                text = album.title,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.bodyLarge,
                fontWeight = FontWeight.Medium,
            )
            Text(
                text =
                album.artistNames().ifBlank {
                    stringResource(R.string.catalog_unknown_artist)
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
            val trackCountLabel = stringResource(R.string.catalog_track_count, album.trackCount)
            Text(
                text =
                remember(album.releaseDate, trackCountLabel) {
                    listOfNotNull(album.releaseDate, trackCountLabel).joinToString(" · ")
                },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                style = MaterialTheme.typography.bodySmall,
            )
        }
    }
}

@Composable
internal fun CatalogArtistRow(artist: CatalogArtistUi, onClick: () -> Unit, modifier: Modifier = Modifier) {
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .clickable(
                role = Role.Button,
                onClick = onClick,
            )
            .padding(horizontal = MaterialTheme.spacing.listRowPadding, vertical = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        CatalogArtwork(
            artwork = artist.artwork,
            fallbackIcon = Icons.Outlined.Person,
            size = MaterialTheme.spacing.artworkMedium,
            shape = CircleShape,
        )
        Spacer(modifier = Modifier.width(14.dp))
        Text(
            text = artist.name,
            modifier = Modifier.weight(1f),
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.bodyLarge,
            fontWeight = FontWeight.Medium,
        )
    }
}

@Composable
internal fun CatalogArtwork(
    artwork: CatalogArtworkUi?,
    fallbackIcon: ImageVector,
    modifier: Modifier = Modifier,
    size: Dp = 52.dp,
    shape: Shape = MaterialTheme.shapes.small,
) {
    MediaArtwork(
        url = artwork?.url,
        cacheKey = artwork?.cacheKey,
        contentDescription = null,
        fallbackIcon = fallbackIcon,
        shape = shape,
        modifier = modifier.size(size),
    )
}

@Composable
internal fun CatalogAlbumShelfCard(
    album: CatalogAlbumUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 168.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier =
        modifier
            .then(if (width.isSpecified) Modifier.width(width) else Modifier)
            .pressScale(interactionSource, pressedScale = 0.965f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        verticalArrangement = Arrangement.spacedBy(6.dp),
    ) {
        MediaArtwork(
            url = album.cover?.url,
            cacheKey = album.cover?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.Outlined.Album,
            shape = MaterialTheme.shapes.medium,
            elevation = 6.dp,
            ambientShadowColor = SHELF_AMBIENT_SHADOW,
            spotShadowColor = SHELF_SPOT_SHADOW,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        Text(
            text = album.title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = album.artistNames().ifBlank { stringResource(R.string.catalog_unknown_artist) },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun CatalogArtistShelfCard(
    artist: CatalogArtistUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 140.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier =
        modifier
            .width(width)
            .pressScale(interactionSource, pressedScale = 0.965f)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        MediaArtwork(
            url = artist.artwork?.url,
            cacheKey = artist.artwork?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.Outlined.Person,
            shape = CircleShape,
            elevation = 6.dp,
            ambientShadowColor = SHELF_AMBIENT_SHADOW,
            spotShadowColor = SHELF_SPOT_SHADOW,
            modifier = Modifier.fillMaxWidth().aspectRatio(1f),
        )
        Text(
            text = artist.name,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = MaterialTheme.typography.titleSmall,
        )
    }
}

@Composable
internal fun CatalogTrackShelfCard(
    track: CatalogTrackUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    onMoreClick: (() -> Unit)? = null,
    width: Dp = 160.dp,
) {
    val interactionSource = remember { MutableInteractionSource() }
    Column(
        modifier = modifier.width(width).pressScale(interactionSource, pressedScale = 0.965f),
        verticalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        Box(
            modifier =
            Modifier
                .fillMaxWidth()
                .aspectRatio(1f)
                .clickable(
                    interactionSource = interactionSource,
                    indication = LocalIndication.current,
                    role = Role.Button,
                    onClick = onClick,
                ),
        ) {
            MediaArtwork(
                url = track.artwork?.url,
                cacheKey = track.artwork?.cacheKey,
                contentDescription = null,
                fallbackIcon = Icons.Outlined.MusicNote,
                shape = MaterialTheme.shapes.medium,
                elevation = 6.dp,
                ambientShadowColor = SHELF_AMBIENT_SHADOW,
                spotShadowColor = SHELF_SPOT_SHADOW,
                modifier = Modifier.fillMaxSize(),
            )
        }
        Row(verticalAlignment = Alignment.CenterVertically) {
            Text(
                text = track.title,
                modifier = Modifier.weight(1f),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleSmall,
            )
            onMoreClick?.let { more ->
                Icon(
                    imageVector = Icons.Default.MoreHoriz,
                    contentDescription = stringResource(R.string.common_more_actions),
                    tint = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier =
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .clickable(onClick = more)
                        .padding(6.dp),
                )
            }
        }
        Text(
            text = track.artistNames().ifBlank { stringResource(R.string.catalog_unknown_artist) },
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
internal fun CatalogArtistLinks(
    artists: List<CatalogArtistLinkUi>,
    onArtistClick: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    if (artists.isEmpty()) {
        Text(
            text = stringResource(R.string.catalog_unknown_artist),
            modifier = modifier,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            style = MaterialTheme.typography.bodyLarge,
        )
        return
    }
    Row(
        modifier = modifier.horizontalScroll(rememberScrollState()),
        horizontalArrangement = Arrangement.spacedBy(2.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        artists.forEachIndexed { index, artist ->
            if (index > 0) Text("·", color = MaterialTheme.colorScheme.primary)
            Text(
                text = artist.name,
                color = MaterialTheme.colorScheme.primary,
                style = MaterialTheme.typography.bodyLarge,
                modifier =
                Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onArtistClick(artist.id) }
                    .padding(horizontal = 3.dp, vertical = 2.dp),
            )
        }
    }
}

@Composable
internal fun CachedCatalogBanner(modifier: Modifier = Modifier, onRetry: (() -> Unit)? = null) {
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.medium)
            .background(MaterialTheme.colorScheme.primary.copy(alpha = 0.08f))
            .padding(horizontal = 20.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        Icon(
            imageVector = Icons.Default.CloudOff,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(18.dp),
        )
        Text(
            text = stringResource(R.string.catalog_cached_content),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        onRetry?.let { retry ->
            TextButton(onClick = retry) {
                Text(
                    stringResource(R.string.catalog_refresh),
                    color = MaterialTheme.colorScheme.primary,
                )
            }
        }
    }
}

@Composable
internal fun <T : Any> CatalogPagedList(
    items: LazyPagingItems<T>,
    emptyTitle: String,
    emptyMessage: String,
    emptyIcon: ImageVector,
    itemKey: (T) -> Any,
    itemContent: @Composable (T) -> Unit,
    modifier: Modifier = Modifier,
    header: (@Composable () -> Unit)? = null,
    listState: LazyListState = rememberLazyListState(),
) {
    val refresh = items.loadState.refresh
    val append = items.loadState.append
    val hasHeader = header != null

    when {
        items.itemCount == 0 && refresh is LoadState.Loading && !hasHeader -> {
            LoadingState(modifier = modifier)
        }
        items.itemCount == 0 && refresh is LoadState.Error && !hasHeader -> {
            ErrorState(onRetry = items::retry, modifier = modifier.fillMaxSize())
        }
        items.itemCount == 0 && refresh is LoadState.NotLoading && !hasHeader -> {
            Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                EmptyState(title = emptyTitle, message = emptyMessage, icon = emptyIcon)
            }
        }
        else -> {
            val spacing = MaterialTheme.spacing
            LazyColumn(
                state = listState,
                modifier = modifier
                    .fillMaxWidth()
                    .wrapContentHeight(Alignment.Top)
                    .padding(horizontal = spacing.contentPadding, vertical = spacing.small)
                    .glassSurface(),
                contentPadding = PaddingValues(
                    start = spacing.groupInset,
                    end = spacing.groupInset,
                    top = spacing.groupInset,
                    bottom = spacing.groupInset,
                ),
            ) {
                if (refresh is LoadState.Loading && items.itemCount > 0) {
                    item(key = "catalog-refresh-loading") {
                        LinearProgressIndicator(
                            modifier = Modifier.fillMaxWidth(),
                            color = MaterialTheme.colorScheme.primary,
                        )
                    }
                }
                if (refresh is LoadState.Error && items.itemCount > 0) {
                    item(key = "catalog-cached-banner") {
                        CachedCatalogBanner(onRetry = items::retry)
                    }
                }
                header?.let { headerContent ->
                    item(key = "catalog-header") { headerContent() }
                }
                if (items.itemCount == 0) {
                    when (refresh) {
                        is LoadState.Loading ->
                            item(key = "catalog-initial-loading") {
                                LoadingState(modifier = Modifier.fillMaxWidth().height(240.dp))
                            }
                        is LoadState.Error ->
                            item(key = "catalog-initial-error") {
                                ErrorState(onRetry = items::retry, modifier = Modifier.fillMaxWidth())
                            }
                        is LoadState.NotLoading ->
                            item(key = "catalog-empty") {
                                EmptyState(title = emptyTitle, message = emptyMessage, icon = emptyIcon)
                            }
                    }
                }
                this.items(
                    count = items.itemCount,
                    key = { index -> items.peek(index)?.let(itemKey) ?: "catalog-loading-$index" },
                    contentType = { _ -> CATALOG_ITEM_CONTENT_TYPE },
                ) { index ->
                    val item = items[index]
                    if (item != null) {
                        itemContent(item)
                    }
                }
                when (append) {
                    is LoadState.Loading ->
                        item(key = "catalog-append-loading") {
                            Row(
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                horizontalArrangement = Arrangement.Center,
                                verticalAlignment = Alignment.CenterVertically,
                            ) {
                                CircularProgressIndicator(
                                    modifier = Modifier.size(20.dp),
                                    color = MaterialTheme.colorScheme.primary,
                                    strokeWidth = 2.dp,
                                )
                                Spacer(modifier = Modifier.width(8.dp))
                                Text(stringResource(R.string.catalog_loading_more))
                            }
                        }
                    is LoadState.Error ->
                        item(key = "catalog-append-error") {
                            Column(
                                modifier = Modifier.fillMaxWidth().padding(20.dp),
                                horizontalAlignment = Alignment.CenterHorizontally,
                            ) {
                                Text(
                                    text = stringResource(R.string.catalog_load_more_failed),
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                                TextButton(onClick = items::retry) {
                                    Icon(
                                        Icons.Default.Refresh,
                                        contentDescription = null,
                                        tint = MaterialTheme.colorScheme.primary,
                                    )
                                    Spacer(modifier = Modifier.width(8.dp))
                                    Text(
                                        stringResource(R.string.common_retry),
                                        color = MaterialTheme.colorScheme.primary,
                                    )
                                }
                            }
                        }
                    is LoadState.NotLoading -> Unit
                }
            }
        }
    }
}

private const val CATALOG_ITEM_CONTENT_TYPE = "catalog-item"
private val SHELF_AMBIENT_SHADOW = Color(0x380E172A)
private val SHELF_SPOT_SHADOW = Color(0x540E172A)

@Composable
internal fun formatDuration(durationMs: Long): String {
    val totalSeconds = durationMs.coerceAtLeast(0L) / 1_000L
    return stringResource(
        R.string.catalog_minutes_seconds,
        totalSeconds / 60L,
        totalSeconds % 60L,
    )
}

// Delegates to the model's cached body property so rows do not rebuild the
// joined artist string on every recomposition.
internal fun CatalogTrackUi.artistNames(): String = artistLine

internal fun CatalogAlbumUi.artistNames(): String = artistLine
