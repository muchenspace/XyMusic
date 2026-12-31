package com.xymusic.app.ui.theme

import androidx.compose.animation.core.CubicBezierEasing
import androidx.compose.animation.core.Easing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.LayoutDirection

object XyMotion {
    const val Instant = 0
    const val Fast = 150
    const val Quick = 210
    const val Standard = 300
    const val Selection = 340
    const val Emphasized = 380
    const val Slow = 460

    val EaseOutQuart: Easing = CubicBezierEasing(0.25f, 1f, 0.5f, 1f)
    val EaseInOutQuart: Easing = CubicBezierEasing(0.76f, 0f, 0.24f, 1f)
    val EaseOutBack: Easing = CubicBezierEasing(0.34f, 1.56f, 0.64f, 1f)
    val EaseOutExp: Easing = CubicBezierEasing(0.16f, 1f, 0.3f, 1f)
    val EmphasizedEasing: Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
    val PlayerExpansion: Easing = CubicBezierEasing(0.32f, 0.08f, 0.18f, 1f)
    val NavigationEasing: Easing = CubicBezierEasing(0.22f, 0.78f, 0.2f, 1f)

    val InteractiveSpring =
        spring<Float>(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessLow,
        )

    val SnapSpring =
        spring<Float>(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessMedium,
        )

    val SheetDismissSpring =
        spring<Float>(
            dampingRatio = 0.88f,
            stiffness = Spring.StiffnessMediumLow,
            // The sheet offset is a fraction of the viewport, not a pixel count.
            visibilityThreshold = 0.0001f,
        )

    val PillNavSpring =
        spring<Dp>(
            dampingRatio = Spring.DampingRatioMediumBouncy,
            stiffness = Spring.StiffnessMedium,
        )

    val PressIn = tween<Float>(durationMillis = 75, easing = EaseOutQuart)

    val PressSpring =
        spring<Float>(
            dampingRatio = 0.82f,
            stiffness = 650f,
        )

    fun snapTo() = tween<Float>(durationMillis = Emphasized, easing = EaseOutExp)

    fun fadeIn(duration: Int = Quick) = tween<Float>(durationMillis = duration, easing = EaseOutQuart)

    fun slideIn(duration: Int = Emphasized) = tween<Float>(durationMillis = duration, easing = EaseOutExp)

    val ShimmerSpec = tween<Float>(durationMillis = 1400, easing = EaseInOutQuart)
}

/** Peer tabs share a plane. Detail navigation moves along the reading direction. */
internal enum class RouteMotion {
    Peer,
    Forward,
    Back,
    ;

    private fun offset(width: Int, layout: LayoutDirection, entering: Boolean): Int {
        val direction = if (layout == LayoutDirection.Ltr) 1 else -1
        val distance = when (this) {
            Peer -> 0
            Forward -> if (entering) width / 10 else -width / 24
            Back -> if (entering) -width / 24 else width / 10
        }
        return distance * direction
    }

    fun enter(layout: LayoutDirection) = fadeIn(
        animationSpec = tween(XyMotion.Quick, easing = XyMotion.NavigationEasing),
    ).let { fade ->
        if (this == Peer) {
            fade
        } else {
            fade + slideInHorizontally(
                animationSpec = tween(XyMotion.Standard, easing = XyMotion.NavigationEasing),
                initialOffsetX = { width -> offset(width, layout, entering = true) },
            )
        }
    }

    fun exit(layout: LayoutDirection) = fadeOut(
        animationSpec = tween(XyMotion.Fast, easing = XyMotion.NavigationEasing),
    ).let { fade ->
        if (this == Peer) {
            fade
        } else {
            fade + slideOutHorizontally(
                animationSpec = tween(XyMotion.Quick, easing = XyMotion.NavigationEasing),
                targetOffsetX = { width -> offset(width, layout, entering = false) },
            )
        }
    }
}
