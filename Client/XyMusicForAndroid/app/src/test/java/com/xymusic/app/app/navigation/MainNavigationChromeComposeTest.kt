package com.xymusic.app.app.navigation

import android.graphics.Bitmap
import android.graphics.Canvas
import android.view.View
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.assertHeightIsEqualTo
import androidx.compose.ui.test.assertIsNotSelected
import androidx.compose.ui.test.assertIsSelected
import androidx.compose.ui.test.assertWidthIsEqualTo
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performClick
import androidx.compose.ui.unit.dp
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.XyMusicTheme
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode

@RunWith(RobolectricTestRunner::class)
@Config(
    sdk = [34],
    application = ComposeTestApplication::class,
    qualifiers = "w740dp-h320dp-land",
)
class MainNavigationChromeComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun bottomBarMovesSelectionWithoutMovingItsDestinations() {
        val destination = mutableStateOf<MainDestination>(MainDestination.Home)
        composeRule.setContent {
            XyMusicTheme {
                MainNavigationBar(
                    currentDestination = destination.value,
                    onDestinationSelected = { destination.value = it },
                )
            }
        }
        val home = composeRule.onNodeWithTag(MainNavigationTestTags.Home)
        val mine = composeRule.onNodeWithTag(MainNavigationTestTags.Mine)
        val homeBounds = home.assertHeightIsEqualTo(64.dp).assertIsSelected().fetchSemanticsNode().boundsInRoot
        val mineBounds = mine.assertHeightIsEqualTo(64.dp).assertIsNotSelected().fetchSemanticsNode().boundsInRoot
        assertThat(homeBounds.right).isAtMost(mineBounds.left + 1f)
        mine.performClick()
        composeRule.waitForIdle()
        assertThat(home.assertIsNotSelected().fetchSemanticsNode().boundsInRoot).isEqualTo(homeBounds)
        assertThat(mine.assertIsSelected().fetchSemanticsNode().boundsInRoot).isEqualTo(mineBounds)
    }

    @Test
    @GraphicsMode(GraphicsMode.Mode.NATIVE)
    fun selectionTravelsBetweenTheTwoStationaryTabs() {
        val destination = mutableStateOf(MainDestination.Home)
        lateinit var view: View
        var indicatorColor = 0
        composeRule.mainClock.autoAdvance = false
        composeRule.setContent {
            XyMusicTheme {
                view = LocalView.current
                indicatorColor = MaterialTheme.colorScheme.onSurface.toArgb()
                MainNavigationBar(destination.value) { destination.value = it }
            }
        }
        val home = composeRule.onNodeWithTag(MainNavigationTestTags.Home).fetchSemanticsNode().boundsInRoot
        val mine = composeRule.onNodeWithTag(MainNavigationTestTags.Mine).fetchSemanticsNode().boundsInRoot
        fun indicatorCenter() = composeRule.runOnIdle {
            val pixels = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
            try {
                view.draw(Canvas(pixels))
                val row = home.bottom.toInt() - 2
                val ink = (0 until pixels.width).filter { pixels.getPixel(it, row) == indicatorColor }
                assertThat(ink).isNotEmpty()
                ink.average().toFloat()
            } finally {
                pixels.recycle()
            }
        }

        assertThat(indicatorCenter()).isWithin(1f).of(home.center.x)
        composeRule.runOnIdle {
            destination.value = MainDestination.Mine
            Snapshot.sendApplyNotifications()
        }
        composeRule.mainClock.advanceTimeByFrame()
        composeRule.onNodeWithTag(MainNavigationTestTags.Mine).assertIsSelected()
        composeRule.mainClock.advanceTimeBy(96L)
        val between = indicatorCenter()
        assertThat(between).isGreaterThan(home.center.x)
        assertThat(between).isLessThan(mine.center.x)
        composeRule.mainClock.advanceTimeBy(360L)
        assertThat(indicatorCenter()).isWithin(1f).of(mine.center.x)
    }

    @Test
    fun navigationRailFillsCompactLandscapeHeight() {
        val destination = mutableStateOf<MainDestination>(MainDestination.Home)
        composeRule.setContent {
            XyMusicTheme {
                Box(modifier = Modifier.size(width = 200.dp, height = 240.dp)) {
                    MainNavigationRail(
                        currentDestination = destination.value,
                        onDestinationSelected = { destination.value = it },
                        modifier = Modifier.testTag(NAVIGATION_RAIL_TAG),
                    )
                }
            }
        }

        composeRule
            .onNodeWithTag(NAVIGATION_RAIL_TAG)
            .assertWidthIsEqualTo(72.dp)
            .assertHeightIsEqualTo(240.dp)
        val home = composeRule.onNodeWithTag(MainNavigationTestTags.Home)
        val mine = composeRule.onNodeWithTag(MainNavigationTestTags.Mine)
        val top = home.assertIsSelected().fetchSemanticsNode().boundsInRoot
        val bottom = mine.assertIsNotSelected().fetchSemanticsNode().boundsInRoot
        assertThat(top.bottom).isAtMost(bottom.top + 1f)
        mine.performClick()
        mine.assertIsSelected()
        home.assertIsNotSelected()
    }

    private companion object {
        const val NAVIGATION_RAIL_TAG = "main_navigation_rail"
    }
}
