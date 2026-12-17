package com.xymusic.app.core.ui.component

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Slider
import androidx.compose.material3.SliderDefaults
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.Fill
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import com.xymusic.app.ui.theme.xyColors

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun XySlider(
    value: Float,
    onValueChange: (Float) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    valueRange: ClosedFloatingPointRange<Float> = 0f..1f,
    steps: Int = 0,
    onValueChangeFinished: (() -> Unit)? = null,
    compact: Boolean = false,
    thumbSize: Float = 14f,
    trackHeight: Float = 4f,
    activeColor: Color = Color.Unspecified,
    inactiveColor: Color = Color.Unspecified,
    visualValue: State<Float>? = null,
) {
    val resolvedActive = if (activeColor == Color.Unspecified) MaterialTheme.colorScheme.primary else activeColor
    val glass = MaterialTheme.xyColors.glass
    val resolvedInactive = if (inactiveColor == Color.Unspecified) glass.track else inactiveColor
    val thumbColor = if (enabled) resolvedActive else resolvedActive.copy(alpha = 0.38f)
    val range = valueRange.endInclusive - valueRange.start
    val interactionSource = remember(compact) { MutableInteractionSource() }
    val strokeWidth = with(LocalDensity.current) { 0.75.dp.toPx() }
    val thumbBorder = remember(strokeWidth) { Stroke(strokeWidth) }
    Slider(
        value = value.coerceIn(valueRange.start, valueRange.endInclusive),
        onValueChange = onValueChange,
        modifier = modifier.fillMaxWidth(),
        enabled = enabled,
        valueRange = valueRange,
        steps = steps,
        onValueChangeFinished = onValueChangeFinished,
        interactionSource = interactionSource,
        colors =
        SliderDefaults.colors(
            thumbColor = resolvedActive,
            activeTrackColor = resolvedActive,
            inactiveTrackColor = resolvedInactive,
            activeTickColor = resolvedActive,
            inactiveTickColor = resolvedInactive,
        ),
        thumb = {
            val footprint = Modifier.size(thumbSize.dp)
            // Material keeps the hit target, keyboard handling and progress semantics.
            // Playback draws its thumb at subpixel precision alongside the filled track.
            if (visualValue != null) {
                Box(footprint)
            } else {
                Box(
                    footprint
                        .background(thumbColor, CircleShape)
                        .border(0.75.dp, glass.highlight, CircleShape),
                )
            }
        },
        track = {
            Box(modifier = Modifier.height((trackHeight + 8).dp)) {
                Canvas(
                    modifier =
                    Modifier
                        .align(Alignment.Center)
                        .fillMaxWidth()
                        .height(trackHeight.dp),
                ) {
                    val trackWidth = size.width
                    val resolvedTrackHeight = size.height
                    val cornerRadius = resolvedTrackHeight / 2
                    drawRoundRect(
                        color = resolvedInactive,
                        topLeft = Offset.Zero,
                        size = Size(trackWidth, resolvedTrackHeight),
                        cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                        style = Fill,
                    )
                    val renderedValue = visualValue?.value ?: value
                    val fraction =
                        if (range > 0f) {
                            ((renderedValue - valueRange.start) / range).coerceIn(0f, 1f)
                        } else {
                            0f
                        }
                    val progressWidth = trackWidth * fraction
                    val fromRight = visualValue != null && layoutDirection == LayoutDirection.Rtl
                    val thumbX = if (fromRight) trackWidth - progressWidth else progressWidth
                    if (progressWidth > 0f) {
                        drawRoundRect(
                            color = thumbColor,
                            topLeft = if (fromRight) Offset(thumbX, 0f) else Offset.Zero,
                            size = Size(progressWidth, resolvedTrackHeight),
                            cornerRadius = CornerRadius(cornerRadius, cornerRadius),
                            style = Fill,
                        )
                    }
                    if (visualValue != null) {
                        val center = Offset(thumbX, size.height / 2f)
                        val radius = thumbSize.dp.toPx() / 2f
                        drawCircle(thumbColor, radius, center)
                        drawCircle(
                            color = glass.highlight,
                            radius = (radius - strokeWidth / 2f).coerceAtLeast(0f),
                            center = center,
                            style = thumbBorder,
                        )
                    }
                }
            }
        },
    )
}
