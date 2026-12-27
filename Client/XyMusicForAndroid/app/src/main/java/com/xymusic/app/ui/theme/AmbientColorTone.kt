package com.xymusic.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.Oklch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.domain.artwork.toOklch
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlin.random.Random

@Immutable
data class AmbientBackdropStops(
    val start: Color,
    val center: Color,
    val highlight: Color,
    val end: Color,
    val movingPrimary: Color,
    val movingAccent: Color,
    val movingHighlight: Color,
    val glow: Color,
    val secondaryGain: Float,
    val accentGain: Float,
)

@Immutable
data class AmbientBackdropPath(
    val angleDeg: Float,
    val orb1XFraction: Float,
    val orb1YFraction: Float,
    val orb2XFraction: Float,
    val orb2YFraction: Float,
)

val DefaultAmbientBackdropPath =
    AmbientBackdropPath(
        angleDeg = 145f,
        orb1XFraction = 0.20f,
        orb1YFraction = 0.22f,
        orb2XFraction = 0.78f,
        orb2YFraction = 0.26f,
    )

@Immutable
data class EditorialOverlayTone(val scrimMid: Color, val scrimBottom: Color)

private fun Oklch.tone(level: Double, scale: Double, limit: Double): Color {
    val chromaScale = ((chroma - 0.006) / 0.01).coerceIn(0.0, 1.0)
    val color = Oklch(level, minOf(limit, chroma * scale * chromaScale), hue).toRgb()
    return Color(color.packed or 0xff000000.toInt())
}

fun resolveAmbientBackdropStops(themeColors: XyColors, palette: ArtworkPalette): AmbientBackdropStops {
    val light = themeColors.isLight
    val main = palette.dominant.color.toOklch()
    val second = palette.secondary?.color?.toOklch() ?: main
    val third = palette.accent?.color?.toOklch() ?: main
    val secondaryWeight = palette.secondary?.weight ?: 0.0
    val accentWeight = palette.accent?.weight ?: 0.0
    val glow = if (light) second.tone(0.865, 0.8, 0.11) else second.tone(0.42, 0.86, 0.125)
    val highlight = if (light) third.tone(0.875, 0.72, 0.095) else third.tone(0.355, 0.78, 0.112)
    return AmbientBackdropStops(
        start = if (light) main.tone(0.865, 0.8, 0.11) else main.tone(0.42, 0.86, 0.125),
        center = if (light) main.tone(0.915, 0.46, 0.056) else main.tone(0.245, 0.58, 0.08),
        end = if (light) main.tone(0.965, 0.22, 0.022) else main.tone(0.115, 0.26, 0.028),
        glow = glow.copy(alpha = (1.8 * secondaryWeight).toFloat()),
        highlight = highlight.copy(alpha = (2.7 * accentWeight).toFloat()),
        movingPrimary = if (light) main.tone(0.71, 1.0, 0.22) else main.tone(0.49, 1.0, 0.23),
        movingAccent = if (light) second.tone(0.76, 0.95, 0.21) else second.tone(0.41, 0.95, 0.22),
        movingHighlight = if (light) third.tone(0.86, 0.85, 0.16) else third.tone(0.51, 0.85, 0.19),
        secondaryGain = (2 * secondaryWeight / (1 - accentWeight)).toFloat(),
        accentGain = (3 * accentWeight).toFloat(),
    )
}

/**
 * Use the same hue as the backdrop, with independent lightness for each UI role.
 * Navigation labels also sit directly on the most saturated end of the gradient.
 */
internal class MainBackdropTones(palette: ArtworkPalette, private val isLight: Boolean) {
    private val anchor = palette.dominant.color.toOklch()

    private fun tone(light: Float, dark: Float, scale: Float, maxChroma: Float): Color =
        anchor.tone((if (isLight) light else dark).toDouble(), scale.toDouble(), maxChroma.toDouble())

    val foreground = tone(light = 0.19f, dark = 0.985f, scale = 0.08f, maxChroma = 0.010f)
    val mutedForeground = tone(light = 0.43f, dark = 0.86f, scale = 0.18f, maxChroma = 0.028f)
    val surface = tone(light = 0.985f, dark = 0.16f, scale = 0.11f, maxChroma = 0.016f)
    val lowest = tone(light = 0.995f, dark = 0.12f, scale = 0.08f, maxChroma = 0.010f)
    val low = tone(light = 0.965f, dark = 0.235f, scale = 0.23f, maxChroma = 0.035f)
    val medium = tone(light = 0.94f, dark = 0.275f, scale = 0.26f, maxChroma = 0.040f)
    val high = tone(light = 0.91f, dark = 0.315f, scale = 0.29f, maxChroma = 0.045f)
    val highest = tone(light = 0.85f, dark = 0.395f, scale = 0.30f, maxChroma = 0.050f)
    val outline = tone(light = 0.555f, dark = 0.68f, scale = 0.24f, maxChroma = 0.036f)
    val divider = tone(light = 0.81f, dark = 0.415f, scale = 0.24f, maxChroma = 0.040f)
}

/**
 * Generates an organic randomized gradient path whose accent orbs stay anchored on the colorful
 * `start` hemisphere while keeping the opposite `end` pole clean and unobstructed. When
 * `previousAngleDeg` is provided, the new axis rotates by 85..275 deg so every track switch
 * produces a visibly fresh gradient sweep.
 */
fun createAmbientBackdropPath(
    previousAngleDeg: Float? = null,
    random: () -> Float = { Random.nextFloat() },
): AmbientBackdropPath {
    fun sample(): Float = random().let { if (it.isFinite()) it.coerceIn(0f, 0.999999f) else 0f }

    val angleDeg =
        if (previousAngleDeg != null && previousAngleDeg.isFinite()) {
            (((previousAngleDeg + 85f + sample() * 190f) % 360f + 360f) % 360f).roundToInt().toFloat() % 360f
        } else {
            (sample() * 360f).roundToInt().toFloat() % 360f
        }

    fun placeOnStartSide(deg: Float, minRadius: Float, maxRadius: Float): Pair<Float, Float> {
        val rad = deg * (PI / 180.0)
        val radius = minRadius + sample() * (maxRadius - minRadius)
        val x = (0.5f - sin(rad).toFloat() * radius).coerceIn(0.08f, 0.92f)
        val y = (0.5f + cos(rad).toFloat() * radius).coerceIn(0.10f, 0.90f)
        return x to y
    }

    val primaryDeg = angleDeg + (sample() * 36f - 18f)
    val sideSign = if (sample() < 0.5f) -1f else 1f
    val companionDeg = angleDeg + sideSign * (52f + sample() * 18f)

    val (orb1X, orb1Y) = placeOnStartSide(primaryDeg, 0.32f, 0.44f)
    val (orb2X, orb2Y) = placeOnStartSide(companionDeg, 0.30f, 0.42f)

    return AmbientBackdropPath(
        angleDeg = angleDeg,
        orb1XFraction = orb1X,
        orb1YFraction = orb1Y,
        orb2XFraction = orb2X,
        orb2YFraction = orb2Y,
    )
}

fun resolveAmbientArtworkShadow(themeColors: XyColors, palette: ArtworkPalette?): Color {
    val anchor = palette?.dominant?.color?.toOklch() ?: return Color.Unspecified
    return anchor.tone(if (themeColors.isLight) 0.44 else 0.36, 0.85, 0.14)
        .copy(alpha = if (themeColors.isLight) 0.46f else 0.52f)
}

fun resolveFloatingCapsuleSurface(themeColors: XyColors, palette: ArtworkPalette?): Color {
    val base = themeColors.floatingSurface
    val anchor = palette?.dominant?.color?.toOklch() ?: return base
    if (anchor.chroma < 0.006) return base
    val tint = if (themeColors.isLight) anchor.tone(0.942, 0.28, 0.036) else anchor.tone(0.245, 0.34, 0.044)
    return tint.copy(alpha = base.alpha)
}

fun resolveEditorialOverlayTone(primary: Color?, secondary: Color?): EditorialOverlayTone {
    val anchor = listOfNotNull(primary, secondary)
        .map { Rgb(it.toArgb() and 0xffffff).toOklch() }
        .firstOrNull { it.chroma >= 0.018 }
        ?: return EditorialOverlayTone(Color(0xff1f2229), Color(0xff0e1015))
    return EditorialOverlayTone(anchor.tone(0.25, 0.55, 0.072), anchor.tone(0.145, 0.48, 0.056))
}
