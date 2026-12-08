package com.xymusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AmbientColorToneTest {
    @Test
    fun analogousBackdropStopsSeparateMonochromeCoverIntoVisibleMultiToneAurora() {
        val yellowCover = Color(0xFFF5D547)
        val stops =
            resolveAmbientBackdropStops(
                themeColors = LightXyColors,
                primary = yellowCover,
                secondary = yellowCover,
                highlight = yellowCover,
            )

        assertThat(stops.start).isNotEqualTo(stops.center)
        assertThat(stops.center).isNotEqualTo(stops.highlight)
        assertThat(stops.center.red).isAtLeast(stops.center.green)
        assertThat(stops.end.luminance()).isGreaterThan(stops.start.luminance())
        listOf(stops.start, stops.center, stops.highlight, stops.end).forEach { stop ->
            assertThat(contrastRatio(LightColors.onBackground, stop)).isAtLeast(10f)
        }
    }

    @Test
    fun editorialOverlayToneGuaranteesCrispWhiteTextContrastForAllCoverTypes() {
        val sampleCovers =
            listOf(
                Color(0xFF0B0B0D) to Color(0xFF1A1A1E),
                Color(0xFFFFFFFF) to Color(0xFFECECEC),
                Color(0xFF1D4ED8) to Color(0xFF0EA5E9),
                Color(0xFFFACC15) to Color(0xFFF97316),
            )

        sampleCovers.forEach { (primary, secondary) ->
            val tone = resolveEditorialOverlayTone(primary, secondary)
            assertThat(contrastRatio(Color.White, tone.scrimBottom)).isAtLeast(12f)
            assertThat(contrastRatio(Color.White, tone.scrimMid)).isAtLeast(7f)
        }
    }

    @Test
    fun editorialOverlayTonePreservesCoverHueForChromaticAlbums() {
        val blueTone = resolveEditorialOverlayTone(Color(0xFF1D4ED8), Color(0xFF0EA5E9))
        val warmTone = resolveEditorialOverlayTone(Color(0xFFE11D48), Color(0xFFF97316))

        assertThat(blueTone.scrimMid.blue).isGreaterThan(blueTone.scrimMid.red)
        assertThat(warmTone.scrimMid.red).isGreaterThan(warmTone.scrimMid.blue)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val fg = foreground.luminance()
        val bg = background.luminance()
        return (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
    }
}
