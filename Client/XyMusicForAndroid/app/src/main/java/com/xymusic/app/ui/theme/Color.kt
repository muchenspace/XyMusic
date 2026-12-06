package com.xymusic.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color

val DarkColors =
    darkColorScheme(
        primary = Color(0xFFAEAEB2),
        onPrimary = Color(0xFF1C1C1E),
        primaryContainer = Color(0xFF2C2C2E),
        onPrimaryContainer = Color(0xFFF2F2F7),
        inversePrimary = Color(0xFF3A3A3C),
        secondary = Color(0xFF8E8E93),
        onSecondary = Color(0xFF000000),
        secondaryContainer = Color(0xFF1C1C1E),
        onSecondaryContainer = Color(0xFFE5E5EA),
        tertiary = Color(0xFFAEAEB2),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFF2C2C2E),
        onTertiaryContainer = Color(0xFFE5E5EA),
        background = Color(0xFF000000),
        onBackground = Color(0xFFFFFFFF),
        surface = Color(0xFF000000),
        onSurface = Color(0xFFFFFFFF),
        surfaceVariant = Color(0xFF1C1C1E),
        onSurfaceVariant = Color(0xFFAEAEB2),
        surfaceTint = Color(0xFF636366),
        inverseSurface = Color(0xFFF2F2F7),
        inverseOnSurface = Color(0xFF1C1C1E),
        surfaceContainerLowest = Color(0xFF000000),
        surfaceContainerLow = Color(0xFF0C0C0E),
        surfaceContainer = Color(0xFF1C1C1E),
        surfaceContainerHigh = Color(0xFF2C2C2E),
        surfaceContainerHighest = Color(0xFF3A3A3C),
        outline = Color(0xFF636366),
        outlineVariant = Color(0xFF38383A),
        error = Color(0xFFFF453A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFF5D1B1B),
        onErrorContainer = Color(0xFFFFB4AB),
        scrim = Color(0xFF000000),
    )

val LightColors =
    lightColorScheme(
        primary = Color(0xFF2C2C2E),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFE5E5EA),
        onPrimaryContainer = Color(0xFF1C1C1E),
        inversePrimary = Color(0xFFD1D1D6),
        secondary = Color(0xFF636366),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF2F2F7),
        onSecondaryContainer = Color(0xFF1C1C1E),
        tertiary = Color(0xFF636366),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFE5E5EA),
        onTertiaryContainer = Color(0xFF1C1C1E),
        background = Color(0xFFFFFFFF),
        onBackground = Color(0xFF000000),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF000000),
        surfaceVariant = Color(0xFFF2F2F7),
        onSurfaceVariant = Color(0xFF636366),
        surfaceTint = Color(0xFF8E8E93),
        inverseSurface = Color(0xFF1C1C1C),
        inverseOnSurface = Color(0xFFF2F2F7),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFAFAFC),
        surfaceContainer = Color(0xFFF2F2F7),
        surfaceContainerHigh = Color(0xFFE5E5EA),
        surfaceContainerHighest = Color(0xFFD1D1D6),
        outline = Color(0xFF8E8E93),
        outlineVariant = Color(0xFFC6C6C8),
        error = Color(0xFFFF3B30),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFDAD4),
        onErrorContainer = Color(0xFF410001),
        scrim = Color(0xFF000000),
    )

data class XyColors(val onSurfaceDim: Color, val gradientStart: Color, val gradientEnd: Color, val nowPlayingBg: Color)

internal val DarkXyColors =
    XyColors(
        onSurfaceDim = Color(0xFF8E8E93),
        gradientStart = Color(0xFF1C1C1E),
        gradientEnd = Color(0xFF000000),
        nowPlayingBg = Color(0xFF000000),
    )

internal val LightXyColors =
    XyColors(
        onSurfaceDim = Color(0xFF8E8E93),
        gradientStart = Color(0xFFE5E5EA),
        gradientEnd = Color(0xFFFFFFFF),
        nowPlayingBg = Color(0xFFFFFFFF),
    )

val LocalXyColors = staticCompositionLocalOf { LightXyColors }

val MaterialTheme.xyColors: XyColors
    @Composable
    @ReadOnlyComposable
    get() = LocalXyColors.current
