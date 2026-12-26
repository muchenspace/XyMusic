package com.xymusic.app.app.navigation

import androidx.compose.animation.core.animateDp
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.tween
import androidx.compose.animation.core.updateTransition
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.isImeVisible
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.zIndex
import com.xymusic.app.feature.player.presentation.CompactPlayerMiniBarHeight
import com.xymusic.app.feature.player.presentation.PlayerMiniBarHeight
import com.xymusic.app.ui.theme.MainBackdropTheme
import com.xymusic.app.ui.theme.SelectedAmbientColors
import com.xymusic.app.ui.theme.XyMotion

@Immutable
internal class MainNavigationBackdrop(val palette: SelectedAmbientColors, val draw: DrawScope.() -> Unit)

@Immutable
internal data class MainNavigationLayoutConfig(
    val useNavigationRail: Boolean,
    val compactPlayerBar: Boolean,
    val hasPlayerItem: Boolean,
) {
    val miniPlayerHeight: Dp
        get() = if (hasPlayerItem) {
            if (compactPlayerBar) CompactPlayerMiniBarHeight else PlayerMiniBarHeight
        } else {
            0.dp
        }
}

@Immutable
internal data class MainNavigationChromeState(
    val showMainNavigation: Boolean,
    val showMiniPlayer: Boolean,
    val selectedMainDestination: MainDestination?,
)

@Immutable
internal data class MainNavigationChromeInsets(
    val primaryStartPadding: Dp,
    val primaryBottomPadding: Dp,
    val miniPlayerBottomPadding: Dp,
)

private data class MainNavigationChromeAnimationState(val showMainNavigation: Boolean, val showMiniPlayer: Boolean)

internal enum class MainNavigationContentLayout {
    Primary,
    Secondary,
    EdgeToEdge,
}

@Composable
internal fun MainNavigationLayout(
    config: MainNavigationLayoutConfig,
    chromeState: MainNavigationChromeState,
    snackbarHostState: SnackbarHostState,
    navigationRail: @Composable () -> Unit,
    bottomNavigation: @Composable () -> Unit,
    miniPlayer: @Composable (Modifier) -> Unit,
    modifier: Modifier = Modifier,
    backdrop: MainNavigationBackdrop? = null,
    onImeVisibilityChanged: (Boolean) -> Unit = {},
    content: @Composable (MainNavigationChromeInsets) -> Unit,
) {
    val chromeMotion = rememberMainNavigationChromeMotion(config, chromeState)

    Box(modifier = modifier.fillMaxSize()) {
        if (backdrop != null) {
            Spacer(Modifier.matchParentSize().graphicsLayer().drawBehind(backdrop.draw))
        }
        MainBackdropTheme(palette = backdrop?.palette) {
            content(chromeMotion.insets)
            MainNavigationChrome(
                motion = chromeMotion,
                navigationRail = navigationRail,
                bottomNavigation = bottomNavigation,
            )
        }
        // The bar belongs to the player and must not inherit the library's optional cover tint.
        MainMiniPlayer(chromeMotion, miniPlayer, onImeVisibilityChanged)
        MainNavigationSnackbar(
            snackbarHostState = snackbarHostState,
            insets = chromeMotion.insets,
        )
    }
}

@Composable
private fun rememberMainNavigationChromeMotion(
    config: MainNavigationLayoutConfig,
    chromeState: MainNavigationChromeState,
): MainNavigationChromeMotion {
    val chromeTransition =
        updateTransition(
            targetState = chromeState.animationState(),
            label = "mainNavigationChrome",
        )
    val navigationAlpha =
        chromeTransition.animateFloat(
            transitionSpec = {
                tween(
                    durationMillis = chromeTransitionDuration(),
                    easing = XyMotion.NavigationEasing,
                )
            },
            label = "mainNavigationAlpha",
        ) { state ->
            if (state.showMainNavigation) 1f else 0f
        }
    val miniPlayerAlpha =
        chromeTransition.animateFloat(
            transitionSpec = {
                tween(
                    durationMillis = chromeTransitionDuration(),
                    easing = XyMotion.NavigationEasing,
                )
            },
            label = "miniPlayerAlpha",
        ) { state ->
            if (state.showMiniPlayer) 1f else 0f
        }
    val miniPlayerBottomOffset =
        chromeTransition.animateDp(
            transitionSpec = {
                tween(
                    durationMillis = chromeTransitionDuration(),
                    easing = XyMotion.NavigationEasing,
                )
            },
            label = "miniPlayerBottomOffset",
        ) { state ->
            state.primaryNavigationBottomPadding(config)
        }
    val targetInsets =
        MainNavigationChromeInsets(
            primaryStartPadding = chromeState.primaryStartPadding(config),
            primaryBottomPadding =
            chromeState.miniPlayerBottomPadding(config) +
                chromeState.primaryNavigationBottomPadding(config),
            miniPlayerBottomPadding = chromeState.miniPlayerBottomPadding(config),
        )
    val visibility =
        mainNavigationChromeVisibility(
            config = config,
            currentState = chromeTransition.currentState,
            targetState = chromeTransition.targetState,
        )
    return MainNavigationChromeMotion(
        navigationAlpha = navigationAlpha,
        miniPlayerAlpha = miniPlayerAlpha,
        miniPlayerBottomOffset = miniPlayerBottomOffset,
        miniPlayerStartPadding = targetInsets.primaryStartPadding,
        insets = targetInsets,
        showNavigationRail = visibility.showNavigationRail,
        showBottomNavigation = visibility.showBottomNavigation,
        showMiniPlayer = visibility.showMiniPlayer,
    )
}

@Composable
private fun BoxScope.MainNavigationChrome(
    motion: MainNavigationChromeMotion,
    navigationRail: @Composable () -> Unit,
    bottomNavigation: @Composable () -> Unit,
) {
    if (motion.showNavigationRail) {
        Box(
            modifier =
            Modifier
                .zIndex(NAVIGATION_CHROME_Z_INDEX)
                .graphicsLayer { alpha = motion.navigationAlpha.value },
        ) {
            navigationRail()
        }
    }
    if (motion.showBottomNavigation) {
        Box(
            modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .zIndex(NAVIGATION_CHROME_Z_INDEX)
                .graphicsLayer { alpha = motion.navigationAlpha.value },
        ) {
            bottomNavigation()
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun BoxScope.MainMiniPlayer(
    motion: MainNavigationChromeMotion,
    miniPlayer: @Composable (Modifier) -> Unit,
    onImeVisibilityChanged: (Boolean) -> Unit,
) {
    // Isolate IME reads to the mini-player slot so MainNavHost and PlayerTransitionOverlay
    // never recompose when the keyboard opens or closes.
    val imeVisible = WindowInsets.isImeVisible
    LaunchedEffect(imeVisible) { onImeVisibilityChanged(imeVisible) }
    if (!motion.showMiniPlayer || imeVisible) return
    Box(
        modifier =
        Modifier
            .align(Alignment.BottomCenter)
            .zIndex(MINI_PLAYER_Z_INDEX)
            .graphicsLayer {
                alpha = motion.miniPlayerAlpha.value
                translationY = -motion.miniPlayerBottomOffset.value.toPx()
            },
    ) {
        miniPlayer(Modifier.mainNavigationMiniPlayerModifier(motion.miniPlayerStartPadding))
    }
}

@Composable
private fun BoxScope.MainNavigationSnackbar(snackbarHostState: SnackbarHostState, insets: MainNavigationChromeInsets) {
    SnackbarHost(
        hostState = snackbarHostState,
        modifier =
        Modifier
            .align(Alignment.BottomCenter)
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(
                    WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                ),
            ).padding(
                start = insets.primaryStartPadding,
                bottom = insets.primaryBottomPadding,
            ).zIndex(SNACKBAR_Z_INDEX),
    )
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
internal fun MainNavigationRouteLayout(
    layout: MainNavigationContentLayout,
    config: MainNavigationLayoutConfig,
    chromeInsets: MainNavigationChromeInsets,
    modifier: Modifier = Modifier,
    content: @Composable () -> Unit,
) {
    val miniPlayerBottom = if (WindowInsets.isImeVisible) 0.dp else chromeInsets.miniPlayerBottomPadding
    val primaryBottom = if (WindowInsets.isImeVisible) {
        (chromeInsets.primaryBottomPadding - chromeInsets.miniPlayerBottomPadding).coerceAtLeast(0.dp)
    } else {
        chromeInsets.primaryBottomPadding
    }
    val layoutModifier =
        when (layout) {
            MainNavigationContentLayout.Primary ->
                Modifier
                    .windowInsetsPadding(
                        WindowInsets.safeDrawing.only(
                            WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
                        ),
                    )
                    .padding(
                        start = chromeInsets.primaryStartPadding,
                        bottom = primaryBottom,
                    )

            MainNavigationContentLayout.Secondary ->
                Modifier
                    .windowInsetsPadding(WindowInsets.safeDrawing)
                    .padding(bottom = miniPlayerBottom)

            MainNavigationContentLayout.EdgeToEdge ->
                if (config.hasPlayerItem) {
                    Modifier
                        .windowInsetsPadding(
                            WindowInsets.safeDrawing.only(WindowInsetsSides.Bottom),
                        ).padding(bottom = miniPlayerBottom)
                } else {
                    Modifier
                }
        }

    Box(
        modifier =
        modifier
            .fillMaxSize()
            .zIndex(PRIMARY_CONTENT_Z_INDEX)
            .then(layoutModifier),
    ) {
        content()
    }
}

internal fun mainNavigationChromeState(
    config: MainNavigationLayoutConfig,
    currentRoute: String?,
    lastSelectedMainDestination: MainDestination? = null,
    imeVisible: Boolean = false,
): MainNavigationChromeState {
    val foregroundRoute = currentRoute ?: MainDestination.Home.route
    return MainNavigationChromeState(
        showMainNavigation = shouldShowMainBottomBar(foregroundRoute),
        showMiniPlayer = config.hasPlayerItem && !imeVisible,
        selectedMainDestination =
        MainDestination.fromRoute(foregroundRoute) ?: lastSelectedMainDestination,
    )
}

internal fun mainNavigationContentLayout(route: String?): MainNavigationContentLayout = when {
    MainDestination.fromRoute(route) != null -> MainNavigationContentLayout.Primary
    route == PlaylistDestination.Detail.route -> MainNavigationContentLayout.EdgeToEdge
    else -> MainNavigationContentLayout.Secondary
}

@Composable
private fun Modifier.mainNavigationMiniPlayerModifier(startPadding: Dp): Modifier = this.windowInsetsPadding(
    WindowInsets.safeDrawing.only(
        WindowInsetsSides.Horizontal + WindowInsetsSides.Bottom,
    ),
).padding(start = startPadding)

private fun chromeTransitionDuration(): Int = XyMotion.Standard

private fun MainNavigationChromeState.primaryNavigationBottomPadding(config: MainNavigationLayoutConfig): Dp =
    if (!config.useNavigationRail && showMainNavigation) MainNavigationBarHeight else 0.dp

private fun MainNavigationChromeAnimationState.primaryNavigationBottomPadding(config: MainNavigationLayoutConfig): Dp =
    if (!config.useNavigationRail && showMainNavigation) MainNavigationBarHeight else 0.dp

private fun MainNavigationChromeState.primaryStartPadding(config: MainNavigationLayoutConfig): Dp =
    if (config.useNavigationRail && showMainNavigation) MainNavigationRailWidth else 0.dp

private fun MainNavigationChromeState.miniPlayerBottomPadding(config: MainNavigationLayoutConfig): Dp =
    if (showMiniPlayer) config.miniPlayerHeight else 0.dp

private fun mainNavigationChromeVisibility(
    config: MainNavigationLayoutConfig,
    currentState: MainNavigationChromeAnimationState,
    targetState: MainNavigationChromeAnimationState,
): MainNavigationChromeVisibility {
    val mainNavigationVisible = currentState.showMainNavigation || targetState.showMainNavigation
    return MainNavigationChromeVisibility(
        showNavigationRail = config.useNavigationRail && mainNavigationVisible,
        showBottomNavigation = !config.useNavigationRail && mainNavigationVisible,
        showMiniPlayer = currentState.showMiniPlayer || targetState.showMiniPlayer,
    )
}

private fun MainNavigationChromeState.animationState() = MainNavigationChromeAnimationState(
    showMainNavigation = showMainNavigation,
    showMiniPlayer = showMiniPlayer,
)

private data class MainNavigationChromeMotion(
    val navigationAlpha: State<Float>,
    val miniPlayerAlpha: State<Float>,
    val miniPlayerBottomOffset: State<Dp>,
    val miniPlayerStartPadding: Dp,
    val insets: MainNavigationChromeInsets,
    val showNavigationRail: Boolean,
    val showBottomNavigation: Boolean,
    val showMiniPlayer: Boolean,
)

private data class MainNavigationChromeVisibility(
    val showNavigationRail: Boolean,
    val showBottomNavigation: Boolean,
    val showMiniPlayer: Boolean,
)

private const val PRIMARY_CONTENT_Z_INDEX = 1f
private const val NAVIGATION_CHROME_Z_INDEX = 2f
private const val MINI_PLAYER_Z_INDEX = 2.5f
private const val SNACKBAR_Z_INDEX = 3f
