package com.xymusic.app.app.navigation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.click
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.domain.artwork.ArtworkPalette
import com.xymusic.app.domain.artwork.ArtworkSwatch
import com.xymusic.app.domain.artwork.Rgb
import com.xymusic.app.testing.ComposeTestApplication
import com.xymusic.app.ui.theme.DarkColors
import com.xymusic.app.ui.theme.DarkXyColors
import com.xymusic.app.ui.theme.LightColors
import com.xymusic.app.ui.theme.LightXyColors
import com.xymusic.app.ui.theme.XyMusicTheme
import com.xymusic.app.ui.theme.screenContainerColor
import com.xymusic.app.ui.theme.xyColors
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = ComposeTestApplication::class, qualifiers = "w360dp-h640dp")
class MainNavigationLayoutComposeTest {
    @get:Rule
    val composeRule = createComposeRule()

    @Test
    fun backdropUpdatesControlsAndSurfacesWithoutRecreatingTheRoute() {
        fun artwork(color: Color): MainNavigationBackdrop {
            val palette = ArtworkPalette(ArtworkSwatch(Rgb(color.toArgb() and 0xffffff), 1.0))
            return MainNavigationBackdrop(palette) { drawRect(color) }
        }

        var backdrop by mutableStateOf<MainNavigationBackdrop?>(null)
        var dark by mutableStateOf(false)
        var container = Color.Unspecified
        var bar = Color.Unspecified
        var navigationAccent = Color.Unspecified
        var playerSurface = Color.Unspecified
        lateinit var colors: ColorScheme
        lateinit var routeState: Any
        composeRule.setContent {
            XyMusicTheme(darkTheme = dark) {
                MainNavigationLayout(
                    config = phoneConfig(),
                    chromeState = homeChrome(),
                    snackbarHostState = remember { SnackbarHostState() },
                    navigationRail = {},
                    bottomNavigation = {
                        bar = screenContainerColor(MaterialTheme.colorScheme.surface)
                        navigationAccent = MaterialTheme.colorScheme.primary
                    },
                    miniPlayer = { playerSurface = MaterialTheme.xyColors.floatingSurface },
                    backdrop = backdrop,
                ) {
                    routeState = remember { Any() }
                    container = screenContainerColor()
                    colors = MaterialTheme.colorScheme
                }
            }
        }
        composeRule.waitForIdle()
        val original = routeState
        assertThat(container).isEqualTo(LightColors.background)
        assertThat(bar).isEqualTo(LightColors.surface)
        assertThat(colors.primary).isEqualTo(LightColors.primary)
        assertThat(colors.surfaceContainerLow).isEqualTo(LightColors.surfaceContainerLow)

        composeRule.runOnIdle { backdrop = artwork(Color(0xFF2459CC)) }
        composeRule.waitForIdle()
        assertThat(container).isEqualTo(Color.Transparent)
        assertThat(bar).isEqualTo(Color.Transparent)
        assertThat(colors.primary).isEqualTo(colors.onSurface)
        assertThat(colors.surfaceContainerLow.blue).isGreaterThan(colors.surfaceContainerLow.red)
        assertThat(navigationAccent).isEqualTo(colors.primary)
        assertThat(colors.surfaceContainerLow).isNotEqualTo(LightColors.surfaceContainerLow)
        assertThat(playerSurface).isEqualTo(LightXyColors.floatingSurface)
        assertReadableTones(colors)

        val lightBlue = colors
        composeRule.runOnIdle { dark = true }
        composeRule.waitForIdle()
        assertThat(container).isEqualTo(Color.Transparent)
        assertThat(colors.primary.luminance()).isGreaterThan(lightBlue.primary.luminance())
        assertThat(colors.surfaceContainerLow.luminance()).isLessThan(lightBlue.surfaceContainerLow.luminance())
        assertThat(colors.surfaceContainerLow).isNotEqualTo(DarkColors.surfaceContainerLow)
        assertReadableTones(colors)

        val darkBlue = colors
        composeRule.runOnIdle { backdrop = artwork(Color(0xFFC34E29)) }
        composeRule.waitForIdle()
        assertThat(colors.primary).isEqualTo(colors.onSurface)
        assertThat(colors.surfaceContainerLow.red).isGreaterThan(colors.surfaceContainerLow.blue)
        assertThat(navigationAccent).isEqualTo(colors.primary)
        assertThat(colors.surfaceContainerLow).isNotEqualTo(darkBlue.surfaceContainerLow)
        assertThat(colors.surfaceContainerHighest).isNotEqualTo(darkBlue.surfaceContainerHighest)
        assertThat(colors.outlineVariant).isNotEqualTo(darkBlue.outlineVariant)
        assertThat(playerSurface).isEqualTo(DarkXyColors.floatingSurface)
        assertReadableTones(colors)

        composeRule.runOnIdle { backdrop = null }
        composeRule.waitForIdle()
        assertThat(container).isEqualTo(DarkColors.background)
        assertThat(bar).isEqualTo(DarkColors.surface)
        assertThat(colors.primary).isEqualTo(DarkColors.primary)
        assertThat(colors.surfaceContainerLow).isEqualTo(DarkColors.surfaceContainerLow)
        assertThat(routeState).isSameInstanceAs(original)
    }

    private fun assertReadableTones(colors: ColorScheme) {
        fun contrast(first: Color, second: Color): Float {
            val a = first.luminance()
            val b = second.luminance()
            return (maxOf(a, b) + 0.05f) / (minOf(a, b) + 0.05f)
        }

        assertThat(contrast(colors.primary, colors.onPrimary)).isAtLeast(4.5f)
        assertThat(contrast(colors.onSurfaceVariant, colors.surfaceContainerLow)).isAtLeast(4.5f)
        assertThat(contrast(colors.onPrimaryContainer, colors.primaryContainer)).isAtLeast(4.5f)
    }

    @Test
    fun primaryContentChangesInsetAtTheChromeStateBoundaryOnly() {
        val config = phoneConfig()
        var chromeState by mutableStateOf(homeChrome())
        val contentHeights = mutableListOf<Int>()

        composeRule.setContent {
            XyMusicTheme {
                MainNavigationLayout(
                    config = config,
                    chromeState = chromeState,
                    snackbarHostState = remember { SnackbarHostState() },
                    navigationRail = {},
                    bottomNavigation = { Box(Modifier.fillMaxWidth().height(MainNavigationBarHeight)) },
                    miniPlayer = { modifier ->
                        Box(modifier.fillMaxWidth().height(config.miniPlayerHeight))
                    },
                ) { chromeInsets ->
                    MainNavigationRouteLayout(
                        layout = MainNavigationContentLayout.Primary,
                        config = config,
                        chromeInsets = chromeInsets,
                    ) {
                        Box(
                            Modifier
                                .fillMaxSize()
                                .onSizeChanged { contentHeights += it.height }
                                .testTag(PRIMARY_CONTENT_TAG),
                        )
                    }
                }
            }
        }
        composeRule.waitForIdle()

        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { chromeState = secondaryChrome() }
        repeat(8) {
            composeRule.mainClock.advanceTimeBy(40L)
            composeRule.waitForIdle()
        }
        composeRule.mainClock.autoAdvance = true

        assertThat(contentHeights.distinct().size).isAtMost(2)
        assertThat(contentHeights.last()).isGreaterThan(contentHeights.first())
    }

    @Test
    fun miniPlayerMovesContinuouslyWhenBottomNavigationLeaves() {
        val config = phoneConfig()
        var chromeState by mutableStateOf(homeChrome())

        composeRule.setContent {
            XyMusicTheme {
                MainNavigationLayout(
                    config = config,
                    chromeState = chromeState,
                    snackbarHostState = remember { SnackbarHostState() },
                    navigationRail = {},
                    bottomNavigation = { Box(Modifier.fillMaxWidth().height(MainNavigationBarHeight)) },
                    miniPlayer = { modifier ->
                        Box(
                            modifier
                                .fillMaxWidth()
                                .height(config.miniPlayerHeight)
                                .testTag(MINI_PLAYER_TAG),
                        )
                    },
                ) { chromeInsets ->
                    MainNavigationRouteLayout(
                        layout = MainNavigationContentLayout.Secondary,
                        config = config,
                        chromeInsets = chromeInsets,
                    ) {
                        Box(Modifier.fillMaxSize())
                    }
                }
            }
        }
        composeRule.waitForIdle()

        val positions = mutableListOf(miniPlayerTop())
        composeRule.mainClock.autoAdvance = false
        composeRule.runOnIdle { chromeState = secondaryChrome() }
        repeat(8) {
            composeRule.mainClock.advanceTimeBy(40L)
            composeRule.waitForIdle()
            positions += miniPlayerTop()
        }
        composeRule.mainClock.autoAdvance = true

        positions.zipWithNext().forEach { (previous, next) ->
            assertThat(next + POSITION_TOLERANCE_PX).isAtLeast(previous)
        }
        assertThat(positions.last()).isGreaterThan(positions.first() + POSITION_TOLERANCE_PX)
    }

    @Test
    fun chromeReceivesTouchAboveNavigationContent() {
        val config = phoneConfig()
        var miniPlayerClicks = 0
        var contentClicks = 0

        composeRule.setContent {
            XyMusicTheme {
                MainNavigationLayout(
                    config = config,
                    chromeState = homeChrome(),
                    snackbarHostState = remember { SnackbarHostState() },
                    navigationRail = {},
                    bottomNavigation = {},
                    miniPlayer = { modifier ->
                        Box(
                            modifier
                                .fillMaxWidth()
                                .height(config.miniPlayerHeight)
                                .clickable { miniPlayerClicks++ }
                                .testTag(MINI_PLAYER_TAG),
                        )
                    },
                ) { _ ->
                    Box(
                        Modifier
                            .fillMaxSize()
                            .clickable { contentClicks++ }
                            .testTag(CONTENT_TAG),
                    )
                }
            }
        }

        composeRule.onNodeWithTag(MINI_PLAYER_TAG).performTouchInput { click() }

        composeRule.runOnIdle {
            assertThat(miniPlayerClicks).isEqualTo(1)
            assertThat(contentClicks).isEqualTo(0)
        }
    }

    private fun miniPlayerTop(): Float =
        composeRule.onNodeWithTag(MINI_PLAYER_TAG).fetchSemanticsNode().boundsInRoot.top

    private fun phoneConfig() = MainNavigationLayoutConfig(
        useNavigationRail = false,
        compactPlayerBar = false,
        hasPlayerItem = true,
    )

    private fun homeChrome() = MainNavigationChromeState(
        showMainNavigation = true,
        showMiniPlayer = true,
        selectedMainDestination = MainDestination.Home,
    )

    private fun secondaryChrome() = MainNavigationChromeState(
        showMainNavigation = false,
        showMiniPlayer = true,
        selectedMainDestination = MainDestination.Home,
    )

    private companion object {
        const val PRIMARY_CONTENT_TAG = "main_navigation_primary_content"
        const val MINI_PLAYER_TAG = "main_navigation_mini_player"
        const val CONTENT_TAG = "main_navigation_content"
        const val POSITION_TOLERANCE_PX = 0.5f
    }
}
