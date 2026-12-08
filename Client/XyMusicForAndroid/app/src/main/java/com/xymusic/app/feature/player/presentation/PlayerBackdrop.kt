package com.xymusic.app.feature.player.presentation

import androidx.compose.ui.graphics.Color
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.ui.theme.XyColors
import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.sin

internal data class PlayerBackdropColors(val start: Color, val center: Color, val highlight: Color, val end: Color)

/**
 * Derives perceptually balanced backdrop colors in OKLCH space so artwork hue drives the
 * atmosphere while keeping contrast and clarity rock-solid in both light and dark modes.
 */
internal fun resolvePlayerBackdropColors(
    themeColors: XyColors,
    ambientPalette: ArtworkAmbientPalette,
): PlayerBackdropColors = if (themeColors.isLight) {
    PlayerBackdropColors(
        start = mapAmbientColor(ambientPalette.primary, LIGHT_START_STOP),
        center = mapAmbientColor(ambientPalette.secondary, LIGHT_CENTER_STOP),
        highlight = mapAmbientColor(ambientPalette.highlight, LIGHT_HIGHLIGHT_STOP),
        end = mapAmbientColor(ambientPalette.secondary, LIGHT_END_STOP),
    )
} else {
    PlayerBackdropColors(
        start = mapAmbientColor(ambientPalette.primary, DARK_START_STOP),
        center = mapAmbientColor(ambientPalette.secondary, DARK_CENTER_STOP),
        highlight = mapAmbientColor(ambientPalette.highlight, DARK_HIGHLIGHT_STOP),
        end = mapAmbientColor(ambientPalette.secondary, DARK_END_STOP),
    )
}

internal fun resolvePlayerArtworkShadowTint(themeColors: XyColors, ambientPalette: ArtworkAmbientPalette?): Color {
    val source = ambientPalette?.primary ?: return Color.Unspecified
    val oklch = source.toOklch()
    val chroma = minOf(oklch.chroma * SHADOW_CHROMA_SCALE, SHADOW_MAX_CHROMA)
    val lightness = if (themeColors.isLight) LIGHT_SHADOW_LIGHTNESS else DARK_SHADOW_LIGHTNESS
    return oklchToColor(lightness = lightness, chroma = chroma, hue = oklch.hue)
        .copy(alpha = if (themeColors.isLight) LIGHT_SHADOW_ALPHA else DARK_SHADOW_ALPHA)
}

private fun mapAmbientColor(source: Color, stop: BackdropToneStop): Color {
    val oklch = source.toOklch()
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

private data class BackdropToneStop(val lightness: Float, val chromaScale: Float, val maxChroma: Float)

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
private const val SHADOW_CHROMA_SCALE = 0.85f
private const val SHADOW_MAX_CHROMA = 0.14f
private const val LIGHT_SHADOW_LIGHTNESS = 0.44f
private const val DARK_SHADOW_LIGHTNESS = 0.36f
private const val LIGHT_SHADOW_ALPHA = 0.46f
private const val DARK_SHADOW_ALPHA = 0.52f

private val LIGHT_START_STOP = BackdropToneStop(lightness = 0.92f, chromaScale = 0.48f, maxChroma = 0.056f)
private val LIGHT_CENTER_STOP = BackdropToneStop(lightness = 0.942f, chromaScale = 0.42f, maxChroma = 0.048f)
private val LIGHT_HIGHLIGHT_STOP = BackdropToneStop(lightness = 0.958f, chromaScale = 0.36f, maxChroma = 0.042f)
private val LIGHT_END_STOP = BackdropToneStop(lightness = 0.982f, chromaScale = 0.22f, maxChroma = 0.020f)

private val DARK_START_STOP = BackdropToneStop(lightness = 0.30f, chromaScale = 0.68f, maxChroma = 0.105f)
private val DARK_CENTER_STOP = BackdropToneStop(lightness = 0.24f, chromaScale = 0.58f, maxChroma = 0.088f)
private val DARK_HIGHLIGHT_STOP = BackdropToneStop(lightness = 0.20f, chromaScale = 0.52f, maxChroma = 0.078f)
private val DARK_END_STOP = BackdropToneStop(lightness = 0.105f, chromaScale = 0.30f, maxChroma = 0.036f)
