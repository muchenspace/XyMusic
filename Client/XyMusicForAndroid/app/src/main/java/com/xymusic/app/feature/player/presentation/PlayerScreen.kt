@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.xymusic.app.feature.player.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.calculateEndPadding
import androidx.compose.foundation.layout.calculateStartPadding
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun PlayerScreen(
    uiState: PlayerUiState,
    artwork: PlaybackArtwork,
    onBack: () -> Unit,
    onTogglePlayback: () -> Unit,
    onSeek: (Long) -> Unit,
    onPrevious: () -> Unit,
    onNext: () -> Unit,
    onCyclePlaybackMode: () -> Unit,
    onSelectQueueItem: (String) -> Unit,
    onRemoveQueueItem: (String) -> Unit,
    onMoveQueueItem: (String, Int) -> Unit,
    onClearQueue: () -> Unit,
    onPlaybackSpeedChange: (Float) -> Unit,
    onSleepTimerChange: (Int?) -> Unit,
    onToggleFavorite: () -> Unit,
    onAddToPlaylist: () -> Unit,
    modifier: Modifier = Modifier,
    playbackPosition: State<Float>? = null,
    isFavorite: Boolean = false,
    dismissGestureModifier: Modifier = Modifier,
    onToggleLyricsTranslation: () -> Unit = {},
    onWriteNote: (() -> Unit)? = null,
    noteEditor: @Composable ((DrawScope.() -> Unit)?) -> Unit = {},
) {
    val portraitPagerState =
        rememberPagerState(
            initialPage = PlayerContentTab.Artwork.ordinal,
            pageCount = { PlayerContentTab.entries.size },
        )
    val landscapePagerState =
        rememberPagerState(
            initialPage = LandscapePlayerPage.NowPlaying.ordinal,
            pageCount = { LandscapePlayerPage.entries.size },
        )
    var confirmClearQueue by rememberSaveable { mutableStateOf(false) }
    var showSpeedDialog by rememberSaveable { mutableStateOf(false) }
    var showSleepTimerDialog by rememberSaveable { mutableStateOf(false) }
    val current = uiState.player.currentItem
    val displayedPlaybackPosition =
        playbackPosition ?: rememberPlaybackPositionSnapshotState(uiState.player)
    val queueUiState = remember(uiState.player.queue) { PlayerQueueUiState(uiState.player.queue) }
    val drawBackdrop = artwork.playerBackdrop

    if (confirmClearQueue) {
        PlayerAlertDialog(
            drawBackdrop = drawBackdrop,
            onDismissRequest = { confirmClearQueue = false },
            title = stringResource(R.string.player_clear_queue_title),
            message = stringResource(R.string.player_clear_queue_message),
            confirmLabel = stringResource(R.string.player_clear_queue),
            onConfirm = {
                confirmClearQueue = false
                onClearQueue()
            },
        )
    }
    val showTrackInfo = remember(portraitPagerState) {
        derivedStateOf { portraitPagerState.currentPage != PlayerContentTab.Artwork.ordinal }
    }
    val dismissGestureEnabled = remember(portraitPagerState) {
        derivedStateOf { portraitPagerState.currentPage == PlayerContentTab.Artwork.ordinal }
    }
    val layoutDirection = LocalLayoutDirection.current
    val safeDrawingPadding = WindowInsets.safeDrawing.asPaddingValues()
    val systemBarsPadding = WindowInsets.systemBars.asPaddingValues()

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val screenMaxWidth = maxWidth
        val screenMaxHeight = maxHeight
        BackHandler(
            enabled = !confirmClearQueue && !showSpeedDialog && !showSleepTimerDialog,
        ) {
            onBack()
        }
        val windowLayoutSpec = playerLayoutSpec(screenMaxWidth, screenMaxHeight)
        val isLandscape = windowLayoutSpec.usesLandscapePlayerLayout
        // Landscape immersion (status bar hidden) is applied app-wide by
        // AppLandscapeSystemBarsEffect at the root. Keeping it here too would
        // fight the root effect on dispose (it re-shows the bar while the root
        // hides it again), so the player relies on the app-wide behavior.
        LandscapeKeepScreenOnEffect(enabled = isLandscape)
        noteEditor(drawBackdrop)
        if (!isLandscape && showSpeedDialog) {
            PlayerChoiceDialog(
                title = stringResource(R.string.player_playback_speed),
                drawBackdrop = drawBackdrop,
                options = PLAYBACK_SPEED_OPTIONS,
                label = { formatPlaybackSpeed(it) },
                selected = uiState.player.playbackSpeed,
                onSelect = onPlaybackSpeedChange,
                onDismiss = { showSpeedDialog = false },
            )
        }
        if (!isLandscape && showSleepTimerDialog) {
            PlayerChoiceDialog(
                title = stringResource(R.string.player_sleep_timer),
                drawBackdrop = drawBackdrop,
                options = SLEEP_TIMER_MINUTE_OPTIONS,
                label = { stringResource(R.string.player_sleep_timer_minutes, it) },
                onSelect = onSleepTimerChange,
                onDismiss = { showSleepTimerDialog = false },
                footer = {
                    uiState.sleepTimerRemainingMs?.let { remaining ->
                        PlayerSleepTimerStatus(remaining = sleepTimerRemainingLabel(remaining)) {
                            onSleepTimerChange(null)
                            showSleepTimerDialog = false
                        }
                    }
                },
            )
        }
        val shadowPalette = artwork.palette.takeIf { drawBackdrop != null }
        val theme = MaterialTheme.xyColors
        val artworkShadowTint = animateColorAsState(
            targetValue = remember(theme, shadowPalette) { resolvePlayerArtworkShadowTint(theme, shadowPalette) },
            animationSpec = PlayerAmbientColorAnimationSpec,
            label = "playerArtworkShadowTint",
        )
        PlayerDismissContainer(
            enableDismiss = !isLandscape,
            dismissGestureEnabled = dismissGestureEnabled,
            modifier = dismissGestureModifier,
        ) {
            val background = if (drawBackdrop == null) {
                Modifier.background(theme.nowPlayingBg)
            } else {
                Modifier.graphicsLayer().drawBehind(drawBackdrop)
            }
            Box(
                modifier = Modifier.fillMaxSize()
                    .then(LocalPlayerExpansion.current?.backdrop ?: Modifier)
                    .then(background),
            )
            if (isLandscape) {
                if (current == null) {
                    EmptyPlayer(
                        modifier =
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing),
                    )
                } else {
                    val landscapeWidth = (
                        screenMaxWidth -
                            safeDrawingPadding.calculateStartPadding(layoutDirection) -
                            safeDrawingPadding.calculateEndPadding(layoutDirection)
                        ).coerceAtLeast(0.dp)
                    val landscapeHeight = (
                        screenMaxHeight -
                            safeDrawingPadding.calculateTopPadding() -
                            safeDrawingPadding.calculateBottomPadding()
                        ).coerceAtLeast(0.dp)
                    HorizontalPager(
                        state = landscapePagerState,
                        modifier =
                        Modifier
                            .fillMaxSize()
                            .windowInsetsPadding(WindowInsets.safeDrawing)
                            .testTag(PlayerTestTags.ContentPager),
                        key = { page -> LandscapePlayerPage.entries[page] },
                    ) { page ->
                        when (LandscapePlayerPage.entries[page]) {
                            LandscapePlayerPage.NowPlaying ->
                                LandscapeNowPlayingContent(
                                    item = current,
                                    onWriteNote = onWriteNote,
                                    uiState = uiState,
                                    playbackPosition = displayedPlaybackPosition,
                                    onSeek = onSeek,
                                    onTogglePlayback = onTogglePlayback,
                                    onPrevious = onPrevious,
                                    onNext = onNext,
                                    availableWidth = landscapeWidth,
                                    availableHeight = landscapeHeight,
                                    artworkShadowTint = artworkShadowTint,
                                    leftPaneModifier = dismissGestureModifier,
                                    onToggleLyricsTranslation = onToggleLyricsTranslation,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            LandscapePlayerPage.Queue ->
                                QueueContent(
                                    queue = queueUiState,
                                    drawBackdrop = drawBackdrop,
                                    currentQueueItemId = uiState.player.currentQueueItemId,
                                    isPlaying = uiState.player.isPlaying,
                                    shuffleEnabled = uiState.player.shuffleEnabled,
                                    repeatMode = uiState.player.repeatMode,
                                    onCyclePlaybackMode = onCyclePlaybackMode,
                                    onSelect = onSelectQueueItem,
                                    onRemove = onRemoveQueueItem,
                                    onMove = onMoveQueueItem,
                                    onClear = { confirmClearQueue = true },
                                    paneWidth = landscapeWidth,
                                    paneHeight = landscapeHeight,
                                    modifier = Modifier.fillMaxSize(),
                                )
                        }
                    }
                }
            } else {
                Column(
                    modifier =
                    Modifier
                        .fillMaxSize()
                        .windowInsetsPadding(WindowInsets.systemBars),
                ) {
                    val contentWidth = (
                        screenMaxWidth -
                            systemBarsPadding.calculateStartPadding(layoutDirection) -
                            systemBarsPadding.calculateEndPadding(layoutDirection)
                        ).coerceAtLeast(0.dp)
                    val contentHeight = (
                        screenMaxHeight -
                            systemBarsPadding.calculateTopPadding() -
                            systemBarsPadding.calculateBottomPadding()
                        ).coerceAtLeast(0.dp)
                    val windowSpec = playerLayoutSpec(contentWidth, contentHeight)
                    if (current == null) {
                        PlayerTopBar(
                            item = null,
                            drawBackdrop = drawBackdrop,
                            showTrackInfo = FalseState,
                            isFavorite = isFavorite,
                            onDismiss = onBack,
                            onToggleFavorite = onToggleFavorite,
                            onAddToPlaylist = onAddToPlaylist,
                            playbackSpeed = uiState.player.playbackSpeed,
                            sleepTimerRemainingMs = uiState.sleepTimerRemainingMs,
                            onShowSpeed = { showSpeedDialog = true },
                            onShowSleepTimer = { showSleepTimerDialog = true },
                            layoutSpec = windowSpec,
                        )
                        EmptyPlayer(modifier = Modifier.weight(1f))
                    } else {
                        val contentSpec = playerLayoutSpec(
                            width = contentWidth,
                            height = (contentHeight - windowSpec.topBarHeight).coerceAtLeast(0.dp),
                        )
                        val wideLayout = contentSpec.usesWideArtworkLayout
                        val estimatedControlsHeight =
                            contentSpec.controlsTopPadding +
                                58.dp +
                                contentSpec.controlsSectionSpacing +
                                contentSpec.playButtonSize +
                                contentSpec.controlsBottomPadding
                        val pagerHeight = (contentSpec.height - estimatedControlsHeight).coerceAtLeast(0.dp)
                        Box(LocalPlayerExpansion.current?.details ?: Modifier) {
                            PlayerTopBar(
                                item = current,
                                onWriteNote = onWriteNote,
                                drawBackdrop = drawBackdrop,
                                showTrackInfo = showTrackInfo,
                                isFavorite = isFavorite,
                                onDismiss = onBack,
                                onToggleFavorite = onToggleFavorite,
                                onAddToPlaylist = onAddToPlaylist,
                                playbackSpeed = uiState.player.playbackSpeed,
                                sleepTimerRemainingMs = uiState.sleepTimerRemainingMs,
                                onShowSpeed = { showSpeedDialog = true },
                                onShowSleepTimer = { showSleepTimerDialog = true },
                                layoutSpec = windowSpec,
                            )
                        }
                        HorizontalPager(
                            state = portraitPagerState,
                            modifier =
                            Modifier
                                .weight(1f)
                                .testTag(PlayerTestTags.ContentPager),
                            key = { page -> PlayerContentTab.entries[page] },
                        ) { page ->
                            val tab = PlayerContentTab.entries[page]
                            when (tab) {
                                PlayerContentTab.Artwork ->
                                    NowPlayingContent(
                                        item = current,
                                        isPlaying = uiState.player.shouldPauseOnToggle,
                                        artworkShadowTint = artworkShadowTint,
                                        shuffleEnabled = uiState.player.shuffleEnabled,
                                        repeatMode = uiState.player.repeatMode,
                                        onCyclePlaybackMode = onCyclePlaybackMode,
                                        onAddToPlaylist = onAddToPlaylist,
                                        wideLayout = wideLayout,
                                        availableWidth = contentWidth,
                                        availableHeight = pagerHeight,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                PlayerContentTab.Lyrics ->
                                    LyricsContent(
                                        uiState = uiState,
                                        onSeek = onSeek,
                                        playbackPosition = displayedPlaybackPosition,
                                        centerActiveLine = true,
                                        onToggleLyricsTranslation = onToggleLyricsTranslation,
                                        paneWidth = contentWidth,
                                        paneHeight = pagerHeight,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                                PlayerContentTab.Queue ->
                                    QueueContent(
                                        queue = queueUiState,
                                        drawBackdrop = drawBackdrop,
                                        currentQueueItemId = uiState.player.currentQueueItemId,
                                        isPlaying = uiState.player.isPlaying,
                                        shuffleEnabled = uiState.player.shuffleEnabled,
                                        repeatMode = uiState.player.repeatMode,
                                        onCyclePlaybackMode = onCyclePlaybackMode,
                                        onSelect = onSelectQueueItem,
                                        onRemove = onRemoveQueueItem,
                                        onMove = onMoveQueueItem,
                                        onClear = { confirmClearQueue = true },
                                        paneWidth = contentWidth,
                                        paneHeight = pagerHeight,
                                        modifier = Modifier.fillMaxSize(),
                                    )
                            }
                        }
                        PlaybackControls(
                            uiState = uiState,
                            playbackPosition = displayedPlaybackPosition,
                            onSeek = onSeek,
                            onTogglePlayback = onTogglePlayback,
                            onPrevious = onPrevious,
                            onNext = onNext,
                            layoutSpec = contentSpec,
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun PlayerDismissContainer(
    enableDismiss: Boolean,
    dismissGestureEnabled: State<Boolean>,
    modifier: Modifier,
    content: @Composable () -> Unit,
) {
    // Isolate pager-page reads so swiping between Artwork/Lyrics/Queue never recomposes PlayerScreen.
    Box(
        modifier = Modifier
            .fillMaxSize()
            .then(if (enableDismiss && dismissGestureEnabled.value) modifier else Modifier),
    ) {
        content()
    }
}

private val FalseState: State<Boolean> = object : State<Boolean> {
    override val value: Boolean = false
}

private enum class LandscapePlayerPage {
    NowPlaying,
    Queue,
}

@Composable
private fun LandscapeKeepScreenOnEffect(enabled: Boolean) {
    val view = LocalView.current
    DisposableEffect(enabled, view) {
        val previousKeepScreenOn = view.keepScreenOn
        if (enabled) {
            view.keepScreenOn = true
        }
        onDispose {
            if (enabled) {
                view.keepScreenOn = previousKeepScreenOn
            }
        }
    }
}
