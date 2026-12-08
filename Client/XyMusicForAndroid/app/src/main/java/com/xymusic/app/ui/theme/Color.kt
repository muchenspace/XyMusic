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
        surfaceContainerLow = Color(0xFF121215),
        surfaceContainer = Color(0xFF1C1C1E),
        surfaceContainerHigh = Color(0xFF2C2C2E),
        surfaceContainerHighest = Color(0xFF3A3A3C),
        outline = Color(0xFF636366),
        outlineVariant = Color(0xFF2C2C30),
        error = Color(0xFFFF453A),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFF5D1B1B),
        onErrorContainer = Color(0xFFFFB4AB),
        scrim = Color(0xFF000000),
    )

val LightColors =
    lightColorScheme(
        primary = Color(0xFF111216),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFEEF0F4),
        onPrimaryContainer = Color(0xFF111216),
        inversePrimary = Color(0xFFD6DAE2),
        secondary = Color(0xFF5E6470),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFF4F5F8),
        onSecondaryContainer = Color(0xFF111216),
        tertiary = Color(0xFF5E6470),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFEEF0F4),
        onTertiaryContainer = Color(0xFF111216),
        background = Color(0xFFFFFFFF),
        onBackground = Color(0xFF111216),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF111216),
        surfaceVariant = Color(0xFFF4F5F8),
        onSurfaceVariant = Color(0xFF7A808D),
        surfaceTint = Color(0xFF7A808D),
        inverseSurface = Color(0xFF18191E),
        inverseOnSurface = Color(0xFFF6F7FA),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFF5F6F9),
        surfaceContainer = Color(0xFFEFF1F5),
        surfaceContainerHigh = Color(0xFFE6E9F0),
        surfaceContainerHighest = Color(0xFFD9DDE6),
        outline = Color(0xFF9EA4B0),
        outlineVariant = Color(0xFFE9ECF1),
        error = Color(0xFFE53935),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFEBEE),
        onErrorContainer = Color(0xFF8E1919),
        scrim = Color(0xFF000000),
    )

data class XyColors(
    val isLight: Boolean,
    val onSurfaceDim: Color,
    val gradientStart: Color,
    val gradientEnd: Color,
    val nowPlayingBg: Color,
    val favoriteAccent: Color,
    val artworkEdge: Color,
    val floatingSurface: Color,
    val floatingBorder: Color,
    val playerGlassAction: Color,
)

internal val DarkXyColors =
    XyColors(
        isLight = false,
        onSurfaceDim = Color(0xFF8E8E93),
        gradientStart = Color(0xFF1C1C1E),
        gradientEnd = Color(0xFF000000),
        nowPlayingBg = Color(0xFF000000),
        favoriteAccent = Color(0xFFFF375F),
        artworkEdge = Color(0x14FFFFFF),
        floatingSurface = Color(0xEE18181C),
        floatingBorder = Color(0x1CFFFFFF),
        playerGlassAction = Color(0x24FFFFFF),
    )

internal val LightXyColors =
    XyColors(
        isLight = true,
        onSurfaceDim = Color(0xFFA2A8B4),
        gradientStart = Color(0xFFF1F3F8),
        gradientEnd = Color(0xFFFFFFFF),
        nowPlayingBg = Color(0xFFF9FAFC),
        favoriteAccent = Color(0xFFFA2D48),
        artworkEdge = Color(0x0D000000),
        floatingSurface = Color(0xF7FFFFFF),
        floatingBorder = Color(0x0F000000),
        playerGlassAction = Color(0x73FFFFFF),
    )

val LocalXyColors = staticCompositionLocalOf { LightXyColors }

val MaterialTheme.xyColors: XyColors
    @Composable
    @ReadOnlyComposable
    get() = LocalXyColors.current
