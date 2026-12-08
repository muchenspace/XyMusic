package com.xymusic.app.feature.player.presentation

import androidx.compose.runtime.Immutable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.ui.theme.AmbientBackdropPath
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

internal data class PlayerBackdropColors(val start: Color, val center: Color, val highlight: Color, val end: Color)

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
): PlayerBackdropColors {
    val stops =
        resolveAmbientBackdropStops(
            themeColors = themeColors,
            primary = ambientPalette.primary,
            secondary = ambientPalette.secondary,
            highlight = ambientPalette.highlight,
        )
    return PlayerBackdropColors(
        start = stops.start,
        center = stops.center,
        highlight = stops.highlight,
        end = stops.end,
    )
}

internal fun resolvePlayerArtworkShadowTint(themeColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color =
    resolveAmbientArtworkShadow(themeColors = themeColors, primary = ambientPalette?.primary)

internal fun resolveMiniBarCapsuleSurface(themeColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color =
    resolveFloatingCapsuleSurface(
        themeColors = themeColors,
        primary = ambientPalette?.primary,
        highlight = ambientPalette?.highlight,
        secondary = ambientPalette?.secondary,
    )
