package com.xymusic.app.ui.theme

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Oklch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.domain.artwork.analyzeArtwork
import com.xymusic.app.domain.artwork.toOklch
import kotlin.math.PI
import kotlin.math.abs
import org.junit.Test

class AmbientColorToneTest {
    @Test
    fun singleHueUsesOnlyLightnessAndChromaForDepth() {
        val yellow = ArtworkPalette(ArtworkSwatch(Rgb(0xf5d547), 1.0))
        val stops = resolveAmbientBackdropStops(LightXyColors, yellow)
        assertThat(stops.secondaryGain).isEqualTo(0f)
        assertThat(stops.accentGain).isEqualTo(0f)
        assertThat(stops.glow.alpha).isEqualTo(0f)
        assertThat(stops.highlight.alpha).isEqualTo(0f)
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
    fun everyHueKeepsItsDirectionInBothThemesIncludingGold() {
        for (degree in 0 until 360 step 5) {
            val color = Oklch(0.68, 0.3, degree * PI / 180).toRgb()
            val palette = ArtworkPalette(ArtworkSwatch(color, 1.0))
            for (theme in listOf(LightXyColors, DarkXyColors)) {
                val tones = resolveAmbientBackdropStops(theme, palette)
                val foreground = if (theme.isLight) LightColors.onBackground else DarkColors.onBackground
                val source = color.toOklch()
                for (tone in listOf(tones.start, tones.movingPrimary, tones.movingAccent, tones.movingHighlight)) {
                    val mapped = Rgb(tone.toArgb() and 0xffffff).toOklch()
                    val delta = abs(mapped.hue - source.hue)
                    assertThat(minOf(delta, 2 * PI - delta) * 180 / PI).isAtMost(3.0)
                    assertThat(contrastRatio(foreground, tone)).isAtLeast(4.5f)
                }
            }
        }
    }

    @Test
    fun grayBackgroundKeepsItsAreaAndOnlyTheActualAccentIsRed() {
        for (count in listOf(1, 7, 8, 9, 25, 26, 30, 45)) {
            val pixels = IntArray(100) { if (it < count) 0xffe62e3d.toInt() else 0xff888888.toInt() }
            val palette = requireNotNull(analyzeArtwork(pixels, 10))
            val tones = resolveAmbientBackdropStops(DarkXyColors, palette)
            assertThat(tones.secondaryGain).isWithin(1e-6f).of(count * 0.02f)
            assertThat(tones.accentGain).isEqualTo(0f)
            assertThat(tones.movingPrimary.red).isEqualTo(tones.movingPrimary.green)
            assertThat(tones.movingAccent.red).isGreaterThan(tones.movingAccent.blue)
            assertThat(tones.glow.alpha).isWithin(0.003f).of(count * 0.018f)
            assertThat(resolveFloatingCapsuleSurface(LightXyColors, palette)).isEqualTo(LightXyColors.floatingSurface)
        }
    }

    @Test
    fun darkMutedPastelAndBlackAndWhiteCoversRemainRestrained() {
        fun bands(vararg blocks: Pair<Int, Int>): ArtworkPalette {
            val pixels = blocks.flatMap { (rgb, count) -> List(count) { rgb or 0xff000000.toInt() } }.toIntArray()
            return requireNotNull(analyzeArtwork(pixels, 10))
        }
        val mint = bands(
            0xa8e6dc to 26,
            0x9edfd5 to 24,
            0xb2ebe1 to 20,
            0xe8dfd3 to 12,
            0x2b3a42 to 10,
            0xa64b2a to 5,
            0xe5b293 to 3,
        )
        val navy = bands(0x1b2434 to 50, 0x141518 to 38, 0xe62e3d to 12)
        val lavender = bands(0xf8f8f8 to 73, 0xb89cc8 to 18, 0x39e639 to 9)
        val portrait = bands(0x121214 to 50, 0xececee to 42, 0xd92638 to 5, 0xd8a488 to 3)
        val azure = bands(0x1e1f22 to 37, 0x8f867d to 35, 0x1d74e6 to 28)
        assertThat(navy.dominant.color.blue).isGreaterThan(navy.dominant.color.red)
        assertThat(lavender.secondary?.color).isEqualTo(Rgb(0xb89cc8))
        assertThat(azure.accent).isEqualTo(ArtworkSwatch(Rgb(0x1d74e6), 0.28))
        assertThat(resolveFloatingCapsuleSurface(LightXyColors, portrait)).isEqualTo(LightXyColors.floatingSurface)
        assertThat(mint.dominant.weight).isAtLeast(0.7)
        val stops = resolveAmbientBackdropStops(DarkXyColors, mint)
        val capsule = resolveFloatingCapsuleSurface(DarkXyColors, mint)
        assertThat(capsule.green).isGreaterThan(capsule.red)
        assertThat(stops.start.green).isAtLeast(0.24f)
        for (tone in listOf(stops.start, stops.center, stops.end)) {
            assertThat(tone.green).isGreaterThan(tone.red)
            assertThat(contrastRatio(DarkColors.onBackground, tone)).isAtLeast(7f)
        }
        val subtle = Rgb(0xebeedf)
        val backdrop = resolveAmbientBackdropStops(DarkXyColors, ArtworkPalette(ArtworkSwatch(subtle, 1.0)))
        val mapped = Rgb(backdrop.movingPrimary.toArgb() and 0xffffff).toOklch()
        assertThat(mapped.chroma).isAtMost(subtle.toOklch().chroma + 0.002)
    }

    @Test
    fun dualToneAndMonochromeKeepTheirOwnRoles() {
        val dual = IntArray(100) { if (it < 65) 0xffe5533d.toInt() else 0xff2563eb.toInt() }
        val palette = requireNotNull(analyzeArtwork(dual, 10))
        assertThat(palette.dominant.color).isEqualTo(Rgb(0xe5533d))
        assertThat(palette.secondary?.color).isEqualTo(Rgb(0x2563eb))
        assertThat(palette.accent).isNull()
        val mono = ArtworkPalette(ArtworkSwatch(Rgb(0x888888), 1.0))
        assertThat(resolveFloatingCapsuleSurface(LightXyColors, mono)).isEqualTo(LightXyColors.floatingSurface)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val fg = foreground.luminance()
        val bg = background.luminance()
        return (maxOf(fg, bg) + 0.05f) / (minOf(fg, bg) + 0.05f)
    }
}
