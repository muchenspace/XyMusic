package com.xymusic.app.domain.artwork

import com.google.common.truth.Truth.assertThat
import com.google.common.truth.Truth.assertWithMessage
import java.nio.file.Files
import java.nio.file.Paths
import org.junit.Assert.assertThrows
import org.junit.Test

class ArtworkPaletteAnalyzerTest {
    @Test
    fun sharedFixturesMatchActualSourceColorsAndAlphaWeightedArea() {
        val csv = Paths.get("..", "..", "testdata", "artwork-palette.csv")
        val cases = Files.readAllLines(csv).drop(1)
        assertThat(cases.size).isAtLeast(19)
        for (line in cases) {
            val fields = line.split(',')
            val name = fields[0]
            val edge = fields[1].toInt()
            val pixels = fixturePixels(edge, fields[2], fields[3])
            val expected = fields[4]
            val palette = analyzeArtwork(pixels, edge)
            if (expected == "empty") {
                assertWithMessage(name).that(palette).isNull()
                continue
            }
            val result = requireNotNull(palette)
            val actual = listOfNotNull(result.dominant, result.secondary, result.accent)
            val entries = expected.split(' ')
            assertWithMessage(name).that(actual).hasSize(entries.size)
            entries.forEachIndexed { i, token ->
                val (hex, weight) = token.split(':')
                assertWithMessage(name).that(actual[i].color.packed).isEqualTo(hex.toInt(16))
                assertWithMessage(name).that(actual[i].weight).isWithin(1e-6).of(weight.toDouble())
            }
        }
    }

    @Test
    fun rejectsOversizeBuffersInvalidChannelsAndNonNormalizedWeights() {
        assertThrows(IllegalArgumentException::class.java) { analyzeArtwork(IntArray(65 * 65), 65) }
        assertThrows(IllegalArgumentException::class.java) { analyzeArtwork(IntArray(3), 2) }
        assertThrows(IllegalArgumentException::class.java) { analyzeArtwork(IntArray(0), 0) }
        assertThrows(IllegalArgumentException::class.java) { Rgb(-1) }
        assertThrows(IllegalArgumentException::class.java) { ArtworkSwatch(Rgb(0), Double.NaN) }
        assertThrows(IllegalArgumentException::class.java) { ArtworkPalette(ArtworkSwatch(Rgb(0), 0.8)) }
    }

    @Test
    fun noisyImageUsesAtMostThreeRealPixelsAndConservesArea() {
        val pixels = IntArray(64 * 64) { (it * 48271) or 0xff000000.toInt() }
        val first = requireNotNull(analyzeArtwork(pixels, 64))
        val second = requireNotNull(analyzeArtwork(pixels, 64))
        assertThat(second).isEqualTo(first)
        val colors = listOfNotNull(first.dominant, first.secondary, first.accent)
        assertThat(colors).hasSize(3)
        assertThat(colors.sumOf { it.weight }).isWithin(1e-6).of(1.0)
        colors.forEach { assertThat(pixels).asList().contains(it.color.packed or 0xff000000.toInt()) }
    }

    @Test
    fun spatialSpreadBreaksEqualMassTies() {
        val pixels = IntArray(64) { i ->
            val x = i % 8
            val y = i / 8
            when {
                x % 2 == 0 && y !in 2..5 -> 0xffff0000.toInt()
                x < 4 && y in 2..5 -> 0xff0000ff.toInt()
                else -> 0
            }
        }
        assertThat(analyzeArtwork(pixels, 8)?.dominant?.color).isEqualTo(Rgb(0xff0000))
    }

    private fun fixturePixels(edge: Int, layout: String, regions: String): IntArray {
        val blocks = regions.split(' ').map { token ->
            val (hex, amount) = token.split(':')
            val argb = (hex.takeLast(2) + hex.take(6)).toLong(16).toInt()
            argb to amount.toInt()
        }
        if (layout == "frame") {
            val border = blocks[0].second
            assertThat(blocks[1].second).isEqualTo(edge - 2 * border)
            return IntArray(edge * edge) { i ->
                val x = i % edge
                val y = i / edge
                val frame = minOf(x, y, edge - x - 1, edge - y - 1) < border
                blocks[if (frame) 0 else 1].first
            }
        }
        assertThat(blocks.sumOf { it.second }).isEqualTo(edge * edge)
        var cursor = 0
        return IntArray(edge * edge).also { buffer ->
            for ((argb, count) in blocks) {
                buffer.fill(argb, cursor, cursor + count)
                cursor += count
            }
        }
    }
}
