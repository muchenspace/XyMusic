package com.xymusic.app.app.navigation

import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.navigation.NavGraphBuilder
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.createGraph
import androidx.navigation.navArgument
import com.xymusic.app.app.home.HomeScreen
import com.xymusic.app.app.mine.MineScreen
import com.xymusic.app.core.ui.media.CatalogPlayback
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.core.ui.media.LocalCatalogPlayback
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.feature.catalog.presentation.AlbumDetailRoute
import com.xymusic.app.feature.catalog.presentation.ArtistDetailRoute
import com.xymusic.app.feature.library.presentation.LibraryScreen
import com.xymusic.app.feature.library.presentation.LibraryTab
import com.xymusic.app.feature.library.presentation.MemoriesScreen
import com.xymusic.app.feature.playlist.presentation.PlaylistRoute
import com.xymusic.app.feature.playlist.presentation.PlaylistRouteArgs
import com.xymusic.app.feature.search.presentation.SearchScreen
import com.xymusic.app.feature.settings.presentation.SettingsScreen
import com.xymusic.app.ui.theme.RouteMotion

internal fun routeMotion(from: String?, to: String?, pop: Boolean): RouteMotion = when {
    from == to -> RouteMotion.Peer
    MainDestination.fromRoute(from) != null && MainDestination.fromRoute(to) != null -> RouteMotion.Peer
    pop -> RouteMotion.Back
    else -> RouteMotion.Forward
}

private const val LIBRARY_TAB_ARGUMENT = "libraryTab"
private val LIBRARY_ROUTE =
    "${MainSecondaryDestination.Library.route}?$LIBRARY_TAB_ARGUMENT={$LIBRARY_TAB_ARGUMENT}"

@Composable
internal fun MainNavHost(
    navController: NavHostController,
    onTrackPlay: (List<CatalogTrackUi>, CatalogTrackUi) -> Unit,
    onTrackMore: (String) -> Unit,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    serverEndpoint: ServerEndpoint,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
    layoutConfig: MainNavigationLayoutConfig,
    chromeInsets: MainNavigationChromeInsets,
    playback: CatalogPlayback,
    modifier: Modifier = Modifier,
    onAlbumPlay: (String) -> Unit = {},
) {
    val hostState =
        remember {
            MainNavHostState(
                onTrackPlay = onTrackPlay,
                onAlbumPlay = onAlbumPlay,
                onTrackMore = onTrackMore,
                isDarkTheme = isDarkTheme,
                onToggleTheme = onToggleTheme,
                serverEndpoint = serverEndpoint,
                onServerEndpointChanged = onServerEndpointChanged,
                layoutConfig = layoutConfig,
                chromeInsets = chromeInsets,
            )
        }.apply {
            this.onTrackPlay = onTrackPlay
            this.onAlbumPlay = onAlbumPlay
            this.onTrackMore = onTrackMore
            this.isDarkTheme = isDarkTheme
            this.onToggleTheme = onToggleTheme
            this.serverEndpoint = serverEndpoint
            this.onServerEndpointChanged = onServerEndpointChanged
            this.layoutConfig = layoutConfig
            this.chromeInsets = chromeInsets
        }
    val graph =
        remember(navController, hostState) {
            buildMainNavGraph(navController = navController, hostState = hostState)
        }
    CompositionLocalProvider(LocalCatalogPlayback provides playback) {
        val layoutDirection = LocalLayoutDirection.current
        NavHost(
            navController = navController,
            graph = graph,
            modifier = modifier,
            enterTransition = {
                routeMotion(initialState.destination.route, targetState.destination.route, pop = false)
                    .enter(layoutDirection)
            },
            exitTransition = {
                routeMotion(initialState.destination.route, targetState.destination.route, pop = false)
                    .exit(layoutDirection)
            },
            popEnterTransition = {
                routeMotion(initialState.destination.route, targetState.destination.route, pop = true)
                    .enter(layoutDirection)
            },
            popExitTransition = {
                routeMotion(initialState.destination.route, targetState.destination.route, pop = true)
                    .exit(layoutDirection)
            },
        )
    }
}

private fun buildMainNavGraph(navController: NavHostController, hostState: MainNavHostState) =
    navController.createGraph(startDestination = MainDestination.Home.route) {
        addPrimaryRoutes(navController = navController, hostState = hostState)
        addSecondaryRoutes(navController = navController, hostState = hostState)
    }

private fun NavGraphBuilder.addPrimaryRoutes(navController: NavHostController, hostState: MainNavHostState) {
    composable(route = MainDestination.Home.route) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Primary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            HomeScreen(
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
                onTrackPlay = { tracks, track -> hostState.onTrackPlay(tracks, track) },
                onAlbumClick = { albumId ->
                    navController.navigate(CatalogDestination.AlbumDetail.createRoute(albumId))
                },
                onAlbumPlay = { albumId -> hostState.onAlbumPlay(albumId) },
                onSearchClick = {
                    navController.navigate(MainSecondaryDestination.Search.route) {
                        launchSingleTop = true
                    }
                },
                isDarkTheme = hostState.isDarkTheme,
                onToggleTheme = { hostState.onToggleTheme() },
                onProfileClick = {
                    navController.navigateMain(MainDestination.Mine.route)
                },
            )
        }
    }
    composable(route = MainDestination.Mine.route) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Primary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            MineScreen(
                onJournal = {
                    navController.navigate(MainSecondaryDestination.Journal.route) { launchSingleTop = true }
                },
                onMemories = {
                    navController.navigate(MainSecondaryDestination.Memories.route) { launchSingleTop = true }
                },
                onPlaylistClick = { navController.navigate(PlaylistDestination.Detail.createRoute(it)) },
                onOpenLibrary = { tab ->
                    navController.navigate(libraryRoute(tab)) {
                        launchSingleTop = true
                    }
                },
                onOpenSettings = {
                    navController.navigate(MainSecondaryDestination.Settings.route) {
                        launchSingleTop = true
                    }
                },
            )
        }
    }
}

private fun NavGraphBuilder.addSecondaryRoutes(navController: NavHostController, hostState: MainNavHostState) {
    listOf(MainSecondaryDestination.Journal, MainSecondaryDestination.Memories).forEach { destination ->
        composable(route = destination.route) {
            MainNavigationRouteLayout(
                layout = MainNavigationContentLayout.Secondary,
                config = hostState.layoutConfig,
                chromeInsets = hostState.chromeInsets,
            ) {
                MemoriesScreen(
                    journal = destination == MainSecondaryDestination.Journal,
                    onBack = navController::navigateUp,
                    onArtistClick = { navController.navigate(CatalogDestination.ArtistDetail.createRoute(it)) },
                    onAlbumClick = { navController.navigate(CatalogDestination.AlbumDetail.createRoute(it)) },
                )
            }
        }
    }
    composable(route = MainSecondaryDestination.Search.route) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Secondary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            SearchScreen(
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
                onTrackPlay = { tracks, track -> hostState.onTrackPlay(tracks, track) },
                onAlbumClick = { navController.navigate(CatalogDestination.AlbumDetail.createRoute(it)) },
                onArtistClick = { navController.navigate(CatalogDestination.ArtistDetail.createRoute(it)) },
                onBack = navController::navigateUp,
            )
        }
    }
    composable(
        route = LIBRARY_ROUTE,
        arguments =
        listOf(
            navArgument(LIBRARY_TAB_ARGUMENT) {
                type = NavType.StringType
                defaultValue = LibraryTab.Favorites.name
            },
        ),
    ) { entry ->
        val initialTab =
            entry.arguments
                ?.getString(LIBRARY_TAB_ARGUMENT)
                ?.let { value -> LibraryTab.entries.firstOrNull { it.name == value } }
                ?: LibraryTab.Favorites
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Secondary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            LibraryScreen(
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
                onPlaylistClick = { navController.navigate(PlaylistDestination.Detail.createRoute(it)) },
                onBack = navController::navigateUp,
                initialTab = initialTab,
            )
        }
    }
    composable(route = MainSecondaryDestination.Settings.route) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Secondary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            SettingsScreen(
                serverEndpoint = hostState.serverEndpoint,
                onServerEndpointChanged = { endpoint -> hostState.onServerEndpointChanged(endpoint) },
                onBack = navController::navigateUp,
            )
        }
    }
    composable(
        route = PlaylistDestination.Detail.route,
        arguments = listOf(navArgument(PlaylistRouteArgs.PlaylistId) { type = NavType.StringType }),
    ) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.EdgeToEdge,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            PlaylistRoute(
                onBack = navController::navigateUp,
                onDeleted = navController::navigateUp,
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
            )
        }
    }
    composable(
        route = CatalogDestination.AlbumDetail.route,
        arguments =
        listOf(
            navArgument(CatalogDestination.AlbumDetail.argumentName) { type = NavType.StringType },
        ),
    ) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Secondary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            AlbumDetailRoute(
                onBack = navController::navigateUp,
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
                onArtistClick = { navController.navigate(CatalogDestination.ArtistDetail.createRoute(it)) },
                onTrackPlay = { tracks, track -> hostState.onTrackPlay(tracks, track) },
            )
        }
    }
    composable(
        route = CatalogDestination.ArtistDetail.route,
        arguments =
        listOf(
            navArgument(CatalogDestination.ArtistDetail.argumentName) { type = NavType.StringType },
        ),
    ) {
        MainNavigationRouteLayout(
            layout = MainNavigationContentLayout.Secondary,
            config = hostState.layoutConfig,
            chromeInsets = hostState.chromeInsets,
        ) {
            ArtistDetailRoute(
                onBack = navController::navigateUp,
                onTrackMore = { trackId -> hostState.onTrackMore(trackId) },
                onAlbumClick = { navController.navigate(CatalogDestination.AlbumDetail.createRoute(it)) },
                onTrackPlay = { tracks, track -> hostState.onTrackPlay(tracks, track) },
            )
        }
    }
}

@Stable
private class MainNavHostState(
    onTrackPlay: (List<CatalogTrackUi>, CatalogTrackUi) -> Unit,
    onAlbumPlay: (String) -> Unit,
    onTrackMore: (String) -> Unit,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    serverEndpoint: ServerEndpoint,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
    layoutConfig: MainNavigationLayoutConfig,
    chromeInsets: MainNavigationChromeInsets,
) {
    var onTrackPlay by mutableStateOf(onTrackPlay)
    var onAlbumPlay by mutableStateOf(onAlbumPlay)
    var onTrackMore by mutableStateOf(onTrackMore)
    var isDarkTheme by mutableStateOf(isDarkTheme)
    var onToggleTheme by mutableStateOf(onToggleTheme)
    var serverEndpoint by mutableStateOf(serverEndpoint)
    var onServerEndpointChanged by mutableStateOf(onServerEndpointChanged)
    var layoutConfig by mutableStateOf(layoutConfig)
    var chromeInsets by mutableStateOf(chromeInsets)
}

private fun libraryRoute(tab: LibraryTab): String =
    "${MainSecondaryDestination.Library.route}?$LIBRARY_TAB_ARGUMENT=${tab.name}"
