package com.xymusic.app.ui.theme

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color

internal val LocalMainBackdropActive = compositionLocalOf { false }

/** Let pages reveal the gradient. Floating and grouped surfaces control their own opacity. */
@Composable
@ReadOnlyComposable
internal fun screenContainerColor(default: Color = MaterialTheme.colorScheme.background): Color =
    if (LocalMainBackdropActive.current) Color.Transparent else default

@Composable
internal fun MainBackdropTheme(palette: SelectedAmbientColors?, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val xy = MaterialTheme.xyColors
    val isLight = xy.isLight
    val colors = remember(base, palette, isLight) {
        if (palette == null) base else base.withBackdropTones(MainBackdropTones(palette, isLight))
    }
    val themedXy = remember(xy, colors, palette) {
        if (palette == null) {
            xy
        } else {
            xy.copy(
                glass = xy.glass.copy(
                    group = colors.surfaceContainerLow.copy(alpha = if (isLight) 0.66f else 0.64f),
                    panel = colors.surfaceContainer.copy(alpha = 0.97f),
                    control = colors.onSurface.copy(alpha = if (isLight) 0.07f else 0.10f),
                    selection = colors.primary.copy(alpha = if (isLight) 0.14f else 0.18f),
                    field = colors.surfaceContainerLowest.copy(alpha = 0.60f),
                    edge = colors.onSurface.copy(alpha = 0.12f),
                    track = colors.onSurface.copy(alpha = 0.20f),
                ),
                onSurfaceDim = colors.onSurfaceVariant,
                artworkEdge = colors.onSurface.copy(alpha = 0.10f),
                floatingSurface = colors.surfaceContainer.copy(alpha = 0.90f),
                floatingBorder = colors.onSurface.copy(alpha = 0.17f),
                playerGlassAction = colors.onSurface.copy(alpha = 0.12f),
            )
        }
    }
    CompositionLocalProvider(
        LocalMainBackdropActive provides (palette != null),
        LocalXyColors provides themedXy,
    ) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}

private fun ColorScheme.withBackdropTones(tones: MainBackdropTones): ColorScheme = copy(
    primary = tones.accent,
    onPrimary = tones.onAccent,
    primaryContainer = tones.accentContainer,
    onPrimaryContainer = tones.onAccentContainer,
    secondary = tones.mutedForeground,
    onSecondary = tones.onAccent,
    secondaryContainer = tones.accentContainer,
    onSecondaryContainer = tones.onAccentContainer,
    background = tones.surface,
    onBackground = tones.foreground,
    surface = tones.surface,
    onSurface = tones.foreground,
    surfaceVariant = tones.medium,
    onSurfaceVariant = tones.mutedForeground,
    surfaceTint = tones.accent,
    surfaceContainerLowest = tones.lowest,
    surfaceContainerLow = tones.low,
    surfaceContainer = tones.medium,
    surfaceContainerHigh = tones.high,
    surfaceContainerHighest = tones.highest,
    outline = tones.outline,
    outlineVariant = tones.divider,
)
