package com.xymusic.app.app.navigation

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBars
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.text.BasicText
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.NavigationRailItemDefaults
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ColorFilter
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.rememberVectorPainter
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.xymusic.app.core.ui.component.ArtworkAmbientPalette
import com.xymusic.app.core.ui.component.pressScale
import com.xymusic.app.feature.player.presentation.PlayerMiniBar
import com.xymusic.app.feature.player.presentation.PlayerUiState
import com.xymusic.app.ui.theme.LocalMainBackdropActive
import com.xymusic.app.ui.theme.XyMotion
import com.xymusic.app.ui.theme.screenContainerColor
import com.xymusic.app.ui.theme.spacing

internal val MainNavigationBarHeight = 56.5.dp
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
    val surface = MaterialTheme.colorScheme.surface
    val fadeBackdrop =
        remember(surface) {
            Brush.verticalGradient(
                0f to surface.copy(alpha = 0f),
                0.18f to surface.copy(alpha = 0.94f),
                1f to surface,
            )
        }

    Column(
        modifier =
        Modifier
            .fillMaxWidth()
            .then(if (LocalMainBackdropActive.current) Modifier else Modifier.background(fadeBackdrop))
            .windowInsetsPadding(WindowInsets.navigationBars),
    ) {
        Row(
            modifier =
            Modifier
                .fillMaxWidth()
                .height(MainNavigationBarHeight)
                .selectableGroup(),
            horizontalArrangement = Arrangement.SpaceEvenly,
            verticalAlignment = Alignment.CenterVertically,
        ) {
            PRIMARY_DESTINATIONS.forEach { destination ->
                val selected = destination == currentDestination
                val label =
                    androidx.compose.ui.res
                        .stringResource(destination.labelRes)
                BottomNavItem(
                    selected = selected,
                    onClick = { onDestinationSelected(destination) },
                    icon = if (selected) destination.selectedIcon else destination.unselectedIcon,
                    label = label,
                    modifier =
                    Modifier
                        .weight(1f)
                        .testTag(MainNavigationTestTags.forDestination(destination)),
                )
            }
        }
    }
}

@Composable
private fun BottomNavItem(
    selected: Boolean,
    onClick: () -> Unit,
    icon: ImageVector,
    label: String,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    val interactionSource = remember { MutableInteractionSource() }
    val contentColor = animateColorAsState(
        targetValue = if (selected) colorScheme.primary else colorScheme.onSurfaceVariant,
        animationSpec = tween(durationMillis = XyMotion.Quick, easing = XyMotion.EaseOutQuart),
        label = "bottomNavContentColor",
    )
    val iconScale =
        animateFloatAsState(
            targetValue = if (selected) 1.07f else 1f,
            animationSpec = XyMotion.PressSpring,
            label = "bottomNavIconScale",
        )
    val iconPainter = rememberVectorPainter(icon)
    val labelStyle =
        MaterialTheme.typography.labelSmall.copy(
            fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
        )

    Column(
        modifier =
        modifier
            .fillMaxHeight()
            .pressScale(interactionSource, pressedScale = 0.92f)
            .selectable(
                selected = selected,
                interactionSource = interactionSource,
                indication = null,
                role = Role.Tab,
                onClick = onClick,
            ).semantics(mergeDescendants = true) {},
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Box(
            modifier =
            Modifier
                .size(24.dp)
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
        Spacer(modifier = Modifier.height(3.dp))
        BasicText(
            text = label,
            style = labelStyle,
            color = { contentColor.value },
        )
    }
}

@Composable
internal fun MainNavigationRail(
    currentDestination: MainDestination?,
    onDestinationSelected: (MainDestination) -> Unit,
    modifier: Modifier = Modifier,
) {
    val colorScheme = MaterialTheme.colorScheme
    Surface(
        modifier =
        modifier
            .windowInsetsPadding(
                WindowInsets.safeDrawing.only(WindowInsetsSides.Start),
            )
            .width(MainNavigationRailWidth)
            .fillMaxHeight(),
        color = screenContainerColor(colorScheme.surface),
    ) {
        Column(
            modifier =
            Modifier
                .fillMaxHeight()
                .windowInsetsPadding(
                    WindowInsets.safeDrawing.only(WindowInsetsSides.Vertical),
                )
                .padding(vertical = MaterialTheme.spacing.large),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Spacer(modifier = Modifier.weight(1f))
            PRIMARY_DESTINATIONS.forEach { destination ->
                val selected = currentDestination == destination
                val label =
                    androidx.compose.ui.res
                        .stringResource(destination.labelRes)
                NavigationRailItem(
                    selected = selected,
                    onClick = { onDestinationSelected(destination) },
                    icon = {
                        Icon(
                            imageVector = if (selected) destination.selectedIcon else destination.unselectedIcon,
                            contentDescription = null,
                            modifier = Modifier.size(24.dp),
                        )
                    },
                    label = { Text(label) },
                    colors =
                    NavigationRailItemDefaults.colors(
                        indicatorColor = Color.Transparent,
                        selectedIconColor = colorScheme.primary,
                        selectedTextColor = colorScheme.primary,
                        unselectedIconColor = colorScheme.onSurfaceVariant,
                        unselectedTextColor = colorScheme.onSurfaceVariant,
                    ),
                    modifier =
                    Modifier
                        .padding(vertical = MaterialTheme.spacing.extraSmall)
                        .testTag(MainNavigationTestTags.forDestination(destination)),
                )
            }
            Spacer(modifier = Modifier.weight(1f))
        }
    }
}

internal fun shouldShowMainBottomBar(route: String?): Boolean =
    MainDestination.fromRoute(route)?.let(PRIMARY_DESTINATIONS::contains) == true
