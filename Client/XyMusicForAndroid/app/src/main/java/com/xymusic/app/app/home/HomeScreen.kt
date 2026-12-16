package com.xymusic.app.app.home

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBars
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.DarkMode
import androidx.compose.material.icons.outlined.LightMode
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.EmptyState
import com.xymusic.app.core.ui.component.ErrorState
import com.xymusic.app.core.ui.component.LoadingState
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.TopStatusBarScrim
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.core.ui.layout.isCompactLandscape
import com.xymusic.app.core.ui.layout.isMediumOrExpandedWidth
import com.xymusic.app.core.ui.layout.isWideLandscape
import com.xymusic.app.core.ui.media.CatalogAlbumUi
import com.xymusic.app.core.ui.media.CatalogTrackRow
import com.xymusic.app.core.ui.media.CatalogTrackUi
import com.xymusic.app.feature.catalog.presentation.CatalogRandomUiEffect
import com.xymusic.app.feature.catalog.presentation.CatalogRandomUiState
import com.xymusic.app.feature.catalog.presentation.CatalogViewModel
import com.xymusic.app.ui.theme.screenContainerColor

internal object HomeTestTags {
    const val ThemeToggle = "home_theme_toggle"
    const val Search = "home_search"
    const val Profile = "home_profile"
    const val ProfileAvatar = "home_profile_avatar"
    const val ProfileImage = "home_profile_image"
    const val ProfilePlaceholder = "home_profile_placeholder"
    const val DiscoverList = "home_discover_list"
    const val RecommendationsPager = "home_recommendations_pager"
    const val LandscapeFeaturedPane = "home_landscape_featured_pane"
    const val LandscapeRecommendedPane = "home_landscape_recommended_pane"
    const val RefreshFeatured = "home_refresh_featured"
    const val RefreshRecommended = "home_refresh_recommended"

    fun featuredAlbum(albumId: String): String = "home_featured_album_$albumId"

    fun featuredAlbumPlay(albumId: String): String = "home_featured_album_play_$albumId"
}

@Composable
fun HomeScreen(
    onTrackMore: (String) -> Unit,
    onSearchClick: () -> Unit,
    onAlbumClick: (String) -> Unit,
    onTrackPlay: (List<CatalogTrackUi>, CatalogTrackUi) -> Unit,
    modifier: Modifier = Modifier,
    isDarkTheme: Boolean = false,
    onToggleTheme: () -> Unit = {},
    onProfileClick: () -> Unit = {},
    activeTrackId: String? = null,
    onAlbumPlay: (String) -> Unit = {},
    loadingAlbumId: String? = null,
    playingAlbumId: String? = null,
    viewModel: CatalogViewModel = hiltViewModel(),
    profileViewModel: HomeProfileViewModel = hiltViewModel(),
) {
    val randomUiState by viewModel.randomUiState.collectAsStateWithLifecycle()
    val profileUiState by profileViewModel.uiState.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val recommendationQueue =
        remember(randomUiState.recommendedTracks) {
            randomUiState.recommendedTracks.take(RECOMMENDED_TRACK_LIMIT)
        }
    val onRecommendedTrackPlay =
        remember(onTrackPlay, recommendationQueue) {
            { track: CatalogTrackUi -> onTrackPlay(recommendationQueue, track) }
        }
    LaunchedEffect(viewModel, snackbarHostState, resources) {
        viewModel.effects.collect { effect ->
            when (effect) {
                is CatalogRandomUiEffect.ShowMessage -> {
                    snackbarHostState.showSnackbar(resources.getString(effect.messageRes))
                }
            }
        }
    }
    HomeContent(
        randomUiState = randomUiState,
        profileUiState = profileUiState,
        isDarkTheme = isDarkTheme,
        activeTrackId = activeTrackId,
        snackbarHostState = snackbarHostState,
        onToggleTheme = onToggleTheme,
        onSearchClick = onSearchClick,
        onProfileClick = onProfileClick,
        onAlbumClick = onAlbumClick,
        onAlbumPlay = onAlbumPlay,
        loadingAlbumId = loadingAlbumId,
        playingAlbumId = playingAlbumId,
        onRecommendedTrackPlay = onRecommendedTrackPlay,
        onTrackMore = onTrackMore,
        onRetryFeatured = viewModel::retryRandomAlbums,
        onRetryRecommended = viewModel::retryRandomTracks,
        onRefreshFeatured = viewModel::refreshRandomAlbums,
        onRefreshRecommended = viewModel::refreshRandomTracks,
        modifier = modifier,
    )
}

@Composable
internal fun HomeContent(
    randomUiState: CatalogRandomUiState,
    profileUiState: HomeProfileUiState,
    onSearchClick: () -> Unit,
    onAlbumClick: (String) -> Unit,
    onRecommendedTrackPlay: (CatalogTrackUi) -> Unit,
    onTrackMore: (String) -> Unit,
    onRetryFeatured: () -> Unit,
    onRetryRecommended: () -> Unit,
    modifier: Modifier = Modifier,
    isDarkTheme: Boolean = false,
    activeTrackId: String? = null,
    onAlbumPlay: (String) -> Unit = {},
    loadingAlbumId: String? = null,
    playingAlbumId: String? = null,
    onToggleTheme: () -> Unit = {},
    snackbarHostState: SnackbarHostState = remember { SnackbarHostState() },
    onProfileClick: () -> Unit = {},
    onRefreshFeatured: () -> Unit = {},
    onRefreshRecommended: () -> Unit = {},
) {
    Box(
        modifier =
        modifier
            .fillMaxSize()
            .background(screenContainerColor(MaterialTheme.colorScheme.surface)),
    ) {
        DiscoverContent(
            randomUiState = randomUiState,
            profileUiState = profileUiState,
            isDarkTheme = isDarkTheme,
            activeTrackId = activeTrackId,
            onToggleTheme = onToggleTheme,
            onSearchClick = onSearchClick,
            onProfileClick = onProfileClick,
            onAlbumClick = onAlbumClick,
            onAlbumPlay = onAlbumPlay,
            loadingAlbumId = loadingAlbumId,
            playingAlbumId = playingAlbumId,
            onTrackPlay = onRecommendedTrackPlay,
            onTrackMore = onTrackMore,
            onRetryFeatured = onRetryFeatured,
            onRetryRecommended = onRetryRecommended,
            onRefreshFeatured = onRefreshFeatured,
            onRefreshRecommended = onRefreshRecommended,
            modifier = Modifier.fillMaxSize(),
        )
        TopStatusBarScrim(modifier = Modifier.align(Alignment.TopCenter))
        SnackbarHost(
            hostState = snackbarHostState,
            modifier =
            Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = 16.dp, vertical = 12.dp),
        )
    }
}

@Composable
private fun DiscoverContent(
    randomUiState: CatalogRandomUiState,
    profileUiState: HomeProfileUiState,
    isDarkTheme: Boolean,
    activeTrackId: String?,
    onToggleTheme: () -> Unit,
    onSearchClick: () -> Unit,
    onProfileClick: () -> Unit,
    onAlbumClick: (String) -> Unit,
    onTrackPlay: (CatalogTrackUi) -> Unit,
    onTrackMore: (String) -> Unit,
    onRetryFeatured: () -> Unit,
    onRetryRecommended: () -> Unit,
    onRefreshFeatured: () -> Unit,
    onRefreshRecommended: () -> Unit,
    modifier: Modifier = Modifier,
    onAlbumPlay: (String) -> Unit = {},
    loadingAlbumId: String? = null,
    playingAlbumId: String? = null,
) {
    val featuredAlbums =
        remember(randomUiState.featuredAlbums) {
            randomUiState.featuredAlbums.take(10)
        }
    val recommendedTracks =
        remember(randomUiState.recommendedTracks) {
            randomUiState.recommendedTracks.take(RECOMMENDED_TRACK_LIMIT)
        }
    val recommendedPages =
        remember(recommendedTracks) {
            recommendedTracks.chunked(RECOMMENDED_TRACKS_PER_PAGE)
        }
    val actions =
        remember(
            onToggleTheme,
            onSearchClick,
            onProfileClick,
            onAlbumClick,
            onAlbumPlay,
            onTrackPlay,
            onTrackMore,
            onRetryFeatured,
            onRetryRecommended,
            onRefreshFeatured,
            onRefreshRecommended,
        ) {
            HomeActions(
                onToggleTheme = onToggleTheme,
                onSearchClick = onSearchClick,
                onProfileClick = onProfileClick,
                onAlbumClick = onAlbumClick,
                onAlbumPlay = onAlbumPlay,
                onTrackPlay = onTrackPlay,
                onTrackMore = onTrackMore,
                onRetryFeatured = onRetryFeatured,
                onRetryRecommended = onRetryRecommended,
                onRefreshFeatured = onRefreshFeatured,
                onRefreshRecommended = onRefreshRecommended,
            )
        }

    BoxWithConstraints(modifier = modifier.fillMaxSize()) {
        val wideLandscape = isWideLandscape(maxWidth, maxHeight)
        val compactLandscape = isCompactLandscape(maxWidth, maxHeight)
        val compactPortraitHeight = maxHeight < 520.dp
        val isTablet = isMediumOrExpandedWidth(maxWidth)
        if (wideLandscape) {
            LandscapeDiscoverContent(
                featuredAlbums = featuredAlbums,
                recommendedTracks = recommendedTracks,
                randomUiState = randomUiState,
                profileUiState = profileUiState,
                isDarkTheme = isDarkTheme,
                activeTrackId = activeTrackId,
                loadingAlbumId = loadingAlbumId,
                playingAlbumId = playingAlbumId,
                compact = compactLandscape,
                actions = actions,
                modifier = Modifier.fillMaxSize(),
            )
        } else {
            PortraitDiscoverContent(
                featuredAlbums = featuredAlbums,
                recommendedTracks = recommendedTracks,
                recommendedPages = recommendedPages,
                randomUiState = randomUiState,
                profileUiState = profileUiState,
                isDarkTheme = isDarkTheme,
                activeTrackId = activeTrackId,
                loadingAlbumId = loadingAlbumId,
                playingAlbumId = playingAlbumId,
                isTablet = isTablet,
                compactHeight = compactPortraitHeight,
                actions = actions,
                modifier = Modifier.fillMaxSize(),
            )
        }
    }
}

@Composable
private fun PortraitDiscoverContent(
    featuredAlbums: List<CatalogAlbumUi>,
    recommendedTracks: List<CatalogTrackUi>,
    recommendedPages: List<List<CatalogTrackUi>>,
    randomUiState: CatalogRandomUiState,
    profileUiState: HomeProfileUiState,
    isDarkTheme: Boolean,
    activeTrackId: String?,
    isTablet: Boolean,
    compactHeight: Boolean,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    loadingAlbumId: String? = null,
    playingAlbumId: String? = null,
) {
    val horizontalPadding = if (isTablet) 24.dp else 20.dp
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val trackPairs =
        remember(recommendedTracks, isTablet) {
            if (isTablet) recommendedTracks.chunked(2) else emptyList()
        }
    LazyColumn(
        modifier = modifier.testTag(HomeTestTags.DiscoverList),
        contentPadding = PaddingValues(top = statusTop, bottom = 14.dp),
    ) {
        item(key = "home-header") {
            HomeHeader(
                profileUiState = profileUiState,
                isDarkTheme = isDarkTheme,
                onToggleTheme = actions.onToggleTheme,
                onSearchClick = actions.onSearchClick,
                onProfileClick = actions.onProfileClick,
                compact = compactHeight,
                isTablet = isTablet,
            )
        }
        item(key = "featured-heading") {
            HomeSectionHeader(
                title = stringResource(R.string.home_featured),
                horizontalPadding = horizontalPadding,
                topPadding = if (compactHeight) 6.dp else 12.dp,
                bottomPadding = if (compactHeight) 2.dp else 4.dp,
                refreshButtonVisible = featuredAlbums.isNotEmpty(),
                refreshing = randomUiState.featuredLoading,
                onRefresh = actions.onRefreshFeatured,
                refreshContentDescription = stringResource(R.string.home_refresh_albums),
                refreshTestTag = HomeTestTags.RefreshFeatured,
            )
        }
        when {
            featuredAlbums.isNotEmpty() ->
                item(key = "featured-albums") {
                    LazyRow(
                        contentPadding =
                        PaddingValues(
                            horizontal = horizontalPadding,
                            vertical = if (compactHeight) 4.dp else 10.dp,
                        ),
                        horizontalArrangement = Arrangement.spacedBy(if (isTablet) 16.dp else 14.dp),
                    ) {
                        items(
                            items = featuredAlbums,
                            key = CatalogAlbumUi::id,
                            contentType = { "featured-album" },
                        ) { album ->
                            HomeEditorialAlbumCard(
                                album = album,
                                onClick = { actions.onAlbumClick(album.id) },
                                onPlayClick = { actions.onAlbumPlay(album.id) },
                                isPlayLoading = loadingAlbumId == album.id,
                                isPlaying = playingAlbumId == album.id,
                                playButtonTag = HomeTestTags.featuredAlbumPlay(album.id),
                                modifier = Modifier.testTag(HomeTestTags.featuredAlbum(album.id)),
                                width =
                                when {
                                    isTablet -> 196.dp
                                    compactHeight -> 142.dp
                                    else -> 176.dp
                                },
                            )
                        }
                    }
                }
            randomUiState.featuredLoading ->
                item(key = "featured-loading") {
                    LoadingState(modifier = Modifier.fillMaxWidth().height(230.dp))
                }
            randomUiState.featuredFailed ->
                item(key = "featured-error") {
                    ErrorState(onRetry = actions.onRetryFeatured)
                }
            else ->
                item(key = "featured-empty") {
                    HomeEmptyContent(modifier = Modifier.height(210.dp))
                }
        }
        item(key = "tracks-heading") {
            HomeSectionHeader(
                title = stringResource(R.string.home_new_tracks),
                horizontalPadding = horizontalPadding,
                topPadding = if (compactHeight) 6.dp else 14.dp,
                bottomPadding = 4.dp,
                refreshButtonVisible = recommendedTracks.isNotEmpty(),
                refreshing = randomUiState.recommendedLoading,
                onRefresh = actions.onRefreshRecommended,
                refreshContentDescription = stringResource(R.string.home_refresh_tracks),
                refreshTestTag = HomeTestTags.RefreshRecommended,
            )
        }
        when {
            recommendedTracks.isNotEmpty() -> {
                if (isTablet) {
                    items(
                        items = trackPairs,
                        key = { pair -> "track-pair-" + pair.first().id },
                        contentType = { "tablet-track-pair" },
                    ) { pair ->
                        Row(
                            modifier =
                            Modifier
                                .fillMaxWidth()
                                .padding(horizontal = horizontalPadding, vertical = 2.dp),
                            horizontalArrangement = Arrangement.spacedBy(20.dp),
                        ) {
                            pair.forEach { track ->
                                Box(modifier = Modifier.weight(1f)) {
                                    CatalogTrackRow(
                                        track = track,
                                        isActive = track.id == activeTrackId,
                                        onClick = { actions.onTrackPlay(track) },
                                        onPlayClick = { actions.onTrackPlay(track) },
                                        onMoreClick = { actions.onTrackMore(track.id) },
                                    )
                                }
                            }
                            if (pair.size == 1) {
                                Spacer(modifier = Modifier.weight(1f))
                            }
                        }
                    }
                } else {
                    item(key = "recommended-tracks") {
                        RecommendedTracksPagerDeck(
                            recommendedPages = recommendedPages,
                            activeTrackId = activeTrackId,
                            horizontalPadding = horizontalPadding,
                            onTrackPlay = actions.onTrackPlay,
                            onTrackMore = actions.onTrackMore,
                        )
                    }
                }
            }
            randomUiState.recommendedLoading ->
                item(key = "recommended-loading") {
                    LoadingState(modifier = Modifier.fillMaxWidth().height(220.dp))
                }
            randomUiState.recommendedFailed ->
                item(key = "recommended-error") {
                    ErrorState(onRetry = actions.onRetryRecommended)
                }
            else ->
                item(key = "recommended-empty") {
                    HomeEmptyContent(modifier = Modifier.height(210.dp))
                }
        }
    }
}

@Composable
private fun RecommendedTracksPagerDeck(
    recommendedPages: List<List<CatalogTrackUi>>,
    activeTrackId: String?,
    horizontalPadding: Dp,
    onTrackPlay: (CatalogTrackUi) -> Unit,
    onTrackMore: (String) -> Unit,
) {
    val pagerState = rememberPagerState(pageCount = { recommendedPages.size })
    val dividerColor = MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.6f)
    Column(
        modifier = Modifier.fillMaxWidth(),
        horizontalAlignment = Alignment.CenterHorizontally,
    ) {
        HorizontalPager(
            state = pagerState,
            verticalAlignment = Alignment.Top,
            modifier =
            Modifier
                .fillMaxWidth()
                .testTag(HomeTestTags.RecommendationsPager),
            key = { page -> recommendedPages[page].first().id },
        ) { page ->
            val pageTracks = recommendedPages[page]
            val trackEndPadding = (horizontalPadding - 14.dp).coerceAtLeast(0.dp)
            Column(
                modifier = Modifier.fillMaxWidth(),
            ) {
                pageTracks.forEachIndexed { index, track ->
                    CatalogTrackRow(
                        track = track,
                        isActive = track.id == activeTrackId,
                        contentPadding =
                        PaddingValues(
                            start = horizontalPadding,
                            end = trackEndPadding,
                            top = 7.dp,
                            bottom = 7.dp,
                        ),
                        onClick = { onTrackPlay(track) },
                        onPlayClick = { onTrackPlay(track) },
                        onMoreClick = { onTrackMore(track.id) },
                    )
                    if (index < pageTracks.lastIndex) {
                        HorizontalDivider(
                            modifier = Modifier.padding(start = horizontalPadding + 60.dp, end = horizontalPadding),
                            thickness = 0.5.dp,
                            color = dividerColor,
                        )
                    }
                }
            }
        }
        if (recommendedPages.size > 1) {
            Spacer(modifier = Modifier.height(10.dp))
            HomePagerIndicator(
                pageCount = recommendedPages.size,
                currentPage = pagerState.currentPage,
            )
        }
    }
}

@Composable
private fun LandscapeDiscoverContent(
    featuredAlbums: List<CatalogAlbumUi>,
    recommendedTracks: List<CatalogTrackUi>,
    randomUiState: CatalogRandomUiState,
    profileUiState: HomeProfileUiState,
    isDarkTheme: Boolean,
    activeTrackId: String?,
    compact: Boolean,
    actions: HomeActions,
    modifier: Modifier = Modifier,
    loadingAlbumId: String? = null,
    playingAlbumId: String? = null,
) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val albumPairs =
        remember(featuredAlbums, compact) {
            if (compact) emptyList() else featuredAlbums.chunked(2)
        }
    Row(
        modifier = modifier.testTag(HomeTestTags.DiscoverList).padding(horizontal = if (compact) 12.dp else 24.dp),
        horizontalArrangement = Arrangement.spacedBy(if (compact) 16.dp else 24.dp),
    ) {
        LazyColumn(
            modifier =
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag(HomeTestTags.LandscapeFeaturedPane),
            contentPadding = PaddingValues(top = statusTop, bottom = 16.dp),
        ) {
            item(key = "home-header") {
                HomeHeader(
                    profileUiState = profileUiState,
                    isDarkTheme = isDarkTheme,
                    onToggleTheme = actions.onToggleTheme,
                    onSearchClick = actions.onSearchClick,
                    onProfileClick = actions.onProfileClick,
                    compact = compact,
                )
            }
            item(key = "featured-heading") {
                HomeSectionHeader(
                    title = stringResource(R.string.home_featured),
                    compact = compact,
                    horizontalPadding = if (compact) 8.dp else 12.dp,
                    refreshButtonVisible = featuredAlbums.isNotEmpty(),
                    refreshing = randomUiState.featuredLoading,
                    onRefresh = actions.onRefreshFeatured,
                    refreshContentDescription = stringResource(R.string.home_refresh_albums),
                    refreshTestTag = HomeTestTags.RefreshFeatured,
                )
            }
            when {
                featuredAlbums.isNotEmpty() ->
                    if (compact) {
                        item(key = "featured-albums") {
                            LazyRow(
                                contentPadding = PaddingValues(horizontal = 8.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                            ) {
                                items(
                                    items = featuredAlbums,
                                    key = CatalogAlbumUi::id,
                                    contentType = { "featured-album" },
                                ) { album ->
                                    HomeEditorialAlbumCard(
                                        album = album,
                                        onClick = { actions.onAlbumClick(album.id) },
                                        onPlayClick = { actions.onAlbumPlay(album.id) },
                                        isPlayLoading = loadingAlbumId == album.id,
                                        isPlaying = playingAlbumId == album.id,
                                        playButtonTag = HomeTestTags.featuredAlbumPlay(album.id),
                                        modifier = Modifier.testTag(HomeTestTags.featuredAlbum(album.id)),
                                        width = 136.dp,
                                    )
                                }
                            }
                        }
                    } else {
                        items(
                            items = albumPairs,
                            key = { pair -> "featured-pair-" + pair.first().id },
                            contentType = { "featured-album-pair" },
                        ) { pair ->
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(horizontal = 12.dp, vertical = 6.dp),
                                horizontalArrangement = Arrangement.spacedBy(16.dp),
                            ) {
                                pair.forEach { album ->
                                    HomeEditorialAlbumCard(
                                        album = album,
                                        onClick = { actions.onAlbumClick(album.id) },
                                        onPlayClick = { actions.onAlbumPlay(album.id) },
                                        isPlayLoading = loadingAlbumId == album.id,
                                        isPlaying = playingAlbumId == album.id,
                                        playButtonTag = HomeTestTags.featuredAlbumPlay(album.id),
                                        modifier = Modifier
                                            .weight(1f)
                                            .testTag(HomeTestTags.featuredAlbum(album.id)),
                                        width = Dp.Unspecified,
                                    )
                                }
                                if (pair.size == 1) {
                                    Spacer(modifier = Modifier.weight(1f))
                                }
                            }
                        }
                    }
                randomUiState.featuredLoading ->
                    item(key = "featured-loading") {
                        LoadingState(modifier = Modifier.fillMaxWidth().height(180.dp))
                    }
                randomUiState.featuredFailed ->
                    item(key = "featured-error") {
                        ErrorState(onRetry = actions.onRetryFeatured)
                    }
                else ->
                    item(key = "featured-empty") {
                        HomeEmptyContent(modifier = Modifier.height(170.dp))
                    }
            }
        }
        LazyColumn(
            modifier =
            Modifier
                .weight(1f)
                .fillMaxHeight()
                .testTag(HomeTestTags.LandscapeRecommendedPane),
            contentPadding = PaddingValues(top = statusTop, bottom = 16.dp),
        ) {
            item(key = "tracks-heading") {
                HomeSectionHeader(
                    title = stringResource(R.string.home_new_tracks),
                    compact = compact,
                    horizontalPadding = if (compact) 8.dp else 12.dp,
                    refreshButtonVisible = recommendedTracks.isNotEmpty(),
                    refreshing = randomUiState.recommendedLoading,
                    onRefresh = actions.onRefreshRecommended,
                    refreshContentDescription = stringResource(R.string.home_refresh_tracks),
                    refreshTestTag = HomeTestTags.RefreshRecommended,
                )
            }
            when {
                recommendedTracks.isNotEmpty() ->
                    items(
                        items = recommendedTracks,
                        key = CatalogTrackUi::id,
                        contentType = { "recommended-track" },
                    ) { track ->
                        CatalogTrackRow(
                            track = track,
                            isActive = track.id == activeTrackId,
                            onClick = { actions.onTrackPlay(track) },
                            onPlayClick = { actions.onTrackPlay(track) },
                            onMoreClick = { actions.onTrackMore(track.id) },
                        )
                    }
                randomUiState.recommendedLoading ->
                    item(key = "recommended-loading") {
                        LoadingState(modifier = Modifier.fillMaxWidth().height(180.dp))
                    }
                randomUiState.recommendedFailed ->
                    item(key = "recommended-error") {
                        ErrorState(onRetry = actions.onRetryRecommended)
                    }
                else ->
                    item(key = "recommended-empty") {
                        HomeEmptyContent(modifier = Modifier.height(170.dp))
                    }
            }
        }
    }
}

@Composable
private fun HomeHeader(
    profileUiState: HomeProfileUiState,
    isDarkTheme: Boolean,
    onToggleTheme: () -> Unit,
    onSearchClick: () -> Unit,
    onProfileClick: () -> Unit,
    compact: Boolean = false,
    isTablet: Boolean = false,
) {
    val horizontalStart =
        when {
            compact -> 8.dp
            isTablet -> 24.dp
            else -> 20.dp
        }
    val horizontalEnd =
        when {
            compact -> 4.dp
            isTablet -> 18.dp
            else -> 12.dp
        }
    val greetingTitle = rememberHomeGreetingTitle()
    Column(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(
                top = when {
                    compact -> 4.dp
                    isTablet -> 16.dp
                    else -> 10.dp
                },
                bottom = 4.dp,
            ),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = horizontalStart, end = horizontalEnd),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Text(
                text = greetingTitle,
                modifier = Modifier.weight(1f),
                style =
                if (compact) {
                    MaterialTheme.typography.headlineMedium
                } else {
                    MaterialTheme.typography.headlineLarge.copy(fontSize = 27.sp, lineHeight = 33.sp)
                },
                fontWeight = FontWeight.Bold,
                color = MaterialTheme.colorScheme.onSurface,
            )
            val themeInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onToggleTheme,
                interactionSource = themeInteraction,
                modifier =
                Modifier
                    .size(44.dp)
                    .pressScale(themeInteraction, pressedScale = 0.88f)
                    .testTag(HomeTestTags.ThemeToggle),
            ) {
                Box(
                    modifier =
                    Modifier
                        .size(34.dp)
                        .clip(CircleShape)
                        .background(MaterialTheme.colorScheme.surfaceContainerLow),
                    contentAlignment = Alignment.Center,
                ) {
                    Icon(
                        imageVector = if (isDarkTheme) Icons.Outlined.LightMode else Icons.Outlined.DarkMode,
                        contentDescription =
                        stringResource(
                            if (isDarkTheme) {
                                R.string.home_switch_to_light_theme
                            } else {
                                R.string.home_switch_to_dark_theme
                            },
                        ),
                        tint = MaterialTheme.colorScheme.onSurface,
                        modifier = Modifier.size(19.dp),
                    )
                }
            }
            val profileDescription = stringResource(R.string.navigation_mine)
            val profileInteraction = remember { MutableInteractionSource() }
            IconButton(
                onClick = onProfileClick,
                interactionSource = profileInteraction,
                modifier =
                Modifier
                    .size(44.dp)
                    .pressScale(profileInteraction, pressedScale = 0.9f)
                    .testTag(HomeTestTags.Profile)
                    .semantics { contentDescription = profileDescription },
            ) {
                MediaArtwork(
                    url = profileUiState.avatarUrl,
                    cacheKey = profileUiState.avatarCacheKey,
                    contentDescription = null,
                    fallbackIcon = Icons.Default.AccountCircle,
                    fallbackIconFraction = 1f,
                    fallbackTint = MaterialTheme.colorScheme.onSurface,
                    fallbackModifier = Modifier.testTag(HomeTestTags.ProfilePlaceholder),
                    imageModifier = Modifier.testTag(HomeTestTags.ProfileImage),
                    shape = CircleShape,
                    modifier = Modifier.size(29.dp).testTag(HomeTestTags.ProfileAvatar),
                )
            }
        }
        Spacer(modifier = Modifier.height(if (compact) 4.dp else 8.dp))
        HomeSearchCapsule(
            onClick = onSearchClick,
            compact = compact,
            modifier = Modifier.padding(horizontal = horizontalStart),
        )
    }
}

@Composable
private fun HomeSectionHeader(
    title: String,
    compact: Boolean = false,
    horizontalPadding: Dp = if (compact) 8.dp else 20.dp,
    topPadding: Dp = if (compact) 8.dp else 16.dp,
    bottomPadding: Dp = if (compact) 6.dp else 8.dp,
    refreshButtonVisible: Boolean = false,
    refreshing: Boolean = false,
    onRefresh: (() -> Unit)? = null,
    refreshContentDescription: String? = null,
    refreshTestTag: String? = null,
) {
    val trailingPadding =
        if (refreshButtonVisible && onRefresh != null) {
            (horizontalPadding - 6.dp).coerceAtLeast(0.dp)
        } else {
            horizontalPadding
        }
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .padding(
                start = horizontalPadding,
                end = trailingPadding,
                top = topPadding,
                bottom = bottomPadding,
            ),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f),
            style = if (compact) MaterialTheme.typography.titleLarge else MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        if (refreshButtonVisible && onRefresh != null) {
            HomeRefreshAction(
                refreshing = refreshing,
                onClick = onRefresh,
                contentDescription = refreshContentDescription,
                testTag = refreshTestTag,
            )
        }
    }
}

@Composable
private fun HomeRefreshAction(
    refreshing: Boolean,
    onClick: () -> Unit,
    contentDescription: String?,
    testTag: String?,
    modifier: Modifier = Modifier,
) {
    val interactionSource = remember { MutableInteractionSource() }
    val contentColor =
        if (refreshing) {
            MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.45f)
        } else {
            MaterialTheme.colorScheme.onSurfaceVariant
        }
    Row(
        modifier =
        modifier
            .heightIn(min = 32.dp)
            .pressScale(interactionSource, pressedScale = 0.94f)
            .clip(RoundedCornerShape(10.dp))
            .clickable(
                enabled = !refreshing,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Button,
                onClick = onClick,
            )
            .let { base -> if (testTag != null) base.testTag(testTag) else base }
            .let { base ->
                if (contentDescription != null) {
                    base.semantics { this.contentDescription = contentDescription }
                } else {
                    base
                }
            }
            .padding(horizontal = 6.dp, vertical = 4.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (refreshing) {
            CircularProgressIndicator(
                modifier = Modifier.size(13.dp),
                strokeWidth = 1.8.dp,
                color = contentColor,
            )
        } else {
            Icon(
                imageVector = Icons.Default.Refresh,
                contentDescription = null,
                tint = contentColor,
                modifier = Modifier.size(15.dp),
            )
        }
        Spacer(modifier = Modifier.width(4.dp))
        Text(
            text = stringResource(R.string.home_refresh_batch),
            style = MaterialTheme.typography.labelMedium,
            color = contentColor,
        )
    }
}

@Composable
internal fun HomeEmptyContent(modifier: Modifier = Modifier) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        EmptyState(
            title = stringResource(R.string.home_empty_title),
            message = stringResource(R.string.home_empty_message),
            icon = Icons.Outlined.MusicNote,
        )
    }
}

private const val RECOMMENDED_TRACK_LIMIT = 16
private const val RECOMMENDED_TRACKS_PER_PAGE = 4

@Immutable
private data class HomeActions(
    val onToggleTheme: () -> Unit,
    val onSearchClick: () -> Unit,
    val onProfileClick: () -> Unit,
    val onAlbumClick: (String) -> Unit,
    val onAlbumPlay: (String) -> Unit,
    val onTrackPlay: (CatalogTrackUi) -> Unit,
    val onTrackMore: (String) -> Unit,
    val onRetryFeatured: () -> Unit,
    val onRetryRecommended: () -> Unit,
    val onRefreshFeatured: () -> Unit,
    val onRefreshRecommended: () -> Unit,
)
