package com.xymusic.app.feature.player.presentation

import com.google.common.truth.Truth.assertThat
import com.xymusic.app.ui.theme.XyMotion
import org.junit.Test

class PlayerDismissMotionTest {
    @Test
    fun releaseCurveContinuesTheFingerSpeedAndNeverOvershoots() {
        val release = playerDismissEasing(600f, 2_000f, 300)
        val step = 0.001f
        val initialSpeed = release.transform(step) * 600f / (step * 0.3f)
        assertThat(initialSpeed).isWithin(50f).of(2_000f)
        for (distance in listOf(0f, 1f, 100f, 600f)) {
            val easing = playerDismissEasing(distance, 8_000f, 150)
            val samples = (0..100).map { easing.transform(it / 100f) }
            assertThat(samples).isInOrder()
            assertThat(samples.first()).isEqualTo(0f)
            assertThat(samples.last()).isEqualTo(1f)
        }
    }

    @Test
    fun dragOffsetAccumulatesImmediatelyAndStaysWithinTheDismissBounds() {
        val afterFirstDelta =
            updatePlayerDismissOffset(
                currentOffsetPx = 24f,
                dragDeltaPx = 56f,
                maxOffsetPx = 180f,
            )
        val afterSecondDelta =
            updatePlayerDismissOffset(
                currentOffsetPx = afterFirstDelta,
                dragDeltaPx = 140f,
                maxOffsetPx = 180f,
            )

        assertThat(afterFirstDelta).isEqualTo(80f)
        assertThat(afterSecondDelta).isEqualTo(180f)
    }

    @Test
    fun upwardDragCannotMoveThePlayerAboveItsRestingPosition() {
        assertThat(
            updatePlayerDismissOffset(
                currentOffsetPx = 24f,
                dragDeltaPx = -56f,
                maxOffsetPx = 180f,
            ),
        ).isEqualTo(0f)
    }

    @Test
    fun shortSlowReleaseRestoresThePlayer() {
        assertThat(
            resolvePlayerDismissTarget(
                offsetPx = 179f,
                releaseVelocityPxPerSecond = 999f,
                distanceThresholdPx = 180f,
                velocityThresholdPxPerSecond = 1_000f,
            ),
        ).isEqualTo(PlayerDismissTarget.Restore)
    }

    @Test
    fun releasePastTheDistanceThresholdDismissesThePlayer() {
        assertThat(
            resolvePlayerDismissTarget(
                offsetPx = 180f,
                releaseVelocityPxPerSecond = 0f,
                distanceThresholdPx = 180f,
                velocityThresholdPxPerSecond = 1_000f,
            ),
        ).isEqualTo(PlayerDismissTarget.Dismiss)
    }

    @Test
    fun shortFastDownwardReleaseDismissesThePlayer() {
        assertThat(
            resolvePlayerDismissTarget(
                offsetPx = 24f,
                releaseVelocityPxPerSecond = 1_001f,
                distanceThresholdPx = 180f,
                velocityThresholdPxPerSecond = 1_000f,
            ),
        ).isEqualTo(PlayerDismissTarget.Dismiss)
    }

    @Test
    fun fastUpwardReleaseRestoresEvenPastTheDistanceThreshold() {
        assertThat(
            resolvePlayerDismissTarget(
                offsetPx = 300f,
                releaseVelocityPxPerSecond = -1_001f,
                distanceThresholdPx = 180f,
                velocityThresholdPxPerSecond = 1_000f,
            ),
        ).isEqualTo(PlayerDismissTarget.Restore)
    }

    @Test
    fun fullDistanceDismissUsesTheStandardDuration() {
        assertThat(
            playerDismissDurationMillis(
                offsetPx = 0f,
                maxOffsetPx = 1_000f,
            ),
        ).isEqualTo(XyMotion.Standard)
    }

    @Test
    fun nearlyCompletedDragFinishesFasterThanAFullDismiss() {
        val duration =
            playerDismissDurationMillis(
                offsetPx = 900f,
                maxOffsetPx = 1_000f,
            )

        assertThat(duration).isAtLeast(XyMotion.Fast)
        assertThat(duration).isLessThan(XyMotion.Standard)
    }

    @Test
    fun fastDownwardFlingUsesTheMinimumDismissDuration() {
        assertThat(
            playerDismissDurationMillis(
                offsetPx = 200f,
                maxOffsetPx = 1_000f,
                releaseVelocityPxPerSecond = 8_000f,
            ),
        ).isEqualTo(XyMotion.Fast)
    }

    @Test
    fun surfaceAlreadyAtTheDismissTargetCompletesImmediately() {
        assertThat(
            playerDismissDurationMillis(
                offsetPx = 1_000f,
                maxOffsetPx = 1_000f,
            ),
        ).isEqualTo(XyMotion.Instant)
    }
}
