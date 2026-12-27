package com.xymusic.app.feature.player.presentation

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.domain.artwork.analyzeArtwork
import com.xymusic.app.ui.theme.DarkColors
import com.xymusic.app.ui.theme.DarkXyColors
import com.xymusic.app.ui.theme.LightColors
import com.xymusic.app.ui.theme.LightXyColors
import com.xymusic.app.ui.theme.createAmbientBackdropPath
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.sin
import org.junit.Test

class PlayerBackdropTest {
    @Test
    fun dynamicLightsKeepTextReadableAndGrayscaleCoversNeutral() {
        val samples = listOf(Color.Gray, Color.Red, Color.Green, Color.Blue, Color.Yellow, Color.Magenta, Color.Cyan)
        for (sample in samples) {
            val palette = testPalette(sample)
            for (theme in listOf(LightXyColors, DarkXyColors)) {
                val backdrop = resolvePlayerBackdropColors(theme, palette)
                val foreground = if (theme.isLight) LightColors.onBackground else DarkColors.onBackground
                for (light in listOf(backdrop.movingPrimary, backdrop.movingAccent, backdrop.movingHighlight)) {
                    assertThat(contrastRatio(foreground, light)).isAtLeast(4.5f)
                    assertThat(light).isNotEqualTo(backdrop.start)
                    if (sample == Color.Gray) {
                        assertThat(light.red).isWithin(0.005f).of(light.green)
                        assertThat(light.blue).isWithin(0.005f).of(light.green)
                    }
                }
            }
        }
    }

    @Test
    fun lightBackdropStaysLuminousAndHighContrastEvenForDarkArtwork() {
        val darkArtwork =
            testPalette(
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
            testPalette(
                primary = Color(0xFFD93B5E),
                secondary = Color(0xFFE07A5F),
                highlight = Color(0xFFF2CC8F),
            )
        val coolArtwork =
            testPalette(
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
            testPalette(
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
            testPalette(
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
            testPalette(
                primary = Color(0xFF0A0A0B),
                secondary = Color(0xFF161618),
                highlight = Color(0xFF28282B),
            )
        val blueArtwork =
            testPalette(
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
    fun miniBarCapsuleReflectsTheVisibleSubjectInsideAWhiteFrame() {
        val pixels = IntArray(64 * 64) { i ->
            if (i / 64 in 16..47 && i % 64 in 16..47) 0xffe13452.toInt() else 0xfff4f4f5.toInt()
        }
        val whiteBorderedRedArtwork = requireNotNull(analyzeArtwork(pixels, 64))
        val capsule = resolveMiniBarCapsuleSurface(LightXyColors, whiteBorderedRedArtwork)

        assertThat(capsule.red - capsule.blue).isAtLeast(0.04f)
        assertThat(contrastRatio(LightColors.onBackground, capsule)).isAtLeast(12f)
    }

    @Test
    fun randomizedBackdropPathRotatesByAtLeast85DegreesAndKeepsOrbsOnStartHemisphere() {
        val first = createAmbientBackdropPath(previousAngleDeg = null) { 0.15f }
        val second = createAmbientBackdropPath(previousAngleDeg = first.angleDeg) { 0.25f }

        assertThat(abs(shortestBackdropAngleDelta(first.angleDeg, second.angleDeg))).isAtLeast(85f)
        listOf(first, second).forEach { path ->
            assertThat(path.angleDeg).isAtLeast(0f)
            assertThat(path.angleDeg).isLessThan(360f)
            val rad = path.angleDeg * (PI / 180.0)
            val startDirX = (-sin(rad)).toFloat()
            val startDirY = cos(rad).toFloat()
            listOf(
                path.orb1XFraction to path.orb1YFraction,
                path.orb2XFraction to path.orb2YFraction,
            ).forEach { (x, y) ->
                assertThat(x).isAtLeast(0.08f)
                assertThat(x).isAtMost(0.92f)
                assertThat(y).isAtLeast(0.10f)
                assertThat(y).isAtMost(0.90f)
                assertThat((x - 0.5f) * startDirX + (y - 0.5f) * startDirY).isGreaterThan(0f)
            }
        }
    }

    @Test
    fun linearGradientEndpointsMatchCardinalAnglesAndShortestDeltaAvoidsLongSpin() {
        val bottomToTop = resolveAmbientLinearGradientEndpoints(width = 400f, height = 800f, angleDeg = 0f)
        assertThat(bottomToTop.start.x).isWithin(0.01f).of(200f)
        assertThat(bottomToTop.start.y).isWithin(0.01f).of(800f)
        assertThat(bottomToTop.end.x).isWithin(0.01f).of(200f)
        assertThat(bottomToTop.end.y).isWithin(0.01f).of(0f)

        val leftToRight = resolveAmbientLinearGradientEndpoints(width = 400f, height = 800f, angleDeg = 90f)
        assertThat(leftToRight.start.x).isWithin(0.01f).of(0f)
        assertThat(leftToRight.start.y).isWithin(0.01f).of(400f)
        assertThat(leftToRight.end.x).isWithin(0.01f).of(400f)
        assertThat(leftToRight.end.y).isWithin(0.01f).of(400f)

        assertThat(shortestBackdropAngleDelta(350f, 20f)).isWithin(0.01f).of(30f)
        assertThat(shortestBackdropAngleDelta(20f, 350f)).isWithin(0.01f).of(-30f)
        assertThat(shortestBackdropAngleDelta(1000f, 20f)).isWithin(0.01f).of(100f)
    }

    @Test
    fun backdropPathTrackerReRandomizesOnlyWhenTrackChanges() {
        val generatedAngles = mutableListOf<Float?>()
        val tracker =
            PlayerBackdropPathTracker { previous ->
                generatedAngles += previous
                createAmbientBackdropPath(previous) { 0.25f }
            }

        val first = tracker.resolveForTrack("queue-1")
        assertThat(tracker.resolveForTrack("queue-1")).isEqualTo(first)
        assertThat(generatedAngles).containsExactly(null)

        val second = tracker.resolveForTrack("queue-2")
        assertThat(second).isNotEqualTo(first)
        assertThat(abs(shortestBackdropAngleDelta(first.angleDeg, second.angleDeg))).isAtLeast(85f)
        assertThat(generatedAngles).containsExactly(null, first.angleDeg).inOrder()

        // Clearing current track preserves last angle memory and assigns a fresh rotated path on next track.
        tracker.resolveForTrack(null)
        val third = tracker.resolveForTrack("queue-1")
        assertThat(third).isNotEqualTo(second)
        assertThat(abs(shortestBackdropAngleDelta(second.angleDeg, third.angleDeg))).isAtLeast(85f)
    }

    private fun contrastRatio(foreground: Color, background: Color): Float {
        val fg = foreground.luminance()
        val bg = background.luminance()
        val lighter = maxOf(fg, bg)
        val darker = minOf(fg, bg)
        return (lighter + 0.05f) / (darker + 0.05f)
    }
}

internal fun testPalette(primary: Color, secondary: Color? = null, highlight: Color? = null): ArtworkPalette {
    fun swatch(color: Color, weight: Double) = ArtworkSwatch(Rgb(color.toArgb() and 0xffffff), weight)
    return if (secondary != null && highlight != null) {
        ArtworkPalette(swatch(primary, 0.4), swatch(secondary, 0.32), swatch(highlight, 0.28))
    } else {
        ArtworkPalette(swatch(primary, 1.0))
    }
}
