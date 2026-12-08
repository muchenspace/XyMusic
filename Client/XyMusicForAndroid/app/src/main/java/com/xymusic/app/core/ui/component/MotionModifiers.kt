package com.xymusic.app.core.ui.component

import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import com.xymusic.app.ui.theme.XyMotion

/**
 * Applies a tactile spring compression driven by [interactionSource] entirely in the draw layer
 * so interactive surfaces stay responsive without recomposing their child subtrees.
 */
@Composable
fun Modifier.pressScale(interactionSource: InteractionSource, pressedScale: Float = 0.96f): Modifier {
    val pressed by interactionSource.collectIsPressedAsState()
    val scale =
        animateFloatAsState(
            targetValue = if (pressed) pressedScale else 1f,
            animationSpec = XyMotion.PressSpring,
            label = "xyPressScale",
        )
    return graphicsLayer {
        val current = scale.value
        scaleX = current
        scaleY = current
    }
}
