package com.xymusic.app.feature.player.presentation

import android.os.SystemClock
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.AnimationVector1D
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.FiniteAnimationSpec
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.scrollBy
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.interaction.collectIsDraggedAsState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.GraphicEq
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.State
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.TransformOrigin
import androidx.compose.ui.graphics.drawscope.ContentDrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.LineBreak
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.xymusic.app.R
import com.xymusic.app.core.model.media.LyricsTiming
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.domain.settings.ActiveSecondaryLyricsTrack
import com.xymusic.app.domain.settings.AppSettings
import kotlin.math.abs
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

@Composable
internal fun LyricsContent(
    uiState: PlayerUiState,
    onSeek: (Long) -> Unit,
    paneWidth: Dp,
    paneHeight: Dp,
    modifier: Modifier = Modifier,
    centerActiveLine: Boolean = false,
    playbackPosition: State<Float>? = null,
    onToggleLyricsTranslation: () -> Unit = {},
) {
    val listState = rememberLazyListState()
    val isDragged by listState.interactionSource.collectIsDraggedAsState()
    val displayPosition = playbackPosition ?: rememberPlaybackPositionSnapshotState(uiState.player)
    val currentLyricIndexState = remember(
        uiState.player.currentQueueItemId,
        uiState.player.currentItem?.trackId,
        uiState.lyrics,
        uiState.synchronizedLyrics,
    ) {
        mutableIntStateOf(
            if (uiState.synchronizedLyrics) {
                playbackLyricIndex(
                    uiState.lyrics,
                    Snapshot.withoutReadObservation { displayPosition.value }.toLong(),
                )
            } else {
                -1
            },
        )
    }
    LaunchedEffect(
        uiState.player.currentQueueItemId,
        uiState.player.currentItem?.trackId,
        uiState.lyrics,
        uiState.synchronizedLyrics,
        displayPosition,
    ) {
        if (!uiState.synchronizedLyrics || uiState.lyrics.isEmpty()) return@LaunchedEffect
        var currentIndex = currentLyricIndexState.intValue
        var intervalStartMs = uiState.lyrics.getOrNull(currentIndex)?.timeMs ?: Long.MIN_VALUE
        var intervalEndMs = uiState.lyrics.getOrNull(currentIndex + 1)?.timeMs ?: Long.MAX_VALUE
        // Compare against cached interval bounds so frames inside the active line skip binary search,
        // and emit the resolved index itself so consecutive boundary jumps are never deduplicated away.
        snapshotFlow {
            val pos = displayPosition.value.toLong()
            if (pos in intervalStartMs until intervalEndMs) {
                currentIndex
            } else {
                playbackLyricIndex(uiState.lyrics, pos, currentIndex)
            }
        }.collect { nextIndex ->
            if (nextIndex == currentIndex) return@collect
            currentIndex = nextIndex
            intervalStartMs = uiState.lyrics.getOrNull(nextIndex)?.timeMs ?: Long.MIN_VALUE
            intervalEndMs = uiState.lyrics.getOrNull(nextIndex + 1)?.timeMs ?: Long.MAX_VALUE
            currentLyricIndexState.intValue = nextIndex
        }
    }
    var autoFollow by rememberSaveable(
        uiState.player.currentItem?.trackId,
        uiState.player.currentQueueItemId,
    ) { mutableStateOf(true) }
    val wordTimed = uiState.lyricsTiming == LyricsTiming.WORD
    val emphasisPhase = remember(
        uiState.player.currentQueueItemId,
        uiState.lyrics,
        uiState.synchronizedLyrics,
    ) {
        Animatable(0f)
    }
    val emphasisPhaseState = remember(emphasisPhase) { emphasisPhase.asState() }
    var pendingLyricSeek by remember(
        uiState.player.currentQueueItemId,
        uiState.player.currentItem?.trackId,
        uiState.lyrics,
    ) {
        mutableStateOf<LyricSeekRequest?>(null)
    }
    var activeLyricSeek by remember(
        uiState.player.currentQueueItemId,
        uiState.player.currentItem?.trackId,
        uiState.lyrics,
    ) {
        mutableStateOf<LyricSeekRequest?>(null)
    }
    var emphasisTransition by remember(
        uiState.player.currentQueueItemId,
        uiState.lyrics,
        uiState.synchronizedLyrics,
    ) {
        mutableStateOf(LyricEmphasisTransition.settled(currentLyricIndexState.intValue))
    }

    LaunchedEffect(isDragged) {
        if (isDragged) {
            autoFollow = false
            pendingLyricSeek = null
            activeLyricSeek = null
        }
    }
    LaunchedEffect(pendingLyricSeek) {
        val request = pendingLyricSeek ?: return@LaunchedEffect
        delay(LyricAnimationConstants.SEEK_ACK_TIMEOUT_MILLIS)
        if (pendingLyricSeek == request) pendingLyricSeek = null
    }
    Box(modifier = modifier.fillMaxSize()) {
        val lyricMetrics = playerLyricMetrics(paneWidth, paneHeight)
        // The slider's default position uses the pane's native lyric typography.
        val typeScale = uiState.lyricsFontScalePercent.toFloat() / AppSettings.DEFAULT_LYRICS_FONT_SCALE_PERCENT
        val fontSize = lyricMetrics.fontSizeSp * typeScale
        val lineHeight = lyricMetrics.lineHeightSp * typeScale
        // Precomputed so item keys stay stable when lines shift and no string is
        // allocated per item per recomposition.
        val lyricKeys = remember(uiState.lyrics) { lyricLineKeys(uiState.lyrics) }
        val baseTextStyle = LocalTextStyle.current
        val lineTextStyle = remember(baseTextStyle, fontSize, lineHeight) {
            baseTextStyle.merge(
                TextStyle(
                    fontSize = fontSize.sp,
                    lineHeight = lineHeight.sp,
                    fontWeight = FontWeight.Bold,
                    lineBreak = LineBreak.Simple,
                    letterSpacing = 0.sp,
                ),
            )
        }
        val translationFontSizeSp = (fontSize * 0.68f).coerceAtLeast(14f)
        val translationLineHeightSp = (lineHeight * 0.68f).coerceAtLeast(20f)
        val translationTextStyle = remember(baseTextStyle, translationFontSizeSp, translationLineHeightSp) {
            baseTextStyle.merge(
                TextStyle(
                    fontSize = translationFontSizeSp.sp,
                    lineHeight = translationLineHeightSp.sp,
                    fontWeight = FontWeight.Medium,
                    lineBreak = LineBreak.Simple,
                    letterSpacing = 0.sp,
                ),
            )
        }
        LaunchedEffect(
            uiState.synchronizedLyrics,
            uiState.player.currentItem?.trackId,
            uiState.player.currentQueueItemId,
            uiState.lyrics,
            centerActiveLine,
            fontSize,
        ) {
            val initialIndex = currentLyricIndexState.intValue
            emphasisTransition = LyricEmphasisTransition.settled(initialIndex)
            emphasisPhase.snapTo(0f)
            var activeLinePosition = initialIndex.toFloat()
            var settledLinePosition = initialIndex.toFloat()
            var transitionPhaseVelocity = 0f
            var previousLyricIndexCollected = initialIndex.takeIf { it >= 0 }
            var previousAutoFollow = autoFollow

            if (uiState.lyrics.isNotEmpty()) {
                if (initialIndex >= 0 && autoFollow) {
                    // A size change can leave the previous line bounds in layoutInfo until the next frame.
                    if (centerActiveLine && listState.layoutInfo.visibleItemsInfo.isNotEmpty()) {
                        withFrameNanos {}
                    }
                    listState.followLyricLine(
                        index = centeredLyricTargetIndex(initialIndex, centerActiveLine),
                        centerActiveLine = centerActiveLine,
                        scrollMode = LyricFollowScrollMode.Snap,
                    )
                } else if (initialIndex < 0 && autoFollow) {
                    listState.scrollToItem(0)
                }
            }

            suspend fun settleLineEmphasis(lineIndex: Int) {
                val startLinePosition = activeLinePosition
                if (!startLinePosition.isFinite() || !emphasisPhase.value.isFinite()) {
                    activeLinePosition = lineIndex.toFloat()
                    settledLinePosition = activeLinePosition
                    emphasisTransition = LyricEmphasisTransition.settled(lineIndex)
                    emphasisPhase.snapTo(0f)
                    transitionPhaseVelocity = 0f
                    return
                }
                if (!lyricTransitionNeedsSettling(
                        animatedLinePosition = startLinePosition,
                        emphasisPhase = emphasisPhase.value,
                        lineIndex = lineIndex,
                        transition = emphasisTransition,
                    )
                ) {
                    activeLinePosition = lineIndex.toFloat()
                    emphasisTransition = LyricEmphasisTransition.settled(lineIndex)
                    emphasisPhase.snapTo(0f)
                    settledLinePosition = lineIndex.toFloat()
                    transitionPhaseVelocity = 0f
                    return
                }
                emphasisTransition =
                    emphasisTransition.retarget(
                        emphasisPhase = emphasisPhase.value,
                        targetLineIndex = lineIndex,
                    )
                val startEmphasisPhase = emphasisTransition.startPhase
                val targetEmphasisPhase = emphasisTransition.endPhase
                var transitionCompleted = false
                try {
                    animateLyricLineTransition(
                        emphasisPhase = emphasisPhase,
                        startEmphasisPhase = startEmphasisPhase,
                        targetEmphasisPhase = targetEmphasisPhase,
                        listState = listState,
                        startLinePosition = startLinePosition,
                        lyricIndex = lineIndex,
                        targetIndex = centeredLyricTargetIndex(lineIndex, centerActiveLine),
                        centerActiveLine = centerActiveLine,
                        autoFollow = false,
                        initialPhaseVelocity = transitionPhaseVelocity,
                        preserveVelocity = abs(startLinePosition - lineIndex.toFloat()) > LYRIC_POSITION_EPSILON,
                        onFrame = { linePosition, phaseVelocity ->
                            activeLinePosition = linePosition
                            transitionPhaseVelocity = phaseVelocity
                        },
                    )
                    transitionCompleted = true
                } finally {
                    settledLinePosition = activeLinePosition
                    if (transitionCompleted) {
                        emphasisTransition = LyricEmphasisTransition.settled(lineIndex)
                        emphasisPhase.snapTo(0f)
                        settledLinePosition = lineIndex.toFloat()
                        activeLinePosition = settledLinePosition
                        transitionPhaseVelocity = 0f
                    }
                }
            }

            snapshotFlow {
                val explicitSeek = activeLyricSeek
                LyricPlaybackSnapshot(
                    // While an explicit seek is animating, playback may advance through later
                    // timestamps. Keep those samples out of this collector so they cannot cancel
                    // and restart the user-visible transition. The real index is picked up after
                    // the request is released.
                    lyricIndex = explicitSeek?.targetIndex ?: currentLyricIndexState.intValue,
                    pendingSeek = pendingLyricSeek,
                    activeSeek = explicitSeek,
                    autoFollow = autoFollow,
                )
            }
                .distinctUntilChanged()
                .collectLatest { snapshot ->
                    val lyricIndex = snapshot.lyricIndex
                    val resumedAutoFollow = snapshot.autoFollow && !previousAutoFollow
                    previousAutoFollow = snapshot.autoFollow
                    snapshot.pendingSeek?.let { request ->
                        val baselineIndex =
                            lyricSeekBaselineIndex(
                                sourceIndex = request.sourceIndex,
                                targetIndex = request.targetIndex,
                                currentIndex = lyricIndex,
                            )
                        if (baselineIndex != null) {
                            pendingLyricSeek = null
                            activeLyricSeek = request.copy(targetIndex = baselineIndex)
                            return@collectLatest
                        }
                        if (!request.isExpired(SystemClock.elapsedRealtime())) return@collectLatest
                        // A failed or clamped seek must not suppress every later auto-follow
                        // transition.  Continue from the position actually acknowledged by the
                        // player once the pending request has aged out.
                        pendingLyricSeek = null
                    }
                    snapshot.activeSeek?.let { request ->
                        val targetIndex = request.targetIndex
                        val scrollTargetIndex = centeredLyricTargetIndex(targetIndex, centerActiveLine)
                        if (snapshot.autoFollow) {
                            awaitLyricLayoutStabilization(
                                listState = listState,
                                index = scrollTargetIndex,
                                centerActiveLine = centerActiveLine,
                            )
                        }

                        val transitionStartPosition = lyricTransitionStartPosition(settledLinePosition)
                        emphasisTransition =
                            emphasisTransition.retarget(
                                emphasisPhase = emphasisPhase.value,
                                targetLineIndex = targetIndex,
                            )
                        val startEmphasisPhase = emphasisTransition.startPhase
                        val targetEmphasisPhase = emphasisTransition.endPhase
                        var transitionCompleted = false
                        try {
                            animateLyricLineTransition(
                                emphasisPhase = emphasisPhase,
                                startEmphasisPhase = startEmphasisPhase,
                                targetEmphasisPhase = targetEmphasisPhase,
                                listState = listState,
                                startLinePosition = transitionStartPosition,
                                lyricIndex = targetIndex,
                                targetIndex = scrollTargetIndex,
                                centerActiveLine = centerActiveLine,
                                autoFollow = snapshot.autoFollow,
                                initialPhaseVelocity = transitionPhaseVelocity,
                                preserveVelocity =
                                abs(transitionStartPosition - request.sourceIndex.toFloat()) >
                                    LYRIC_POSITION_EPSILON,
                                onFrame = { linePosition, phaseVelocity ->
                                    activeLinePosition = linePosition
                                    transitionPhaseVelocity = phaseVelocity
                                },
                            )
                            transitionCompleted = true
                        } finally {
                            settledLinePosition = activeLinePosition
                            if (transitionCompleted) {
                                emphasisTransition = LyricEmphasisTransition.settled(targetIndex)
                                emphasisPhase.snapTo(0f)
                                activeLinePosition = targetIndex.toFloat()
                                settledLinePosition = activeLinePosition
                                transitionPhaseVelocity = 0f
                            }
                        }
                        if (transitionCompleted) {
                            previousLyricIndexCollected = targetIndex
                            activeLyricSeek = null
                        }
                        return@collectLatest
                    }
                    if (lyricIndex < 0) {
                        previousLyricIndexCollected = null
                        emphasisTransition = LyricEmphasisTransition.Empty
                        emphasisPhase.snapTo(0f)
                        activeLinePosition = -1f
                        settledLinePosition = -1f
                        transitionPhaseVelocity = 0f
                        return@collectLatest
                    }
                    if (lyricIndex == previousLyricIndexCollected && !resumedAutoFollow) {
                        if (
                            lyricTransitionNeedsSettling(
                                animatedLinePosition = activeLinePosition,
                                emphasisPhase = emphasisPhase.value,
                                lineIndex = lyricIndex,
                                transition = emphasisTransition,
                            )
                        ) {
                            settleLineEmphasis(lyricIndex)
                        }
                        return@collectLatest
                    }
                    val previousIndex = previousLyricIndexCollected
                    previousLyricIndexCollected = lyricIndex
                    val targetIndex = centeredLyricTargetIndex(lyricIndex, centerActiveLine)
                    val scrollMode =
                        lyricFollowScrollMode(
                            previousLyricIndex = previousIndex,
                            lyricIndex = lyricIndex,
                            previousLyricTimeMs = previousIndex?.let { index ->
                                uiState.lyrics.getOrNull(index)?.timeMs
                            },
                            lyricTimeMs = uiState.lyrics.getOrNull(lyricIndex)?.timeMs,
                            forceAnimation = resumedAutoFollow,
                        )
                    when (scrollMode) {
                        LyricFollowScrollMode.Snap -> {
                            activeLinePosition = lyricIndex.toFloat()
                            emphasisTransition = LyricEmphasisTransition.settled(lyricIndex)
                            emphasisPhase.snapTo(0f)
                            settledLinePosition = lyricIndex.toFloat()
                            transitionPhaseVelocity = 0f
                            if (snapshot.autoFollow) {
                                listState.followLyricLine(
                                    index = targetIndex,
                                    centerActiveLine = centerActiveLine,
                                    scrollMode = scrollMode,
                                )
                            }
                        }
                        LyricFollowScrollMode.Animate -> {
                            val transitionStartPosition = lyricTransitionStartPosition(settledLinePosition)
                            emphasisTransition =
                                emphasisTransition.retarget(
                                    emphasisPhase = emphasisPhase.value,
                                    targetLineIndex = lyricIndex,
                                )
                            val startEmphasisPhase = emphasisTransition.startPhase
                            val targetEmphasisPhase = emphasisTransition.endPhase
                            var transitionCompleted = false
                            try {
                                animateLyricLineTransition(
                                    emphasisPhase = emphasisPhase,
                                    startEmphasisPhase = startEmphasisPhase,
                                    targetEmphasisPhase = targetEmphasisPhase,
                                    listState = listState,
                                    startLinePosition = transitionStartPosition,
                                    lyricIndex = lyricIndex,
                                    targetIndex = targetIndex,
                                    centerActiveLine = centerActiveLine,
                                    autoFollow = snapshot.autoFollow,
                                    initialPhaseVelocity = transitionPhaseVelocity,
                                    preserveVelocity = previousIndex != null &&
                                        abs(settledLinePosition - previousIndex.toFloat()) > 0.01f,
                                    onFrame = { linePosition, phaseVelocity ->
                                        activeLinePosition = linePosition
                                        transitionPhaseVelocity = phaseVelocity
                                    },
                                )
                                transitionCompleted = true
                            } finally {
                                settledLinePosition = activeLinePosition
                                if (transitionCompleted) {
                                    transitionPhaseVelocity = 0f
                                    emphasisTransition = LyricEmphasisTransition.settled(lyricIndex)
                                    emphasisPhase.snapTo(0f)
                                    activeLinePosition = lyricIndex.toFloat()
                                }
                            }
                            settledLinePosition = lyricIndex.toFloat()
                        }
                    }
                }
        }
        if (uiState.lyrics.isEmpty()) {
            Text(
                text = stringResource(R.string.player_no_lyrics),
                modifier = Modifier.align(Alignment.Center),
                color = PlayerSecondaryContent,
                style = MaterialTheme.typography.bodyLarge,
            )
        } else {
            LazyColumn(
                state = listState,
                modifier = Modifier
                    .widthIn(max = lyricMetrics.maxContentWidth)
                    .fillMaxWidth()
                    .fillMaxHeight()
                    .clipToBounds()
                    .align(Alignment.Center)
                    .testTag(PlayerTestTags.LyricsList),
                contentPadding =
                PaddingValues(
                    horizontal = lyricMetrics.horizontalPadding,
                    vertical =
                    when {
                        centerActiveLine -> paneHeight / 2
                        else -> lyricMetrics.verticalPadding
                    },
                ),
                verticalArrangement = Arrangement.spacedBy(lyricMetrics.lineSpacing),
            ) {
                itemsIndexed(
                    items = uiState.lyrics,
                    key = { index, _ -> lyricKeys[index] },
                    contentType = { _, _ -> "lyric-line" },
                ) { index, line ->
                    val lineEmphasis = remember(emphasisPhaseState, index) {
                        derivedStateOf {
                            val transition = emphasisTransition
                            // Only the target and lines still fading out observe the animation.
                            when {
                                index != transition.targetLineIndex &&
                                    !transition.startEmphasis.containsKey(
                                        index,
                                    ) -> 0f
                                transition.endPhase <= transition.startPhase ->
                                    if (index == transition.targetLineIndex) 1f else 0f
                                else -> lyricLineTransitionEmphasis(emphasisPhaseState.value, index, transition)
                            }
                        }
                    }
                    val interactionSource = remember { MutableInteractionSource() }
                    // The focus marker stays below the threshold at which repeated scale
                    // changes become visually tiring, especially on 90/120 Hz panels.
                    // The actual line movement remains on the shared scroll clock.
                    val animatedAlpha = if (uiState.synchronizedLyrics) 1f else 0.88f
                    val lineModifier =
                        Modifier
                            .fillMaxWidth()
                            .testTag(PlayerTestTags.lyricLine(index))
                            .graphicsLayer {
                                transformOrigin = TransformOrigin(0f, 0.5f)
                                val emphasis = lineEmphasis.value
                                scaleX = 1f + 0.012f * emphasis
                                scaleY = 1f + 0.012f * emphasis
                                alpha = animatedAlpha
                            }
                            .clickable(
                                interactionSource = interactionSource,
                                indication = null,
                                enabled = uiState.synchronizedLyrics && line.timeMs != null,
                                role = Role.Button,
                                onClick = {
                                    line.timeMs?.let { timestamp ->
                                        val targetIndex = canonicalLyricTargetIndex(uiState.lyrics, index)
                                        activeLyricSeek = null
                                        pendingLyricSeek = LyricSeekRequest(
                                            sourceIndex = currentLyricIndexState.intValue.takeIf { it >= 0 }
                                                ?: index,
                                            targetIndex = targetIndex,
                                            requestedAtElapsedRealtimeMs = SystemClock.elapsedRealtime(),
                                        )
                                        autoFollow = true
                                        onSeek(timestamp)
                                    }
                                },
                            ).semantics {
                                if (uiState.synchronizedLyrics) selected = currentLyricIndexState.intValue == index
                            }
                    val secondaryText = line.secondaryText(uiState.activeSecondaryLyricsTrack)
                    if (secondaryText != null) {
                        Column(modifier = lineModifier) {
                            if (wordTimed && line.timeMs != null && line.words.isNotEmpty()) {
                                WordByWordLyricText(
                                    text = line.text,
                                    words = line.words,
                                    playbackPosition = displayPosition,
                                    lineIndex = index,
                                    currentLyricIndex = currentLyricIndexState,
                                    lineEmphasis = lineEmphasis,
                                    modifier = Modifier.fillMaxWidth(),
                                    baseColor = PlayerMutedContent,
                                    highlightColor = PlayerPrimaryContent,
                                    style = lineTextStyle,
                                )
                            } else if (uiState.synchronizedLyrics) {
                                AnimatedLyricLineText(
                                    text = line.text,
                                    modifier = Modifier.fillMaxWidth(),
                                    lineEmphasis = lineEmphasis,
                                    baseColor = PlayerMutedContent,
                                    highlightColor = PlayerPrimaryContent,
                                    style = lineTextStyle,
                                )
                            } else {
                                Text(
                                    text = line.text,
                                    modifier = Modifier.fillMaxWidth(),
                                    color = PlayerPrimaryContent.copy(alpha = 0.88f),
                                    style = lineTextStyle,
                                    softWrap = true,
                                    overflow = TextOverflow.Clip,
                                    maxLines = Int.MAX_VALUE,
                                )
                            }
                            Spacer(modifier = Modifier.height(4.dp))
                            if (uiState.synchronizedLyrics) {
                                AnimatedLyricLineText(
                                    text = secondaryText,
                                    modifier = Modifier.fillMaxWidth(),
                                    lineEmphasis = lineEmphasis,
                                    baseColor = PlayerMutedContent,
                                    highlightColor = PlayerPrimaryContent,
                                    style = translationTextStyle,
                                )
                            } else {
                                Text(
                                    text = secondaryText,
                                    modifier = Modifier.fillMaxWidth(),
                                    color = PlayerPrimaryContent.copy(alpha = 0.88f),
                                    style = translationTextStyle,
                                    softWrap = true,
                                    overflow = TextOverflow.Clip,
                                    maxLines = Int.MAX_VALUE,
                                )
                            }
                        }
                    } else if (wordTimed && line.timeMs != null && line.words.isNotEmpty()) {
                        WordByWordLyricText(
                            text = line.text,
                            words = line.words,
                            playbackPosition = displayPosition,
                            lineIndex = index,
                            currentLyricIndex = currentLyricIndexState,
                            lineEmphasis = lineEmphasis,
                            modifier = lineModifier,
                            baseColor = PlayerMutedContent,
                            highlightColor = PlayerPrimaryContent,
                            style = lineTextStyle,
                        )
                    } else if (uiState.synchronizedLyrics) {
                        AnimatedLyricLineText(
                            text = line.text,
                            modifier = lineModifier,
                            lineEmphasis = lineEmphasis,
                            baseColor = PlayerMutedContent,
                            highlightColor = PlayerPrimaryContent,
                            style = lineTextStyle,
                        )
                    } else {
                        Text(
                            text = line.text,
                            modifier = lineModifier,
                            color = PlayerPrimaryContent.copy(alpha = 0.88f),
                            style = lineTextStyle,
                            softWrap = true,
                            overflow = TextOverflow.Clip,
                            maxLines = Int.MAX_VALUE,
                        )
                    }
                }
            }
        }
        if (uiState.hasSecondaryLyrics && uiState.showLyricsTranslationButton) {
            val isSecondaryActive = uiState.activeSecondaryLyricsTrack != ActiveSecondaryLyricsTrack.NONE
            val buttonLabelRes =
                when (uiState.activeSecondaryLyricsTrack) {
                    ActiveSecondaryLyricsTrack.TRANSLATION -> R.string.player_lyrics_translation_short
                    ActiveSecondaryLyricsTrack.ROMANIZATION -> R.string.player_lyrics_romanization_short
                    ActiveSecondaryLyricsTrack.NONE ->
                        if (!uiState.hasLyricsTranslation && uiState.hasLyricsRomanization) {
                            R.string.player_lyrics_romanization_short
                        } else {
                            R.string.player_lyrics_translation_short
                        }
                }
            val toggleDescription =
                stringResource(
                    when {
                        uiState.hasLyricsTranslation && uiState.hasLyricsRomanization ->
                            when (uiState.activeSecondaryLyricsTrack) {
                                ActiveSecondaryLyricsTrack.TRANSLATION -> R.string.player_switch_lyrics_to_romanization
                                ActiveSecondaryLyricsTrack.ROMANIZATION -> R.string.player_hide_lyrics_secondary
                                ActiveSecondaryLyricsTrack.NONE -> R.string.player_show_lyrics_translation
                            }
                        uiState.hasLyricsRomanization ->
                            if (isSecondaryActive) {
                                R.string.player_hide_lyrics_romanization
                            } else {
                                R.string.player_show_lyrics_romanization
                            }
                        else ->
                            if (isSecondaryActive) {
                                R.string.player_hide_lyrics_translation
                            } else {
                                R.string.player_show_lyrics_translation
                            }
                    },
                )
            FilledTonalButton(
                onClick = onToggleLyricsTranslation,
                shape = MaterialTheme.shapes.small,
                contentPadding = PaddingValues(0.dp),
                modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .padding(
                        end = lyricMetrics.horizontalPadding,
                        bottom = lyricMetrics.resumeFollowButtonPadding,
                    )
                    .size(40.dp)
                    .glassSurface(
                        kind = if (isSecondaryActive) GlassKind.Selection else GlassKind.Control,
                        shape = MaterialTheme.shapes.small,
                    )
                    .testTag(PlayerTestTags.ToggleLyricsTranslation)
                    .semantics {
                        contentDescription = toggleDescription
                        selected = isSecondaryActive
                    },
                colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = if (isSecondaryActive) {
                        PlayerPrimaryContent
                    } else {
                        PlayerSecondaryContent
                    },
                ),
            ) {
                Text(
                    text = stringResource(buttonLabelRes),
                    style = MaterialTheme.typography.labelLarge,
                    fontWeight = if (isSecondaryActive) FontWeight.Bold else FontWeight.Medium,
                )
            }
        }
        if (!autoFollow && uiState.synchronizedLyrics) {
            FilledTonalButton(
                onClick = {
                    autoFollow = true
                    pendingLyricSeek = null
                    activeLyricSeek = null
                },
                shape = MaterialTheme.shapes.medium,
                modifier =
                Modifier
                    .align(Alignment.BottomCenter)
                    .padding(lyricMetrics.resumeFollowButtonPadding)
                    .glassSurface(GlassKind.Floating, MaterialTheme.shapes.medium),
                colors =
                ButtonDefaults.filledTonalButtonColors(
                    containerColor = Color.Transparent,
                    contentColor = PlayerPrimaryContent,
                ),
            ) {
                Icon(Icons.Default.GraphicEq, contentDescription = null, modifier = Modifier.size(18.dp))
                Text(
                    text = stringResource(R.string.player_resume_lyrics_follow),
                    modifier = Modifier.padding(start = 6.dp),
                )
            }
        }
    }
}

internal enum class LyricFollowScrollMode {
    Snap,
    Animate,
}

internal fun lyricFollowScrollMode(
    previousLyricIndex: Int?,
    lyricIndex: Int,
    previousLyricTimeMs: Long? = null,
    lyricTimeMs: Long? = null,
    forceAnimation: Boolean = false,
): LyricFollowScrollMode {
    if (forceAnimation) return LyricFollowScrollMode.Animate
    // A decreasing lyric index is a seek/repeat discontinuity, not natural playback.  Reversing
    // the whole list animation is distracting and can briefly highlight already-finished words.
    if (previousLyricIndex != null && lyricIndex < previousLyricIndex) {
        return LyricFollowScrollMode.Snap
    }
    val indexGap =
        previousLyricIndex?.let { previous ->
            abs(lyricIndex - previous)
        } ?: return LyricFollowScrollMode.Snap
    val denseNaturalAdvance =
        previousLyricTimeMs != null &&
            lyricTimeMs != null &&
            lyricTimeMs >= previousLyricTimeMs &&
            lyricTimeMs - previousLyricTimeMs <= LyricAnimationConstants.DENSE_LYRIC_TIME_GAP_MILLIS
    return if (indexGap > 1 && !denseNaturalAdvance) {
        LyricFollowScrollMode.Snap
    } else {
        LyricFollowScrollMode.Animate
    }
}

internal fun lyricTransitionStartPosition(activeLinePosition: Float): Float = activeLinePosition

internal fun lyricTransitionDurationMillis(lineDistance: Float, scrollDistance: Float): Int {
    val visualDistancePx = maxOf(
        abs(lineDistance) * LyricAnimationConstants.TRANSITION_LINE_DISTANCE_PX,
        abs(scrollDistance),
    )
    return (visualDistancePx / LyricAnimationConstants.TRANSITION_PIXELS_PER_SECOND * 1_000f)
        .toInt()
        .coerceIn(
            LyricAnimationConstants.TRANSITION_MIN_DURATION_MILLIS,
            LyricAnimationConstants.TRANSITION_MAX_DURATION_MILLIS,
        )
}

private suspend fun LazyListState.followLyricLine(
    index: Int,
    centerActiveLine: Boolean,
    scrollMode: LyricFollowScrollMode,
) {
    when (scrollMode) {
        LyricFollowScrollMode.Snap ->
            if (centerActiveLine) {
                snapScrollToCenteredItem(index)
            } else {
                scrollToItem(index)
            }
        LyricFollowScrollMode.Animate -> error("Animated lyric transitions must use the shared transition clock")
    }
}

private suspend fun LazyListState.snapScrollToCenteredItem(index: Int) {
    if (centeredItemDelta(index)?.let { abs(it) <= 0.5f } == true) return
    scrollToItem(index)
    withFrameNanos {}
    centeredItemDelta(index)?.let { scrollBy(it) }
    withFrameNanos {}
    val residual = centeredItemDelta(index) ?: return
    if (abs(residual) > 0.5f) scrollBy(residual)
}

internal fun lyricLayoutDeltaHasSettled(previousDelta: Float?, currentDelta: Float?): Boolean = previousDelta != null &&
    currentDelta != null &&
    previousDelta.isFinite() &&
    currentDelta.isFinite() &&
    abs(currentDelta - previousDelta) <= LyricAnimationConstants.LAYOUT_STABILITY_EPSILON_PX

private fun LazyListState.centeredItemDelta(index: Int): Float? {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    val viewportCenter = (layoutInfo.viewportStartOffset + layoutInfo.viewportEndOffset) / 2f
    val itemCenter = item.offset + item.size / 2f
    return itemCenter - viewportCenter
}

private fun LazyListState.alignedItemDelta(index: Int): Float? {
    val item = layoutInfo.visibleItemsInfo.firstOrNull { it.index == index } ?: return null
    return (item.offset - layoutInfo.viewportStartOffset).toFloat()
}

/**
 * Estimates an off-screen item's alignment from the nearest laid-out item.  LazyColumn cannot
 * report an exact target delta until that item is visible; using the measured neighbour keeps the
 * first movement on the same frame clock as the line emphasis instead of starting a second,
 * unrelated animateScrollToItem clock.
 */
private fun LazyListState.estimatedItemDelta(index: Int, centerActiveLine: Boolean): Float? {
    val info = layoutInfo
    val visibleItems = info.visibleItemsInfo
    if (visibleItems.isEmpty()) return null
    val exact = if (centerActiveLine) centeredItemDelta(index) else alignedItemDelta(index)
    if (exact != null) return exact

    var nearest = visibleItems.first()
    var totalSize = 0L
    for (position in visibleItems.indices) {
        val item = visibleItems[position]
        if (abs(item.index - index) < abs(nearest.index - index)) nearest = item
        totalSize += item.size
    }
    val averageItemSize = totalSize.toFloat() / visibleItems.size
    val averageStride =
        if (visibleItems.size > 1) {
            val first = visibleItems.first()
            val last = visibleItems.last()
            val indexDistance = abs(last.index - first.index).coerceAtLeast(1)
            abs(last.offset - first.offset).toFloat() / indexDistance
        } else {
            nearest.size.toFloat()
        }.coerceAtLeast(1f)
    val indexDistance = index - nearest.index
    val estimatedStart =
        if (indexDistance > 0) {
            nearest.offset + nearest.size + (indexDistance - 1) * averageStride
        } else {
            nearest.offset + indexDistance * averageStride
        }
    val targetAnchor =
        if (centerActiveLine) {
            val viewportCenter = (info.viewportStartOffset + info.viewportEndOffset) / 2f
            estimatedStart + averageItemSize / 2f - viewportCenter
        } else {
            estimatedStart - info.viewportStartOffset
        }
    return targetAnchor
}

private suspend fun awaitLyricLayoutStabilization(listState: LazyListState, index: Int, centerActiveLine: Boolean) {
    var previousDelta: Float? = null
    var stableFrameCount = 0
    repeat(LyricAnimationConstants.BASELINE_MAX_FRAME_COUNT) {
        withFrameNanos {}
        val currentDelta =
            if (centerActiveLine) {
                listState.centeredItemDelta(index)
            } else {
                listState.alignedItemDelta(index)
            }
        if (lyricLayoutDeltaHasSettled(previousDelta, currentDelta)) {
            stableFrameCount += 1
            if (stableFrameCount >= LyricAnimationConstants.REQUIRED_STABLE_FRAMES) return
        } else {
            stableFrameCount = 0
        }
        previousDelta = currentDelta
    }
}

private suspend fun animateLyricLineTransition(
    emphasisPhase: Animatable<Float, AnimationVector1D>,
    startEmphasisPhase: Float,
    targetEmphasisPhase: Float,
    listState: LazyListState,
    startLinePosition: Float,
    lyricIndex: Int,
    targetIndex: Int,
    centerActiveLine: Boolean,
    autoFollow: Boolean,
    initialPhaseVelocity: Float,
    preserveVelocity: Boolean,
    onFrame: (linePosition: Float, phaseVelocity: Float) -> Unit,
) {
    val initialScrollDelta =
        if (autoFollow) {
            listState.estimatedItemDelta(targetIndex, centerActiveLine)
        } else {
            null
        }
    val lineDistance = lyricIndex - startLinePosition
    val initialScrollDistance = initialScrollDelta ?: 0f
    val transitionDurationMillis = lyricTransitionDurationMillis(
        lineDistance = lineDistance,
        scrollDistance = initialScrollDistance,
    )
    val animationSpec: FiniteAnimationSpec<Float> = if (preserveVelocity) {
        spring(
            dampingRatio = Spring.DampingRatioNoBouncy,
            stiffness = Spring.StiffnessLow,
        )
    } else {
        tween(
            durationMillis = transitionDurationMillis,
            easing = FastOutSlowInEasing,
        )
    }

    val phaseDistance = targetEmphasisPhase - startEmphasisPhase
    val animationInitialVelocity = initialPhaseVelocity
        .takeIf { preserveVelocity && it.isFinite() }
        ?: 0f
    var appliedScroll = 0f
    var previousProgress = 0f
    emphasisPhase.animateTo(
        targetValue = targetEmphasisPhase,
        animationSpec = animationSpec,
        initialVelocity = animationInitialVelocity,
    ) {
        val progress =
            if (abs(phaseDistance) <= LYRIC_POSITION_EPSILON) {
                1f
            } else {
                ((value - startEmphasisPhase) / phaseDistance).coerceIn(0f, 1f)
            }
        val linePosition = startLinePosition + lineDistance * progress
        onFrame(linePosition, velocity)
        if (autoFollow) {
            // Once the target enters visibleItemsInfo, steer live toward the measured delta so
            // scroll converges in ONE smooth pass with zero post-animation bump.
            val measuredRemaining = if (centerActiveLine) {
                listState.centeredItemDelta(targetIndex)
            } else {
                listState.alignedItemDelta(targetIndex)
            }
            val remainingDelta = measuredRemaining
                ?: (initialScrollDistance - appliedScroll).takeIf { initialScrollDelta != null }
            if (remainingDelta != null) {
                val scrollStep = if (progress >= 1f) {
                    remainingDelta
                } else {
                    val remainingFraction = (1f - previousProgress).coerceAtLeast(LYRIC_POSITION_EPSILON)
                    val stepFraction = ((progress - previousProgress) / remainingFraction).coerceIn(0f, 1f)
                    remainingDelta * stepFraction
                }
                if (abs(scrollStep) > 0.01f) {
                    appliedScroll += listState.dispatchRawDelta(scrollStep)
                }
            }
        }
        previousProgress = progress
    }
    onFrame(lyricIndex.toFloat(), 0f)
    if (autoFollow) {
        val residual = if (centerActiveLine) {
            listState.centeredItemDelta(targetIndex)
        } else {
            listState.alignedItemDelta(targetIndex)
        }
        if (residual != null && abs(residual) > LyricAnimationConstants.LAYOUT_STABILITY_EPSILON_PX) {
            listState.scrollBy(residual)
        } else if (residual == null) {
            listState.estimatedItemDelta(targetIndex, centerActiveLine)?.let { delta ->
                if (abs(delta) > LyricAnimationConstants.LAYOUT_STABILITY_EPSILON_PX) {
                    listState.scrollBy(delta)
                }
            }
        }
    }
}

/** Returns only the target and preserved interruption weights; skipped lines remain dark. */
internal fun lyricLineTransitionEmphasis(
    emphasisPhase: Float,
    lineIndex: Int,
    transition: LyricEmphasisTransition,
): Float = transition.emphasisAt(emphasisPhase, lineIndex)

/**
 * Captures the visible line weights at the start of a transition. Retargeting samples those
 * weights before changing the destination, so an interrupted dense transition cannot make its
 * previous target disappear for one frame or light a skipped line.
 */
internal data class LyricEmphasisTransition(
    val startPhase: Float,
    val endPhase: Float,
    val targetLineIndex: Int,
    val startEmphasis: Map<Int, Float>,
) {
    fun emphasisAt(emphasisPhase: Float, lineIndex: Int): Float {
        if (!emphasisPhase.isFinite() || lineIndex < 0 || targetLineIndex < 0) return 0f
        val progress = progressAt(emphasisPhase)
        val initial = startEmphasis[lineIndex] ?: 0f
        val target = if (lineIndex == targetLineIndex) 1f else 0f
        return (initial + (target - initial) * progress).coerceIn(0f, 1f)
    }

    fun retarget(emphasisPhase: Float, targetLineIndex: Int): LyricEmphasisTransition {
        if (!emphasisPhase.isFinite() || targetLineIndex < 0) return Empty
        val sampledEmphasis = buildMap {
            val previousTarget = this@LyricEmphasisTransition.targetLineIndex
            for (lineIndex in startEmphasis.keys) {
                val emphasis = emphasisAt(emphasisPhase, lineIndex)
                if (emphasis > MIN_RETAINED_EMPHASIS) put(lineIndex, emphasis)
            }
            if (previousTarget >= 0 && previousTarget !in startEmphasis) {
                val emphasis = emphasisAt(emphasisPhase, previousTarget)
                if (emphasis > MIN_RETAINED_EMPHASIS) put(previousTarget, emphasis)
            }
        }
        return LyricEmphasisTransition(
            startPhase = emphasisPhase,
            endPhase = emphasisPhase + 1f,
            targetLineIndex = targetLineIndex,
            startEmphasis = sampledEmphasis,
        )
    }

    fun isSettledAt(emphasisPhase: Float, lineIndex: Int): Boolean =
        lineIndex == targetLineIndex && progressAt(emphasisPhase) >= 1f - LYRIC_POSITION_EPSILON

    private fun progressAt(emphasisPhase: Float): Float = when {
        endPhase <= startPhase -> 1f
        else -> ((emphasisPhase - startPhase) / (endPhase - startPhase)).coerceIn(0f, 1f)
    }

    companion object {
        val Empty = LyricEmphasisTransition(0f, 0f, -1, emptyMap())

        fun settled(lineIndex: Int): LyricEmphasisTransition = if (lineIndex >= 0) {
            LyricEmphasisTransition(
                startPhase = 0f,
                endPhase = 0f,
                targetLineIndex = lineIndex,
                startEmphasis = mapOf(lineIndex to 1f),
            )
        } else {
            Empty
        }

        // Below half of one 8-bit alpha step after easing, a discarded residual cannot produce a
        // visible flash. The threshold also bounds the sparse map because its weights sum to one.
        private const val MIN_RETAINED_EMPHASIS = 1f / 1_024f
    }
}

internal fun lyricTransitionNeedsSettling(
    animatedLinePosition: Float,
    emphasisPhase: Float,
    lineIndex: Int,
    transition: LyricEmphasisTransition,
): Boolean = when {
    lineIndex < 0 -> false
    !animatedLinePosition.isFinite() -> true
    !emphasisPhase.isFinite() -> true
    abs(animatedLinePosition - lineIndex.toFloat()) > LYRIC_POSITION_EPSILON -> true
    else -> !transition.isSettledAt(emphasisPhase, lineIndex)
}

private fun centeredLyricTargetIndex(index: Int, centerActiveLine: Boolean): Int =
    if (centerActiveLine) index else (index - 2).coerceAtLeast(0)

private data class LyricSeekRequest(
    val sourceIndex: Int,
    val targetIndex: Int,
    val requestedAtElapsedRealtimeMs: Long,
) {
    fun isExpired(nowElapsedRealtimeMs: Long): Boolean =
        nowElapsedRealtimeMs - requestedAtElapsedRealtimeMs >= LyricAnimationConstants.SEEK_ACK_TIMEOUT_MILLIS
}

private data class LyricPlaybackSnapshot(
    val lyricIndex: Int,
    val pendingSeek: LyricSeekRequest?,
    val activeSeek: LyricSeekRequest?,
    val autoFollow: Boolean,
)

internal fun lyricSeekBaselineIndex(sourceIndex: Int, targetIndex: Int, currentIndex: Int): Int? = when {
    currentIndex < 0 -> null
    currentIndex == targetIndex -> targetIndex
    targetIndex > sourceIndex && currentIndex > targetIndex -> targetIndex
    targetIndex < sourceIndex && currentIndex < targetIndex -> targetIndex
    else -> null
}

/** Playback resolves equal timestamps to the last line, so clicks use that same canonical target. */
internal fun canonicalLyricTargetIndex(lines: List<PlayerLyricLineUi>, requestedIndex: Int): Int {
    val requestedTime = lines.getOrNull(requestedIndex)?.timeMs ?: return requestedIndex
    return playbackLyricIndex(lines, requestedTime, requestedIndex).takeIf { it >= 0 } ?: requestedIndex
}

/**
 * Stable identity per lyric line, computed once per list. Keys are derived from
 * the timestamp so they survive list edits, with a running counter to keep
 * duplicate or missing timestamps unique (LazyColumn requires unique keys).
 */
internal fun lyricLineKeys(lines: List<PlayerLyricLineUi>): List<String> {
    val seenTimestamps = HashMap<Long?, Int>()
    return lines.map { line ->
        val occurrence = seenTimestamps.getOrPut(line.timeMs) { 0 }
        seenTimestamps[line.timeMs] = occurrence + 1
        "${line.timeMs ?: "plain"}#$occurrence"
    }
}

internal fun lyricLineDisplayColor(baseColor: Color, highlightColor: Color, emphasis: Float): Color {
    val smoothed = emphasis.smoothLyricEmphasis()
    return when {
        smoothed <= 0f -> baseColor
        smoothed >= 1f -> highlightColor
        else -> lerp(baseColor, highlightColor, smoothed)
    }
}

@Composable
private fun AnimatedLyricLineText(
    text: String,
    modifier: Modifier,
    lineEmphasis: State<Float>,
    baseColor: Color,
    highlightColor: Color,
    style: TextStyle,
) {
    val drawCache = remember(text) { LyricLineDrawCache() }
    Text(
        text = text,
        modifier = modifier.drawWithContent {
            val resolvedColor = lyricLineDisplayColor(
                baseColor = baseColor,
                highlightColor = highlightColor,
                emphasis = lineEmphasis.value,
            )
            if (!drawCache.drawSinglePass(drawScope = this, color = resolvedColor)) {
                drawContent()
            }
        },
        style = style,
        color = baseColor,
        softWrap = true,
        overflow = TextOverflow.Clip,
        maxLines = Int.MAX_VALUE,
        onTextLayout = drawCache::updateLayout,
    )
}

private class LyricLineDrawCache {
    private var layoutResult: TextLayoutResult? = null

    fun updateLayout(layoutResult: TextLayoutResult) {
        this.layoutResult = layoutResult
    }

    fun drawSinglePass(drawScope: ContentDrawScope, color: Color): Boolean {
        val layout = layoutResult ?: return false
        with(drawScope) {
            drawText(layout, color = color)
        }
        return true
    }
}

private object LyricAnimationConstants {
    const val TRANSITION_MIN_DURATION_MILLIS = 300
    const val TRANSITION_MAX_DURATION_MILLIS = 520
    const val TRANSITION_LINE_DISTANCE_PX = 56f
    const val TRANSITION_PIXELS_PER_SECOND = 185f
    const val DENSE_LYRIC_TIME_GAP_MILLIS = 450L
    const val BASELINE_MAX_FRAME_COUNT = 8
    const val REQUIRED_STABLE_FRAMES = 2
    const val LAYOUT_STABILITY_EPSILON_PX = 0.5f
    const val SEEK_ACK_TIMEOUT_MILLIS = 1_500L
}

private const val LYRIC_POSITION_EPSILON = 0.01f
