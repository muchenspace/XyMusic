@file:OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)

package com.xymusic.app.feature.player.presentation

import androidx.activity.compose.BackHandler
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.systemBars
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.rememberArtworkAmbientPalette
import com.xymusic.app.ui.theme.AmbientBackdropPath
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

@Composable
fun PlayerScreen(
    uiState: PlayerUiState,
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
    var draggedPosition by remember(current?.queueItemId) { mutableStateOf<Float?>(null) }

    if (confirmClearQueue) {
        PlayerAlertDialog(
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
    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        BackHandler(
            enabled = !confirmClearQueue && !showSpeedDialog && !showSleepTimerDialog,
        ) {
            onBack()
        }
        val windowLayoutSpec = playerLayoutSpec(maxWidth, maxHeight)
        val isLandscape = windowLayoutSpec.usesLandscapePlayerLayout
        // Landscape immersion (status bar hidden) is applied app-wide by
        // AppLandscapeSystemBarsEffect at the root. Keeping it here too would
        // fight the root effect on dispose (it re-shows the bar while the root
        // hides it again), so the player relies on the app-wide behavior.
        LandscapeKeepScreenOnEffect(enabled = isLandscape)
        if (!isLandscape && showSpeedDialog) {
            PlayerChoiceDialog(
                title = stringResource(R.string.player_playback_speed),
                options = PLAYBACK_SPEED_OPTIONS.map(::formatPlaybackSpeed),
                selectedIndex = PLAYBACK_SPEED_OPTIONS.indexOf(uiState.player.playbackSpeed),
                onSelect = { index ->
                    onPlaybackSpeedChange(PLAYBACK_SPEED_OPTIONS[index])
                    showSpeedDialog = false
                },
                onDismiss = { showSpeedDialog = false },
            )
        }
        if (!isLandscape && showSleepTimerDialog) {
            val options =
                listOf(
                    stringResource(R.string.player_sleep_timer_minutes, 15),
                    stringResource(R.string.player_sleep_timer_minutes, 30),
                    stringResource(R.string.player_sleep_timer_minutes, 60),
                ).toMutableList()
            if (uiState.sleepTimerRemainingMs != null) {
                options += stringResource(R.string.player_sleep_timer_off)
            }
            PlayerChoiceDialog(
                title = stringResource(R.string.player_sleep_timer),
                options = options,
                selectedIndex = -1,
                onSelect = { index ->
                    if (index in SLEEP_TIMER_MINUTE_OPTIONS.indices) {
                        onSleepTimerChange(SLEEP_TIMER_MINUTE_OPTIONS[index])
                    } else {
                        onSleepTimerChange(null)
                    }
                    showSleepTimerDialog = false
                },
                onDismiss = { showSleepTimerDialog = false },
            )
        }
        val ambientPalette = rememberArtworkAmbientPalette(current?.artworkUrl, current?.artworkCacheKey)
        val artworkShadowTint by animateColorAsState(
            targetValue = resolvePlayerArtworkShadowTint(MaterialTheme.xyColors, ambientPalette),
            animationSpec = PlayerAmbientColorAnimationSpec,
            label = "playerArtworkShadowTint",
        )
        Box(
            modifier =
            Modifier
                .fillMaxSize()
                .then(
                    if (!isLandscape &&
                        portraitPagerState.currentPage == PlayerContentTab.Artwork.ordinal
                    ) {
                        dismissGestureModifier
                    } else {
                        Modifier
                    },
                ),
        ) {
            PlayerAmbientBackdrop(
                ambientPalette = ambientPalette ?: PlayerFallbackAmbientPalette,
                backdropPath = uiState.backdropPath,
                isPlaying = uiState.player.shouldPauseOnToggle,
                modifier = Modifier.fillMaxSize(),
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
                                    uiState = uiState,
                                    playbackPosition = displayedPlaybackPosition,
                                    onSeek = onSeek,
                                    onTogglePlayback = onTogglePlayback,
                                    onPrevious = onPrevious,
                                    onNext = onNext,
                                    artworkShadowTint = artworkShadowTint,
                                    leftPaneModifier = dismissGestureModifier,
                                    modifier = Modifier.fillMaxSize(),
                                )
                            LandscapePlayerPage.Queue ->
                                QueueContent(
                                    queue = queueUiState,
                                    currentQueueItemId = uiState.player.currentQueueItemId,
                                    shuffleEnabled = uiState.player.shuffleEnabled,
                                    repeatMode = uiState.player.repeatMode,
                                    onCyclePlaybackMode = onCyclePlaybackMode,
                                    onSelect = onSelectQueueItem,
                                    onRemove = onRemoveQueueItem,
                                    onMove = onMoveQueueItem,
                                    onClear = { confirmClearQueue = true },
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
                    if (current == null) {
                        PlayerTopBar(
                            item = null,
                            showTrackInfo = false,
                            isFavorite = isFavorite,
                            onDismiss = onBack,
                            onToggleFavorite = onToggleFavorite,
                            onAddToPlaylist = onAddToPlaylist,
                            playbackSpeed = uiState.player.playbackSpeed,
                            sleepTimerRemainingMs = uiState.sleepTimerRemainingMs,
                            onShowSpeed = { showSpeedDialog = true },
                            onShowSleepTimer = { showSleepTimerDialog = true },
                            layoutSpec = windowLayoutSpec,
                        )
                        EmptyPlayer(modifier = Modifier.weight(1f))
                    } else {
                        BoxWithConstraints(modifier = Modifier.weight(1f)) {
                            val windowSpec = playerLayoutSpec(maxWidth, maxHeight)
                            val contentSpec = playerLayoutSpec(
                                width = maxWidth,
                                height = (maxHeight - windowSpec.topBarHeight).coerceAtLeast(0.dp),
                            )
                            val wideLayout = contentSpec.usesWideArtworkLayout
                            Column(modifier = Modifier.fillMaxSize()) {
                                PlayerTopBar(
                                    item = current,
                                    showTrackInfo = portraitPagerState.currentPage != PlayerContentTab.Artwork.ordinal,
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
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        PlayerContentTab.Lyrics ->
                                            LyricsContent(
                                                uiState = uiState,
                                                onSeek = onSeek,
                                                playbackPosition = displayedPlaybackPosition,
                                                centerActiveLine = true,
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                        PlayerContentTab.Queue ->
                                            QueueContent(
                                                queue = queueUiState,
                                                currentQueueItemId = uiState.player.currentQueueItemId,
                                                shuffleEnabled = uiState.player.shuffleEnabled,
                                                repeatMode = uiState.player.repeatMode,
                                                onCyclePlaybackMode = onCyclePlaybackMode,
                                                onSelect = onSelectQueueItem,
                                                onRemove = onRemoveQueueItem,
                                                onMove = onMoveQueueItem,
                                                onClear = { confirmClearQueue = true },
                                                modifier = Modifier.fillMaxSize(),
                                            )
                                    }
                                }
                                PlaybackControls(
                                    uiState = uiState,
                                    playbackPosition = displayedPlaybackPosition,
                                    draggedPosition = draggedPosition,
                                    onPositionChange = { draggedPosition = it },
                                    onPositionChangeFinished = {
                                        draggedPosition?.let { onSeek(it.toLong()) }
                                        draggedPosition = null
                                    },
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
    }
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

@Composable
private fun PlayerAmbientBackdrop(
    ambientPalette: ArtworkAmbientPalette,
    backdropPath: AmbientBackdropPath,
    isPlaying: Boolean,
    modifier: Modifier = Modifier,
) {
    val themeColors = MaterialTheme.xyColors
    val animatedPrimary = animateColorAsState(
        targetValue = ambientPalette.primary,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientPrimary",
    )
    val animatedSecondary = animateColorAsState(
        targetValue = ambientPalette.secondary,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientSecondary",
    )
    val animatedHighlight = animateColorAsState(
        targetValue = ambientPalette.highlight,
        animationSpec = PlayerAmbientColorAnimationSpec,
        label = "playerAmbientHighlight",
    )
    var targetAngleDeg by remember { mutableFloatStateOf(backdropPath.angleDeg) }
    LaunchedEffect(backdropPath.angleDeg) {
        val delta = shortestBackdropAngleDelta(targetAngleDeg, backdropPath.angleDeg)
        if (delta != 0f) {
            targetAngleDeg += delta
        }
    }
    val animatedAngleDeg =
        animateFloatAsState(
            targetValue = targetAngleDeg,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientAngle",
        )
    val animatedOrb1X =
        animateFloatAsState(
            targetValue = backdropPath.orb1XFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb1X",
        )
    val animatedOrb1Y =
        animateFloatAsState(
            targetValue = backdropPath.orb1YFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb1Y",
        )
    val animatedOrb2X =
        animateFloatAsState(
            targetValue = backdropPath.orb2XFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb2X",
        )
    val animatedOrb2Y =
        animateFloatAsState(
            targetValue = backdropPath.orb2YFraction,
            animationSpec = PlayerAmbientPathAnimationSpec,
            label = "playerAmbientOrb2Y",
        )
    val driftTransition = rememberInfiniteTransition(label = "playerAmbientDrift")
    val driftProgress =
        driftTransition.animateFloat(
            initialValue = 0f,
            targetValue = 1f,
            animationSpec =
            infiniteRepeatable(
                animation = tween(durationMillis = AMBIENT_DRIFT_CYCLE_MS, easing = LinearEasing),
                repeatMode = RepeatMode.Restart,
            ),
            label = "playerAmbientDriftProgress",
        )
    val driftAmplitude =
        animateFloatAsState(
            targetValue = if (isPlaying) 1f else 0f,
            animationSpec = tween(durationMillis = XyMotion.Slow, easing = XyMotion.EaseOutQuart),
            label = "playerAmbientDriftAmplitude",
        )
    Box(
        modifier =
        modifier
            .background(themeColors.nowPlayingBg)
            .drawBehind {
                // Read animated palette, randomized path, and drift strictly during draw so the
                // fluid backdrop animates at full refresh rate without recomposing the player tree.
                val backdropColors =
                    resolvePlayerBackdropColors(
                        themeColors = themeColors,
                        ambientPalette =
                        ArtworkAmbientPalette(
                            primary = animatedPrimary.value,
                            secondary = animatedSecondary.value,
                            highlight = animatedHighlight.value,
                        ),
                    )
                val angle = (driftProgress.value * 2.0 * PI).toFloat()
                val amplitude = driftAmplitude.value
                val endpoints =
                    resolveAmbientLinearGradientEndpoints(
                        width = size.width,
                        height = size.height,
                        angleDeg = animatedAngleDeg.value,
                    )
                val baseWash =
                    Brush.linearGradient(
                        0f to backdropColors.start,
                        0.46f to backdropColors.center,
                        1f to backdropColors.end,
                        start = endpoints.start,
                        end = endpoints.end,
                    )
                drawRect(baseWash)

                val orbBaseRadius = min(size.width, size.height) * 1.02f
                val orbOneCenter =
                    Offset(
                        x = size.width * (animatedOrb1X.value + 0.06f * amplitude * cos(angle)),
                        y = size.height * (animatedOrb1Y.value + 0.05f * amplitude * sin(angle)),
                    )
                val orbTwoCenter =
                    Offset(
                        x = size.width * (animatedOrb2X.value + 0.06f * amplitude * sin(angle * 0.85f)),
                        y = size.height * (animatedOrb2Y.value + 0.05f * amplitude * cos(angle * 0.85f)),
                    )
                val orbAlpha = if (themeColors.isLight) 0.86f else 0.84f

                drawRect(
                    Brush.radialGradient(
                        0f to backdropColors.start.copy(alpha = orbAlpha),
                        0.48f to backdropColors.start.copy(alpha = orbAlpha * 0.36f),
                        1f to Color.Transparent,
                        center = orbOneCenter,
                        radius = orbBaseRadius,
                    ),
                )
                drawRect(
                    Brush.radialGradient(
                        0f to backdropColors.highlight.copy(alpha = orbAlpha * 0.90f),
                        0.48f to backdropColors.highlight.copy(alpha = orbAlpha * 0.32f),
                        1f to Color.Transparent,
                        center = orbTwoCenter,
                        radius = orbBaseRadius * 0.94f,
                    ),
                )
            },
    )
}

private const val AMBIENT_DRIFT_CYCLE_MS = 22_000
private const val AMBIENT_PATH_TRANSITION_MS = 680

private val PlayerAmbientColorAnimationSpec = tween<Color>(
    durationMillis = XyMotion.Emphasized,
    easing = XyMotion.EaseOutQuart,
)

private val PlayerAmbientPathAnimationSpec = tween<Float>(
    durationMillis = AMBIENT_PATH_TRANSITION_MS,
    easing = XyMotion.EaseOutQuart,
)

private val PlayerFallbackAmbientPalette = ArtworkAmbientPalette(
    primary = Color(0xFF684032),
    secondary = Color(0xFF344B50),
    highlight = Color(0xFF563950),
)
