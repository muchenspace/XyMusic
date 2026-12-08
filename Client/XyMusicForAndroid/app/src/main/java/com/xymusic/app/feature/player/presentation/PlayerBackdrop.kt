package com.xymusic.app.feature.player.presentation

import androidx.compose.ui.graphics.Color
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.ui.theme.XyColors
import com.xymusic.app.ui.theme.resolveAmbientArtworkShadow
import com.xymusic.app.ui.theme.resolveAmbientBackdropStops
import com.xymusic.app.ui.theme.resolveFloatingCapsuleSurface

internal data class PlayerBackdropColors(val start: Color, val center: Color, val highlight: Color, val end: Color)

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
