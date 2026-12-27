package com.xymusic.app.domain.artwork

import kotlin.math.abs

private const val MAX_CLUSTERS = 8
private const val MAX_PASSES = 4
private const val MIN_SEED_DISTANCE_SQUARED = 0.045 * 0.045
private const val MERGE_DISTANCE_SQUARED = 0.065 * 0.065
private const val FRAME_TOLERANCE = 12
private const val FRAME_EDGE_FRACTION = 0.4
private const val SPATIAL_GRID = 4

/** Pixels are a square, unpremultiplied sRGB sample in packed ARGB order. */
fun analyzeArtwork(pixels: IntArray, edge: Int): ArtworkPalette? {
    require(edge in 1..ARTWORK_SAMPLE_EDGE && pixels.size == edge * edge) { "Invalid artwork sample" }
    val frame = detectFrame(pixels, edge)
    val samples = ArrayList<Sample>(pixels.size)
    for (y in frame until edge - frame) {
        for (x in frame until edge - frame) {
            val argb = pixels[y * edge + x]
            val mass = argb ushr 24
            if (mass == 0) continue
            val color = Rgb(argb and 0xffffff)
            val cell = (y * SPATIAL_GRID / edge) * SPATIAL_GRID + x * SPATIAL_GRID / edge
            samples.add(Sample(color, color.toOklab(), mass, 1 shl cell))
        }
    }
    if (samples.isEmpty()) return null
    return reduceClusters(cluster(samples))
}

/** Only a continuous, near-white or near-black frame around a substantial subject is removable. */
private fun detectFrame(pixels: IntArray, edge: Int): Int {
    val reference = (pixels[0] ushr 16) and 255
    if (reference in 25..230) return 0
    fun matches(x: Int, y: Int): Boolean {
        val argb = pixels[y * edge + x]
        val rgb = Rgb(argb and 0xffffff)
        return argb ushr 24 == 255 &&
            abs(rgb.red - reference) <= FRAME_TOLERANCE &&
            abs(rgb.green - reference) <= FRAME_TOLERANCE &&
            abs(rgb.blue - reference) <= FRAME_TOLERANCE
    }
    val limit = ((1.0 - FRAME_EDGE_FRACTION) * edge / 2).toInt()
    for (d in 0..limit) {
        val far = edge - d - 1
        for (i in d..far) {
            if (!matches(i, d) || !matches(i, far) || !matches(d, i) || !matches(far, i)) return d
        }
    }
    return 0
}

private class Sample(val color: Rgb, val lab: Oklab, val mass: Int, val cell: Int)

private class Cluster(var sample: Sample) {
    private var l = 0.0
    private var a = 0.0
    private var b = 0.0
    private var nearest = Double.POSITIVE_INFINITY
    var mass = 0
    var cells = 0

    fun add(point: Sample, distance: Double) {
        l += point.lab.l * point.mass
        a += point.lab.a * point.mass
        b += point.lab.b * point.mass
        mass += point.mass
        cells = cells or point.cell
        if (distance < nearest) {
            nearest = distance
            sample = point
        }
    }

    fun center() = Oklab(l / mass, a / mass, b / mass)
}

/** Farthest-first seeding is also the first assignment. Each sweep tests only the new center. */
private fun initialClusters(points: List<Sample>, labels: IntArray): List<Cluster> {
    val nearest = DoubleArray(points.size) { Double.POSITIVE_INFINITY }
    var seed = points.first()
    val clusters = ArrayList<Cluster>(MAX_CLUSTERS)
    for (k in 0 until MAX_CLUSTERS) {
        clusters.add(Cluster(seed))
        var maxError = MIN_SEED_DISTANCE_SQUARED
        val center = seed.lab
        for (i in points.indices) {
            val point = points[i]
            val distance = point.lab.distanceSquared(center)
            if (distance < nearest[i]) {
                nearest[i] = distance
                labels[i] = k
            }
            val error = nearest[i] * (point.mass / 255.0)
            if (error > maxError) {
                maxError = error
                seed = point
            }
        }
        if (maxError == MIN_SEED_DISTANCE_SQUARED) break
    }
    for (i in points.indices) clusters[labels[i]].add(points[i], nearest[i])
    return clusters
}

private fun cluster(points: List<Sample>): List<Cluster> {
    val labels = IntArray(points.size)
    var active = initialClusters(points, labels)
    for (pass in 1 until MAX_PASSES) {
        val centers = active.map(Cluster::center)
        val next = active.map { Cluster(it.sample) }
        var changed = false
        for (i in points.indices) {
            val point = points[i]
            var best = 0
            var min = point.lab.distanceSquared(centers[0])
            for (j in 1 until centers.size) {
                val d = point.lab.distanceSquared(centers[j])
                if (d < min) {
                    min = d
                    best = j
                }
            }
            if (labels[i] != best) changed = true
            labels[i] = best
            next[best].add(point, min)
        }
        active = next.filter { it.mass > 0 }
        if (!changed) break
    }
    return active
}

private val byArea = compareByDescending<Cluster> { it.mass }
    .thenByDescending { it.cells.countOneBits() }
    .thenBy { it.sample.color.packed }

/** Preserve all alpha-weighted area when collapsing close shades or reducing to three colors. */
private fun reduceClusters(clusters: List<Cluster>): ArtworkPalette {
    val kept = ArrayList<Cluster>(MAX_ARTWORK_COLORS)
    val total = clusters.sumOf(Cluster::mass).toDouble()
    for (item in clusters.sortedWith(byArea)) {
        val nearest = kept.minByOrNull { item.sample.lab.distanceSquared(it.sample.lab) }
        val merge = nearest != null && item.sample.lab.distanceSquared(nearest.sample.lab) < MERGE_DISTANCE_SQUARED
        if (nearest != null && (kept.size == MAX_ARTWORK_COLORS || merge)) {
            nearest.mass += item.mass
            nearest.cells = nearest.cells or item.cells
        } else {
            kept.add(item)
        }
    }
    val colors = kept.sortedWith(byArea).map { ArtworkSwatch(it.sample.color, it.mass / total) }
    return ArtworkPalette(colors.first(), colors.getOrNull(1), colors.getOrNull(2))
}
