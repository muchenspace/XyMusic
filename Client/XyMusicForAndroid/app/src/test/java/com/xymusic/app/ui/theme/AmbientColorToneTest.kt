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

    @Test
    fun perceptualPalettePrioritizesChromaticSubjectOverLargeWhiteOrBlackBackground() {
        val whiteBorderedCover =
            listOf(
                ColorSwatchSample(Color(0xFFF6F6F6), population = 800),
                ColorSwatchSample(Color(0xFFE86A28), population = 180),
                ColorSwatchSample(Color(0xFF222224), population = 20),
            )
        val darkBackgroundCover =
            listOf(
                ColorSwatchSample(Color(0xFF0E1014), population = 820),
                ColorSwatchSample(Color(0xFF1EA8E0), population = 160),
                ColorSwatchSample(Color(0xFF2B2D32), population = 20),
            )

        val warmSelected = requireNotNull(selectPerceptualAmbientPalette(whiteBorderedCover))
        val coolSelected = requireNotNull(selectPerceptualAmbientPalette(darkBackgroundCover))

        assertThat(warmSelected.primary).isEqualTo(Color(0xFFE86A28))
        assertThat(coolSelected.primary).isEqualTo(Color(0xFF1EA8E0))
    }

    @Test
    fun perceptualPalettePicksDistinctSecondaryAndKeepsMonochromeNeutral() {
        val dualTone =
            listOf(
                ColorSwatchSample(Color(0xFFE5533D), population = 450),
                ColorSwatchSample(Color(0xFF2563EB), population = 300),
                ColorSwatchSample(Color(0xFFECECEC), population = 250),
            )
        val monochrome =
            listOf(
                ColorSwatchSample(Color(0xFF121214), population = 600),
                ColorSwatchSample(Color(0xFF88888C), population = 250),
                ColorSwatchSample(Color(0xFFF2F2F4), population = 150),
            )

        val dualSelected = requireNotNull(selectPerceptualAmbientPalette(dualTone))
        val monoSelected = requireNotNull(selectPerceptualAmbientPalette(monochrome))
        val monoCapsule =
            resolveFloatingCapsuleSurface(
                themeColors = LightXyColors,
                primary = monoSelected.primary,
                highlight = monoSelected.highlight,
                secondary = monoSelected.secondary,
            )

        assertThat(listOf(dualSelected.primary, dualSelected.secondary))
            .containsExactly(Color(0xFFE5533D), Color(0xFF2563EB))
        assertThat(monoCapsule).isEqualTo(LightXyColors.floatingSurface)
    }

    @Test
    fun dominantPastelCoverIsNotHijackedBySmallVividContrastingAccent() {
        val pastelMintWithSmallOrangeHair =
            listOf(
                ColorSwatchSample(Color(0xFFA8E6DC), population = 260),
                ColorSwatchSample(Color(0xFF9EDFD5), population = 240),
                ColorSwatchSample(Color(0xFFB2EBE1), population = 200),
                ColorSwatchSample(Color(0xFFE8DFD3), population = 120),
                ColorSwatchSample(Color(0xFF2B3A42), population = 100),
                ColorSwatchSample(Color(0xFFA64B2A), population = 50),
                ColorSwatchSample(Color(0xFFE5B293), population = 30),
            )

        val selected = requireNotNull(selectPerceptualAmbientPalette(pastelMintWithSmallOrangeHair))
        val darkStops =
            resolveAmbientBackdropStops(
                themeColors = DarkXyColors,
                primary = selected.primary,
                secondary = selected.secondary,
                highlight = selected.highlight,
            )
        val darkCapsule =
            resolveFloatingCapsuleSurface(
                themeColors = DarkXyColors,
                primary = selected.primary,
                highlight = selected.highlight,
                secondary = selected.secondary,
            )

        assertThat(selected.primary.green).isGreaterThan(selected.primary.red)
        assertThat(selected.secondary.green).isGreaterThan(selected.secondary.red)
        listOf(darkStops.start, darkStops.center, darkStops.highlight, darkStops.end).forEach { stop ->
            assertThat(stop.green).isGreaterThan(stop.red)
            assertThat(contrastRatio(DarkColors.onBackground, stop)).isAtLeast(7f)
        }
        assertThat(darkStops.start.green).isAtLeast(0.24f)
        assertThat(darkCapsule.green).isGreaterThan(darkCapsule.red)
    }

    @Test
    fun additiveScoringBalancesAreaDominanceWithComparableAreaVibrancyAndMonochromeGuard() {
        val darkMutedNavyWithSmallRedLogo =
            listOf(
                ColorSwatchSample(Color(0xFF1B2434), population = 500),
                ColorSwatchSample(Color(0xFF141518), population = 380),
                ColorSwatchSample(Color(0xFFE62E3D), population = 120),
            )
        val whiteBorderLavenderWithNeonSticker =
            listOf(
                ColorSwatchSample(Color(0xFFF8F8F8), population = 730),
                ColorSwatchSample(Color(0xFFB89CC8), population = 180),
                ColorSwatchSample(Color(0xFF39E639), population = 90),
            )
        val monochromePortraitWithSmallRose =
            listOf(
                ColorSwatchSample(Color(0xFF121214), population = 500),
                ColorSwatchSample(Color(0xFFECECEE), population = 420),
                ColorSwatchSample(Color(0xFFD92638), population = 50),
                ColorSwatchSample(Color(0xFFD8A488), population = 30),
            )
        val muddyWallWithComparableAzureSubject =
            listOf(
                ColorSwatchSample(Color(0xFF1E1F22), population = 370),
                ColorSwatchSample(Color(0xFF8F867D), population = 350),
                ColorSwatchSample(Color(0xFF1D74E6), population = 280),
            )

        val navySelected = requireNotNull(selectPerceptualAmbientPalette(darkMutedNavyWithSmallRedLogo))
        val lavenderSelected = requireNotNull(selectPerceptualAmbientPalette(whiteBorderLavenderWithNeonSticker))
        val monoSelected = requireNotNull(selectPerceptualAmbientPalette(monochromePortraitWithSmallRose))
        val azureSelected = requireNotNull(selectPerceptualAmbientPalette(muddyWallWithComparableAzureSubject))

        assertThat(navySelected.primary.blue).isGreaterThan(navySelected.primary.red)
        assertThat(lavenderSelected.primary.blue).isGreaterThan(lavenderSelected.primary.green)
        assertThat(
            resolveFloatingCapsuleSurface(
                themeColors = LightXyColors,
                primary = monoSelected.primary,
                highlight = monoSelected.highlight,
                secondary = monoSelected.secondary,
            ),
        ).isEqualTo(LightXyColors.floatingSurface)
        assertThat(azureSelected.primary).isEqualTo(Color(0xFF1D74E6))
    }

    @Test
    fun ambientBackdropPromotesChromaticSecondaryWhenPrimaryIsNeutral() {
        val stops =
            resolveAmbientBackdropStops(
                themeColors = LightXyColors,
                primary = Color(0xFFF4F4F5),
                secondary = Color(0xFFD93B5E),
                highlight = Color(0xFFECECED),
            )

        assertThat(stops.start.red).isGreaterThan(stops.start.blue)
        assertThat(contrastRatio(LightColors.onBackground, stops.start)).isAtLeast(10f)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val fg = foreground.luminance()
        val bg = background.luminance()
        return (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
    }
}
