package com.xymusic.app.app.home

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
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
import java.util.Calendar

@Composable
internal fun HomeSearchCapsule(onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = MaterialTheme.shapes.medium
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
            .padding(horizontal = 14.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Rounded.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.primary,
            modifier = Modifier.size(if (compact) 17.dp else 19.dp),
        )
        Spacer(modifier = Modifier.width(9.dp))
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
    val buttonFill by animateColorAsState(
        targetValue = if (isPlaying) colors.primary else Color.White.copy(alpha = 0.92f),
        animationSpec = tween(XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "albumPlayButtonFill",
    )
    val buttonContent = if (isPlaying) colors.onPrimary else Color(0xFF17181B)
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
            MediaArtwork(
                url = album.cover?.url,
                cacheKey = album.cover?.cacheKey,
                contentDescription = null,
                fallbackIcon = Icons.Outlined.Album,
                shape = MaterialTheme.shapes.medium,
                elevation = 6.dp,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(3.dp)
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
                    .padding(8.dp)
                    .shadow(5.dp, CircleShape)
                    .background(buttonFill, CircleShape),
                contentAlignment = Alignment.Center,
            ) {
                if (isPlayLoading) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = buttonContent,
                    )
                } else {
                    Icon(
                        imageVector = if (isPlaying) Icons.Rounded.Pause else Icons.Rounded.PlayArrow,
                        contentDescription = null,
                        tint = buttonContent,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
        }
        Text(
            text = album.title,
            modifier = Modifier.padding(top = 7.dp),
            style = MaterialTheme.typography.titleSmall,
            color = if (isPlaying) colors.primary else colors.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Text(
            text = artistLine,
            modifier = Modifier.padding(top = 1.dp),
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
    val activeColor = MaterialTheme.colorScheme.primary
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
