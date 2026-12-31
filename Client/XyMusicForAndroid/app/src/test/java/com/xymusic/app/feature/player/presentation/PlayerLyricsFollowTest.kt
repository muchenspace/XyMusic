package com.xymusic.app.feature.player.presentation

import androidx.compose.ui.graphics.Color
import com.google.common.truth.Truth.assertThat
import org.junit.Test

class PlayerLyricsFollowTest {
    @Test
    fun adjacentVisibleLyricsUseContinuousScrolling() {
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 4,
                lyricIndex = 5,
            ),
        ).isEqualTo(LyricFollowScrollMode.Animate)
    }

    @Test
    fun resumingAutoFollowAnimatesBackToTheCurrentLineEvenWhenTheIndexDoesNotChange() {
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 7,
                lyricIndex = 7,
                forceAnimation = true,
            ),
        ).isEqualTo(LyricFollowScrollMode.Animate)
    }

    @Test
    fun firstAndFarLyricsSnapWhileAdjacentUnlaidOutLyricsAnimate() {
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = null,
                lyricIndex = 0,
            ),
        ).isEqualTo(LyricFollowScrollMode.Snap)
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 2,
                lyricIndex = 8,
            ),
        ).isEqualTo(LyricFollowScrollMode.Snap)
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 4,
                lyricIndex = 5,
            ),
        ).isEqualTo(LyricFollowScrollMode.Animate)
    }

    @Test
    fun denseTimestampJumpUsesAnimationWhileSparseTimestampJumpSnaps() {
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 2,
                lyricIndex = 5,
                previousLyricTimeMs = 1_000,
                lyricTimeMs = 1_450,
            ),
        ).isEqualTo(LyricFollowScrollMode.Animate)
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 2,
                lyricIndex = 5,
                previousLyricTimeMs = 1_000,
                lyricTimeMs = 1_451,
            ),
        ).isEqualTo(LyricFollowScrollMode.Snap)
        assertThat(
            lyricFollowScrollMode(
                previousLyricIndex = 2,
                lyricIndex = 5,
                previousLyricTimeMs = 1_450,
                lyricTimeMs = 1_000,
            ),
        ).isEqualTo(LyricFollowScrollMode.Snap)
    }

    @Test
    fun interruptedTransitionKeepsTheCurrentVisualPosition() {
        val motion = PlayerLyricMotion(19.35f, 21, 168f, 2f, 250f)
        assertThat(motion.linePosition(motion.transform(0f))).isEqualTo(19.35f)
        assertThat(motion.linePosition(motion.transform(1f))).isEqualTo(21f)
    }

    @Test
    fun transitionDurationScalesWithDistanceInsteadOfRunningTooFast() {
        val single = PlayerLyricMotion(0f, 1, 56f, 1f, 0f).durationMillis
        val wrapped = PlayerLyricMotion(0f, 1, 128f, 1f, 0f).durationMillis
        assertThat(single).isAtLeast(300)
        assertThat(single).isAtMost(340)
        assertThat(wrapped).isGreaterThan(single)
        assertThat(wrapped).isLessThan(520)
        assertThat(PlayerLyricMotion(0f, 8, 448f, 1f, 0f).durationMillis).isEqualTo(520)
    }

    @Test
    fun equalVisualDistancesHaveTheSameTimingAcrossScreenDensities() {
        for (distanceDp in listOf(56f, 92f, 180f)) {
            val baseline = PlayerLyricMotion(1f, 2, distanceDp, 1f, 0f)
            for (density in listOf(2f, 2.75f, 3.5f)) {
                val motion = PlayerLyricMotion(1f, 2, distanceDp * density, density, 0f)
                assertThat(motion.durationMillis).isEqualTo(baseline.durationMillis)
            }
        }
    }

    @Test
    fun retargetingPreservesPhysicalSpeedAcrossDifferentDistancesAndStopsAtCenter() {
        for (distancePx in listOf(90f, 240f, 450f)) {
            val motion = PlayerLyricMotion(1.5f, 3, distancePx, 3f, 300f)
            val dt = 0.001f
            val speedScale = distancePx * 1_000f / (motion.durationMillis * dt)
            assertThat(motion.transform(dt) * speedScale).isWithin(4f).of(300f)
            assertThat((1f - motion.transform(1f - dt)) * speedScale).isWithin(4f).of(0f)
        }
    }

    @Test
    fun highlightAndTravelStayTogetherForShortAndWrappedLyrics() {
        val short = PlayerLyricMotion(0f, 1, 56f, 1f, 0f)
        val wrapped = PlayerLyricMotion(0f, 1, 288f, 1f, 0f)
        assertThat(wrapped.durationMillis).isGreaterThan(short.durationMillis)
        val transition = LyricEmphasisTransition.settled(0).retarget(0f, 1)
        for (motion in listOf(short, wrapped)) {
            for (sample in 0..60) {
                val phase = motion.transform(sample / 60f)
                val position = motion.linePosition(transition.progressAt(phase))
                val emphasis = transition.emphasisAt(phase, 1)
                val color = lyricLineDisplayColor(Color.White.copy(alpha = 0f), Color.White, emphasis)
                assertThat(color.alpha).isWithin(1f / 255f).of(position)
                assertThat(transition.emphasisAt(phase, 0)).isWithin(0.001f).of(1f - position)
            }
        }
    }

    @Test
    fun fastChangePreservesPartiallyLitLinesThenCompletesTheNewHighlight() {
        val motion = PlayerLyricMotion(0f, 1, 56f, 1f, 0f)
        val first = LyricEmphasisTransition.settled(0).retarget(0f, 1)
        val phase = motion.transform(60f / motion.durationMillis)
        val next = first.retarget(phase, 2)
        for (index in 0..2) {
            assertThat(next.emphasisAt(phase, index)).isEqualTo(first.emphasisAt(phase, index))
        }
        val end = next.endPhase
        assertThat(next.emphasisAt(end, 2)).isEqualTo(1f)
        assertThat(next.emphasisAt(end, 1)).isEqualTo(0f)
    }

    @Test
    fun interruptedRowsNeverOvershootOrReverseAtHighRefreshRates() {
        for (speed in listOf(-900f, 0f, 240f, 10_000f)) {
            val motion = PlayerLyricMotion(0f, 1, 100f, 2f, speed)
            for (hz in listOf(60, 90, 120, 144)) {
                val frames = motion.durationMillis * hz / 1_000
                val positions = (0..frames).map { motion.transform(it.toFloat() / frames) }
                assertThat(positions).isInOrder()
                assertThat(positions.first()).isEqualTo(0f)
                assertThat(positions.last()).isEqualTo(1f)
            }
        }
    }

    @Test
    fun seekBaselineWaitsForTheTargetInsteadOfSettlingOnAnIntermediateLine() {
        assertThat(
            lyricSeekBaselineIndex(sourceIndex = 4, targetIndex = 20, currentIndex = 19),
        ).isNull()
        assertThat(
            lyricSeekBaselineIndex(sourceIndex = 4, targetIndex = 20, currentIndex = 20),
        ).isEqualTo(20)
        assertThat(
            lyricSeekBaselineIndex(sourceIndex = 4, targetIndex = 20, currentIndex = 21),
        ).isEqualTo(20)
        assertThat(
            lyricSeekBaselineIndex(sourceIndex = 20, targetIndex = 4, currentIndex = 5),
        ).isNull()
        assertThat(
            lyricSeekBaselineIndex(sourceIndex = 20, targetIndex = 4, currentIndex = 3),
        ).isEqualTo(4)
    }

    @Test
    fun duplicateTimestampSeekUsesTheSameCanonicalLineAsPlayback() {
        val lines = listOf(
            PlayerLyricLineUi(1_000L, "first"),
            PlayerLyricLineUi(1_000L, "second"),
            PlayerLyricLineUi(2_000L, "third"),
        )

        assertThat(canonicalLyricTargetIndex(lines, requestedIndex = 0)).isEqualTo(1)
        assertThat(canonicalLyricTargetIndex(lines, requestedIndex = 1)).isEqualTo(1)
        assertThat(canonicalLyricTargetIndex(lines, requestedIndex = 2)).isEqualTo(2)
    }

    @Test
    fun missingLyricLayoutIsNotConsideredASettledBaseline() {
        assertThat(lyricLayoutDeltaHasSettled(previousDelta = null, currentDelta = null)).isFalse()
        assertThat(lyricLayoutDeltaHasSettled(previousDelta = null, currentDelta = 0f)).isFalse()
        assertThat(lyricLayoutDeltaHasSettled(previousDelta = 10f, currentDelta = null)).isFalse()
        assertThat(lyricLayoutDeltaHasSettled(previousDelta = 10f, currentDelta = 10.4f)).isTrue()
        assertThat(lyricLayoutDeltaHasSettled(previousDelta = 10f, currentDelta = 10.6f)).isFalse()
    }
}
