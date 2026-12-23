package com.xymusic.app.app.home

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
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
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.Album
import androidx.compose.material.icons.rounded.Pause
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Search
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.media.CatalogAlbumUi
import com.xymusic.app.core.ui.media.artistNames
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import java.util.Calendar

@Composable
internal fun HomeSearchCapsule(onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.small
    val searchDescription = stringResource(R.string.navigation_search)

    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .height(if (compact) 36.dp else 40.dp)
            .pressScale(interactionSource, pressedScale = 0.985f)
            .glassSurface(GlassKind.Field, shape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .semantics { contentDescription = searchDescription }
            .testTag(HomeTestTags.Search)
            .padding(horizontal = 12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(if (compact) 17.dp else 18.dp),
        )
        Spacer(modifier = Modifier.width(7.dp))
        Text(
            text = stringResource(R.string.search_hint),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun HomeEditorialAlbumCard(
    album: CatalogAlbumUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 160.dp,
    onPlayClick: () -> Unit = {},
    isPlayLoading: Boolean = false,
    isPlaying: Boolean = false,
    playButtonTag: String? = null,
) {
    val colors = MaterialTheme.colorScheme
    val interaction = remember { MutableInteractionSource() }
    val playInteraction = remember { MutableInteractionSource() }
    val playDescription = stringResource(
        if (isPlaying) R.string.catalog_pause_album else R.string.catalog_play_album,
        album.title,
    )
    val artistLine = album.artistNames().ifBlank { stringResource(R.string.catalog_unknown_artist) }
    Column(
        modifier =
        modifier
            .then(if (width.isSpecified) Modifier.width(width) else Modifier)
            .pressScale(interaction)
            .clickable(
                interactionSource = interaction,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        Box(modifier = Modifier.fillMaxWidth().aspectRatio(1f)) {
            val shape = MaterialTheme.shapes.small
            MediaArtwork(
                url = album.cover?.url,
                cacheKey = album.cover?.cacheKey,
                contentDescription = null,
                fallbackIcon = Icons.Outlined.Album,
                shape = shape,
                showEdgeBorder = false,
                modifier = Modifier.fillMaxSize().border(0.5.dp, MaterialTheme.xyColors.artworkEdge, shape),
            )
            Box(
                modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(48.dp)
                    .pressScale(playInteraction, pressedScale = 0.9f)
                    .clickable(
                        enabled = !isPlayLoading,
                        interactionSource = playInteraction,
                        indication = null,
                        role = Role.Button,
                        onClick = onPlayClick,
                    )
                    .semantics { contentDescription = playDescription }
                    .let { base -> if (playButtonTag != null) base.testTag(playButtonTag) else base }
                    .padding(10.dp)
                    .background(Color.Black.copy(alpha = 0.48f), CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isPlayLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(16.dp),
                        strokeWidth = 2.dp,
                        color = Color.White,
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = Color.White,
                        modifier = Modifier.size(20.dp),
                    )
                }
            }
        }
        Text(
            text = album.title,
            modifier = Modifier.padding(top = 6.dp),
            style = MaterialTheme.typography.titleSmall,
            color = colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = artistLine,
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
    }
}

@Composable
internal fun HomePagerIndicator(pageCount: Int, currentPage: Int, modifier: Modifier = Modifier) {
    if (pageCount <= 1) return
    val activeColor = MaterialTheme.colorScheme.onSurfaceVariant
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    val widths = List(pageCount) { index ->
        animateDpAsState(
            targetValue = if (index == currentPage) 16.dp else 5.dp,
            animationSpec = tween(durationMillis = XyMotion.Standard, easing = XyMotion.EaseOutQuart),
            label = "homePagerDotWidth",
        )
    }
    val colors = List(pageCount) { index ->
        animateColorAsState(
            targetValue = if (index == currentPage) activeColor else inactiveColor,
            animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
            label = "homePagerDotColor",
        )
    }
    Canvas(modifier.size(16.dp + 11.dp * (pageCount - 1), 4.dp)) {
        val gap = 6.dp.toPx()
        var drawnWidth = gap * (pageCount - 1)
        for (index in widths.indices) drawnWidth += widths[index].value.toPx()
        val scale = if (drawnWidth > size.width) size.width / drawnWidth else 1f
        val rtl = layoutDirection == LayoutDirection.Rtl
        var start = (size.width - drawnWidth * scale) / 2
        for (index in widths.indices) {
            val width = widths[index].value.toPx() * scale
            drawRoundRect(
                color = colors[index].value,
                topLeft = Offset(if (rtl) size.width - start - width else start, 0f),
                size = Size(width, size.height),
                cornerRadius = CornerRadius(size.height / 2),
            )
            start += width + gap * scale
        }
    }
}

@Composable
internal fun rememberHomeGreetingTitle(): String {
    val greetingRes =
        remember {
            homeGreetingResForHour(Calendar.getInstance().get(Calendar.HOUR_OF_DAY))
        }
    val raw = stringResource(greetingRes)
    return remember(raw) { extractGreetingHeadline(raw) }
}

@StringRes
internal fun homeGreetingResForHour(hourOfDay: Int): Int = when (hourOfDay) {
    in 5..11 -> R.string.home_greeting_morning
    in 12..17 -> R.string.home_greeting_afternoon
    else -> R.string.home_greeting_evening
}

internal fun extractGreetingHeadline(raw: String): String {
    val separatorIndex = raw.indexOfAny(charArrayOf('，', ','))
    return if (separatorIndex > 0) raw.substring(0, separatorIndex).trim() else raw
}
