package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.boundsInRoot
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.xymusic.app.feature.player.domain.PlaybackHandoffOffer
import kotlinx.coroutines.CompletableDeferred

// Both player layouts use PlayerArtwork. Only the artwork inside the opening
// overlay should publish a destination for this particular handoff.
internal val LocalHandoffTransition = compositionLocalOf<PlaybackHandoffTransition?> { null }

private val Expansion = CubicBezierEasing(0.25f, 0.32f, 0.18f, 1f)
private val PressRelease = CubicBezierEasing(0.18f, 0.85f, 0.32f, 1.12f)
private const val EXPANSION_MS = 480

internal class PlaybackHandoffTransition(val offer: PlaybackHandoffOffer) {
    private val stretch = Animatable(0f)
    private val content = Animatable(0f)
    private val pageDrawn = CompletableDeferred<Unit>()
    private val thumbnailShape = RoundedCornerShape(10.dp)
    private var capsule = Rect.Zero
    private var thumbnail = Rect.Zero
    private var capsulePosition: LayoutCoordinates? = null
    private var thumbnailPosition: LayoutCoordinates? = null
    private var finished by mutableStateOf(false)
    private var layerOrigin by mutableStateOf(Offset.Zero)
    private var layerCenterX by mutableFloatStateOf(0f)
    private var destination by mutableStateOf(Rect.Zero)

    var capturedScale by mutableStateOf<Float?>(null)
        private set
    val capsuleAlpha get() = if (finished) 0f else 1f - fadeIn(0f, 0.24f)

    val capsuleAnchor = Modifier.onGloballyPositioned { capsulePosition = it }
    val coverAnchor = Modifier.onGloballyPositioned { thumbnailPosition = it }

    fun capture(scale: Float) {
        // Capture the displayed bounds on release, even for a very short tap.
        capturedScale = scale
        capsule = capsulePosition?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero
        thumbnail = thumbnailPosition?.takeIf { it.isAttached }?.boundsInRoot() ?: Rect.Zero
    }

    suspend fun preview() {
        // A pending claim only stretches the pill. Never fill the window
        // with an empty player while the other device's pause is checked.
        stretch.animateTo(1f, tween(190, easing = PressRelease))
    }

    suspend fun awaitPageDraw() = pageDrawn.await()

    suspend fun revealPlayer() {
        try {
            content.animateTo(1f, tween(EXPANSION_MS, easing = LinearEasing))
        } finally {
            // The outgoing AnimatedContent may outlive an interrupted reveal.
            finished = true
        }
    }

    // The outline is available before the player exists. Keep it on the same
    // layer as content is added so measuring the page cannot restart the reveal.
    fun Modifier.surface(color: Color, showPlayer: Boolean): Modifier = this
        .onGloballyPositioned {
            layerOrigin = it.positionInRoot()
            layerCenterX = layerOrigin.x + it.size.width / 2f
        }
        .drawWithCache {
            val page = if (showPlayer) obtainGraphicsLayer() else null
            var recorded = false
            val path = Path()
            val growX = 9.dp.toPx()
            val growY = 4.dp.toPx()
            onDrawWithContent {
                if (capturedScale == null) return@onDrawWithContent
                // Record the live page at full opacity, outside the capsule
                // clip. Only the draw below composites it onto the screen.
                if (page != null && !recorded) {
                    page.record { this@onDrawWithContent.drawContent() }
                    recorded = true
                    pageDrawn.complete(Unit)
                }
                val time = content.value
                if (time >= 1f) {
                    drawContent()
                    return@onDrawWithContent
                }
                drawReveal(color, time, growX, growY, path, page)
            }
        }

    private fun DrawScope.drawReveal(
        color: Color,
        time: Float,
        growX: Float,
        growY: Float,
        path: Path,
        page: GraphicsLayer?,
    ) {
        if (page != null) page.alpha = fadeIn(CONTENT_START, CONTENT_OPAQUE)
        if (capsule.isEmpty) {
            if (page != null && time > CONTENT_START) drawLayer(page)
            return
        }
        // Interpolate the four edges directly. A new Rect and RoundRect for every
        // animation frame would only be converted back to floats by the native path.
        val remaining = 1f - Expansion.transform(time)
        val stretchAmount = stretch.value
        val halfWidth = (capsule.width / 2f + growX * stretchAmount).coerceAtMost(size.width / 2f)
        val halfHeight = capsule.height / 2f + growY * stretchAmount
        val centerY = capsule.center.y - layerOrigin.y
        val left = (size.width / 2f - halfWidth) * remaining
        val top = (centerY - halfHeight) * remaining
        val right = size.width - left
        val bottom = size.height + (centerY + halfHeight - size.height) * remaining
        val radius = halfHeight * remaining
        if (time <= CONTENT_START) {
            drawRoundRect(color, Offset(left, top), Size(right - left, bottom - top), CornerRadius(radius))
            return
        }
        path.reset()
        path.asAndroidPath().addRoundRect(left, top, right, bottom, radius, radius, android.graphics.Path.Direction.CW)
        clipPath(path) {
            if (time < CONTENT_OPAQUE) drawRect(color)
            if (page != null) drawLayer(page)
        }
    }

    private fun fadeIn(start: Float, end: Float): Float {
        val t = ((content.value - start) / (end - start)).coerceIn(0f, 1f)
        return t * t * (3f - 2f * t)
    }

    val details = Modifier.graphicsLayer {
        val reveal = fadeIn(0.30f, 0.85f)
        alpha = reveal
        translationY = 10.dp.toPx() * (1f - reveal)
    }
    val playerCover = Modifier
        .onGloballyPositioned {
            // boundsInRoot would include the pager's current clipping rectangle.
            destination = Rect(it.positionInRoot(), it.size.toSize())
        }
        .graphicsLayer { alpha = fadeIn(0.70f, 0.83f) }

    // Move the original image above the pager, which would otherwise clip it
    // as it crosses the status bar and the player's top bar.
    val movingCover =
        Modifier
            .graphicsLayer {
                val target = destination
                if (!target.isEmpty && !thumbnail.isEmpty && size.width > 0f) {
                    clip = false
                    shadowElevation = 0f
                    val t = Expansion.transform(content.value)
                    val parentScale = thumbnail.width / size.width
                    // Pass through the central axis at thumbnail size, then grow
                    // toward the album's measured center, including in landscape.
                    val lift = (1f - t / 0.48f).coerceAtLeast(0f)
                    val grow = ((t - 0.48f) / 0.52f).coerceAtLeast(0f)
                    val x = layerCenterX + (thumbnail.center.x - layerCenterX) * lift * lift +
                        (target.center.x - layerCenterX) * grow * grow
                    val y = thumbnail.center.y + (target.center.y - thumbnail.center.y) * t * t
                    val delta = (Offset(x, y) - thumbnail.center) / parentScale
                    translationX = delta.x
                    translationY = delta.y
                    val scale = 1f + (target.width / thumbnail.width - 1f) * t * t * t
                    scaleX = scale
                    scaleY = scale
                    // Fade the small cover only once the full-resolution layer is opaque.
                    alpha = if (finished) 0f else 1f - fadeIn(0.82f, 1f)
                } else {
                    clip = true
                    shape = thumbnailShape
                    shadowElevation = 1.dp.toPx()
                    alpha = capsuleAlpha
                }
            }
            .drawWithCache {
                val clipPath = Path()
                val startRadiusPx = 10.dp.toPx()
                val endRadiusPx = 13.dp.toPx()
                onDrawWithContent {
                    val target = destination
                    if (!target.isEmpty && !thumbnail.isEmpty && size.width > 0f) {
                        val t = Expansion.transform(content.value)
                        val scale = 1f + (target.width / thumbnail.width - 1f) * t * t * t
                        val cornerRadius = (startRadiusPx + (endRadiusPx - startRadiusPx) * t) / scale
                        clipPath.reset()
                        clipPath.asAndroidPath().addRoundRect(
                            0f,
                            0f,
                            size.width,
                            size.height,
                            cornerRadius,
                            cornerRadius,
                            android.graphics.Path.Direction.CW,
                        )
                        clipPath(clipPath) {
                            this@onDrawWithContent.drawContent()
                        }
                    } else {
                        drawContent()
                    }
                }
            }

    private companion object {
        const val CONTENT_START = 0.12f
        const val CONTENT_OPAQUE = 0.74f
    }
}
