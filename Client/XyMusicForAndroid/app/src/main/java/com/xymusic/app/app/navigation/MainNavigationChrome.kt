package com.xymusic.app.app.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.GlassSelectionTrack
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.presentation.PlayerMiniBar
import com.xymusic.app.feature.player.presentation.PlayerUiState
import com.xymusic.app.ui.theme.XyMotion

internal val MainNavigationBarHeight = 50.dp
internal val MainNavigationRailWidth = 72.dp

internal object MainNavigationTestTags {
    const val Home = "main_navigation_home"
    const val Mine = "main_navigation_mine"

    fun forDestination(destination: MainDestination): String = when (destination) {
        MainDestination.Home -> Home
        MainDestination.Mine -> Mine
    }
}

private val PRIMARY_DESTINATIONS =
    listOf(
        MainDestination.Home,
        MainDestination.Mine,
    )

@Composable
internal fun PlayerMiniBarRoute(
    uiState: PlayerUiState,
    ambientPalette: ArtworkAmbientPalette?,
    playbackPosition: State<Float>,
    onOpenPlayer: () -> Unit,
    onTogglePlayback: () -> Unit,
    onNext: () -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    if (uiState.player.currentItem == null) return
    PlayerMiniBar(
        uiState = uiState,
        ambientPalette = ambientPalette,
        playbackPosition = playbackPosition,
        onOpenPlayer = onOpenPlayer,
        onTogglePlayback = onTogglePlayback,
        onNext = onNext,
        compact = compact,
        modifier = modifier,
    )
}

@Composable
internal fun GlassNavigationBar(
    currentDestination: MainDestination?,
    onDestinationSelected: (MainDestination) -> Unit,
) {
    Box(
        modifier = Modifier
            .fillMaxWidth()
            .windowInsetsPadding(WindowInsets.navigationBars)
            .height(MainNavigationBarHeight),
        contentAlignment = Alignment.Center,
    ) {
        NavigationStrip(
            currentDestination = currentDestination,
            onDestinationSelected = onDestinationSelected,
            vertical = false,
            modifier = Modifier.widthIn(max = 460.dp).fillMaxWidth().fillMaxHeight(),
        )
    }
}

@Composable
internal fun MainNavigationRail(
    currentDestination: MainDestination?,
    onDestinationSelected: (MainDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    Box(
        modifier =
        modifier
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Start))
            .width(MainNavigationRailWidth)
            .fillMaxHeight()
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical))
            .padding(horizontal = 5.dp, vertical = 8.dp)
            .glassSurface(GlassKind.Floating)
            .padding(4.dp),
        contentAlignment = Alignment.Center,
    ) {
        NavigationStrip(
            currentDestination = currentDestination,
            onDestinationSelected = onDestinationSelected,
            vertical = true,
            modifier = Modifier.fillMaxWidth().height(64.dp * PRIMARY_DESTINATIONS.size),
        )
    }
}

@Composable
private fun NavigationStrip(
    currentDestination: MainDestination?,
    onDestinationSelected: (MainDestination) -> Unit,
    vertical: Boolean,
    modifier: Modifier,
) {
    Box(modifier = modifier.selectableGroup()) {
        if (currentDestination != null) {
            GlassSelectionTrack(
                selectedIndex = PRIMARY_DESTINATIONS.indexOf(currentDestination),
                count = PRIMARY_DESTINATIONS.size,
                vertical = vertical,
                modifier = if (vertical) Modifier.matchParentSize() else Modifier.matchParentSize().padding(vertical = 7.dp),
                shape = if (vertical) MaterialTheme.shapes.medium else CircleShape,
                maxIndicatorWidth = if (vertical) null else 94.dp,
            )
        }
        if (vertical) {
            Column(Modifier.fillMaxSize()) {
                PRIMARY_DESTINATIONS.forEach { destination ->
                    NavigationItem(
                        destination = destination,
                        selected = currentDestination == destination,
                        onClick = { onDestinationSelected(destination) },
                        vertical = true,
                        modifier = Modifier.weight(1f).fillMaxWidth(),
                    )
                }
            }
        } else {
            Row(Modifier.fillMaxSize()) {
                PRIMARY_DESTINATIONS.forEach { destination ->
                    NavigationItem(
                        destination = destination,
                        selected = currentDestination == destination,
                        onClick = { onDestinationSelected(destination) },
                        vertical = false,
                        modifier = Modifier.weight(1f).fillMaxHeight(),
                    )
                }
            }
        }
    }
}

@Composable
private fun NavigationItem(
    destination: MainDestination,
    selected: Boolean,
    vertical: Boolean,
    onClick: () -> Unit,
    modifier: Modifier,
) {
    val label = stringResource(destination.labelRes)
    val icon = if (selected) destination.selectedIcon else destination.unselectedIcon
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val contentColor = animateColorAsState(
        targetValue = if (selected) colorScheme.primary else colorScheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "navigationContentColor",
    )
    val iconScale =
        animateFloatAsState(
            targetValue = if (selected) 1.07f else 1f,
            animationSpec = XyMotion.PressSpring,
            label = "navigationIconScale",
        )
    val iconPainter = rememberVectorPainter(icon)
    val labelStyle =
        (if (vertical) MaterialTheme.typography.labelSmall else MaterialTheme.typography.labelLarge).copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )

    val target = modifier
            .testTag(MainNavigationTestTags.forDestination(destination))
            .pressScale(interactionSource, pressedScale = 0.92f)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ).semantics(mergeDescendants = true) {}

    val content: @Composable () -> Unit = {
        Box(
            modifier =
            Modifier
                .size(if (vertical) 24.dp else 20.dp)
                .graphicsLayer {
                    val scale = iconScale.value
                    scaleX = scale
                    scaleY = scale
                }
                .drawBehind {
                    with(iconPainter) {
                        draw(size = size, colorFilter = ColorFilter.tint(contentColor.value))
                    }
                },
        )
        Spacer(modifier = if (vertical) Modifier.height(3.dp) else Modifier.width(7.dp))
        BasicText(
            text = label,
            style = labelStyle,
            color = { contentColor.value },
        )
    }
    if (vertical) {
        Column(target, Arrangement.Center, Alignment.CenterHorizontally) { content() }
    } else {
        Row(target, Arrangement.Center, Alignment.CenterVertically) { content() }
    }
}

internal fun shouldShowMainBottomBar(route: String?): Boolean =
    MainDestination.fromRoute(route)?.let(PRIMARY_DESTINATIONS::contains) == true
