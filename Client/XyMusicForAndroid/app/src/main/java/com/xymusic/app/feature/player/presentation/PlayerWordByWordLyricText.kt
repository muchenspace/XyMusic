package com.xymusic.app.feature.player.presentation

import android.graphics.RectF
import androidx.compose.foundation.layout.Box
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathOperation
import androidx.compose.ui.graphics.asAndroidPath
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.drawscope.clipPath
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.style.ResolvedTextDirection
import androidx.compose.ui.text.style.TextOverflow
import kotlin.math.abs
import kotlin.math.min

@Composable
internal fun WordByWordLyricText(
    text: String,
    words: List<PlayerLyricWordUi>,
    playbackPosition: State<Float>,
    modifier: Modifier = Modifier,
    isActive: Boolean = true,
    lineIndex: Int = if (isActive) 0 else 1,
    currentLyricIndex: State<Int>? = null,
    lineEmphasis: State<Float>? = null,
    baseColor: Color,
    highlightColor: Color,
    style: TextStyle,
) {
    val normalizedWords =
        remember(text, words) { normalizedTimedWordLayouts(text, words) }
    val drawCache = remember(text, normalizedWords) { WordByWordLyricDrawCache(normalizedWords) }

    Box(modifier = modifier) {
        Text(
            text = text,
            modifier = Modifier
                .drawWithContent {
                    drawContent()
                    // The line clock is also the visibility gate.  Starting a word overlay at
                    // the exact timestamp makes a newly-entering wrapped line flash before its
                    // scroll transition has settled.  Reading the state from the draw phase keeps
                    // this high-frequency update out of composition and layout.
                    val resolvedCurrentIndex = currentLyricIndex?.value ?: 0
                    val emphasis =
                        wordByWordHighlightEmphasis(
                            isActive = lineIndex == resolvedCurrentIndex,
                            lineEmphasis = lineEmphasis?.value,
                        )
                            .smoothLyricEmphasis()
                    if (emphasis <= 0f || normalizedWords.isEmpty()) return@drawWithContent
                    val clock = wordByWordHighlightPlaybackPosition(
                        lineIndex = lineIndex,
                        currentLyricIndex = resolvedCurrentIndex,
                        playbackPositionMs = playbackPosition,
                    ) ?: return@drawWithContent
                    drawCache.drawHighlight(
                        drawScope = this,
                        playbackPositionMs = clock.value,
                        highlightColor = highlightColor,
                        alpha = emphasis,
                    )
                },
            color = baseColor,
            style = style,
            softWrap = true,
            overflow = TextOverflow.Clip,
            maxLines = Int.MAX_VALUE,
            onTextLayout = drawCache::updateLayout,
        )
    }
}

/**
 * Converts the line-position interpolation into a gentle alpha curve.  A cubic smoothstep has
 * zero slope at both ends, so a line never appears as a one-frame flash when a frame lands exactly
 * on a lyric boundary.  The function is intentionally allocation-free and is called from draw.
 */
internal fun Float.smoothLyricEmphasis(): Float {
    if (!isFinite()) return 0f
    val value = coerceIn(0f, 1f)
    return value * value * (3f - 2f * value)
}

internal fun wordByWordHighlightEmphasis(isActive: Boolean, lineEmphasis: Float?): Float =
    lineEmphasis ?: if (isActive) 1f else 0f

/** Select the source before reading it so hidden lines do not subscribe to playback ticks. */
internal fun <T> wordByWordHighlightPlaybackPosition(
    lineIndex: Int,
    currentLyricIndex: Int,
    playbackPositionMs: T,
): T? = playbackPositionMs.takeIf { lineIndex <= currentLyricIndex }

internal data class WordTimedHighlightProgress(val completedCount: Int, val currentFraction: Float)

internal fun calculateWordTimedHighlightProgress(
    words: List<PlayerLyricWordUi>,
    playbackPositionMs: Long,
): WordTimedHighlightProgress {
    val indexedWords = words.mapIndexed { index, word ->
        TimedWordLayout(
            timeMs = word.timeMs,
            endTimeMs = word.effectiveEndTimeMs(words.getOrNull(index + 1)?.timeMs),
            startOffset = 0,
            endOffset = 0,
        )
    }
    val output = MutableWordTimedHighlightProgress()
    WordTimingIndex(indexedWords).progressInto(playbackPositionMs.toFloat(), output)
    return WordTimedHighlightProgress(output.completedCount, output.currentFraction)
}

internal data class TimedWordLayout(val timeMs: Long, val endTimeMs: Long?, val startOffset: Int, val endOffset: Int)

/**
 * Text layout ranges use UTF-16 offsets. Validate each word against the
 * original string so highlighting never drifts when a word contains spaces,
 * surrogate pairs, or combining characters.
 */
internal fun normalizedTimedWordLayouts(text: String, words: List<PlayerLyricWordUi>): List<TimedWordLayout> {
    val validBoundaries = BooleanArray(text.length + 1)
    validBoundaries[0] = true
    forEachCharacterFragment(text, 0, text.length) { _, endOffset ->
        validBoundaries[endOffset] = true
    }
    var startOffset = 0
    val layouts = words.mapIndexedNotNull { index, word ->
        if (word.text.isEmpty()) {
            null
        } else {
            val endOffset = startOffset + word.text.length
            if (
                endOffset > text.length ||
                !validBoundaries[startOffset] ||
                !validBoundaries[endOffset] ||
                !text.regionMatches(
                    thisOffset = startOffset,
                    other = word.text,
                    otherOffset = 0,
                    length = word.text.length,
                )
            ) {
                return emptyList()
            }
            TimedWordLayout(
                timeMs = word.timeMs,
                endTimeMs = word.effectiveEndTimeMs(words.getOrNull(index + 1)?.timeMs),
                startOffset = startOffset,
                endOffset = endOffset,
            ).also { startOffset = endOffset }
        }
    }
    return layouts.takeIf { startOffset == text.length } ?: emptyList()
}

/** Scratch space belongs to one measured line. Reuse rectangle objects on each frame. */
private class RectBands {
    private val storage = ArrayList<RectF>()
    private var count = 0
    val indices: IntRange get() = 0 until count

    operator fun get(index: Int): RectF = storage[index]

    fun lastOrNull(): RectF? = if (count == 0) null else storage[count - 1]

    fun clear() {
        count = 0
    }

    fun add(left: Float, top: Float, right: Float, bottom: Float) {
        if (count == storage.size) storage.add(RectF())
        storage[count++].set(left, top, right, bottom)
    }

    fun copyFrom(source: RectBands) {
        clear()
        for (index in source.indices) {
            val band = source[index]
            add(band.left, band.top, band.right, band.bottom)
        }
    }
}

private class WordByWordLyricDrawCache(private val words: List<TimedWordLayout>) {
    private val completedPath = Path()
    private val selectionRect = RectF()
    private val completedRectBands = RectBands()
    private val activeBands = RectBands()
    private val tempRect = RectF()
    private var completedAllRects = true

    // Reused per frame only when a non-rectangular or multi-run bidi fragment requires clipPath.
    private val highlightPath = Path()
    private val partialRectPath = Path()
    private val partialClipPath = Path()
    private val timingIndex = WordTimingIndex(words)
    private val progress = MutableWordTimedHighlightProgress()
    private var layoutResult: TextLayoutResult? = null
    private val wordPaths = arrayOfNulls<WordHighlightPath>(words.size)
    private var completedPathCount = 0

    fun updateLayout(layoutResult: TextLayoutResult) {
        if (this.layoutResult === layoutResult) return
        this.layoutResult = layoutResult
        wordPaths.fill(null)
        completedPath.reset()
        completedRectBands.clear()
        completedAllRects = true
        completedPathCount = 0
    }

    private fun wordPath(layout: TextLayoutResult, index: Int): WordHighlightPath {
        wordPaths[index]?.let { return it }
        val word = words[index]
        val fragments = splitIntoCharacterFragments(layout, word.startOffset, word.endOffset)
        return WordHighlightPath(fragments).also { wordPaths[index] = it }
    }

    fun drawHighlight(drawScope: ContentDrawScope, playbackPositionMs: Float, highlightColor: Color, alpha: Float) {
        if (alpha <= 0f || words.isEmpty()) return
        timingIndex.progressInto(playbackPositionMs, progress)
        with(drawScope) {
            val layout = layoutResult ?: return@with
            val completedCount = progress.completedCount.coerceIn(0, wordPaths.size)
            if (completedCount >= wordPaths.size) {
                drawText(layout, color = highlightColor, alpha = alpha.coerceIn(0f, 1f))
            } else {
                drawPartialHighlight(
                    layout = layout,
                    completedCount = completedCount,
                    word = if (progress.currentFraction > 0f) wordPath(layout, completedCount) else null,
                    fraction = progress.currentFraction,
                    highlightColor = highlightColor,
                    alpha = alpha,
                )
            }
        }
    }

    private fun ContentDrawScope.drawPartialHighlight(
        layout: TextLayoutResult,
        completedCount: Int,
        word: WordHighlightPath?,
        fraction: Float,
        highlightColor: Color,
        alpha: Float,
    ) {
        ensureCompletedRegions(layout, completedCount)
        val highlightAlpha = alpha.coerceIn(0f, 1f)
        val currentWord = word
        val clampedFraction = fraction.coerceIn(0f, 1f)
        if (currentWord == null || clampedFraction <= 0f || currentWord.totalAdvance <= 0f) {
            if (completedCount > 0) {
                drawCompletedOnly(layout, highlightColor, highlightAlpha)
            }
            return
        }
        if (completedAllRects &&
            tryDrawRectFastPath(layout, currentWord, clampedFraction, highlightColor, highlightAlpha)
        ) {
            return
        }
        highlightPath.reset()
        var hasHighlight = false
        if (completedCount > 0) {
            highlightPath.addPath(completedPath)
            hasHighlight = true
        }
        var remainingAdvance = currentWord.totalAdvance * clampedFraction
        for (index in currentWord.fragments.indices) {
            val fragment = currentWord.fragments[index]
            if (remainingAdvance >= fragment.advanceWidth) {
                highlightPath.addPath(fragment.path)
                hasHighlight = true
                remainingAdvance -= fragment.advanceWidth
            } else {
                if (appendPartialFragmentPath(fragment, remainingAdvance)) {
                    hasHighlight = true
                }
                break
            }
        }
        if (hasHighlight) {
            clipPath(highlightPath) {
                drawText(layout, color = highlightColor, alpha = highlightAlpha)
            }
        }
    }

    private fun ContentDrawScope.drawCompletedOnly(
        layout: TextLayoutResult,
        highlightColor: Color,
        highlightAlpha: Float,
    ) {
        if (completedAllRects) {
            for (index in completedRectBands.indices) {
                val band = completedRectBands[index]
                clipRect(left = band.left, top = band.top, right = band.right, bottom = band.bottom) {
                    drawText(layout, color = highlightColor, alpha = highlightAlpha)
                }
            }
        } else {
            clipPath(completedPath) {
                drawText(layout, color = highlightColor, alpha = highlightAlpha)
            }
        }
    }

    /**
     * Hardware-scissored fast path for rectangular runs (no highlightPath.addPath copy, no stencil clip).
     * Falls back to clipPath if any active fragment is non-rectangular or overlaps an existing band
     * (which would otherwise double-composite alpha).
     */
    private fun ContentDrawScope.tryDrawRectFastPath(
        layout: TextLayoutResult,
        currentWord: WordHighlightPath,
        clampedFraction: Float,
        highlightColor: Color,
        highlightAlpha: Float,
    ): Boolean {
        activeBands.copyFrom(completedRectBands)
        if (!appendActiveFragments(currentWord, clampedFraction)) return false
        for (index in activeBands.indices) {
            val band = activeBands[index]
            clipRect(left = band.left, top = band.top, right = band.right, bottom = band.bottom) {
                drawText(layout, color = highlightColor, alpha = highlightAlpha)
            }
        }
        return true
    }

    private fun appendActiveFragments(currentWord: WordHighlightPath, fraction: Float): Boolean {
        var remaining = currentWord.totalAdvance * fraction
        for (index in currentWord.fragments.indices) {
            val fragment = currentWord.fragments[index]
            if (!fragment.rectangularSelection) return false
            val bounds = fragment.bounds
            if (remaining < fragment.advanceWidth) {
                return appendPartialBand(fragment, remaining)
            }
            if (!appendRectBand(activeBands, bounds.left, bounds.top, bounds.right, bounds.bottom)) return false
            remaining -= fragment.advanceWidth
        }
        return true
    }

    private fun appendPartialBand(fragment: WordHighlightFragment, remaining: Float): Boolean {
        if (remaining <= 0f || fragment.bounds.width <= 0f || fragment.advanceWidth <= 0f) return true
        val bounds = fragment.bounds
        val width = bounds.width * (remaining / fragment.advanceWidth).coerceIn(0f, 1f)
        val left = if (fragment.isRightToLeft) bounds.right - width else bounds.left
        val right = if (fragment.isRightToLeft) bounds.right else bounds.left + width
        return appendRectBand(activeBands, left, bounds.top, right, bounds.bottom)
    }

    private fun appendRectBand(bands: RectBands, left: Float, top: Float, right: Float, bottom: Float): Boolean {
        if (right <= left || bottom <= top) return true
        val last = bands.lastOrNull()
        if (last != null && abs(last.top - top) <= 0.5f && abs(last.bottom - bottom) <= 0.5f) {
            if (left <= last.right + 1f && right >= last.left - 1f) {
                last.left = minOf(last.left, left)
                last.right = maxOf(last.right, right)
                return true
            }
            // Disjoint band on the same line (e.g., bidi reordering): avoid double alpha overlap risk.
            tempRect.set(left, top, right, bottom)
            for (index in bands.indices) {
                if (RectF.intersects(bands[index], tempRect)) return false
            }
        } else {
            for (index in bands.indices) {
                val other = bands[index]
                if (top < other.bottom - 0.5f &&
                    bottom > other.top + 0.5f &&
                    left < other.right - 0.5f &&
                    right > other.left + 0.5f
                ) {
                    return false
                }
            }
        }
        bands.add(left, top, right, bottom)
        return true
    }

    private fun appendPartialFragmentPath(fragment: WordHighlightFragment, remainingAdvance: Float): Boolean {
        if (remainingAdvance <= 0f || fragment.bounds.width <= 0f || fragment.advanceWidth <= 0f) return false
        val revealFraction = (remainingAdvance / fragment.advanceWidth).coerceIn(0f, 1f)
        val revealWidth = min(fragment.bounds.width * revealFraction, fragment.bounds.width)
        val revealLeft =
            if (fragment.isRightToLeft) {
                fragment.bounds.right - revealWidth
            } else {
                fragment.bounds.left
            }
        val revealRight =
            if (fragment.isRightToLeft) {
                fragment.bounds.right
            } else {
                fragment.bounds.left + revealWidth
            }
        // A single rectangular selection can be clipped arithmetically. Keep the
        // path intersection for complex shapes such as multi-run selections.
        if (fragment.rectangularSelection) {
            highlightPath.asAndroidPath().addRect(
                revealLeft,
                fragment.bounds.top,
                revealRight,
                fragment.bounds.bottom,
                android.graphics.Path.Direction.CW,
            )
            return true
        }
        partialRectPath.reset()
        partialRectPath.asAndroidPath().addRect(
            revealLeft,
            fragment.bounds.top,
            revealRight,
            fragment.bounds.bottom,
            android.graphics.Path.Direction.CW,
        )
        partialClipPath.reset()
        partialClipPath.op(fragment.path, partialRectPath, PathOperation.Intersect)
        highlightPath.addPath(partialClipPath)
        return true
    }

    private fun ensureCompletedRegions(layout: TextLayoutResult, completedCount: Int) {
        if (completedCount < completedPathCount) {
            completedPath.reset()
            completedRectBands.clear()
            completedAllRects = true
            completedPathCount = 0
        }
        while (completedPathCount < completedCount) {
            val fragments = wordPath(layout, completedPathCount).fragments
            for (index in fragments.indices) {
                val fragment = fragments[index]
                completedPath.addPath(fragment.path)
                if (completedAllRects) {
                    if (!fragment.rectangularSelection ||
                        !appendRectBand(
                            completedRectBands,
                            fragment.bounds.left,
                            fragment.bounds.top,
                            fragment.bounds.right,
                            fragment.bounds.bottom,
                        )
                    ) {
                        completedAllRects = false
                    }
                }
            }
            completedPathCount++
        }
    }

    /**
     * Keeps each timed word's reveal range independent. A single range that crosses a soft wrap
     * can produce a path whose bounds cover the whole visual line, so it must not be used as the
     * unit of the first visible animation step.
     */
    private fun splitIntoCharacterFragments(
        layoutResult: TextLayoutResult,
        startOffset: Int,
        endOffset: Int,
    ): List<WordHighlightFragment> {
        if (startOffset >= endOffset) return emptyList()
        val fragments = mutableListOf<WordHighlightFragment>()
        forEachCharacterFragment(
            text = layoutResult.layoutInput.text.text,
            startOffset = startOffset,
            endOffset = endOffset,
        ) { fragmentStart, fragmentEnd ->
            val path = layoutResult.getPathForRange(fragmentStart, fragmentEnd)
            val bounds = characterBounds(layoutResult, fragmentStart, fragmentEnd, path)
            val advanceWidth = characterAdvanceWidth(layoutResult, fragmentStart, fragmentEnd, bounds)
            fragments +=
                WordHighlightFragment(
                    path = path,
                    bounds = bounds,
                    rectangularSelection = path.asAndroidPath().isRect(selectionRect) &&
                        selectionRect.contains(bounds.left, bounds.top, bounds.right, bounds.bottom),
                    isRightToLeft = layoutResult.getBidiRunDirection(fragmentStart) == ResolvedTextDirection.Rtl,
                    advanceWidth = advanceWidth,
                )
        }
        return fragments
    }

    private fun characterAdvanceWidth(
        layoutResult: TextLayoutResult,
        startOffset: Int,
        endOffset: Int,
        bounds: Rect,
    ): Float {
        val startLine = layoutResult.getLineForOffset(startOffset)
        val endLine = layoutResult.getLineForOffset((endOffset - 1).coerceAtLeast(startOffset))
        if (startLine != endLine || endOffset >= layoutResult.getLineEnd(startLine)) return bounds.width
        val startPosition = layoutResult.getHorizontalPosition(startOffset, usePrimaryDirection = true)
        val endPosition = layoutResult.getHorizontalPosition(endOffset, usePrimaryDirection = true)
        return maxOf(abs(endPosition - startPosition), bounds.width)
    }

    private fun characterBounds(layoutResult: TextLayoutResult, startOffset: Int, endOffset: Int, path: Path): Rect {
        var bounds: Rect? = null
        var offset = startOffset
        while (offset < endOffset) {
            val characterBounds = layoutResult.getBoundingBox(offset)
            if (characterBounds.width > 0f && characterBounds.height > 0f) {
                bounds = bounds?.let { unionRects(it, characterBounds) } ?: characterBounds
            }
            offset += Character.charCount(layoutResult.layoutInput.text.text.codePointAt(offset))
        }
        return bounds ?: path.getBounds()
    }

    private fun unionRects(first: Rect, second: Rect): Rect = Rect(
        left = minOf(first.left, second.left),
        top = minOf(first.top, second.top),
        right = maxOf(first.right, second.right),
        bottom = maxOf(first.bottom, second.bottom),
    )
}

/** Keeps a timed word's visual fragments inside its own UTF-16 range, even when it soft-wraps. */
internal fun characterFragmentOffsets(text: String, startOffset: Int, endOffset: Int): List<Pair<Int, Int>> =
    buildList {
        forEachCharacterFragment(text, startOffset, endOffset) { start, end -> add(start to end) }
    }

private inline fun forEachCharacterFragment(
    text: String,
    startOffset: Int,
    endOffset: Int,
    visit: (Int, Int) -> Unit,
) {
    if (!text.hasValidFragmentRange(startOffset, endOffset)) return
    var fragmentStart = startOffset
    while (fragmentStart < endOffset) {
        val fragmentEnd = text.nextLyricCharacterFragmentEnd(fragmentStart, endOffset)
        if (fragmentEnd <= fragmentStart) break
        visit(fragmentStart, fragmentEnd)
        fragmentStart = fragmentEnd
    }
}

private fun String.hasValidFragmentRange(startOffset: Int, endOffset: Int): Boolean = startOffset < endOffset &&
    startOffset >= 0 &&
    endOffset <= length &&
    isUtf16Boundary(startOffset) &&
    isUtf16Boundary(endOffset)

private fun String.isUtf16Boundary(offset: Int): Boolean = offset in 0..length &&
    !(offset > 0 && offset < length && this[offset - 1].isHighSurrogate() && this[offset].isLowSurrogate())

/** Uses the text layout's line boundaries so a wrap never splits the last character of a line. */
internal fun lineFragmentOffsets(
    startOffset: Int,
    endOffset: Int,
    lineForOffset: (Int) -> Int,
    lineEnd: (Int) -> Int,
): List<Pair<Int, Int>> {
    if (startOffset >= endOffset) return emptyList()
    val fragments = mutableListOf<Pair<Int, Int>>()
    var fragmentStart = startOffset
    while (fragmentStart < endOffset) {
        val fragmentEnd = lineEnd(lineForOffset(fragmentStart)).coerceAtMost(endOffset)
        if (fragmentEnd <= fragmentStart) break
        fragments += fragmentStart to fragmentEnd
        fragmentStart = fragmentEnd
    }
    return fragments
}

private class MutableWordTimedHighlightProgress {
    var completedCount: Int = 0
    var currentFraction: Float = 0f

    fun set(completedCount: Int, currentFraction: Float) {
        this.completedCount = completedCount
        this.currentFraction = currentFraction
    }
}

private class WordTimingIndex(private val words: List<TimedWordLayout>) {
    private val completionTimes = LongArray(words.size) { index ->
        words[index].endTimeMs ?: Long.MAX_VALUE
    }
    private val completionTimesAreSorted = completionTimesAreSorted(completionTimes)

    fun progressInto(playbackPositionMs: Float, output: MutableWordTimedHighlightProgress) {
        when {
            words.isEmpty() || playbackPositionMs.isNaN() -> output.set(0, 0f)
            !completionTimesAreSorted -> calculateLinearProgress(playbackPositionMs, output)
            else -> calculateSortedProgress(playbackPositionMs, output)
        }
    }

    private fun calculateSortedProgress(playbackPositionMs: Float, output: MutableWordTimedHighlightProgress) {
        val completedCount = firstCompletionAfter(playbackPositionMs)
        val currentWord = words.getOrNull(completedCount)
        when {
            currentWord == null -> output.set(completedCount, 0f)
            playbackPositionMs < currentWord.timeMs -> output.set(completedCount, 0f)
            currentWord.endTimeMs == null -> output.set(completedCount, 1f)
            else -> progressForTimedWord(currentWord, completedCount, playbackPositionMs, output)
        }
    }

    private fun progressForTimedWord(
        word: TimedWordLayout,
        completedCount: Int,
        playbackPositionMs: Float,
        output: MutableWordTimedHighlightProgress,
    ) {
        val endTimeMs = word.endTimeMs ?: return output.set(completedCount, 1f)
        val duration = endTimeMs - word.timeMs
        if (duration <= 0L || playbackPositionMs >= endTimeMs) {
            output.set(completedCount + 1, 0f)
            return
        }
        val fraction =
            ((playbackPositionMs - word.timeMs).toDouble() / duration)
                .toFloat()
                .coerceIn(0f, 1f)
        output.set(completedCount, fraction)
    }

    private fun firstCompletionAfter(playbackPositionMs: Float): Int {
        var low = 0
        var high = completionTimes.lastIndex
        while (low <= high) {
            val middle = (low + high).ushr(1)
            if (completionTimes[middle].toFloat() <= playbackPositionMs) {
                low = middle + 1
            } else {
                high = middle - 1
            }
        }
        return low
    }

    private fun calculateLinearProgress(playbackPositionMs: Float, output: MutableWordTimedHighlightProgress) {
        var completedCount = 0
        for (word in words) {
            if (playbackPositionMs < word.timeMs) {
                output.set(completedCount, 0f)
                return
            }
            val endTimeMs = word.endTimeMs
                ?: return output.set(completedCount, 1f)
            if (endTimeMs <= word.timeMs || playbackPositionMs >= endTimeMs) {
                completedCount += 1
                continue
            }
            val fraction =
                ((playbackPositionMs - word.timeMs).toDouble() / (endTimeMs - word.timeMs))
                    .toFloat()
                    .coerceIn(0f, 1f)
            output.set(completedCount, fraction)
            return
        }
        output.set(completedCount, 0f)
    }

    private fun completionTimesAreSorted(times: LongArray): Boolean {
        for (index in 1 until times.size) {
            if (times[index - 1] > times[index]) return false
        }
        return true
    }
}

private class WordHighlightPath(val fragments: List<WordHighlightFragment>) {
    val totalAdvance: Float = fragments.sumOf { fragment -> fragment.advanceWidth.toDouble() }.toFloat()
}

private data class WordHighlightFragment(
    val path: Path,
    val bounds: Rect,
    val rectangularSelection: Boolean,
    val isRightToLeft: Boolean,
    val advanceWidth: Float,
)
