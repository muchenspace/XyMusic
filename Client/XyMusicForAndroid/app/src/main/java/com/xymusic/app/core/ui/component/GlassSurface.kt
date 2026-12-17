package com.xymusic.app.core.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.widthIn
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

internal enum class GlassKind { Group, Panel, Control, Field, Selection, Floating }

/** Lists share a single sheet. Only independent floating surfaces cast a shadow. */
@Composable
internal fun Modifier.glassSurface(
    kind: GlassKind = GlassKind.Group,
    shape: Shape = MaterialTheme.shapes.extraLarge,
    tint: Color = Color.Unspecified,
): Modifier {
    val xy = MaterialTheme.xyColors
    val glass = xy.glass
    val base = if (tint != Color.Unspecified) {
        tint
    } else {
        when (kind) {
            GlassKind.Group -> glass.group
            GlassKind.Panel -> glass.panel
            GlassKind.Control -> glass.control
            GlassKind.Field -> glass.field
            GlassKind.Selection -> glass.selection
            GlassKind.Floating -> xy.floatingSurface
        }
    }
    val raised = kind == GlassKind.Panel || kind == GlassKind.Floating
    val shapeLayer = clip(shape).background(base)
    if (kind == GlassKind.Field || kind == GlassKind.Control || kind == GlassKind.Selection) {
        return shapeLayer
    }
    val edge = if (raised) xy.floatingBorder else glass.edge.copy(alpha = glass.edge.alpha * 0.42f)
    val rim = remember(edge, glass.highlight, raised) {
        val top = if (raised) glass.highlight else edge
        Brush.linearGradient(
            0f to top,
            0.28f to edge,
            0.75f to edge,
            1f to edge,
        )
    }
    val sheen = remember(kind, glass.highlight) {
        val strength = if (kind == GlassKind.Group) 0.04f else 0.10f
        val highlight = glass.highlight
        Brush.linearGradient(
            0f to highlight.copy(alpha = highlight.alpha * strength),
            0.58f to highlight.copy(alpha = 0f),
        )
    }
    val surface = if (raised) {
        val shade = Color.Black.copy(alpha = if (xy.isLight) 0.12f else 0.30f)
        shadow(8.dp, shape, clip = false, ambientColor = shade, spotColor = shade).clip(shape).background(base)
    } else {
        shapeLayer
    }
    return surface.background(sheen).border(0.5.dp, rim, shape)
}

/** Selection on independently sized list rows never fades the row's content. */
@Composable
internal fun Modifier.glassSelection(
    selected: Boolean,
    shape: Shape = MaterialTheme.shapes.medium,
): Modifier {
    val fill = MaterialTheme.xyColors.glass.selection
    val opacity = animateFloatAsState(
        targetValue = if (selected) 1f else 0f,
        animationSpec = tween(XyMotion.Fast, easing = XyMotion.NavigationEasing),
        label = "rowSelection",
    )
    return clip(shape).drawWithCache {
        val outline = shape.createOutline(size, layoutDirection, this)
        onDrawBehind {
            if (opacity.value > 0f) drawOutline(outline, color = fill, alpha = opacity.value)
        }
    }
}

/** Place behind equally sized destinations. Move the highlight without measuring the row per frame. */
@Composable
internal fun GlassSelectionTrack(
    selectedIndex: Int,
    count: Int,
    modifier: Modifier = Modifier,
    vertical: Boolean = false,
    maxIndicatorWidth: Dp? = null,
    shape: Shape = MaterialTheme.shapes.medium,
) {
    if (selectedIndex !in 0 until count) return
    val position = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(XyMotion.Selection, easing = XyMotion.NavigationEasing),
        label = "glassSelectionPosition",
    )
    val direction = if (LocalLayoutDirection.current == LayoutDirection.Rtl) -1f else 1f
    Box(modifier) {
        Box(
            Modifier
                .fillMaxWidth(if (vertical) 1f else 1f / count)
                .fillMaxHeight(if (vertical) 1f / count else 1f)
                .graphicsLayer {
                    translationX = if (vertical) 0f else direction * position.value * size.width
                    translationY = if (vertical) position.value * size.height else 0f
                },
            contentAlignment = Alignment.Center,
        ) {
            val bounds = if (maxIndicatorWidth == null) Modifier else Modifier.widthIn(max = maxIndicatorWidth)
            Box(bounds.fillMaxWidth().fillMaxHeight().glassSurface(GlassKind.Selection, shape))
        }
    }
}

@Composable
internal fun glassButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
    containerColor = MaterialTheme.colorScheme.onSurface,
    contentColor = MaterialTheme.colorScheme.surface,
)

@Composable
internal fun glassFieldColors(): TextFieldColors {
    val glass = MaterialTheme.xyColors.glass
    return OutlinedTextFieldDefaults.colors(
        focusedContainerColor = glass.field,
        unfocusedContainerColor = glass.field,
        disabledContainerColor = glass.field,
        errorContainerColor = glass.field,
        focusedBorderColor = MaterialTheme.colorScheme.primary,
        unfocusedBorderColor = glass.edge,
    )
}

@Composable
internal fun glassSwitchColors(): SwitchColors {
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedTrackColor = if (scheme.primary.luminance() > 0.45f) {
            scheme.primary.copy(alpha = 0.72f)
        } else {
            scheme.primary
        },
        checkedThumbColor = Color.White,
        checkedBorderColor = Color.Transparent,
        uncheckedTrackColor = MaterialTheme.xyColors.glass.track,
        uncheckedThumbColor = Color.White,
        uncheckedBorderColor = MaterialTheme.xyColors.glass.edge,
    )
}
