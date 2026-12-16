package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.AnimatedVisibilityScope
import androidx.compose.animation.EnterExitState
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Transition
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.outlined.Close
import androidx.compose.material.icons.outlined.Computer
import androidx.compose.material.icons.outlined.Devices
import androidx.compose.material.icons.outlined.PhoneAndroid
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.RectangleShape
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.feature.player.domain.PlaybackHandoffOffer
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

private val Arrival = CubicBezierEasing(0.2f, 0.88f, 0.28f, 1.09f)
private val Retreat = CubicBezierEasing(0.4f, 0f, 0.65f, 1f)

@Composable
internal fun AnimatedVisibilityScope.PlaybackHandoffCapsule(
    offer: PlaybackHandoffOffer,
    enabled: Boolean,
    onContinue: (PlaybackHandoffTransition) -> Unit,
    onDismiss: () -> Unit,
    modifier: Modifier = Modifier,
) {
    val expansion = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(450, easing = Arrival) else tween(280, easing = Retreat)
        },
        label = "handoffExpansion",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val opacity = transition.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) tween(190) else tween(205, delayMillis = 75)
        },
        label = "handoffOpacity",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    val interaction = remember { MutableInteractionSource() }
    val closeInteraction = remember { MutableInteractionSource() }
    val handoff = remember(offer) { PlaybackHandoffTransition(offer) }
    val pressed = interaction.collectIsPressedAsState()
    val pressScale = animateFloatAsState(
        targetValue = if (pressed.value) 0.975f else 1f,
        animationSpec = tween(65, easing = XyMotion.EaseOutQuart),
        label = "handoffPress",
    )
    val action = stringResource(R.string.handoff_continue)
    val foreground = MaterialTheme.colorScheme.onSurface
    val coverMotion = Modifier.handoffReveal(transition, 65, offsetX = 24.dp, initialScale = 0.84f)
    val fading = Modifier.graphicsLayer { alpha = handoff.capsuleAlpha }
    val textMotion = fading.handoffReveal(transition, 100, offsetY = 5.dp)
    val actionMotion = fading.handoffReveal(transition, 145, offsetX = (-12).dp, initialScale = 0.86f)

    Box(
        modifier = modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal + WindowInsetsSides.Top))
            .padding(horizontal = 14.dp)
            .widthIn(max = 376.dp)
            .fillMaxWidth()
            .graphicsLayer {
                val remaining = 1f - expansion.value
                transformOrigin = TransformOrigin(0.5f, 0f)
                alpha = opacity.value
                translationY = -16.dp.toPx() * remaining
                scaleX = 1f - 0.08f * remaining
                scaleY = scaleX
            }
            .padding(vertical = 10.dp)
            .graphicsLayer {
                scaleX = handoff.capturedScale ?: pressScale.value
                scaleY = scaleX
            }
            .then(handoff.capsuleAnchor)
            .semantics { liveRegion = LiveRegionMode.Polite },
    ) {
        // Stretch the glass independently so artwork and text keep their proportions.
        CapsuleGlass(
            offer = offer,
            modifier = Modifier.matchParentSize().graphicsLayer {
                scaleX = 1f - 0.32f * (1f - expansion.value)
                alpha = handoff.capsuleAlpha
            },
        )
        Row(
            modifier = Modifier.fillMaxWidth().padding(end = 2.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Row(
                modifier = Modifier
                    .weight(1f)
                    .clickable(
                        enabled = enabled,
                        interactionSource = interaction,
                        indication = null,
                        role = Role.Button,
                        onClickLabel = action,
                        onClick = {
                            handoff.capture(pressScale.value)
                            onContinue(handoff)
                        },
                    )
                    .padding(start = 10.dp, top = 10.dp, bottom = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                MediaArtwork(
                    url = offer.artworkUrl,
                    cacheKey = offer.artworkCacheKey,
                    contentDescription = null,
                    fallbackImageRes = R.drawable.xymusic_compact,
                    shape = if (handoff.hasDestination) RectangleShape else RoundedCornerShape(14.dp),
                    modifier = coverMotion.size(42.dp).then(handoff.coverAnchor).then(handoff.movingCover),
                    elevation = if (handoff.hasDestination) 0.dp else 1.dp,
                )
                HandoffTrack(offer, Modifier.weight(1f).then(textMotion))
                Box(
                    modifier = actionMotion
                        .size(36.dp)
                        .pressScale(interaction, pressedScale = 0.9f)
                        .background(foreground, CircleShape),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = Icons.Default.PlayArrow,
                        contentDescription = null,
                        tint = MaterialTheme.colorScheme.surface,
                        modifier = Modifier.size(22.dp),
                    )
                }
            }
            IconButton(
                onClick = onDismiss,
                enabled = enabled,
                interactionSource = closeInteraction,
                modifier = actionMotion.pressScale(closeInteraction, pressedScale = 0.9f),
            ) {
                Icon(
                    imageVector = Icons.Outlined.Close,
                    contentDescription = stringResource(R.string.common_close),
                    tint = foreground.copy(alpha = 0.58f),
                    modifier = Modifier.size(18.dp),
                )
            }
        }
    }
}

@Composable
private fun CapsuleGlass(offer: PlaybackHandoffOffer, modifier: Modifier) {
    val colors = MaterialTheme.xyColors
    val palette = rememberArtworkAmbientPalette(offer.artworkUrl, offer.artworkCacheKey)
    val surface = animateColorAsState(
        targetValue = resolveMiniBarCapsuleSurface(colors, palette),
        animationSpec = tween(XyMotion.Standard, easing = XyMotion.EaseOutQuart),
        label = "handoffSurface",
    )
    val sheen = remember(colors.isLight) {
        Brush.linearGradient(listOf(Color.White.copy(alpha = if (colors.isLight) 0.34f else 0.085f), Color.Transparent))
    }
    Spacer(
        modifier = modifier
            .shadow(8.dp, CircleShape, clip = true)
            .drawBehind {
                drawRect(surface.value)
                drawRect(sheen)
            }
            .border(0.5.dp, colors.floatingBorder, CircleShape),
    )
}

@Composable
private fun HandoffTrack(offer: PlaybackHandoffOffer, modifier: Modifier) {
    val (icon, source) = when (offer.sourcePlatform) {
        "WINDOWS" -> Icons.Outlined.Computer to R.string.handoff_from_windows
        "ANDROID" -> Icons.Outlined.PhoneAndroid to R.string.handoff_from_android
        else -> Icons.Outlined.Devices to R.string.handoff_from_other
    }
    val secondary = MaterialTheme.colorScheme.onSurface.copy(alpha = 0.7f)
    Column(modifier = modifier, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Text(
            text = offer.title,
            style = MaterialTheme.typography.titleSmall,
            fontWeight = FontWeight.SemiBold,
            color = MaterialTheme.colorScheme.onSurface,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
        )
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp),
        ) {
            Icon(icon, contentDescription = null, tint = secondary, modifier = Modifier.size(13.dp))
            Text(
                text = stringResource(source, formatPlaybackTime(offer.positionMs).padStart(5, '0')),
                style = MaterialTheme.typography.bodySmall,
                color = secondary,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
            )
        }
    }
}

@Composable
private fun Modifier.handoffReveal(
    visibility: Transition<EnterExitState>,
    delayMillis: Int,
    offsetX: Dp = 0.dp,
    offsetY: Dp = 0.dp,
    initialScale: Float = 1f,
): Modifier {
    val progress = visibility.animateFloat(
        transitionSpec = {
            if (targetState == EnterExitState.Visible) {
                tween(XyMotion.Standard, delayMillis = delayMillis, easing = XyMotion.EaseOutQuart)
            } else {
                tween(140, easing = Retreat)
            }
        },
        label = "handoffContent$delayMillis",
    ) { if (it == EnterExitState.Visible) 1f else 0f }
    return graphicsLayer {
        val remaining = 1f - progress.value
        alpha = progress.value
        translationX = offsetX.toPx() * remaining
        translationY = offsetY.toPx() * remaining
        scaleX = 1f - (1f - initialScale) * remaining
        scaleY = scaleX
    }
}
