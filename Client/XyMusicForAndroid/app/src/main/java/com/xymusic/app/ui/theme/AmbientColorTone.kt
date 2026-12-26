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

@Immutable
data class ColorSwatchSample(val color: Color, val population: Int)

@Immutable
data class SelectedAmbientColors(val primary: Color, val secondary: Color, val highlight: Color)

/**
 * Selects perceptually true ambient colors from raw artwork swatches in OKLCH space.
 * Nearby hues are clustered before scoring so smooth backgrounds (e.g. pastel skies or studio
 * backdrops split across multiple median-cut bins) remain dominant over small contrasting accents,
 * while large white/black borders are skipped and monochrome covers stay cleanly neutral.
 */
fun selectPerceptualAmbientPalette(swatches: List<ColorSwatchSample>): SelectedAmbientColors? {
    val valid = swatches.filter { it.population > 0 }
    if (valid.isEmpty()) return null
    val totalPopulation = valid.sumOf { it.population.toLong() }.coerceAtLeast(1L).toFloat()
    val samples =
        valid.map { swatch ->
            SwatchSampleOklch(
                color = swatch.color,
                oklch = swatch.color.toOklch(),
                proportion = swatch.population / totalPopulation,
            )
        }
    val chromaticSamples = samples.filter { it.oklch.chroma >= MIN_CHROMATIC_SWATCH_CHROMA }
    val clusters = clusterChromaticSwatches(chromaticSamples)
    val meaningfulClusters = clusters.filter { it.proportion >= MIN_CHROMATIC_CLUSTER_PROPORTION }
    if (meaningfulClusters.isEmpty()) {
        val dominant = samples.maxBy(SwatchSampleOklch::proportion).color
        return SelectedAmbientColors(primary = dominant, secondary = dominant, highlight = dominant)
    }
    val scoredClusters = scoreClusters(meaningfulClusters)
    val primaryCluster = scoredClusters.maxBy(HueCluster::score)
    val secondaryCluster = selectSecondaryCluster(primaryCluster, scoredClusters)
    val highlightSwatch = selectHighlightSwatch(primaryCluster, secondaryCluster)
    return SelectedAmbientColors(
        primary = primaryCluster.representative.color,
        secondary = (secondaryCluster ?: primaryCluster).representative.color,
        highlight = highlightSwatch.color,
    )
}

/**
 * Derives perceptually balanced full-screen player backdrop stops in OKLCH space with automatic
 * analogous hue separation so light and dark backdrops show rich living depth while keeping
 * text contrast comfortably above WCAG AAA.
 */
fun resolveAmbientBackdropStops(
    themeColors: XyColors,
    primary: Color,
    secondary: Color,
    highlight: Color,
): AmbientBackdropStops {
    val anchor = resolvePrimaryAnchor(primary, secondary, highlight)
    val rawSecondary = secondary.toOklch()
    val rawHighlight = highlight.toOklch()
    val secondaryOklch = harmonizeAnalogousHue(anchor, rawSecondary, ANALOGOUS_SECONDARY_SHIFT_RAD)
    val highlightOklch = harmonizeAnalogousHue(anchor, rawHighlight, ANALOGOUS_HIGHLIGHT_SHIFT_RAD)
    val accent = resolveDistinctFlowTone(anchor, rawSecondary, -FLOW_ACCENT_FALLBACK_SHIFT_RAD)
    val shine = resolveDistinctFlowTone(anchor, rawHighlight, FLOW_HIGHLIGHT_FALLBACK_SHIFT_RAD, avoid = accent)
    val isDark = !themeColors.isLight
    return if (themeColors.isLight) {
        AmbientBackdropStops(
            start = mapOklchStop(anchor, LIGHT_BACKDROP_START, isDark),
            center = mapOklchStop(secondaryOklch, LIGHT_BACKDROP_CENTER, isDark),
            highlight = mapOklchStop(highlightOklch, LIGHT_BACKDROP_HIGHLIGHT, isDark),
            end = mapOklchStop(secondaryOklch, LIGHT_BACKDROP_END, isDark),
            movingPrimary = mapOklchStop(anchor, LIGHT_FLOW_PRIMARY, isDark),
            movingAccent = mapOklchStop(accent, LIGHT_FLOW_ACCENT, isDark),
            movingHighlight = mapOklchStop(shine, LIGHT_FLOW_HIGHLIGHT, isDark),
        )
    } else {
        AmbientBackdropStops(
            start = mapOklchStop(anchor, DARK_BACKDROP_START, isDark),
            center = mapOklchStop(secondaryOklch, DARK_BACKDROP_CENTER, isDark),
            highlight = mapOklchStop(highlightOklch, DARK_BACKDROP_HIGHLIGHT, isDark),
            end = mapOklchStop(anchor, DARK_BACKDROP_END, isDark),
            movingPrimary = mapOklchStop(anchor, DARK_FLOW_PRIMARY, isDark),
            movingAccent = mapOklchStop(accent, DARK_FLOW_ACCENT, isDark),
            movingHighlight = mapOklchStop(shine, DARK_FLOW_HIGHLIGHT, isDark),
        )
    }
}

private fun resolveDistinctFlowTone(
    anchor: OklchColor,
    sample: OklchColor,
    fallbackShiftRad: Float,
    avoid: OklchColor? = null,
): OklchColor {
    if (anchor.chroma < ACHROMATIC_CHROMA_THRESHOLD) {
        return OklchColor(lightness = anchor.lightness, chroma = 0f, hue = anchor.hue)
    }
    val farFromAnchor = abs(shortestHueDeltaRad(anchor.hue, sample.hue)) >= MIN_HUE_SEPARATION_RAD
    val farFromAvoid = avoid == null ||
        avoid.chroma < ACHROMATIC_CHROMA_THRESHOLD ||
        abs(shortestHueDeltaRad(avoid.hue, sample.hue)) >= MIN_HUE_SEPARATION_RAD
    if (sample.chroma >= MIN_CHROMATIC_SWATCH_CHROMA && farFromAnchor && farFromAvoid) return sample
    return harmonizeAnalogousHue(anchor, sample, fallbackShiftRad)
}

/**
 * Use the same hue as the backdrop, with independent lightness for each UI role.
 * Navigation labels also sit directly on the most saturated end of the gradient.
 */
internal class MainBackdropTones(palette: SelectedAmbientColors, private val isLight: Boolean) {
    private val anchor = resolvePrimaryAnchor(palette.primary, palette.secondary, palette.highlight)

    private fun tone(light: Float, dark: Float, scale: Float, maxChroma: Float): Color =
        mapOklchStop(anchor, OklchToneStop(if (isLight) light else dark, scale, maxChroma))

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

fun resolveAmbientArtworkShadow(themeColors: XyColors, primary: Color?): Color {
    if (primary == null) return Color.Unspecified
    val oklch = primary.toOklch()
    val chroma =
        if (oklch.chroma < ACHROMATIC_CHROMA_THRESHOLD) {
            0f
        } else {
            minOf(effectiveChroma(oklch) * SHADOW_CHROMA_SCALE, SHADOW_MAX_CHROMA)
        }
    val lightness = if (themeColors.isLight) LIGHT_SHADOW_LIGHTNESS else DARK_SHADOW_LIGHTNESS
    return oklchToColor(lightness = lightness, chroma = chroma, hue = oklch.hue)
        .copy(alpha = if (themeColors.isLight) LIGHT_SHADOW_ALPHA else DARK_SHADOW_ALPHA)
}

/**
 * Resolves a single uniform, cover-tinted floating mini-bar capsule surface anchored to the
 * artwork's primary hue. Monochrome covers remain crisp neutral without muddying the capsule.
 */
fun resolveFloatingCapsuleSurface(
    themeColors: XyColors,
    primary: Color?,
    highlight: Color?,
    secondary: Color? = null,
): Color {
    val base = themeColors.floatingSurface
    val anchor = resolveChromaticAnchor(primary, secondary, highlight, CAPSULE_CHROMATIC_THRESHOLD) ?: return base
    val perceptualChroma = effectiveChroma(anchor)
    val tinted =
        if (themeColors.isLight) {
            oklchToColor(
                lightness = CAPSULE_LIGHT_LIGHTNESS,
                chroma = minOf(perceptualChroma * CAPSULE_LIGHT_CHROMA_SCALE, CAPSULE_LIGHT_MAX_CHROMA),
                hue = anchor.hue,
            )
        } else {
            oklchToColor(
                lightness = CAPSULE_DARK_LIGHTNESS,
                chroma = minOf(perceptualChroma * CAPSULE_DARK_CHROMA_SCALE, CAPSULE_DARK_MAX_CHROMA),
                hue = anchor.hue,
            )
        }
    return tinted.copy(alpha = base.alpha)
}

/**
 * Derives a deep cover-harmonized bottom gradient scrim for full-bleed editorial album cards so
 * white typography always achieves crisp readability while preserving each cover's color mood.
 */
fun resolveEditorialOverlayTone(primary: Color?, secondary: Color?): EditorialOverlayTone {
    val chosen = resolveChromaticAnchor(primary, secondary, null, OVERLAY_CHROMATIC_THRESHOLD)
        ?: return NEUTRAL_EDITORIAL_OVERLAY
    val perceptualChroma = effectiveChroma(chosen)
    return EditorialOverlayTone(
        scrimMid =
        oklchToColor(
            lightness = OVERLAY_MID_LIGHTNESS,
            chroma = minOf(perceptualChroma * OVERLAY_MID_CHROMA_SCALE, OVERLAY_MID_MAX_CHROMA),
            hue = chosen.hue,
        ),
        scrimBottom =
        oklchToColor(
            lightness = OVERLAY_BOTTOM_LIGHTNESS,
            chroma = minOf(perceptualChroma * OVERLAY_BOTTOM_CHROMA_SCALE, OVERLAY_BOTTOM_MAX_CHROMA),
            hue = chosen.hue,
        ),
    )
}

private fun clusterChromaticSwatches(samples: List<SwatchSampleOklch>): List<HueCluster> {
    if (samples.isEmpty()) return emptyList()
    val groups = mutableListOf<MutableList<SwatchSampleOklch>>()
    val anchors = mutableListOf<Float>()
    samples.sortedByDescending(SwatchSampleOklch::proportion).forEach { sample ->
        var matchedIndex = -1
        var bestDistance = Float.MAX_VALUE
        for (index in anchors.indices) {
            val distance = abs(shortestHueDeltaRad(anchors[index], sample.oklch.hue))
            if (distance <= CLUSTER_HUE_RADIUS_RAD && distance < bestDistance) {
                bestDistance = distance
                matchedIndex = index
            }
        }
        if (matchedIndex >= 0) {
            groups[matchedIndex].add(sample)
        } else {
            anchors.add(sample.oklch.hue)
            groups.add(mutableListOf(sample))
        }
    }
    return groups.mapIndexed { index, members ->
        val clusterProportion = members.sumOf { it.proportion.toDouble() }.toFloat()
        val representative = weightedClusterRepresentative(members, clusterProportion)
        HueCluster(
            anchorHue = anchors[index],
            members = members,
            proportion = clusterProportion,
            representative = representative,
            score = 0f,
        )
    }
}

private fun weightedClusterRepresentative(
    members: List<SwatchSampleOklch>,
    clusterProportion: Float,
): SwatchSampleOklch {
    if (members.size == 1) return members.first()
    var sumL = 0.0
    var sumA = 0.0
    var sumB = 0.0
    var weightSum = 0.0
    members.forEach { member ->
        val weight = member.proportion.toDouble()
        val chroma = member.oklch.chroma.toDouble()
        val hue = member.oklch.hue.toDouble()
        sumL += member.oklch.lightness * weight
        sumA += chroma * cos(hue) * weight
        sumB += chroma * sin(hue) * weight
        weightSum += weight
    }
    val invWeight = 1.0 / weightSum.coerceAtLeast(1e-6)
    val meanL = (sumL * invWeight).toFloat().coerceIn(0f, 1f)
    val meanA = (sumA * invWeight).toFloat()
    val meanB = (sumB * invWeight).toFloat()
    val meanOklch =
        OklchColor(
            lightness = meanL,
            chroma = hypot(meanA, meanB),
            hue = atan2(meanB, meanA),
        )
    return SwatchSampleOklch(
        color = oklchToColor(meanOklch.lightness, meanOklch.chroma, meanOklch.hue),
        oklch = meanOklch,
        proportion = clusterProportion,
    )
}

private fun scoreClusters(clusters: List<HueCluster>): List<HueCluster> {
    val totalChromaticProportion = clusters.sumOf { it.proportion.toDouble() }.coerceAtLeast(1e-6).toFloat()
    return clusters.map { cluster ->
        val chromaticShare = (cluster.proportion / totalChromaticProportion).coerceIn(0f, 1f)
        cluster.copy(score = additiveClusterScore(cluster.representative.oklch, chromaticShare))
    }
}

private fun selectSecondaryCluster(primary: HueCluster, clusters: List<HueCluster>): HueCluster? = clusters
    .filter { candidate ->
        if (candidate === primary) return@filter false
        val hueDelta = abs(shortestHueDeltaRad(primary.anchorHue, candidate.anchorHue))
        val meetsBaseShare =
            candidate.proportion >= SECONDARY_MIN_PROPORTION &&
                candidate.proportion >= primary.proportion * SECONDARY_MIN_PRIMARY_RATIO
        val isHarmoniousOrLargeSplit =
            hueDelta <= SECONDARY_HARMONIOUS_MAX_DELTA_RAD ||
                candidate.proportion >= SECONDARY_OPPOSING_MIN_PROPORTION
        meetsBaseShare && hueDelta >= SECONDARY_HUE_DELTA_RAD && isHarmoniousOrLargeSplit
    }.maxByOrNull(HueCluster::score)

private fun selectHighlightSwatch(primary: HueCluster, secondary: HueCluster?): SwatchSampleOklch {
    val pool =
        if (secondary != null) {
            primary.members + secondary.members
        } else {
            primary.members
        }
    return pool.maxBy { member ->
        member.proportion * (0.70f + member.oklch.lightness * 0.65f)
    }
}

private fun additiveClusterScore(oklch: OklchColor, chromaticShare: Float): Float {
    val perceptualChroma = effectiveChroma(oklch)
    val chromaScore =
        if (perceptualChroma <= TARGET_EFFECTIVE_CHROMA) {
            (perceptualChroma / TARGET_EFFECTIVE_CHROMA) * CHROMA_SCORE_AT_TARGET
        } else {
            val excessRatio = ((perceptualChroma - TARGET_EFFECTIVE_CHROMA) / TARGET_EFFECTIVE_CHROMA).coerceIn(0f, 1f)
            CHROMA_SCORE_AT_TARGET + excessRatio * (1f - CHROMA_SCORE_AT_TARGET)
        }
    return SCORE_PROPORTION_WEIGHT * chromaticShare + SCORE_CHROMA_WEIGHT * chromaScore
}

/**
 * Normalizes raw OKLCH chroma relative to the approximate sRGB gamut envelope at the swatch's
 * original lightness so pastel covers (e.g. bright mint-cyan near L=0.88) retain their true
 * perceived vividness when remapped into darker or lighter UI tones.
 */
private fun effectiveChroma(oklch: OklchColor): Float {
    if (oklch.chroma < ACHROMATIC_CHROMA_THRESHOLD) return 0f
    val gamutEnvelope = (4f * oklch.lightness * (1f - oklch.lightness)).coerceIn(MIN_GAMUT_ENVELOPE, 1f)
    return (oklch.chroma / gamutEnvelope).coerceAtMost(MAX_EFFECTIVE_CHROMA)
}

private fun resolvePrimaryAnchor(primary: Color, secondary: Color, highlight: Color): OklchColor {
    val rawPrimary = primary.toOklch()
    if (rawPrimary.chroma >= MIN_CHROMATIC_SWATCH_CHROMA) return rawPrimary
    return mostChromaticOklch(primary, secondary, highlight) ?: rawPrimary
}

private fun resolveChromaticAnchor(
    primary: Color?,
    secondary: Color?,
    highlight: Color?,
    threshold: Float,
): OklchColor? {
    val rawPrimary = primary?.toOklch()
    if (rawPrimary != null && rawPrimary.chroma >= threshold) return rawPrimary
    return mostChromaticOklch(primary, secondary, highlight)?.takeIf { it.chroma >= threshold }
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
        lightness = anchor.lightness,
        chroma = maxOf(candidate.chroma, anchor.chroma * 0.90f),
        hue = anchor.hue + directionAdjustedShift,
    )
}

private fun shortestHueDeltaRad(from: Float, to: Float): Float {
    var diff = (to - from) % TWO_PI
    if (diff > PI.toFloat()) diff -= TWO_PI
    if (diff < -PI.toFloat()) diff += TWO_PI
    return diff
}

private fun mostChromaticOklch(first: Color?, second: Color?, third: Color? = null): OklchColor? =
    listOfNotNull(first, second, third).map { it.toOklch() }.maxByOrNull(OklchColor::chroma)

private fun mapOklchStop(oklch: OklchColor, stop: OklchToneStop, warmShiftYellow: Boolean = false): Color {
    val isAchromatic = oklch.chroma < ACHROMATIC_CHROMA_THRESHOLD
    val hue = if (warmShiftYellow && !isAchromatic) warmShiftDarkYellowHue(oklch.hue) else oklch.hue
    val chroma = if (isAchromatic) 0f else minOf(effectiveChroma(oklch) * stop.chromaScale, stop.maxChroma)
    return oklchToColor(
        lightness = stop.lightness,
        chroma = chroma,
        hue = hue,
    )
}

/** Matches Windows palette calibration: shift dark-mode yellow/olive hues toward warm bronze-amber. */
private fun warmShiftDarkYellowHue(hueRad: Float): Float {
    val normalized = ((hueRad % TWO_PI) + TWO_PI) % TWO_PI
    if (normalized < DARK_YELLOW_MIN_RAD || normalized > DARK_YELLOW_MAX_RAD) return normalized
    val center = DARK_YELLOW_CENTER_RAD
    val halfWidth = if (normalized <= center) center - DARK_YELLOW_MIN_RAD else DARK_YELLOW_MAX_RAD - center
    val weight = (1f - abs(normalized - center) / halfWidth).coerceAtLeast(0f)
    val smooth = weight * weight * (3f - 2f * weight)
    return (normalized - DARK_YELLOW_SHIFT_RAD * smooth + TWO_PI) % TWO_PI
}

private data class SwatchSampleOklch(val color: Color, val oklch: OklchColor, val proportion: Float)

private data class HueCluster(
    val anchorHue: Float,
    val members: List<SwatchSampleOklch>,
    val proportion: Float,
    val representative: SwatchSampleOklch,
    val score: Float,
)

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
    val targetL = lightness.coerceIn(0f, 1f)
    val targetC = chroma.coerceAtLeast(0f)
    val cosH = cos(hue)
    val sinH = sin(hue)
    fun toLinear(c: Float): Triple<Float, Float, Float> {
        val a = c * cosH
        val b = c * sinH
        val lCube = (targetL + 0.3963377774f * a + 0.2158037573f * b).let { it * it * it }
        val mCube = (targetL - 0.1055613458f * a - 0.0638541728f * b).let { it * it * it }
        val sCube = (targetL - 0.0894841775f * a - 1.2914855480f * b).let { it * it * it }
        return Triple(
            +4.0767416621f * lCube - 3.3077115913f * mCube + 0.2309699292f * sCube,
            -1.2684380046f * lCube + 2.6097574011f * mCube - 0.3413193965f * sCube,
            -0.0041960863f * lCube - 0.7034186147f * mCube + 1.7076147010f * sCube,
        )
    }
    fun inGamut(rgb: Triple<Float, Float, Float>): Boolean {
        val eps = 1e-4f
        return rgb.first in -eps..(1f + eps) &&
            rgb.second in -eps..(1f + eps) &&
            rgb.third in -eps..(1f + eps)
    }
    val direct = toLinear(targetC)
    val mapped = if (inGamut(direct)) {
        direct
    } else {
        // Reduce chroma only so perceptual lightness and hue match Windows exactly.
        var low = 0f
        var high = targetC
        var best = toLinear(0f)
        repeat(16) {
            val mid = (low + high) * 0.5f
            val candidate = toLinear(mid)
            if (inGamut(candidate)) {
                best = candidate
                low = mid
            } else {
                high = mid
            }
        }
        best
    }
    return Color(
        red = linearToSrgb(mapped.first.coerceIn(0f, 1f)),
        green = linearToSrgb(mapped.second.coerceIn(0f, 1f)),
        blue = linearToSrgb(mapped.third.coerceIn(0f, 1f)),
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

private const val MIN_CHROMATIC_SWATCH_CHROMA = 0.018f
private const val MIN_CHROMATIC_CLUSTER_PROPORTION = 0.08f
private const val SCORE_PROPORTION_WEIGHT = 0.70f
private const val SCORE_CHROMA_WEIGHT = 0.30f
private const val TARGET_EFFECTIVE_CHROMA = 0.16f
private const val CHROMA_SCORE_AT_TARGET = 0.85f
private const val CLUSTER_HUE_RADIUS_RAD = 0.38f
private const val SECONDARY_HUE_DELTA_RAD = 0.44f
private const val SECONDARY_HARMONIOUS_MAX_DELTA_RAD = 1.66f
private const val SECONDARY_MIN_PROPORTION = 0.12f
private const val SECONDARY_MIN_PRIMARY_RATIO = 0.35f
private const val SECONDARY_OPPOSING_MIN_PROPORTION = 0.22f
private const val MIN_GAMUT_ENVELOPE = 0.38f
private const val MAX_EFFECTIVE_CHROMA = 0.32f
private const val ACHROMATIC_CHROMA_THRESHOLD = 0.012f
private const val CAPSULE_CHROMATIC_THRESHOLD = 0.018f
private const val OVERLAY_CHROMATIC_THRESHOLD = 0.018f
private const val MIN_HUE_SEPARATION_RAD = 0.42f
private const val ANALOGOUS_SECONDARY_SHIFT_RAD = 0.42f
private const val ANALOGOUS_HIGHLIGHT_SHIFT_RAD = 0.66f
private const val FLOW_ACCENT_FALLBACK_SHIFT_RAD = 0.488692f
private const val FLOW_HIGHLIGHT_FALLBACK_SHIFT_RAD = 0.733038f
private const val TWO_PI = (2.0 * PI).toFloat()
private const val YELLOW_ZONE_MIN_RAD = 1.15f
private const val YELLOW_ZONE_MAX_RAD = 2.25f
private const val DARK_YELLOW_MIN_RAD = 1.256637f
private const val DARK_YELLOW_CENTER_RAD = 1.710423f
private const val DARK_YELLOW_MAX_RAD = 2.129302f
private const val DARK_YELLOW_SHIFT_RAD = 0.558505f

private const val CAPSULE_LIGHT_LIGHTNESS = 0.942f
private const val CAPSULE_LIGHT_CHROMA_SCALE = 0.28f
private const val CAPSULE_LIGHT_MAX_CHROMA = 0.036f
private const val CAPSULE_DARK_LIGHTNESS = 0.245f
private const val CAPSULE_DARK_CHROMA_SCALE = 0.34f
private const val CAPSULE_DARK_MAX_CHROMA = 0.044f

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

private val LIGHT_BACKDROP_START = OklchToneStop(lightness = 0.865f, chromaScale = 0.80f, maxChroma = 0.110f)
private val LIGHT_BACKDROP_CENTER = OklchToneStop(lightness = 0.915f, chromaScale = 0.46f, maxChroma = 0.056f)
private val LIGHT_BACKDROP_HIGHLIGHT = OklchToneStop(lightness = 0.875f, chromaScale = 0.72f, maxChroma = 0.095f)
private val LIGHT_BACKDROP_END = OklchToneStop(lightness = 0.965f, chromaScale = 0.22f, maxChroma = 0.022f)

private val DARK_BACKDROP_START = OklchToneStop(lightness = 0.420f, chromaScale = 0.86f, maxChroma = 0.125f)
private val DARK_BACKDROP_CENTER = OklchToneStop(lightness = 0.245f, chromaScale = 0.58f, maxChroma = 0.080f)
private val DARK_BACKDROP_HIGHLIGHT = OklchToneStop(lightness = 0.355f, chromaScale = 0.78f, maxChroma = 0.112f)
private val DARK_BACKDROP_END = OklchToneStop(lightness = 0.115f, chromaScale = 0.26f, maxChroma = 0.028f)

// Exact parity with Windows vivid luminous orb stops.
private val LIGHT_FLOW_PRIMARY = OklchToneStop(lightness = 0.710f, chromaScale = 1.65f, maxChroma = 0.220f)
private val LIGHT_FLOW_ACCENT = OklchToneStop(lightness = 0.760f, chromaScale = 1.55f, maxChroma = 0.210f)
private val LIGHT_FLOW_HIGHLIGHT = OklchToneStop(lightness = 0.860f, chromaScale = 1.25f, maxChroma = 0.160f)
private val DARK_FLOW_PRIMARY = OklchToneStop(lightness = 0.490f, chromaScale = 1.70f, maxChroma = 0.230f)
private val DARK_FLOW_ACCENT = OklchToneStop(lightness = 0.410f, chromaScale = 1.60f, maxChroma = 0.220f)
private val DARK_FLOW_HIGHLIGHT = OklchToneStop(lightness = 0.510f, chromaScale = 1.40f, maxChroma = 0.190f)
