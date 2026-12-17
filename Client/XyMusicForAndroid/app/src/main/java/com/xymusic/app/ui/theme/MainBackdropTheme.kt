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

/** Only page backgrounds reveal the gradient. Cards, dialogs and menus keep opaque tonal surfaces. */
@Composable
@ReadOnlyComposable
internal fun screenContainerColor(default: Color = MaterialTheme.colorScheme.background): Color =
    if (LocalMainBackdropActive.current) Color.Transparent else default

@Composable
internal fun MainBackdropTheme(palette: SelectedAmbientColors?, content: @Composable () -> Unit) {
    val base = MaterialTheme.colorScheme
    val isLight = MaterialTheme.xyColors.isLight
    val colors = remember(base, palette, isLight) {
        if (palette == null) base else base.withBackdropTones(MainBackdropTones(palette, isLight))
    }
    CompositionLocalProvider(LocalMainBackdropActive provides (palette != null)) {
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
