package com.xymusic.app.feature.player.presentation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.ui.theme.AmbientBackdropPath
import com.xymusic.app.ui.theme.AmbientBackdropStops
import com.xymusic.app.ui.theme.DefaultAmbientBackdropPath
import com.xymusic.app.ui.theme.XyColors
import com.xymusic.app.ui.theme.createAmbientBackdropPath
import com.xymusic.app.ui.theme.resolveAmbientArtworkShadow
import com.xymusic.app.ui.theme.resolveAmbientBackdropStops
import com.xymusic.app.ui.theme.resolveFloatingCapsuleSurface
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin

@Immutable
internal data class AmbientGradientEndpoints(val start: Offset, val end: Offset)

internal class PlayerBackdropPathTracker(
    private val createPath: (Float?) -> AmbientBackdropPath = ::createAmbientBackdropPath,
) {
    private var currentTrackKey: String? = null
    private var lastAssignedAngleDeg: Float? = null
    private var activePath: AmbientBackdropPath = DefaultAmbientBackdropPath

    @Synchronized
    fun resolveForTrack(trackKey: String?): AmbientBackdropPath {
        if (trackKey.isNullOrBlank()) {
            currentTrackKey = null
            return activePath
        }
        if (trackKey != currentTrackKey) {
            val next = createPath(lastAssignedAngleDeg)
            currentTrackKey = trackKey
            lastAssignedAngleDeg = next.angleDeg
            activePath = next
        }
        return activePath
    }
}

internal const val AMBIENT_FLOW_CYCLE_SECONDS = 60f

@Immutable
internal data class AmbientFlowPhases(val p1: Float, val p2: Float, val p3: Float, val p4: Float)

@Immutable
internal data class AmbientFlowMotion(
    val orb0X: Float,
    val orb0Y: Float,
    val orb0Radius: Float,
    val orb1X: Float,
    val orb1Y: Float,
    val orb1Radius: Float,
    val orb2X: Float,
    val orb2Y: Float,
    val orb2Radius: Float,
    val orb3X: Float,
    val orb3Y: Float,
    val orb3Radius: Float,
)

private const val AMBIENT_FLOW_BASE_OMEGA = (2.0 * PI / AMBIENT_FLOW_CYCLE_SECONDS).toFloat()

/** Matches Windows `computeAmbientFlowPhases`: 4 multiplies, zero trig, wrapping seamlessly every 60s. */
internal fun computeAmbientFlowPhases(seconds: Float): AmbientFlowPhases {
    val wrapped = if (!seconds.isFinite()) {
        0f
    } else {
        ((seconds % AMBIENT_FLOW_CYCLE_SECONDS) + AMBIENT_FLOW_CYCLE_SECONDS) % AMBIENT_FLOW_CYCLE_SECONDS
    }
    return AmbientFlowPhases(
        p1 = wrapped * (AMBIENT_FLOW_BASE_OMEGA * 12f),
        p2 = wrapped * (AMBIENT_FLOW_BASE_OMEGA * 9f),
        p3 = wrapped * (AMBIENT_FLOW_BASE_OMEGA * 7f),
        p4 = wrapped * (AMBIENT_FLOW_BASE_OMEGA * 5f),
    )
}

/** CPU orb trajectories for the API <33 and software ShaderMatrix fallback renderer only. */
internal fun computeAmbientFlowOrbs(seconds: Float): AmbientFlowMotion {
    val (p1, p2, p3, p4) = computeAmbientFlowPhases(seconds)
    return AmbientFlowMotion(
        orb0X = -0.32f * cos(p1 + 0.3f) - 0.18f * sin(p3),
        orb0Y = 0.28f * sin(p2) + 0.14f * cos(p4),
        orb0Radius = 0.56f + 0.08f * sin(p3),
        orb1X = 0.34f * sin(p2 - 0.7f) + 0.16f * cos(p1),
        orb1Y = -0.26f * cos(p3 + 0.5f) + 0.16f * sin(p4),
        orb1Radius = 0.54f + 0.08f * cos(p4),
        orb2X = 0.30f * cos(p3 + 1.8f) - 0.18f * sin(p1),
        orb2Y = 0.26f * sin(p4 - 0.9f) - 0.14f * cos(p2),
        orb2Radius = 0.50f + 0.07f * sin(p1 + 1.0f),
        orb3X = -0.28f * sin(p4 + 1.2f) + 0.20f * cos(p2),
        orb3Y = -0.24f * cos(p1 + 2.1f) - 0.12f * sin(p3),
        orb3Radius = 0.58f + 0.09f * cos(p2 + 0.5f),
    )
}

internal fun resolveAmbientLinearGradientEndpoints(
    width: Float,
    height: Float,
    angleDeg: Float,
): AmbientGradientEndpoints {
    val rad = angleDeg * (PI / 180.0)
    val dirX = sin(rad).toFloat()
    val dirY = (-cos(rad)).toFloat()
    val halfSpan = 0.5f * (abs(dirX) * width + abs(dirY) * height)
    val centerX = width * 0.5f
    val centerY = height * 0.5f
    return AmbientGradientEndpoints(
        start = Offset(centerX - dirX * halfSpan, centerY - dirY * halfSpan),
        end = Offset(centerX + dirX * halfSpan, centerY + dirY * halfSpan),
    )
}

internal fun shortestBackdropAngleDelta(fromDeg: Float, toDeg: Float): Float {
    val diff = ((toDeg - fromDeg) % 360f + 540f) % 360f - 180f
    return if (diff == -180f) 180f else diff
}

internal fun resolvePlayerBackdropColors(
    themeColors: XyColors,
    ambientPalette: ArtworkAmbientPalette,
): AmbientBackdropStops = resolveAmbientBackdropStops(
    themeColors = themeColors,
    primary = ambientPalette.primary,
    secondary = ambientPalette.secondary,
    highlight = ambientPalette.highlight,
)

internal fun resolvePlayerArtworkShadowTint(themeColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color =
    resolveAmbientArtworkShadow(themeColors = themeColors, primary = ambientPalette?.primary)

internal fun resolveMiniBarCapsuleSurface(themeColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color =
    resolveFloatingCapsuleSurface(
        themeColors = themeColors,
        primary = ambientPalette?.primary,
        highlight = ambientPalette?.highlight,
        secondary = ambientPalette?.secondary,
    )
