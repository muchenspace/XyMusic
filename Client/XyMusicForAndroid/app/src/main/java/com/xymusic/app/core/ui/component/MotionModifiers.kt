package com.xymusic.app.core.ui.component

import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.interaction.collectIsPressedAsState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.GraphicsLayerScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.dp
import com.xymusic.app.ui.theme.XyMotion

internal fun GraphicsLayerScope.revealContent(progress: Float) {
    val remaining = 1f - progress
    alpha = progress
    translationY = 6.dp.toPx() * remaining
    scaleX = 1f - 0.03f * remaining
    scaleY = scaleX
}

@Composable
internal fun Modifier.dialogEntrance(): Modifier {
    val progress = remember { Animatable(0f) }
    LaunchedEffect(progress) { progress.animateTo(1f, XyMotion.fadeIn()) }
    return graphicsLayer { revealContent(progress.value) }
}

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
            animationSpec = if (pressed) XyMotion.PressIn else XyMotion.PressSpring,
            label = "xyPressScale",
        )
    return graphicsLayer {
        val current = scale.value
        scaleX = current
        scaleY = current
    }
}

/** A single live icon keeps one accessibility action even while the state changes rapidly. */
@Composable
internal fun <T : Any> Modifier.stateChangeScale(key: T): Modifier {
    val scale = remember { Animatable(1f) }
    val previous = remember { mutableStateOf(key) }
    LaunchedEffect(key) {
        if (previous.value == key) return@LaunchedEffect
        previous.value = key
        scale.animateTo(0.84f, animationSpec = XyMotion.PressIn)
        scale.animateTo(1f, animationSpec = XyMotion.PressSpring)
    }
    return graphicsLayer {
        scaleX = scale.value
        scaleY = scale.value
    }
}
