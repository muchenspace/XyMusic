package com.xymusic.app.app.home

import androidx.annotation.StringRes
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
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
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.core.ui.media.CatalogAlbumUi
import com.xymusic.app.core.ui.media.artistNames
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.resolveEditorialOverlayTone
import com.xymusic.app.ui.theme.xyColors
import java.util.Calendar

@Composable
internal fun HomeSearchCapsule(onClick: () -> Unit, modifier: Modifier = Modifier, compact: Boolean = false) {
    val interactionSource = remember { MutableInteractionSource() }
    val shape = RoundedCornerShape(if (compact) 18.dp else 20.dp)
    val searchDescription = stringResource(R.string.navigation_search)

    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .height(if (compact) 36.dp else 40.dp)
            .pressScale(interactionSource, pressedScale = 0.985f)
            .clip(shape)
            .background(MaterialTheme.colorScheme.surfaceContainerLow)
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
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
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

/**
 * Full-bleed cinematic editorial album card inspired by modern streaming showcases: edge-to-edge
 * cover art paired with an OKLCH cover-harmonized bottom veil and crisp white editorial typography.
 */
@Composable
internal fun HomeEditorialAlbumCard(
    album: CatalogAlbumUi,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    width: Dp = 176.dp,
    onPlayClick: () -> Unit = {},
    isPlayLoading: Boolean = false,
    isPlaying: Boolean = false,
    playButtonTag: String? = null,
) {
    val isLight = MaterialTheme.xyColors.isLight
    val palette = rememberArtworkAmbientPalette(album.cover?.url, album.cover?.cacheKey)
    val targetTone =
        remember(palette) {
            resolveEditorialOverlayTone(
                primary = palette?.primary,
                secondary = palette?.secondary,
            )
        }
    val scrimMid by animateColorAsState(
        targetValue = targetTone.scrimMid,
        animationSpec = EditorialColorAnimSpec,
        label = "editorialScrimMid",
    )
    val scrimBottom by animateColorAsState(
        targetValue = targetTone.scrimBottom,
        animationSpec = EditorialColorAnimSpec,
        label = "editorialScrimBottom",
    )
    val cardShape = RoundedCornerShape(20.dp)
    val interactionSource = remember { MutableInteractionSource() }
    val playInteractionSource = remember { MutableInteractionSource() }
    val artistLine = album.artistNames().ifBlank { stringResource(R.string.catalog_unknown_artist) }
    val playDescription =
        stringResource(
            if (isPlaying) R.string.catalog_pause_album else R.string.catalog_play_album,
            album.title,
        )
    val playButtonBackground by animateColorAsState(
        targetValue = if (isPlaying) Color.White.copy(alpha = 0.94f) else Color.White.copy(alpha = 0.24f),
        animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "editorialPlayButtonBackground",
    )
    val playButtonBorder by animateColorAsState(
        targetValue = if (isPlaying) Color.White else Color.White.copy(alpha = 0.36f),
        animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "editorialPlayButtonBorder",
    )
    val playIconTint by animateColorAsState(
        targetValue = if (isPlaying) MaterialTheme.colorScheme.primary else Color.White,
        animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "editorialPlayIconTint",
    )

    Box(
        modifier =
        modifier
            .then(if (width.isSpecified) Modifier.width(width) else Modifier)
            .aspectRatio(EDITORIAL_CARD_ASPECT_RATIO)
            .pressScale(interactionSource, pressedScale = 0.965f)
            .shadow(
                elevation = if (isLight) 10.dp else 12.dp,
                shape = cardShape,
                ambientColor = if (isLight) EDITORIAL_AMBIENT_SHADOW else Color(0x66000000),
                spotColor = if (isLight) EDITORIAL_SPOT_SHADOW else Color(0x88000000),
            )
            .clip(cardShape)
            .border(width = 0.5.dp, color = MaterialTheme.xyColors.artworkEdge, shape = cardShape)
            .clickable(
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            ),
    ) {
        MediaArtwork(
            url = album.cover?.url,
            cacheKey = album.cover?.cacheKey,
            contentDescription = null,
            fallbackIcon = Icons.Outlined.Album,
            shape = RectangleShape,
            showEdgeBorder = false,
            modifier = Modifier.fillMaxSize(),
        )
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        0.52f to Color.Transparent,
                        0.78f to scrimMid.copy(alpha = 0.72f),
                        1f to scrimBottom.copy(alpha = 0.94f),
                    ),
                ),
        )
        Row(
            modifier =
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .padding(start = 14.dp, end = 8.dp, bottom = 9.dp, top = 12.dp),
            verticalAlignment = Alignment.Bottom,
            horizontalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Column(
                modifier = Modifier.weight(1f).padding(bottom = 4.dp),
                verticalArrangement = Arrangement.spacedBy(2.dp),
            ) {
                Text(
                    text = album.title,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.titleMedium,
                    fontWeight = FontWeight.Bold,
                    color = Color.White,
                )
                Text(
                    text = artistLine,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis,
                    style = MaterialTheme.typography.bodySmall,
                    color = Color.White.copy(alpha = 0.80f),
                )
            }
            Box(
                modifier =
                Modifier
                    .size(40.dp)
                    .pressScale(playInteractionSource, pressedScale = 0.88f)
                    .clip(CircleShape)
                    .clickable(
                        enabled = !isPlayLoading,
                        interactionSource = playInteractionSource,
                        indication = null,
                        role = Role.Button,
                        onClick = onPlayClick,
                    )
                    .semantics { contentDescription = playDescription }
                    .let { base -> if (playButtonTag != null) base.testTag(playButtonTag) else base },
                contentAlignment = Alignment.Center,
            ) {
                Box(
                    modifier =
                    Modifier
                        .size(32.dp)
                        .clip(CircleShape)
                        .background(playButtonBackground)
                        .border(0.5.dp, playButtonBorder, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    when {
                        isPlayLoading ->
                            CircularProgressIndicator(
                                modifier = Modifier.size(16.dp),
                                strokeWidth = 2.dp,
                                color = Color.White,
                            )
                        isPlaying ->
                            Icon(
                                imageVector = Icons.Rounded.Pause,
                                contentDescription = null,
                                tint = playIconTint,
                                modifier = Modifier.size(18.dp),
                            )
                        else ->
                            Icon(
                                imageVector = Icons.Rounded.PlayArrow,
                                contentDescription = null,
                                tint = playIconTint,
                                modifier = Modifier.size(19.dp),
                            )
                    }
                }
            }
        }
    }
}

@Composable
internal fun HomePagerIndicator(pageCount: Int, currentPage: Int, modifier: Modifier = Modifier) {
    if (pageCount <= 1) return
    val activeColor = MaterialTheme.colorScheme.primary
    val inactiveColor = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.22f)
    Row(
        modifier = modifier,
        horizontalArrangement = Arrangement.spacedBy(6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        repeat(pageCount) { index ->
            val selected = index == currentPage
            val dotWidth by animateDpAsState(
                targetValue = if (selected) 16.dp else 5.dp,
                animationSpec = tween(durationMillis = XyMotion.Standard, easing = XyMotion.EaseOutQuart),
                label = "homePagerDotWidth",
            )
            val dotColor by animateColorAsState(
                targetValue = if (selected) activeColor else inactiveColor,
                animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
                label = "homePagerDotColor",
            )
            Box(
                modifier =
                Modifier
                    .height(4.dp)
                    .width(dotWidth)
                    .clip(CircleShape)
                    .background(dotColor),
            )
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

private const val EDITORIAL_CARD_ASPECT_RATIO = 1f
private val EDITORIAL_AMBIENT_SHADOW = Color(0x360E172A)
private val EDITORIAL_SPOT_SHADOW = Color(0x520E172A)

private val EditorialColorAnimSpec =
    tween<Color>(
        durationMillis = XyMotion.Emphasized,
        easing = XyMotion.EaseOutQuart,
    )
