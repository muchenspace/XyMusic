package com.xymusic.app.app.navigation

import androidx.activity.compose.LocalActivity
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.EnterTransition
import androidx.compose.animation.ExitTransition
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.xymusic.app.app.playback.CatalogPlaybackUiEffect
import com.xymusic.app.app.playback.CatalogPlaybackViewModel
import com.xymusic.app.app.playback.PlaybackHandoffViewModel
import com.xymusic.app.app.trackactions.TrackActionsSheet
import com.xymusic.app.app.trackactions.TrackActionsUiEffect
import com.xymusic.app.app.trackactions.TrackActionsUiState
import com.xymusic.app.app.trackactions.TrackActionsViewModel
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.media.CatalogPlayback
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.domain.server.ServerEndpoint
import com.xymusic.app.feature.library.presentation.JournalDraft
import com.xymusic.app.feature.library.presentation.JournalEditorHost
import com.xymusic.app.feature.player.presentation.LocalPlayerExpansion
import com.xymusic.app.feature.player.presentation.PlaybackArtwork
import com.xymusic.app.feature.player.presentation.PlaybackHandoffCapsule
import com.xymusic.app.feature.player.presentation.PlaybackHandoffTransition
import com.xymusic.app.feature.player.presentation.PlayerScreen
import com.xymusic.app.feature.player.presentation.PlayerUiEffect
import com.xymusic.app.feature.player.presentation.PlayerUiState
import com.xymusic.app.feature.player.presentation.PlayerViewModel
import com.xymusic.app.feature.player.presentation.rememberPlaybackArtwork
import com.xymusic.app.feature.player.presentation.rememberPlaybackPositionState
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

private class HandoffEntry(val motion: PlaybackHandoffTransition, val preview: Job, val accepted: Deferred<Boolean>)

@Composable
fun MainNavigation(
    snackbarHostState: SnackbarHostState,
    isDarkTheme: Boolean,
    mainBackdropEnabled: Boolean,
    onToggleTheme: () -> Unit,
    serverEndpoint: ServerEndpoint,
    onServerEndpointChanged: (ServerEndpoint) -> Unit,
    modifier: Modifier = Modifier,
) {
    val navController = rememberNavController()
    val currentBackStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = currentBackStackEntry?.destination?.route
    val selectedMainDestination = MainDestination.fromRoute(currentRoute)
    var lastSelectedMainDestination by remember { mutableStateOf(MainDestination.Home) }
    SideEffect {
        selectedMainDestination?.let { lastSelectedMainDestination = it }
    }
    val resources = LocalResources.current
    val playerViewModel: PlayerViewModel = hiltViewModel()
    val handoff: PlaybackHandoffViewModel = hiltViewModel()
    val offer by handoff.offer.collectAsStateWithLifecycle()
    val activity = LocalActivity.current
    val catalogPlaybackViewModel: CatalogPlaybackViewModel = hiltViewModel()
    val trackActionsViewModel: TrackActionsViewModel = hiltViewModel()
    val playerUiState by playerViewModel.structuralUiState.collectAsStateWithLifecycle()
    val loadingAlbumId by catalogPlaybackViewModel.loadingAlbumId.collectAsStateWithLifecycle()
    var playerPresented by rememberSaveable { mutableStateOf(false) }
    val playerMotion = remember { PlayerOverlayMotion(initialVisible = playerPresented) }
    val handoffScope = rememberCoroutineScope()
    var handoffEntry by remember { mutableStateOf<HandoffEntry?>(null) }
    // Allocate and measure the transition surface with the offer. Accepting it
    // clears the offer, so retain the very same instance through the reveal.
    val prepared = remember(offer) { offer?.let(::PlaybackHandoffTransition) }
    val capsule = handoffEntry?.motion ?: prepared
    val playerVisible = playerPresented || playerMotion.shouldCompose
    val trackActionsUiState by trackActionsViewModel.uiState.collectAsStateWithLifecycle()
    val playerIsFavorite = trackActionsUiState.playerIsFavorite
    val hasPlayerItem = playerUiState.player.currentItem != null
    val imeVisibleState = remember { mutableStateOf(false) }
    val artwork = rememberPlaybackArtwork(
        palettes = playerViewModel.artworkPalettes,
        uiState = playerUiState,
        mainBackdropEnabled = mainBackdropEnabled,
        playerVisible = playerVisible,
        isMiniBarVisible = { hasPlayerItem && !imeVisibleState.value },
    )
    val backdrop = remember(artwork) {
        val palette = artwork.palette
        val draw = artwork.mainBackdrop
        if (palette != null && draw != null) {
            MainNavigationBackdrop(palette) {
                if (handoffEntry != null || !playerMotion.coversContent) draw()
            }
        } else {
            null
        }
    }
    // The expanded player and lyrics need VSync; the collapsed mini bar only draws a
    // thin progress line and is served by a coarse tick.
    val playbackPosition =
        rememberPlaybackPositionState(
            playerViewModel.playbackState,
            highFrequency = playerVisible && handoffEntry == null,
        )
    // Keep the mini bar laid out for a drag back to the library. Once fully covered,
    // it must stop observing the expanded player's frame-rate progress.
    val miniBarPosition = remember(playerMotion, playbackPosition) {
        derivedStateOf {
            if (handoffEntry == null && playerMotion.coversContent) 0f else playbackPosition.value
        }
    }
    val miniBarBackdrop: (DrawScope.() -> Unit)? = remember(artwork.miniBarBackdrop, playerMotion) {
        artwork.miniBarBackdrop?.let { draw ->
            {
                if (handoffEntry != null || !playerMotion.coversContent) draw()
            }
        }
    }

    fun continueFromCapsule(motion: PlaybackHandoffTransition) {
        if (handoffEntry != null || handoff.offer.value !== motion.offer) return
        if (playerPresented || playerMotion.shouldCompose) {
            handoff.accept()
            return
        }
        // Register for the next frame on release, before starting Media3 work.
        val preview = handoffScope.launch(start = CoroutineStart.UNDISPATCHED) { motion.preview() }
        val accepted = handoff.accept()
        if (accepted == null) {
            preview.cancel()
            return
        }
        handoffEntry = HandoffEntry(motion, preview, accepted)
    }

    LaunchedEffect(handoffEntry) {
        val entry = handoffEntry ?: return@LaunchedEffect
        try {
            if (!entry.accepted.await()) return@LaunchedEffect
            // Media3 can acknowledge the queue before the UI observes the new
            // item. Never reveal the old item or wait indefinitely for a stale one.
            val target = entry.motion.offer.queueItemId
            withTimeoutOrNull(1_000L) {
                snapshotFlow { playerUiState.player.currentItem?.queueItemId }.first { it == target }
            } ?: return@LaunchedEffect
            if (handoffEntry !== entry || playerPresented || playerMotion.shouldCompose) return@LaunchedEffect
            playerPresented = true
            // Keep the release animation running through the first draw. If
            // drawing is suspended, leave the confirmed player open normally.
            withTimeoutOrNull(1_000L) { entry.motion.awaitPageDraw() } ?: return@LaunchedEffect
            if (handoffEntry !== entry || !playerPresented || playerUiState.player.currentItem?.queueItemId != target) {
                return@LaunchedEffect
            }
            entry.preview.cancel()
            entry.motion.revealPlayer()
        } finally {
            entry.preview.cancel()
            if (handoffEntry === entry) handoffEntry = null
        }
    }
    LaunchedEffect(playerUiState.player.currentItem?.queueItemId) {
        val entry = handoffEntry ?: return@LaunchedEffect
        if (playerPresented && playerUiState.player.currentItem?.queueItemId != entry.motion.offer.queueItemId) {
            handoffEntry = null
        }
    }

    // Building PlaybackService, ExoPlayer and the media session runs on the main thread,
    // so start it only after the first frame has been drawn.
    var firstFrameDrawn by remember { mutableStateOf(false) }
    LaunchedEffect(playerViewModel) {
        withFrameNanos { }
        playerViewModel.startPlaybackSession()
        firstFrameDrawn = true
    }
    if (firstFrameDrawn) {
        LifecycleStartEffect(handoff) {
            handoff.enterForeground()
            onStopOrDispose {
                handoffEntry = null
                if (activity?.isChangingConfigurations != true) handoff.leaveForeground()
            }
        }
    }

    PlayerEffectSnackbar(playerViewModel.effects, snackbarHostState)
    LaunchedEffect(catalogPlaybackViewModel, snackbarHostState, resources) {
        catalogPlaybackViewModel.effects.collect { effect ->
            when (effect) {
                is CatalogPlaybackUiEffect.ShowMessage -> {
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
                }
            }
        }
    }
    LaunchedEffect(trackActionsViewModel, snackbarHostState, resources) {
        trackActionsViewModel.effects.collect { effect ->
            when (effect) {
                is TrackActionsUiEffect.ShowMessage -> {
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
                }
            }
        }
    }
    // Reuse the lifecycle-aware subscription above. A second permanent collector
    // would keep lyric requests and parsing alive while the activity is stopped.
    val playerTrackId = playerUiState.player.currentItem?.trackId
    LaunchedEffect(playerTrackId, trackActionsViewModel) {
        trackActionsViewModel.setPlayerTrack(playerTrackId)
    }

    val navigateMain = remember(navController) {
        { destination: MainDestination -> navController.navigateMain(destination.route) }
    }
    val onTrackPlay = remember(catalogPlaybackViewModel) {
        { tracks: List<CatalogTrackUi>, track: CatalogTrackUi ->
            catalogPlaybackViewModel.playQueue(tracks = tracks, startTrack = track)
        }
    }
    val onOpenPlayer = remember {
        {
            handoffEntry = null
            playerPresented = true
        }
    }
    val onDismissPlayer = remember(handoff) {
        {
            if (handoffEntry != null && !playerPresented) handoff.dismiss()
            handoffEntry = null
            playerPresented = false
        }
    }
    val activeAlbumId = playerUiState.player.currentItem?.albumId
        ?.takeIf { playerUiState.player.shouldPauseOnToggle }
    val animateTrack = playerUiState.player.isPlaying && !playerPresented
    val catalogPlayback = remember(playerTrackId, animateTrack, activeAlbumId, loadingAlbumId) {
        CatalogPlayback(
            activeTrackId = playerTrackId,
            animateTrack = animateTrack,
            playingAlbumId = activeAlbumId,
            loadingAlbumId = loadingAlbumId,
        )
    }

    BoxWithConstraints(modifier = modifier) {
        val compactLandscape = isCompactLandscape(maxWidth, maxHeight)
        val layoutConfig =
            remember(maxWidth, compactLandscape, hasPlayerItem) {
                MainNavigationLayoutConfig(
                    useNavigationRail = maxWidth >= 600.dp,
                    compactPlayerBar = compactLandscape,
                    hasPlayerItem = hasPlayerItem,
                )
            }
        val chromeState =
            remember(layoutConfig, currentRoute, lastSelectedMainDestination) {
                mainNavigationChromeState(
                    config = layoutConfig,
                    currentRoute = currentRoute,
                    lastSelectedMainDestination = lastSelectedMainDestination,
                )
            }

        MainNavigationLayout(
            modifier = Modifier.behindPlayer(playerVisible),
            config = layoutConfig,
            chromeState = chromeState,
            backdrop = backdrop,
            snackbarHostState = snackbarHostState,
            onImeVisibilityChanged = { imeVisibleState.value = it },
            navigationRail = {
                MainNavigationRail(
                    currentDestination = chromeState.selectedMainDestination,
                    onDestinationSelected = navigateMain,
                )
            },
            bottomNavigation = {
                MainNavigationBar(
                    currentDestination = chromeState.selectedMainDestination,
                    onDestinationSelected = navigateMain,
                )
            },
            miniPlayer = { miniPlayerModifier ->
                CompositionLocalProvider(LocalPlayerExpansion provides playerMotion.expansion) {
                    PlayerMiniBarRoute(
                        uiState = playerUiState,
                        drawBackdrop = miniBarBackdrop,
                        playbackPosition = miniBarPosition,
                        onOpenPlayer = onOpenPlayer,
                        onTogglePlayback = playerViewModel::togglePlayback,
                        onNext = playerViewModel::skipToNext,
                        compact = layoutConfig.compactPlayerBar,
                        modifier = miniPlayerModifier,
                    )
                }
            },
        ) { chromeInsets ->
            MainNavHost(
                navController = navController,
                onTrackPlay = onTrackPlay,
                onAlbumPlay = catalogPlaybackViewModel::toggleOrPlayAlbum,
                onTrackMore = trackActionsViewModel::open,
                isDarkTheme = isDarkTheme,
                onToggleTheme = onToggleTheme,
                serverEndpoint = serverEndpoint,
                onServerEndpointChanged = onServerEndpointChanged,
                layoutConfig = layoutConfig,
                chromeInsets = chromeInsets,
                playback = catalogPlayback,
                modifier = Modifier.fillMaxSize(),
            )
        }
        PlayerTransitionOverlay(
            motion = playerMotion,
            visible = playerPresented,
            handoff = handoffEntry?.motion ?: prepared?.takeUnless { playerPresented || playerMotion.shouldCompose },
            onDismissRequest = onDismissPlayer,
            modifier = Modifier.fillMaxSize(),
        ) { onDismiss, dismissGestureModifier ->
            PlayerOverlayContent(
                uiState = playerUiState,
                artwork = artwork,
                playerViewModel = playerViewModel,
                playbackPosition = playbackPosition,
                onBack = onDismiss,
                isFavorite = playerIsFavorite,
                onToggleFavorite = trackActionsViewModel::togglePlayerFavorite,
                onAddToPlaylist = trackActionsViewModel::open,
                modifier = dismissGestureModifier,
            )
        }
        // Keep the outgoing offer mounted until its own animations finish, without resizing the host.
        AnimatedContent(
            targetState = capsule,
            modifier = Modifier.fillMaxWidth().align(Alignment.TopCenter),
            contentAlignment = Alignment.TopCenter,
            transitionSpec = { (EnterTransition.None togetherWith ExitTransition.None).using(null) },
            label = "playbackHandoff",
        ) { candidate ->
            if (candidate != null) {
                PlaybackHandoffCapsule(
                    handoff = candidate,
                    palettes = playerViewModel.artworkPalettes,
                    enabled = candidate.offer === offer && handoffEntry == null,
                    onContinue = ::continueFromCapsule,
                    onDismiss = handoff::dismiss,
                )
            }
        }
    }
    TrackActionsSheetHost(
        uiState = trackActionsUiState,
        viewModel = trackActionsViewModel,
        drawBackdrop = artwork.playerBackdrop.takeIf { playerVisible } ?: artwork.mainBackdrop,
    )
}

@Composable
internal fun PlayerEffectSnackbar(effects: Flow<PlayerUiEffect>, snackbarHostState: SnackbarHostState) {
    val resources = LocalResources.current
    LaunchedEffect(effects, snackbarHostState, resources) {
        effects.collect { effect ->
            when (effect) {
                is PlayerUiEffect.ShowMessage ->
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
            }
        }
    }
}

internal fun NavHostController.navigateMain(route: String, restoreState: Boolean = true) {
    navigate(route) {
        popUpTo(graph.findStartDestination().id) {
            saveState = true
        }
        launchSingleTop = true
        this.restoreState = restoreState
    }
}

@Composable
private fun PlayerOverlayContent(
    uiState: PlayerUiState,
    artwork: PlaybackArtwork,
    playerViewModel: PlayerViewModel,
    playbackPosition: State<Float>,
    onBack: () -> Unit,
    isFavorite: Boolean,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: (String) -> Unit,
    modifier: Modifier,
) {
    val draft = remember { mutableStateOf<JournalDraft?>(null) }
    val currentTrackId = uiState.player.currentItem?.trackId
    val onWriteNote = remember(uiState.player.currentItem, playbackPosition) {
        {
            uiState.player.currentItem?.let { item ->
                draft.value = JournalDraft(item.trackId, item.title, playbackPosition.value.toLong())
            }
            Unit
        }
    }
    val onAddCurrentTrackToPlaylist = remember(currentTrackId, onAddToPlaylist) {
        {
            currentTrackId?.let(onAddToPlaylist)
            Unit
        }
    }
    PlayerScreen(
        onWriteNote = onWriteNote,
        noteEditor = { drawBackdrop ->
            JournalEditorHost(draft, drawBackdrop) { draft.value = null }
        },
        uiState = uiState,
        artwork = artwork,
        onBack = onBack,
        onTogglePlayback = playerViewModel::togglePlayback,
        onSeek = playerViewModel::seekTo,
        onPrevious = playerViewModel::skipToPrevious,
        onNext = playerViewModel::skipToNext,
        onCyclePlaybackMode = playerViewModel::cyclePlaybackMode,
        onSelectQueueItem = playerViewModel::selectQueueItem,
        onRemoveQueueItem = playerViewModel::removeQueueItem,
        onMoveQueueItem = playerViewModel::moveQueueItem,
        onClearQueue = playerViewModel::clearQueue,
        onPlaybackSpeedChange = playerViewModel::setPlaybackSpeed,
        onSleepTimerChange = playerViewModel::setSleepTimer,
        isFavorite = isFavorite,
        onToggleFavorite = onToggleFavorite,
        onAddToPlaylist = onAddCurrentTrackToPlaylist,
        playbackPosition = playbackPosition,
        dismissGestureModifier = modifier,
        onToggleLyricsTranslation = playerViewModel::toggleLyricsTranslation,
    )
}

@Composable
private fun TrackActionsSheetHost(
    uiState: TrackActionsUiState,
    viewModel: TrackActionsViewModel,
    drawBackdrop: (DrawScope.() -> Unit)?,
) {
    TrackActionsSheet(
        uiState = uiState,
        drawBackdrop = drawBackdrop,
        onDismiss = viewModel::dismiss,
        onToggleFavorite = viewModel::toggleSelectedFavorite,
        onAddToPlaylist = viewModel::addToPlaylist,
        onCreatePlaylistAndAdd = viewModel::createPlaylistAndAdd,
        onDownload = viewModel::downloadSelected,
        onRemoveDownload = viewModel::removeSelectedDownload,
    )
}
