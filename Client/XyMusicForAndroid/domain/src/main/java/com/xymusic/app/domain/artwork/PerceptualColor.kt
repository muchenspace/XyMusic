package com.xymusic.app.domain.artwork

import kotlin.math.atan2
import kotlin.math.cbrt
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.pow
import kotlin.math.roundToInt
import kotlin.math.sin

internal data class Oklab(val l: Double, val a: Double, val b: Double) {
    fun distanceSquared(other: Oklab): Double {
        val dl = l - other.l
        val da = a - other.a
        val db = b - other.b
        return dl * dl + da * da + db * db
    }
}

/** Hue in radians. Only perceptual math lives here. Theme policy belongs to presentation. */
data class Oklch(val lightness: Double, val chroma: Double, val hue: Double) {
    fun toRgb(): Rgb {
        require(lightness in 0.0..1.0 && chroma.isFinite() && chroma >= 0.0 && hue.isFinite())
        val ca = cos(hue)
        val cb = sin(hue)
        fun convert(c: Double): LinearRgb {
            val a = c * ca
            val b = c * cb
            val l = cube(lightness + 0.3963377774 * a + 0.2158037573 * b)
            val m = cube(lightness - 0.1055613458 * a - 0.0638541728 * b)
            val s = cube(lightness - 0.0894841775 * a - 1.291485548 * b)
            return LinearRgb(
                4.0767416621 * l - 3.3077115913 * m + 0.2309699292 * s,
                -1.2684380046 * l + 2.6097574011 * m - 0.3413193965 * s,
                -0.0041960863 * l - 0.7034186147 * m + 1.707614701 * s,
            )
        }
        // Moving along the chroma axis keeps hue and perceived lightness intact.
        val direct = convert(chroma)
        if (direct.inGamut) return direct.encode()
        var low = 0.0
        var high = chroma
        var best = convert(0.0)
        repeat(16) {
            val mid = (low + high) * 0.5
            val candidate = convert(mid)
            if (candidate.inGamut) {
                best = candidate
                low = mid
            } else {
                high = mid
            }
        }
        return best.encode()
    }
}

fun Rgb.toOklch(): Oklch {
    val (l, a, b) = toOklab()
    val c = hypot(a, b)
    return Oklch(l.coerceIn(0.0, 1.0), c, if (c < 1e-6) 0.0 else atan2(b, a))
}

private val linear = DoubleArray(256) { value ->
    val c = value / 255.0
    if (c <= 0.04045) c / 12.92 else ((c + 0.055) / 1.055).pow(2.4)
}

/** Interpolation in cube-root LMS is identical to interpolation in OKLab. */
data class LmsRoot(val l: Double, val m: Double, val s: Double)

fun Rgb.toLmsRoot(): LmsRoot {
    val r = linear[red]
    val g = linear[green]
    val b = linear[blue]
    val l = cbrt(0.4122214708 * r + 0.5363325363 * g + 0.0514459929 * b)
    val m = cbrt(0.2119034982 * r + 0.6806995451 * g + 0.1073969566 * b)
    val s = cbrt(0.0883024619 * r + 0.2817188376 * g + 0.6299787005 * b)
    return LmsRoot(l, m, s)
}

internal fun Rgb.toOklab(): Oklab {
    val (l, m, s) = toLmsRoot()
    return Oklab(
        0.2104542553 * l + 0.793617785 * m - 0.0040720468 * s,
        1.9779984951 * l - 2.428592205 * m + 0.4505937099 * s,
        0.0259040371 * l + 0.7827717662 * m - 0.808675766 * s,
    )
}

private fun cube(value: Double) = value * value * value

private class LinearRgb(val r: Double, val g: Double, val b: Double) {
    val inGamut: Boolean get() = r.inUnitRange() && g.inUnitRange() && b.inUnitRange()

    fun encode(): Rgb = Rgb((r.toByteValue() shl 16) or (g.toByteValue() shl 8) or b.toByteValue())

    private fun Double.inUnitRange() = this in -0.0001..1.0001

    private fun Double.toByteValue(): Int {
        val v = coerceIn(0.0, 1.0)
        val c = if (v <= 0.0031308) 12.92 * v else 1.055 * v.pow(1.0 / 2.4) - 0.055
        return (c * 255.0).roundToInt()
    }
}
