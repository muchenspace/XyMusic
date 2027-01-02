package com.xymusic.app.app.navigation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.draggable
import androidx.compose.foundation.gestures.rememberDraggableState
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.hideFromAccessibility
import androidx.compose.ui.unit.dp
import com.xymusic.app.feature.player.presentation.LocalHandoffTransition
import com.xymusic.app.feature.player.presentation.LocalPlayerExpansion
import com.xymusic.app.feature.player.presentation.PlaybackHandoffTransition
import com.xymusic.app.feature.player.presentation.PlayerDismissTarget
import com.xymusic.app.feature.player.presentation.PlayerExpansionMotion
import com.xymusic.app.feature.player.presentation.playerDismissDurationMillis
import com.xymusic.app.feature.player.presentation.playerDismissEasing
import com.xymusic.app.feature.player.presentation.resolvePlayerDismissTarget
import com.xymusic.app.feature.player.presentation.updatePlayerDismissOffset
import com.xymusic.app.ui.theme.XyMotion
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.launch

// Keep the library measured for a drag back, but give the overlay sole ownership
// of gestures and accessibility until its exit has finished.
internal fun Modifier.behindPlayer(covered: Boolean): Modifier {
    if (!covered) return this
    return clearAndSetSemantics { hideFromAccessibility() }
        .pointerInput(Unit) {
            awaitPointerEventScope {
                while (true) {
                    val event = awaitPointerEvent(PointerEventPass.Initial)
                    event.changes.forEach { it.consume() }
                }
            }
        }
}

internal object PlayerTransitionTestTags {
    const val Surface = "player_transition_surface"
}

private enum class PlayerOverlayPhase {
    Hidden,
    Entering,
    Visible,
    Exiting,
}

internal data class PlayerOverlayMetrics(
    val dismissTargetOffset: Float,
    val dismissThreshold: Float,
    val dismissVelocityThreshold: Float,
)

/**
 * One normalized offset keeps the sheet, artwork and mini player together through
 * drags, interrupted transitions and changes to the viewport height.
 */
@Stable
internal class PlayerOverlayMotion(initialVisible: Boolean) {
    private val offset = Animatable(if (initialVisible) 0f else 1f)
    private var phase by mutableStateOf(
        if (initialVisible) PlayerOverlayPhase.Visible else PlayerOverlayPhase.Hidden,
    )
    private var dragOffset by mutableFloatStateOf(0f)
    private var isDragging by mutableStateOf(false)
    private var dismissRequested by mutableStateOf(false)
    val expansion = PlayerExpansionMotion { 1f - currentOffset() }

    val shouldCompose: Boolean
        get() = phase != PlayerOverlayPhase.Hidden

    // Read in the draw phase so a covered background stops observing the animation clock.
    val coversContent: Boolean
        get() = phase == PlayerOverlayPhase.Visible && !isDragging && offset.value == 0f

    val dragEnabled: Boolean
        get() = !dismissRequested && phase != PlayerOverlayPhase.Exiting

    val startDragImmediately: Boolean
        get() = offset.isRunning

    suspend fun updateVisibility(visible: Boolean, metrics: PlayerOverlayMetrics, fromCapsule: Boolean = false) {
        when {
            visible && fromCapsule -> {
                // The capsule owns the reveal. The player must already be at its
                // resting position when its cover reports the destination.
                offset.snapTo(0f)
                dismissRequested = false
                phase = PlayerOverlayPhase.Visible
            }
            visible && (phase == PlayerOverlayPhase.Hidden || phase == PlayerOverlayPhase.Exiting) -> enter()
            !visible && phase != PlayerOverlayPhase.Hidden && phase != PlayerOverlayPhase.Exiting -> {
                exitToHidden(metrics)
            }
        }
    }

    fun requestDismiss(
        scope: CoroutineScope,
        metrics: PlayerOverlayMetrics,
        releaseVelocity: Float,
        onDismissRequest: () -> Unit,
    ) {
        if (dismissRequested || phase == PlayerOverlayPhase.Exiting) return

        val startingOffset = currentOffset()
        dismissRequested = true
        phase = PlayerOverlayPhase.Exiting
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Cancels an in-flight entry before the parent updates visibility.
            offset.snapTo(startingOffset)
            isDragging = false
            onDismissRequest()
            animateExit(metrics, releaseVelocity)
        }
    }

    fun dragBy(dragDelta: Float, metrics: PlayerOverlayMetrics) {
        if (!dragEnabled || !isDragging) return
        dragOffset =
            updatePlayerDismissOffset(
                currentOffsetPx = dragOffset * metrics.dismissTargetOffset,
                dragDeltaPx = dragDelta,
                maxOffsetPx = metrics.dismissTargetOffset,
            ) / metrics.dismissTargetOffset
    }

    fun startDrag(scope: CoroutineScope) {
        dragOffset = currentOffset()
        isDragging = true
        scope.launch(start = CoroutineStart.UNDISPATCHED) { offset.stop() }
    }

    fun stopDrag(
        scope: CoroutineScope,
        metrics: PlayerOverlayMetrics,
        releaseVelocity: Float,
        onDismissRequest: () -> Unit,
    ) {
        if (!dragEnabled) return
        when (
            resolvePlayerDismissTarget(
                offsetPx = dragOffset * metrics.dismissTargetOffset,
                releaseVelocityPxPerSecond = releaseVelocity,
                distanceThresholdPx = metrics.dismissThreshold,
                velocityThresholdPxPerSecond = metrics.dismissVelocityThreshold,
            )
        ) {
            PlayerDismissTarget.Dismiss ->
                requestDismiss(
                    scope = scope,
                    metrics = metrics,
                    releaseVelocity = releaseVelocity,
                    onDismissRequest = onDismissRequest,
                )

            PlayerDismissTarget.Restore -> restore(scope, releaseVelocity / metrics.dismissTargetOffset)
        }
    }

    private suspend fun enter() {
        dismissRequested = false
        phase = PlayerOverlayPhase.Entering
        offset.animateTo(0f, tween(XyMotion.Emphasized, easing = XyMotion.PlayerExpansion))
        phase = PlayerOverlayPhase.Visible
    }

    private suspend fun exitToHidden(metrics: PlayerOverlayMetrics) {
        val startingOffset = currentOffset()
        isDragging = false
        phase = PlayerOverlayPhase.Exiting
        offset.snapTo(startingOffset)
        animateExit(metrics, 0f)
    }

    private suspend fun animateExit(metrics: PlayerOverlayMetrics, velocity: Float) {
        val height = metrics.dismissTargetOffset
        val duration = playerDismissDurationMillis(offset.value * height, height, velocity)
        val easing = playerDismissEasing((1f - offset.value) * height, velocity, duration)
        offset.animateTo(1f, tween(duration, easing = easing))
        phase = PlayerOverlayPhase.Hidden
        dismissRequested = false
    }

    private fun restore(scope: CoroutineScope, releaseVelocity: Float) {
        val startingOffset = dragOffset
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            offset.snapTo(startingOffset)
            isDragging = false
            offset.animateTo(
                targetValue = 0f,
                animationSpec = XyMotion.SheetDismissSpring,
                initialVelocity = releaseVelocity,
            )
            phase = PlayerOverlayPhase.Visible
        }
    }

    private fun currentOffset(): Float = if (isDragging) dragOffset else offset.value.coerceIn(0f, 1f)
}

@Composable
internal fun PlayerTransitionOverlay(
    motion: PlayerOverlayMotion,
    visible: Boolean,
    onDismissRequest: () -> Unit,
    modifier: Modifier = Modifier,
    handoff: PlaybackHandoffTransition? = null,
    content: @Composable (
        onDismiss: () -> Unit,
        dismissGestureModifier: Modifier,
    ) -> Unit,
) {
    // Hidden navigation pages have no overlay to measure or animate.
    if (!visible && handoff == null && !motion.shouldCompose) return
    val density = LocalDensity.current
    val scope = rememberCoroutineScope()

    val expansion = motion.expansion.takeIf { handoff == null }
    val viewport = modifier.fillMaxSize()
    val surfaceModifier = expansion?.run { viewport.surface() } ?: viewport
    BoxWithConstraints(modifier = surfaceModifier) {
        val dismissTargetOffset = with(density) { maxHeight.toPx() }.coerceAtLeast(1f)
        val metrics = remember(dismissTargetOffset, density) {
            PlayerOverlayMetrics(
                dismissTargetOffset = dismissTargetOffset,
                dismissThreshold = minOf(with(density) { 180.dp.toPx() }, dismissTargetOffset),
                dismissVelocityThreshold = with(density) { 1_000.dp.toPx() },
            )
        }

        LaunchedEffect(visible, handoff) {
            motion.updateVisibility(visible = visible, metrics = metrics, fromCapsule = handoff != null)
        }

        val showPlayer = visible || motion.shouldCompose
        val surfaceColor = MaterialTheme.colorScheme.surface
        val reveal = remember(handoff, surfaceColor, showPlayer) {
            handoff?.run { Modifier.surface(surfaceColor, showPlayer) } ?: Modifier
        }
        val dragState = rememberDraggableState { dragDelta -> motion.dragBy(dragDelta, metrics) }
        val dragModifier =
            Modifier.draggable(
                state = dragState,
                orientation = Orientation.Vertical,
                enabled = handoff == null && motion.dragEnabled,
                startDragImmediately = motion.startDragImmediately,
                onDragStarted = { motion.startDrag(scope) },
                onDragStopped = { releaseVelocity ->
                    motion.stopDrag(
                        scope = scope,
                        metrics = metrics,
                        releaseVelocity = releaseVelocity,
                        onDismissRequest = onDismissRequest,
                    )
                },
            )
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .graphicsLayer {
                    translationY = if (expansion != null) (1f - expansion.progress) * size.height else 0f
                }
                .then(reveal)
                .testTag(PlayerTransitionTestTags.Surface),
        ) {
            if (!showPlayer) {
                // Premeasure only the viewport. Until a tap, the hidden
                // surface must neither own back navigation nor draw pixels.
                BackHandler(enabled = handoff?.capturedScale != null, onBack = onDismissRequest)
                return@Box
            }
            CompositionLocalProvider(
                LocalHandoffTransition provides handoff,
                LocalPlayerExpansion provides expansion,
            ) {
                // The transition records a reference to this live layer.
                // Its children can update without rebuilding the reveal.
                val page = if (handoff != null) Modifier.graphicsLayer() else Modifier
                Box(Modifier.fillMaxSize().then(page)) {
                    content(
                        {
                            motion.requestDismiss(
                                scope = scope,
                                metrics = metrics,
                                releaseVelocity = 0f,
                                onDismissRequest = onDismissRequest,
                            )
                        },
                        dragModifier,
                    )
                }
            }
        }
    }
}
