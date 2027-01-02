package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.Animatable
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.lerp
import androidx.compose.ui.graphics.drawscope.withTransform
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.toSize
import com.xymusic.app.core.ui.component.revealContent
import com.xymusic.app.ui.theme.XyMotion

internal val LocalPlayerExpansion = compositionLocalOf<PlayerExpansionMotion?> { null }

/** Shared by the mini bar and the full player. Only draw and layer callbacks read the offset. */
@Stable
internal class PlayerExpansionMotion(private val readProgress: () -> Float) {
    val progress get() = readProgress()
    private var mini by mutableStateOf<LayoutCoordinates?>(null)
    private var page by mutableStateOf<LayoutCoordinates?>(null)
    private var cover by mutableStateOf<LayoutCoordinates?>(null)
    private var artwork by mutableStateOf<GraphicsLayer?>(null)

    private val movingCover by derivedStateOf {
        progress > 0f && progress < 1f && mini != null && page != null && cover != null && artwork != null
    }

    val miniBar = Modifier.graphicsLayer {
        alpha = 1f - progress.segment(0f, 0.22f)
    }

    @Composable
    fun Modifier.miniCover(): Modifier {
        DisposableEffect(this@PlayerExpansionMotion) { onDispose { mini = null } }
        return onGloballyPositioned { mini = it }
            .graphicsLayer { alpha = if (movingCover) 0f else 1f }
    }

    @Composable
    fun Modifier.fullCover(): Modifier {
        val layer = rememberGraphicsLayer()
        DisposableEffect(this@PlayerExpansionMotion, layer) {
            artwork = layer
            onDispose {
                artwork = null
                cover = null
            }
        }
        return onGloballyPositioned { cover = it }
            .drawWithContent {
                if (movingCover) {
                    layer.record { this@drawWithContent.drawContent() }
                } else {
                    drawContent()
                }
            }
    }

    // The pager clips its children. Place the live cover above it for the flight, without
    // decoding another bitmap or remeasuring the page as the sheet moves.
    @Composable
    fun Modifier.surface(): Modifier {
        DisposableEffect(this@PlayerExpansionMotion) { onDispose { page = null } }
        return graphicsLayer().onGloballyPositioned { page = it }.then(flight)
    }

    private val flight = Modifier
        .drawWithContent {
            drawContent()
            if (!movingCover) return@drawWithContent
            val host = page ?: return@drawWithContent
            val source = mini ?: return@drawWithContent
            val target = cover ?: return@drawWithContent
            val layer = artwork ?: return@drawWithContent
            if (!host.isAttached || !source.isAttached || !target.isAttached) return@drawWithContent
            val start = Rect(host.localPositionOf(source, Offset.Zero), source.size.toSize())
            // Measure the target in the fixed viewport, removing the sheet's current displacement.
            val sheetOffset = Offset(0f, (1f - progress) * size.height)
            val end = Rect(host.localPositionOf(target, Offset.Zero) - sheetOffset, target.size.toSize())
            if (start.isEmpty || end.isEmpty) return@drawWithContent
            val bounds = lerp(start, end, progress)
            val ratio = bounds.width / end.width
            withTransform({
                translate(bounds.left, bounds.top)
                scale(ratio, ratio, Offset.Zero)
            }) {
                drawLayer(layer)
            }
        }

    val backdrop = Modifier.graphicsLayer { alpha = progress.segment(0f, 0.34f) }
    val details = Modifier.reveal(start = 0.28f, end = 0.86f)
    val controls = Modifier.reveal(start = 0.42f, end = 0.96f)

    private fun Modifier.reveal(start: Float, end: Float): Modifier = graphicsLayer {
        val amount = progress.segment(start, end)
        alpha = amount
        translationY = (1f - amount) * 12.dp.toPx()
    }
}

private fun Float.segment(start: Float, end: Float): Float {
    val t = ((this - start) / (end - start)).coerceIn(0f, 1f)
    return t * t * (3f - 2f * t)
}

/** Initial composition belongs to the sheet transition. Only a different queue item animates here. */
@Composable
internal fun Modifier.trackChangeMotion(queueItemId: String): Modifier {
    val progress = remember { Animatable(1f) }
    var previous by remember { mutableStateOf(queueItemId) }
    LaunchedEffect(queueItemId) {
        if (previous == queueItemId) return@LaunchedEffect
        previous = queueItemId
        progress.snapTo(0.45f)
        progress.animateTo(1f, XyMotion.fadeIn(XyMotion.Standard))
    }
    return graphicsLayer { revealContent(progress.value) }
}
