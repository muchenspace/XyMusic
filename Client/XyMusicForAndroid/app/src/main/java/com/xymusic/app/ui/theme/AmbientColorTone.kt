package com.xymusic.app.ui.theme

import androidx.compose.runtime.Immutable
import androidx.compose.ui.graphics.Color
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

@Immutable
data class AmbientBackdropStops(val start: Color, val center: Color, val highlight: Color, val end: Color)

@Immutable
data class EditorialOverlayTone(val scrimMid: Color, val scrimBottom: Color)

/**
 * Derives perceptually balanced full-screen player backdrop stops in OKLCH space with automatic
 * analogous hue separation so light and dark backdrops show rich living aurora depth while keeping
 * text contrast comfortably above WCAG AAA.
 */
fun resolveAmbientBackdropStops(
    themeColors: XyColors,
    primary: Color,
    secondary: Color,
    highlight: Color,
): AmbientBackdropStops {
    val primaryOklch = primary.toOklch()
    val secondaryOklch = harmonizeAnalogousHue(primaryOklch, secondary.toOklch(), ANALOGOUS_SECONDARY_SHIFT_RAD)
    val highlightOklch = harmonizeAnalogousHue(primaryOklch, highlight.toOklch(), ANALOGOUS_HIGHLIGHT_SHIFT_RAD)
    return if (themeColors.isLight) {
        AmbientBackdropStops(
            start = mapOklchStop(primaryOklch, LIGHT_BACKDROP_START),
            center = mapOklchStop(secondaryOklch, LIGHT_BACKDROP_CENTER),
            highlight = mapOklchStop(highlightOklch, LIGHT_BACKDROP_HIGHLIGHT),
            end = mapOklchStop(secondaryOklch, LIGHT_BACKDROP_END),
        )
    } else {
        AmbientBackdropStops(
            start = mapOklchStop(primaryOklch, DARK_BACKDROP_START),
            center = mapOklchStop(secondaryOklch, DARK_BACKDROP_CENTER),
            highlight = mapOklchStop(highlightOklch, DARK_BACKDROP_HIGHLIGHT),
            end = mapOklchStop(secondaryOklch, DARK_BACKDROP_END),
        )
    }
}

fun resolveAmbientArtworkShadow(themeColors: XyColors, primary: Color?): Color {
    if (primary == null) return Color.Unspecified
    val oklch = primary.toOklch()
    val chroma = minOf(oklch.chroma * SHADOW_CHROMA_SCALE, SHADOW_MAX_CHROMA)
    val lightness = if (themeColors.isLight) LIGHT_SHADOW_LIGHTNESS else DARK_SHADOW_LIGHTNESS
    return oklchToColor(lightness = lightness, chroma = chroma, hue = oklch.hue)
        .copy(alpha = if (themeColors.isLight) LIGHT_SHADOW_ALPHA else DARK_SHADOW_ALPHA)
}

/**
 * Keeps dark and achromatic artwork crisp white in light mode instead of muddying the floating
 * mini player capsule, while giving chromatic covers an airy luminous wash.
 */
fun resolveFloatingCapsuleSurface(themeColors: XyColors, primary: Color?, highlight: Color?): Color {
    val base = themeColors.floatingSurface
    val chosen = mostChromaticOklch(primary, highlight) ?: return base
    if (chosen.chroma < CAPSULE_CHROMATIC_THRESHOLD) return base
    val tinted =
        if (themeColors.isLight) {
            oklchToColor(
                lightness = CAPSULE_LIGHT_LIGHTNESS,
                chroma = minOf(chosen.chroma * CAPSULE_LIGHT_CHROMA_SCALE, CAPSULE_LIGHT_MAX_CHROMA),
                hue = chosen.hue,
            )
        } else {
            oklchToColor(
                lightness = CAPSULE_DARK_LIGHTNESS,
                chroma = minOf(chosen.chroma * CAPSULE_DARK_CHROMA_SCALE, CAPSULE_DARK_MAX_CHROMA),
                hue = chosen.hue,
            )
        }
    return tinted.copy(alpha = base.alpha)
}

/**
 * Derives a deep cover-harmonized bottom gradient scrim for full-bleed editorial album cards so
 * white typography always achieves crisp readability while preserving each cover's color mood.
 */
fun resolveEditorialOverlayTone(primary: Color?, secondary: Color?): EditorialOverlayTone {
    val chosen = mostChromaticOklch(primary, secondary)
    if (chosen == null || chosen.chroma < OVERLAY_CHROMATIC_THRESHOLD) {
        return NEUTRAL_EDITORIAL_OVERLAY
    }
    return EditorialOverlayTone(
        scrimMid =
        oklchToColor(
            lightness = OVERLAY_MID_LIGHTNESS,
            chroma = minOf(chosen.chroma * OVERLAY_MID_CHROMA_SCALE, OVERLAY_MID_MAX_CHROMA),
            hue = chosen.hue,
        ),
        scrimBottom =
        oklchToColor(
            lightness = OVERLAY_BOTTOM_LIGHTNESS,
            chroma = minOf(chosen.chroma * OVERLAY_BOTTOM_CHROMA_SCALE, OVERLAY_BOTTOM_MAX_CHROMA),
            hue = chosen.hue,
        ),
    )
}

private fun harmonizeAnalogousHue(anchor: OklchColor, candidate: OklchColor, fallbackShiftRad: Float): OklchColor {
    if (anchor.chroma < ACHROMATIC_CHROMA_THRESHOLD && candidate.chroma < ACHROMATIC_CHROMA_THRESHOLD) {
        return candidate
    }
    val delta = shortestHueDeltaRad(anchor.hue, candidate.hue)
    val needsSeparation = abs(delta) < MIN_HUE_SEPARATION_RAD || candidate.chroma < ACHROMATIC_CHROMA_THRESHOLD
    if (!needsSeparation) return candidate
    // Avoid shifting yellow-gold covers toward chartreuse-green; rotate them toward warm peach-apricot.
    val normalizedHue = ((anchor.hue % TWO_PI) + TWO_PI) % TWO_PI
    val directionAdjustedShift =
        if (normalizedHue in YELLOW_ZONE_MIN_RAD..YELLOW_ZONE_MAX_RAD && fallbackShiftRad > 0f) {
            -fallbackShiftRad * 0.85f
        } else {
            fallbackShiftRad
        }
    return OklchColor(
        lightness = candidate.lightness,
        chroma = maxOf(candidate.chroma, anchor.chroma * 0.85f),
        hue = anchor.hue + directionAdjustedShift,
    )
}

private fun shortestHueDeltaRad(from: Float, to: Float): Float {
    var diff = (to - from) % (2.0 * PI).toFloat()
    if (diff > PI.toFloat()) diff -= (2.0 * PI).toFloat()
    if (diff < -PI.toFloat()) diff += (2.0 * PI).toFloat()
    return diff
}

private fun mostChromaticOklch(first: Color?, second: Color?): OklchColor? {
    val firstOklch = first?.toOklch()
    val secondOklch = second?.toOklch()
    return when {
        firstOklch == null -> secondOklch
        secondOklch == null -> firstOklch
        secondOklch.chroma > firstOklch.chroma -> secondOklch
        else -> firstOklch
    }
}

private fun mapOklchStop(oklch: OklchColor, stop: OklchToneStop): Color {
    val chroma =
        if (oklch.chroma < ACHROMATIC_CHROMA_THRESHOLD) {
            0f
        } else {
            minOf(oklch.chroma * stop.chromaScale, stop.maxChroma)
        }
    return oklchToColor(
        lightness = stop.lightness,
        chroma = chroma,
        hue = oklch.hue,
    )
}

private data class OklchColor(val lightness: Float, val chroma: Float, val hue: Float)

private data class OklchToneStop(val lightness: Float, val chromaScale: Float, val maxChroma: Float)

private fun Color.toOklch(): OklchColor {
    val r = srgbToLinear(red)
    val g = srgbToLinear(green)
    val b = srgbToLinear(blue)
    val l = cbrt((0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b).coerceAtLeast(0.0))
    val m = cbrt((0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b).coerceAtLeast(0.0))
    val s = cbrt((0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b).coerceAtLeast(0.0))
    val lightness = (0.2104542553 * l + 0.7936177850 * m - 0.0040720468 * s).toFloat()
    val a = (1.9779984951 * l - 2.4285922050 * m + 0.4505937099 * s).toFloat()
    val okB = (0.0259040371 * l + 0.7827717662 * m - 0.8086757660 * s).toFloat()
    return OklchColor(
        lightness = lightness.coerceIn(0f, 1f),
        chroma = hypot(a, okB),
        hue = atan2(okB, a),
    )
}

private fun oklchToColor(lightness: Float, chroma: Float, hue: Float): Color {
    val a = chroma * cos(hue)
    val b = chroma * sin(hue)
    val lCube = (lightness + 0.3963377774f * a + 0.2158037573f * b).let { it * it * it }
    val mCube = (lightness - 0.1055613458f * a - 0.0638541728f * b).let { it * it * it }
    val sCube = (lightness - 0.0894841775f * a - 1.2914855480f * b).let { it * it * it }
    val linearR = (+4.0767416621f * lCube - 3.3077115913f * mCube + 0.2309699292f * sCube).coerceIn(0f, 1f)
    val linearG = (-1.2684380046f * lCube + 2.6097574011f * mCube - 0.3413193965f * sCube).coerceIn(0f, 1f)
    val linearB = (-0.0041960863f * lCube - 0.7034186147f * mCube + 1.7076147010f * sCube).coerceIn(0f, 1f)
    return Color(
        red = linearToSrgb(linearR),
        green = linearToSrgb(linearG),
        blue = linearToSrgb(linearB),
        alpha = 1f,
    )
}

private fun srgbToLinear(channel: Float): Double {
    val clamped = channel.coerceIn(0f, 1f).toDouble()
    return if (clamped <= 0.04045) {
        clamped / 12.92
    } else {
        ((clamped + 0.055) / 1.055).pow(2.4)
    }
}

private fun linearToSrgb(channel: Float): Float {
    val clamped = channel.coerceIn(0f, 1f).toDouble()
    val encoded =
        if (clamped <= 0.0031308) {
            12.92 * clamped
        } else {
            1.055 * clamped.pow(1.0 / 2.4) - 0.055
        }
    return encoded.toFloat().coerceIn(0f, 1f)
}

private const val ACHROMATIC_CHROMA_THRESHOLD = 0.012f
private const val CAPSULE_CHROMATIC_THRESHOLD = 0.04f
private const val OVERLAY_CHROMATIC_THRESHOLD = 0.025f
private const val MIN_HUE_SEPARATION_RAD = 0.45f
private const val ANALOGOUS_SECONDARY_SHIFT_RAD = 0.68f
private const val ANALOGOUS_HIGHLIGHT_SHIFT_RAD = -0.56f
private const val TWO_PI = (2.0 * PI).toFloat()
private const val YELLOW_ZONE_MIN_RAD = 1.15f
private const val YELLOW_ZONE_MAX_RAD = 2.25f

private const val CAPSULE_LIGHT_LIGHTNESS = 0.974f
private const val CAPSULE_LIGHT_CHROMA_SCALE = 0.20f
private const val CAPSULE_LIGHT_MAX_CHROMA = 0.020f
private const val CAPSULE_DARK_LIGHTNESS = 0.19f
private const val CAPSULE_DARK_CHROMA_SCALE = 0.25f
private const val CAPSULE_DARK_MAX_CHROMA = 0.032f

private const val OVERLAY_MID_LIGHTNESS = 0.25f
private const val OVERLAY_MID_CHROMA_SCALE = 0.55f
private const val OVERLAY_MID_MAX_CHROMA = 0.072f
private const val OVERLAY_BOTTOM_LIGHTNESS = 0.145f
private const val OVERLAY_BOTTOM_CHROMA_SCALE = 0.48f
private const val OVERLAY_BOTTOM_MAX_CHROMA = 0.056f

private const val SHADOW_CHROMA_SCALE = 0.85f
private const val SHADOW_MAX_CHROMA = 0.14f
private const val LIGHT_SHADOW_LIGHTNESS = 0.44f
private const val DARK_SHADOW_LIGHTNESS = 0.36f
private const val LIGHT_SHADOW_ALPHA = 0.46f
private const val DARK_SHADOW_ALPHA = 0.52f

private val NEUTRAL_EDITORIAL_OVERLAY =
    EditorialOverlayTone(
        scrimMid = Color(0xFF1F2229),
        scrimBottom = Color(0xFF0E1015),
    )

private val LIGHT_BACKDROP_START = OklchToneStop(lightness = 0.885f, chromaScale = 0.62f, maxChroma = 0.088f)
private val LIGHT_BACKDROP_CENTER = OklchToneStop(lightness = 0.915f, chromaScale = 0.56f, maxChroma = 0.074f)
private val LIGHT_BACKDROP_HIGHLIGHT = OklchToneStop(lightness = 0.945f, chromaScale = 0.42f, maxChroma = 0.048f)
private val LIGHT_BACKDROP_END = OklchToneStop(lightness = 0.986f, chromaScale = 0.14f, maxChroma = 0.014f)

private val DARK_BACKDROP_START = OklchToneStop(lightness = 0.31f, chromaScale = 0.72f, maxChroma = 0.115f)
private val DARK_BACKDROP_CENTER = OklchToneStop(lightness = 0.24f, chromaScale = 0.62f, maxChroma = 0.095f)
private val DARK_BACKDROP_HIGHLIGHT = OklchToneStop(lightness = 0.20f, chromaScale = 0.54f, maxChroma = 0.082f)
private val DARK_BACKDROP_END = OklchToneStop(lightness = 0.10f, chromaScale = 0.28f, maxChroma = 0.032f)
