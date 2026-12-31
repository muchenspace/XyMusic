package com.xymusic.app.feature.player.presentation

import androidx.compose.animation.core.tween
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectDragGesturesAfterLongPress
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.DragHandle
import androidx.compose.material.icons.filled.MoreHoriz
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.model.player.PlayerQueueItem
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.panelBackdrop
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.layout.isWideLandscape
import com.xymusic.app.core.ui.media.TrackPlayback
import com.xymusic.app.core.ui.media.TrackTitle
import com.xymusic.app.feature.player.domain.model.RepeatMode
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.abs

@Composable
private fun rememberQueueScrollState(queue: List<PlayerQueueItem>, currentId: String?) = rememberLazyListState(
    initialFirstVisibleItemIndex = remember {
        queue.indexOfFirst { it.queueItemId == currentId }.coerceAtLeast(0)
    },
)

@Composable
internal fun QueueContent(
    queue: PlayerQueueUiState,
    drawBackdrop: (DrawScope.() -> Unit)?,
    currentQueueItemId: String?,
    isPlaying: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    onCyclePlaybackMode: () -> Unit,
    onSelect: (String) -> Unit,
    onRemove: (String) -> Unit,
    onMove: (String, Int) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
    paneWidth: Dp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() },
    paneHeight: Dp = with(LocalDensity.current) { LocalWindowInfo.current.containerSize.height.toDp() },
) {
    val queueItems = queue.items
    val wideLandscape = isWideLandscape(paneWidth, paneHeight)
    val compactLandscape = isCompactLandscape(paneWidth, paneHeight)
    val shortPortraitPlayer = !wideLandscape && paneHeight < 520.dp
    Box(
        modifier = modifier.fillMaxSize().testTag(PlayerTestTags.QueueContent),
        contentAlignment = Alignment.TopCenter,
    ) {
        val pane = if (wideLandscape) {
            Modifier.fillMaxHeight().widthIn(max = QueueLandscapeMaxWidth).fillMaxWidth()
        } else {
            Modifier.fillMaxSize()
        }
        Column(
            modifier = pane
                .testTag(PlayerQueueTestTags.ContentPane)
                .padding(horizontal = if (wideLandscape) 4.dp else 8.dp, vertical = 4.dp),
        ) {
            if (compactLandscape || shortPortraitPlayer) {
                CompactLandscapeQueueHeader(
                    queueIsNotEmpty = queueItems.isNotEmpty(),
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                    onClear = onClear,
                    showModeLabel = shortPortraitPlayer,
                )
            } else {
                QueueModeControls(
                    shuffleEnabled = shuffleEnabled,
                    repeatMode = repeatMode,
                    onCyclePlaybackMode = onCyclePlaybackMode,
                )
                QueueHeader(queueIsNotEmpty = queueItems.isNotEmpty(), onClear = onClear)
            }
            HorizontalDivider(
                color = MaterialTheme.xyColors.glass.edge,
                thickness = 0.75.dp,
                modifier = Modifier.padding(horizontal = 8.dp),
            )
            if (queueItems.isEmpty()) {
                Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = stringResource(R.string.player_queue_empty),
                        color = PlayerSecondaryContent,
                        style = MaterialTheme.typography.bodyLarge,
                    )
                }
            } else {
                LazyColumn(
                    state = rememberQueueScrollState(queueItems, currentQueueItemId),
                    modifier = Modifier.fillMaxSize().testTag(PlayerQueueTestTags.List),
                    contentPadding =
                    PaddingValues(
                        start = 8.dp,
                        end = 8.dp,
                        top = 6.dp,
                        bottom = if (compactLandscape) 12.dp else 24.dp,
                    ),
                    verticalArrangement = Arrangement.spacedBy(2.dp),
                ) {
                    itemsIndexed(
                        items = queueItems,
                        key = { _, item -> item.queueItemId },
                        contentType = { _, _ -> "player-queue-item" },
                    ) { index, item ->
                        QueueItem(
                            modifier = Modifier.animateItem(
                                fadeInSpec = null,
                                placementSpec = tween(XyMotion.Quick, easing = XyMotion.NavigationEasing),
                                fadeOutSpec = tween(XyMotion.Fast),
                            ),
                            item = item,
                            drawBackdrop = drawBackdrop,
                            index = index,
                            lastIndex = queueItems.lastIndex,
                            playback = when {
                                item.queueItemId != currentQueueItemId -> TrackPlayback.Inactive
                                isPlaying -> TrackPlayback.Playing
                                else -> TrackPlayback.Current
                            },
                            onSelect = { onSelect(item.queueItemId) },
                            onRemove = { onRemove(item.queueItemId) },
                            onMove = { direction -> onMove(item.queueItemId, direction) },
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun QueueHeader(queueIsNotEmpty: Boolean, onClear: () -> Unit) {
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 0.dp, top = 2.dp, bottom = 8.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = stringResource(R.string.player_up_next),
                color = PlayerPrimaryContent,
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.Bold,
            )
            Text(
                text = stringResource(R.string.player_queue),
                color = PlayerSecondaryContent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        QueueClearButton(queueIsNotEmpty = queueIsNotEmpty, onClear = onClear)
    }
}

@Composable
private fun CompactLandscapeQueueHeader(
    queueIsNotEmpty: Boolean,
    shuffleEnabled: Boolean,
    repeatMode: RepeatMode,
    onCyclePlaybackMode: () -> Unit,
    onClear: () -> Unit,
    showModeLabel: Boolean = false,
) {
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(start = 8.dp, end = 0.dp, top = 2.dp, bottom = 2.dp)
            .testTag(PlayerQueueTestTags.CompactHeader),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.player_up_next),
            modifier = Modifier.weight(1f).testTag(PlayerQueueTestTags.CompactTitle),
            color = PlayerPrimaryContent,
            style = MaterialTheme.typography.titleMedium,
            fontWeight = FontWeight.Bold,
            maxLines = 1,
        )
        PlayerPlaybackModeButton(
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            onClick = onCyclePlaybackMode,
            showLabel = showModeLabel,
            modifier = Modifier.testTag(PlayerQueueTestTags.CompactPlaybackMode),
        )
        QueueClearButton(
            queueIsNotEmpty = queueIsNotEmpty,
            onClear = onClear,
            modifier = Modifier.testTag(PlayerQueueTestTags.CompactClear),
        )
    }
}

@Composable
private fun QueueClearButton(queueIsNotEmpty: Boolean, onClear: () -> Unit, modifier: Modifier = Modifier) {
    TextButton(onClick = onClear, enabled = queueIsNotEmpty, modifier = modifier) {
        Text(
            text = stringResource(R.string.player_clear_queue),
            color = if (queueIsNotEmpty) PlayerSecondaryContent else PlayerMutedContent,
            style = MaterialTheme.typography.bodySmall,
        )
    }
}

@Composable
private fun QueueModeControls(shuffleEnabled: Boolean, repeatMode: RepeatMode, onCyclePlaybackMode: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp, vertical = 4.dp),
        horizontalArrangement = Arrangement.Start,
    ) {
        PlayerPlaybackModeButton(
            shuffleEnabled = shuffleEnabled,
            repeatMode = repeatMode,
            onClick = onCyclePlaybackMode,
            showLabel = true,
        )
    }
}

@Composable
private fun QueueItem(
    item: PlayerQueueItem,
    drawBackdrop: (DrawScope.() -> Unit)?,
    index: Int,
    lastIndex: Int,
    playback: TrackPlayback,
    onSelect: () -> Unit,
    onRemove: () -> Unit,
    onMove: (Int) -> Unit,
    modifier: Modifier = Modifier,
) {
    var menuExpanded by remember { mutableStateOf(false) }
    var dragDistance by remember(item.queueItemId) { mutableFloatStateOf(0f) }
    val currentIndex by rememberUpdatedState(index)
    val currentLastIndex by rememberUpdatedState(lastIndex)
    val currentOnMove by rememberUpdatedState(onMove)
    val moveUpLabel = stringResource(R.string.player_move_up)
    val moveDownLabel = stringResource(R.string.player_move_down)
    val isCurrent = playback != TrackPlayback.Inactive
    val currentDescription = stringResource(R.string.player_queue_current)
    val accessibilityActions =
        remember(index, lastIndex, moveUpLabel, moveDownLabel) {
            buildList {
                if (index > 0) {
                    add(
                        CustomAccessibilityAction(moveUpLabel) {
                            currentOnMove(-1)
                            true
                        },
                    )
                }
                if (index < lastIndex) {
                    add(
                        CustomAccessibilityAction(moveDownLabel) {
                            currentOnMove(1)
                            true
                        },
                    )
                }
            }
        }
    Row(
        modifier =
        modifier
            .fillMaxWidth()
            .clip(MaterialTheme.shapes.small)
            .clickable(onClick = onSelect)
            .padding(vertical = 5.dp)
            .semantics {
                selected = isCurrent
                if (isCurrent) stateDescription = currentDescription
            },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        MediaArtwork(
            url = item.artworkUrl,
            cacheKey = item.artworkCacheKey,
            contentDescription = null,
            fallbackImageRes = R.drawable.xymusic_compact,
            modifier = Modifier.size(44.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
            TrackTitle(item.title, playback, color = PlayerPrimaryContent)
            Text(
                text = item.artistLine.ifBlank { stringResource(R.string.catalog_unknown_artist) },
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                color = PlayerSecondaryContent,
                style = MaterialTheme.typography.bodySmall,
            )
        }
        Icon(
            imageVector = Icons.Default.DragHandle,
            contentDescription = stringResource(R.string.player_reorder_queue_item),
            modifier =
            Modifier
                .size(48.dp)
                .semantics { customActions = accessibilityActions }
                .pointerInput(item.queueItemId) {
                    detectDragGesturesAfterLongPress(
                        onDragEnd = { dragDistance = 0f },
                        onDragCancel = { dragDistance = 0f },
                    ) { change, amount ->
                        change.consume()
                        dragDistance += amount.y
                        if (abs(dragDistance) >= 48.dp.toPx()) {
                            val direction = if (dragDistance > 0) 1 else -1
                            val idx = currentIndex
                            val last = currentLastIndex
                            if ((direction < 0 && idx > 0) || (direction > 0 && idx < last)) {
                                currentOnMove(direction)
                            }
                            dragDistance = 0f
                        }
                    }
                }.padding(10.dp),
            tint = PlayerSecondaryContent,
        )
        Box {
            IconButton(onClick = { menuExpanded = true }, modifier = Modifier.size(48.dp)) {
                Icon(
                    Icons.Default.MoreHoriz,
                    contentDescription = stringResource(R.string.common_more_actions),
                    tint = PlayerSecondaryContent,
                )
            }
            DropdownMenu(
                expanded = menuExpanded,
                onDismissRequest = { menuExpanded = false },
                modifier = Modifier.panelBackdrop(MaterialTheme.shapes.medium, drawBackdrop),
                shape = MaterialTheme.shapes.medium,
                containerColor = if (drawBackdrop == null) MaterialTheme.colorScheme.surface else Color.Transparent,
                tonalElevation = 0.dp,
                shadowElevation = 4.dp,
                border = BorderStroke(0.5.dp, MaterialTheme.xyColors.glass.edge),
            ) {
                DropdownMenuItem(
                    text = { Text(moveUpLabel) },
                    onClick = {
                        menuExpanded = false
                        onMove(-1)
                    },
                    enabled = index > 0,
                )
                DropdownMenuItem(
                    text = { Text(moveDownLabel) },
                    onClick = {
                        menuExpanded = false
                        onMove(1)
                    },
                    enabled = index < lastIndex,
                )
                DropdownMenuItem(
                    text = {
                        Text(stringResource(R.string.player_remove_queue_item), color = MaterialTheme.colorScheme.error)
                    },
                    onClick = {
                        menuExpanded = false
                        onRemove()
                    },
                    leadingIcon = { Icon(Icons.Outlined.DeleteOutline, contentDescription = null) },
                )
            }
        }
    }
}

private val QueueLandscapeMaxWidth = 720.dp

internal object PlayerQueueTestTags {
    const val ContentPane = "player_queue_content_pane"
    const val CompactHeader = "player_queue_compact_header"
    const val CompactTitle = "player_queue_compact_title"
    const val CompactPlaybackMode = "player_queue_compact_playback_mode"
    const val CompactClear = "player_queue_compact_clear"
    const val List = "player_queue_list"
}
