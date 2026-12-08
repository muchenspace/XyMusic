package com.xymusic.app.feature.player.presentation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.ui.theme.DarkColors
import com.xymusic.app.ui.theme.DarkXyColors
import com.xymusic.app.ui.theme.LightColors
import com.xymusic.app.ui.theme.LightXyColors
import org.junit.Test

class PlayerBackdropTest {
    @Test
    fun lightBackdropStaysLuminousAndHighContrastEvenForDarkArtwork() {
        val darkArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFF140D0A),
                secondary = Color(0xFF0A1018),
                highlight = Color(0xFF21171D),
            )

        val backdrop = resolvePlayerBackdropColors(LightXyColors, darkArtwork)
        val stops = listOf(backdrop.start, backdrop.center, backdrop.highlight, backdrop.end)

        stops.forEach { stop ->
            assertThat(stop.luminance()).isAtLeast(0.60f)
            assertThat(contrastRatio(LightColors.onBackground, stop)).isAtLeast(10f)
        }
        assertThat(backdrop.end.luminance()).isGreaterThan(backdrop.start.luminance())
    }

    @Test
    fun lightBackdropPreservesArtworkChromaticDirectionAcrossHues() {
        val warmArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFFD93B5E),
                secondary = Color(0xFFE07A5F),
                highlight = Color(0xFFF2CC8F),
            )
        val coolArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFF1E6BD6),
                secondary = Color(0xFF2A9D8F),
                highlight = Color(0xFF72C8E8),
            )

        val warmBackdrop = resolvePlayerBackdropColors(LightXyColors, warmArtwork)
        val coolBackdrop = resolvePlayerBackdropColors(LightXyColors, coolArtwork)

        assertThat(warmBackdrop.start.red).isGreaterThan(warmBackdrop.start.blue)
        assertThat(coolBackdrop.start.blue).isGreaterThan(coolBackdrop.start.red)
        assertThat(warmBackdrop.start.luminance()).isAtLeast(0.58f)
        assertThat(coolBackdrop.start.luminance()).isAtLeast(0.58f)
    }

    @Test
    fun darkBackdropStaysDeepAndHighContrastEvenForBrightArtwork() {
        val brightArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFFFFEE58),
                secondary = Color(0xFF80DEEA),
                highlight = Color(0xFFFFFFFF),
            )

        val backdrop = resolvePlayerBackdropColors(DarkXyColors, brightArtwork)
        val stops = listOf(backdrop.start, backdrop.center, backdrop.highlight, backdrop.end)

        stops.forEach { stop ->
            assertThat(stop.luminance()).isAtMost(0.12f)
            assertThat(contrastRatio(DarkColors.onBackground, stop)).isAtLeast(7f)
        }
        assertThat(backdrop.start.luminance()).isGreaterThan(backdrop.end.luminance())
    }

    @Test
    fun artworkShadowTintAdaptsToThemeAndFallsBackWhenAbsent() {
        val artwork =
            ArtworkAmbientPalette(
                primary = Color(0xFF2D6CDF),
                secondary = Color(0xFF45A29E),
                highlight = Color(0xFF90CAF9),
            )

        assertThat(resolvePlayerArtworkShadowTint(LightXyColors, null)).isEqualTo(Color.Unspecified)
        assertThat(resolvePlayerArtworkShadowTint(DarkXyColors, null)).isEqualTo(Color.Unspecified)

        val lightShadow = resolvePlayerArtworkShadowTint(LightXyColors, artwork)
        val darkShadow = resolvePlayerArtworkShadowTint(DarkXyColors, artwork)

        assertThat(lightShadow.alpha).isGreaterThan(0f)
        assertThat(lightShadow.alpha).isLessThan(1f)
        assertThat(lightShadow.blue).isGreaterThan(lightShadow.red)
        assertThat(darkShadow.alpha).isGreaterThan(0f)
        assertThat(darkShadow.alpha).isLessThan(1f)
    }

    @Test
    fun miniBarCapsuleStaysCrispWhiteForDarkOrAchromaticArtworkInLightMode() {
        val blackArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFF0A0A0B),
                secondary = Color(0xFF161618),
                highlight = Color(0xFF28282B),
            )
        val blueArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFF1E6BD6),
                secondary = Color(0xFF2A9D8F),
                highlight = Color(0xFF72C8E8),
            )

        assertThat(resolveMiniBarCapsuleSurface(LightXyColors, null)).isEqualTo(LightXyColors.floatingSurface)
        assertThat(resolveMiniBarCapsuleSurface(LightXyColors, blackArtwork)).isEqualTo(LightXyColors.floatingSurface)

        val tintedLight = resolveMiniBarCapsuleSurface(LightXyColors, blueArtwork)
        assertThat(tintedLight.luminance()).isAtLeast(0.74f)
        assertThat(contrastRatio(LightColors.onBackground, tintedLight)).isAtLeast(12f)
        assertThat(tintedLight.blue - tintedLight.red).isAtLeast(0.05f)
    }

    @Test
    fun miniBarCapsuleUsesSecondaryColorWhenPrimaryAndHighlightAreNeutral() {
        val whiteBorderedRedArtwork =
            ArtworkAmbientPalette(
                primary = Color(0xFFF4F4F5),
                secondary = Color(0xFFE13452),
                highlight = Color(0xFFE9E9EB),
            )

        val capsule = resolveMiniBarCapsuleSurface(LightXyColors, whiteBorderedRedArtwork)

        assertThat(capsule.red - capsule.blue).isAtLeast(0.04f)
        assertThat(contrastRatio(LightColors.onBackground, capsule)).isAtLeast(12f)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val fg = foreground.luminance()
        val bg = background.luminance()
        val lighter = maxOf(fg, bg)
        val darker = minOf(fg, bg)
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}
