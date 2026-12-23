package com.xymusic.app.core.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextFieldDefaults
import androidx.compose.material3.SwitchColors
import androidx.compose.material3.SwitchDefaults
import androidx.compose.material3.TextFieldColors
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors

internal enum class GlassKind { Group, Panel, Control, Field, Selection, Floating }

/** Only dialogs and floating controls need elevation over the page. */
@Composable
internal fun Modifier.glassSurface(
    kind: GlassKind,
    shape: Shape = MaterialTheme.shapes.large,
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
    if (kind != GlassKind.Panel && kind != GlassKind.Floating) return clip(shape).background(base)
    val shade = Color.Black.copy(alpha = if (xy.isLight) 0.10f else 0.24f)
    return shadow(4.dp, shape, clip = false, ambientColor = shade, spotColor = shade)
        .clip(shape)
        .background(base)
        .border(0.5.dp, xy.floatingBorder, shape)
}

/** The mark moves in the draw phase and leaves the full tab available for touch. */
@Composable
internal fun TabIndicator(selectedIndex: Int, count: Int, modifier: Modifier = Modifier, vertical: Boolean = false) {
    if (selectedIndex !in 0 until count) return
    val position = animateFloatAsState(
        targetValue = selectedIndex.toFloat(),
        animationSpec = tween(XyMotion.Selection, easing = XyMotion.NavigationEasing),
        label = "tabIndicatorPosition",
    )
    val ink = MaterialTheme.colorScheme.onSurface
    Canvas(modifier) {
        val rtl = layoutDirection == LayoutDirection.Rtl
        val fraction = (position.value + 0.5f) / count
        val thickness = 2.5.dp.toPx()
        val length = 20.dp.toPx()
        val start = if (vertical) {
            Offset(if (rtl) size.width - thickness else 0f, fraction * size.height - length / 2)
        } else {
            Offset((if (rtl) 1f - fraction else fraction) * size.width - length / 2, size.height - thickness)
        }
        drawRoundRect(
            color = ink,
            topLeft = start,
            size = if (vertical) Size(thickness, length) else Size(length, thickness),
            cornerRadius = CornerRadius(thickness / 2),
        )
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
        focusedBorderColor = MaterialTheme.colorScheme.onSurfaceVariant,
        unfocusedBorderColor = Color.Transparent,
    )
}

@Composable
internal fun glassSwitchColors(): SwitchColors {
    val scheme = MaterialTheme.colorScheme
    return SwitchDefaults.colors(
        checkedTrackColor = scheme.onSurface,
        checkedThumbColor = scheme.surface,
        checkedBorderColor = Color.Transparent,
        uncheckedTrackColor = MaterialTheme.xyColors.glass.track,
        uncheckedThumbColor = Color.White,
        uncheckedBorderColor = MaterialTheme.xyColors.glass.edge,
    )
}
