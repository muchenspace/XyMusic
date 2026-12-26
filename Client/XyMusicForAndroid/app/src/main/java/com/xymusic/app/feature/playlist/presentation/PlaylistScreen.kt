package com.xymusic.app.feature.playlist.presentation

import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.snap
import androidx.compose.animation.core.spring
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.PlaylistPlay
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.derivedStateOf
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.EmptyState
import com.xymusic.app.core.ui.component.ErrorState
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.component.LoadingState
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.layout.isWideLandscape
import com.xymusic.app.core.ui.media.PlaylistEditorDialog
import com.xymusic.app.ui.theme.screenContainerColor
import com.xymusic.app.ui.theme.spacing

@Composable
fun PlaylistRoute(
    onBack: () -> Unit,
    onDeleted: () -> Unit,
    onTrackMore: (String) -> Unit,
    modifier: Modifier = Modifier,
    viewModel: PlaylistViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    LaunchedEffect(viewModel, snackbarHostState, resources) {
        viewModel.effects.collect { effect ->
            when (effect) {
                PlaylistUiEffect.Deleted -> onDeleted()
                is PlaylistUiEffect.ShowMessage -> {
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
                }
            }
        }
    }
    PlaylistScreen(
        uiState = uiState,
        snackbarHostState = snackbarHostState,
        onBack = onBack,
        onRefresh = viewModel::refresh,
        onLoadMore = viewModel::loadMore,
        onPlay = viewModel::playFrom,
        onUpdate = viewModel::update,
        onDelete = viewModel::delete,
        onRemove = viewModel::remove,
        onReorder = viewModel::reorder,
        onTrackMore = onTrackMore,
        modifier = modifier,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PlaylistScreen(
    uiState: PlaylistUiState,
    snackbarHostState: SnackbarHostState,
    onBack: () -> Unit,
    onRefresh: () -> Unit,
    onLoadMore: () -> Unit,
    onPlay: (String?) -> Unit,
    onUpdate: (String, String?) -> Unit,
    onDelete: () -> Unit,
    onRemove: (String) -> Unit,
    onReorder: (List<String>) -> Unit,
    onTrackMore: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    var showEditDialog by remember { mutableStateOf(false) }
    var showDeleteDialog by remember { mutableStateOf(false) }
    var menuExpanded by remember { mutableStateOf(false) }
    val detail = uiState.detail
    val reorderState = remember(detail?.id) { PlaylistReorderState(detail?.entries.orEmpty()) }
    LaunchedEffect(detail?.entries) {
        reorderState.sync(detail?.entries.orEmpty())
    }
    val listState = rememberLazyListState()
    val collapsedTopBar by remember(listState) {
        derivedStateOf {
            listState.firstVisibleItemIndex > 0 || listState.firstVisibleItemScrollOffset > 180
        }
    }

    if (showEditDialog && detail != null) {
        PlaylistEditorDialog(
            title = stringResource(R.string.playlist_edit),
            submitLabel = stringResource(R.string.common_confirm),
            initialName = detail.name,
            initialDescription = detail.description.orEmpty(),
            onDismiss = { showEditDialog = false },
            onSubmit = { name, description ->
                onUpdate(name, description)
                showEditDialog = false
            },
        )
    }
    if (showDeleteDialog) {
        GlassDialog(
            onDismissRequest = { showDeleteDialog = false },
            title = stringResource(R.string.playlist_delete_title),
            actions = {
                TextButton(onClick = { showDeleteDialog = false }) {
                    Text(stringResource(R.string.common_cancel))
                }
                TextButton(
                    onClick = {
                        showDeleteDialog = false
                        onDelete()
                    },
                ) {
                    Text(stringResource(R.string.playlist_delete), color = MaterialTheme.colorScheme.error)
                }
            },
        ) {
            Text(stringResource(R.string.playlist_delete_message), color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }

    BoxWithConstraints(modifier = modifier) {
        val wideLandscape = isWideLandscape(maxWidth, maxHeight)
        val containerWidth = maxWidth
        val containerHeight = maxHeight
        if (wideLandscape) {
            PlaylistLandscapeScreen(
                uiState = uiState,
                snackbarHostState = snackbarHostState,
                reorderState = reorderState,
                menuExpanded = menuExpanded,
                compactLandscape = isCompactLandscape(maxWidth, maxHeight),
                containerWidth = containerWidth,
                containerHeight = containerHeight,
                actions =
                PlaylistLandscapeActions(
                    onBack = onBack,
                    onRefresh = onRefresh,
                    onLoadMore = onLoadMore,
                    onPlay = onPlay,
                    onEdit = { showEditDialog = true },
                    onDelete = { showDeleteDialog = true },
                    onRemove = onRemove,
                    onReorder = onReorder,
                    onTrackMore = onTrackMore,
                    onMenuExpandedChange = { menuExpanded = it },
                ),
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            Scaffold(
                containerColor = screenContainerColor(),
                topBar = {
                    PlaylistTopBar(
                        title = detail?.name ?: stringResource(R.string.playlist_title),
                        collapsed = collapsedTopBar || detail == null,
                        refreshing = uiState.isRefreshing,
                        menuExpanded = menuExpanded,
                        menuEnabled = detail != null && !uiState.isMutating,
                        onBack = onBack,
                        onRefresh = onRefresh,
                        onMenuExpandedChange = { menuExpanded = it },
                        onEdit = { showEditDialog = true },
                        onDelete = { showDeleteDialog = true },
                    )
                },
                snackbarHost = { SnackbarHost(snackbarHostState) },
                contentWindowInsets = WindowInsets(0, 0, 0, 0),
            ) { contentPadding ->
                Box(
                    modifier =
                    Modifier
                        .fillMaxSize()
                        .padding(contentPadding),
                ) {
                    when {
                        detail == null && uiState.refreshFailed ->
                            ErrorState(
                                onRetry = onRefresh,
                                modifier = Modifier.fillMaxSize(),
                            )

                        detail == null ->
                            LoadingState(
                                modifier = Modifier.fillMaxSize(),
                            )

                        else -> {
                            LazyColumn(
                                state = listState,
                                modifier = Modifier
                                    .fillMaxSize()
                                    .wrapContentHeight(Alignment.Top)
                                    .padding(bottom = MaterialTheme.spacing.small)
                                    .testTag(PlaylistDetailTestTags.TracksList),
                                contentPadding = PaddingValues(bottom = MaterialTheme.spacing.groupInset),
                            ) {
                                if (uiState.isRefreshing || uiState.isMutating) {
                                    item(key = "playlist-progress") {
                                        LinearProgressIndicator(
                                            modifier = Modifier.fillMaxWidth(),
                                            color = MaterialTheme.colorScheme.primary,
                                        )
                                    }
                                }
                                item(key = "playlist-header") {
                                    PlaylistHeader(
                                        detail = detail,
                                        onPlayAll = { onPlay(null) },
                                        onEdit = { showEditDialog = true },
                                        playAllEnabled =
                                        uiState.entriesComplete && detail.entries.isNotEmpty() && !uiState.isMutating,
                                        containerWidth = containerWidth,
                                        containerHeight = containerHeight,
                                    )
                                }
                                item(key = "playlist-track-heading") {
                                    PlaylistTrackHeading(detail.trackCount)
                                }
                                if (detail.entries.isEmpty()) {
                                    item(key = "playlist-empty") {
                                        EmptyState(
                                            title = stringResource(R.string.playlist_tracks_empty_title),
                                            message = stringResource(R.string.playlist_tracks_empty_message),
                                            icon = Icons.AutoMirrored.Outlined.PlaylistPlay,
                                        )
                                    }
                                } else {
                                    itemsIndexed(
                                        reorderState.entries,
                                        key = { _, item -> item.entryId },
                                        contentType = { _, _ -> "playlist-track" },
                                    ) { index, entry ->
                                        val dragging = reorderState.draggedEntryId == entry.entryId
                                        PlaylistTrackRow(
                                            entry = entry,
                                            index = index,
                                            lastIndex = reorderState.entries.lastIndex,
                                            enabled = !uiState.isMutating,
                                            removeEnabled = !uiState.isMutating,
                                            reorderEnabled = uiState.entriesComplete && !uiState.isMutating,
                                            isDragging = dragging,
                                            onPlay = { onPlay(entry.entryId) },
                                            onDragStarted = { reorderState.startDrag(entry.entryId) },
                                            onMove = { direction -> reorderState.move(entry.entryId, direction) },
                                            onReorderFinished = {
                                                reorderState.finish()?.let(onReorder)
                                            },
                                            onReorderCancelled = reorderState::cancel,
                                            onRemove = { onRemove(entry.entryId) },
                                            onMore = { onTrackMore(entry.track.id) },
                                            modifier =
                                            Modifier
                                                .animateItem(
                                                    fadeInSpec = null,
                                                    placementSpec =
                                                    if (dragging) {
                                                        snap()
                                                    } else {
                                                        spring(
                                                            dampingRatio = Spring.DampingRatioNoBouncy,
                                                            stiffness = Spring.StiffnessMedium,
                                                        )
                                                    },
                                                    fadeOutSpec = null,
                                                ).testTag(PlaylistDetailTestTags.track(entry.entryId)),
                                        )
                                    }
                                }
                                if (uiState.hasMore) {
                                    item(key = "playlist-load-more") {
                                        PlaylistLoadMoreFooter(
                                            isLoading = uiState.isLoadingMore,
                                            failed = uiState.loadMoreFailed,
                                            onLoadMore = onLoadMore,
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
