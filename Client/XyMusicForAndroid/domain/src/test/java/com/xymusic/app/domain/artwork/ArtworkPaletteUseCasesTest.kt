package com.xymusic.app.domain.artwork

import com.google.common.truth.Truth.assertThat
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class ArtworkPaletteUseCasesTest {
    private val palette = ArtworkPalette(ArtworkSwatch(Rgb(0x123456), 1.0))

    @Test
    fun activeRequestSurvivesCancelledPreviewAndReusesCacheAcrossUrls() = runTest {
        val gate = CompletableDeferred<Unit>()
        var calls = 0
        val extractor = ArtworkPaletteExtractor { _, _ ->
            calls++
            gate.await()
            palette
        }
        val useCases = ArtworkPaletteUseCases(extractor, StandardTestDispatcher(testScheduler))
        val preview = async { useCases.load("first", "key") }
        val current = async { useCases.load("second", "key") }
        runCurrent()
        preview.cancelAndJoin()
        gate.complete(Unit)
        val expected = ArtworkPaletteResult.Ready(palette)
        assertThat(current.await()).isEqualTo(expected)
        assertThat(useCases.load("third", "key")).isEqualTo(expected)
        assertThat(calls).isEqualTo(1)
    }

    @Test
    fun lastSubscriberStopsWorkAndFailedResultsCanBeRetried() = runTest {
        var calls = 0
        var stopped = false
        val extractor = ArtworkPaletteExtractor { _, _ ->
            when (++calls) {
                1 -> try {
                    awaitCancellation()
                } finally {
                    stopped = true
                }
                2 -> error("broken image")
                else -> palette
            }
        }
        val useCases = ArtworkPaletteUseCases(extractor, StandardTestDispatcher(testScheduler))
        val retired = async { useCases.load("cover", null) }
        runCurrent()
        retired.cancelAndJoin()
        runCurrent()
        assertThat(stopped).isTrue()
        assertThat(useCases.load("cover", null)).isInstanceOf(ArtworkPaletteResult.Failed::class.java)
        assertThat(useCases.load("cover", null)).isEqualTo(ArtworkPaletteResult.Ready(palette))
        assertThat(calls).isEqualTo(3)
    }

    @Test
    fun clearInvalidatesBothCompletedAndOutstandingWork() = runTest {
        var calls = 0
        val extractor = ArtworkPaletteExtractor { url, _ ->
            calls++
            if (url == "old") awaitCancellation()
            palette
        }
        val useCases = ArtworkPaletteUseCases(extractor, StandardTestDispatcher(testScheduler))
        useCases.load("cached", null)
        val pending = async { useCases.load("old", "same") }
        runCurrent()
        useCases.clear()
        assertThat(pending.await()).isEqualTo(ArtworkPaletteResult.Cancelled)
        assertThat(useCases.load("new", "same")).isEqualTo(ArtworkPaletteResult.Ready(palette))
        useCases.load("cached", null)
        assertThat(calls).isEqualTo(4)
    }

    @Test
    fun emptyAndReadyEntriesShareOneAccessOrderedLimit() = runTest {
        var calls = 0
        val extractor = ArtworkPaletteExtractor { url, _ ->
            calls++
            if (url == "0") null else palette
        }
        val useCases = ArtworkPaletteUseCases(extractor, StandardTestDispatcher(testScheduler))
        assertThat(useCases.load("  ", "id")).isEqualTo(ArtworkPaletteResult.Empty)
        repeat(256) { useCases.load("$it", null) }
        assertThat(useCases.load("0", null)).isEqualTo(ArtworkPaletteResult.Empty)
        useCases.load("256", null)
        useCases.load("0", null)
        assertThat(calls).isEqualTo(257)
        useCases.load("1", null)
        assertThat(calls).isEqualTo(258)
    }
}
