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
        primary = Color(0xFFF3F3F1),
        onPrimary = Color(0xFF18191C),
        primaryContainer = Color(0xFF303136),
        onPrimaryContainer = Color(0xFFF3F3F1),
        inversePrimary = Color(0xFF1D1D1F),
        secondary = Color(0xFFBBBDBF),
        onSecondary = Color(0xFF111214),
        secondaryContainer = Color(0xFF2C2D31),
        onSecondaryContainer = Color(0xFFF3F3F1),
        tertiary = Color(0xFFF0F0ED),
        onTertiary = Color(0xFF111214),
        tertiaryContainer = Color(0xFF303136),
        onTertiaryContainer = Color(0xFFF3F3F1),
        background = Color(0xFF0D0E10),
        onBackground = Color(0xFFFFFFFF),
        surface = Color(0xFF18191C),
        onSurface = Color(0xFFF3F3F1),
        surfaceVariant = Color(0xFF232428),
        onSurfaceVariant = Color(0xFFA6A9B0),
        surfaceTint = Color.Transparent,
        inverseSurface = Color(0xFFF3F3F1),
        inverseOnSurface = Color(0xFF1D1D1F),
        surfaceContainerLowest = Color(0xFF0D0E10),
        surfaceContainerLow = Color(0xFF18191C),
        surfaceContainer = Color(0xFF1D1E21),
        surfaceContainerHigh = Color(0xFF232428),
        surfaceContainerHighest = Color(0xFF3A3B40),
        outline = Color(0xFF82858D),
        outlineVariant = Color(0xFF393A40),
        error = Color(0xFFFF858E),
        onError = Color(0xFF360F15),
        errorContainer = Color(0xFF51242B),
        onErrorContainer = Color(0xFFFFD9DC),
        scrim = Color(0xFF000000),
    )

val LightColors =
    lightColorScheme(
        primary = Color(0xFF1D1D1F),
        onPrimary = Color(0xFFFFFFFF),
        primaryContainer = Color(0xFFECECEF),
        onPrimaryContainer = Color(0xFF1D1D1F),
        inversePrimary = Color(0xFFF3F3F1),
        secondary = Color(0xFF4B4B50),
        onSecondary = Color(0xFFFFFFFF),
        secondaryContainer = Color(0xFFE6E6E9),
        onSecondaryContainer = Color(0xFF1D1D1F),
        tertiary = Color(0xFF1D1D1F),
        onTertiary = Color(0xFFFFFFFF),
        tertiaryContainer = Color(0xFFEEEEF0),
        onTertiaryContainer = Color(0xFF1D1D1F),
        background = Color(0xFFF8F8F9),
        onBackground = Color(0xFF111216),
        surface = Color(0xFFFFFFFF),
        onSurface = Color(0xFF1D1D1F),
        surfaceVariant = Color(0xFFF0F0F2),
        onSurfaceVariant = Color(0xFF62646B),
        surfaceTint = Color.Transparent,
        inverseSurface = Color(0xFF18191C),
        inverseOnSurface = Color(0xFFF3F3F1),
        surfaceContainerLowest = Color(0xFFFFFFFF),
        surfaceContainerLow = Color(0xFFFFFFFF),
        surfaceContainer = Color(0xFFF5F5F7),
        surfaceContainerHigh = Color(0xFFECECEF),
        surfaceContainerHighest = Color(0xFFDADADF),
        outline = Color(0xFF86868B),
        outlineVariant = Color(0xFFDADADF),
        error = Color(0xFFC42B42),
        onError = Color(0xFFFFFFFF),
        errorContainer = Color(0xFFFFE8EB),
        onErrorContainer = Color(0xFF82081E),
        scrim = Color(0xFF000000),
    )

data class GlassColors(
    val group: Color,
    val panel: Color,
    val control: Color,
    val selection: Color,
    val field: Color,
    val highlight: Color,
    val edge: Color,
    val track: Color,
)

data class XyColors(
    val glass: GlassColors,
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
        glass = GlassColors(
            group = Color(0x90232326),
            panel = Color(0xF71F1F21),
            control = Color(0x12FFFFFF),
            selection = Color(0x24FFFFFF),
            field = Color(0x12FFFFFF),
            highlight = Color(0x38FFFFFF),
            edge = Color(0x1AFFFFFF),
            track = Color(0x2BFFFFFF),
        ),
        isLight = false,
        onSurfaceDim = Color(0xFF9D9DA2),
        gradientStart = Color(0xFF232428),
        gradientEnd = DarkColors.background,
        nowPlayingBg = DarkColors.surface,
        favoriteAccent = Color(0xFFFF375F),
        artworkEdge = Color(0x14FFFFFF),
        floatingSurface = Color(0xDB202023),
        floatingBorder = Color(0x1CFFFFFF),
        playerGlassAction = Color(0x24FFFFFF),
    )

internal val LightXyColors =
    XyColors(
        glass = GlassColors(
            group = Color(0x94FFFFFF),
            panel = Color(0xF7FAFAFB),
            control = Color(0x0C10131B),
            selection = Color(0x181D1D1F),
            field = Color(0x0F10131B),
            highlight = Color(0xFAFFFFFF),
            edge = Color(0x10000000),
            track = Color(0x21000000),
        ),
        isLight = true,
        onSurfaceDim = Color(0xFF6E6E73),
        gradientStart = Color(0xFFEEEEF1),
        gradientEnd = LightColors.background,
        nowPlayingBg = LightColors.background,
        favoriteAccent = Color(0xFFFA2D48),
        artworkEdge = Color(0x0D000000),
        floatingSurface = Color(0xE6FAFAFC),
        floatingBorder = Color(0x121D1D1F),
        playerGlassAction = Color(0x73FFFFFF),
    )

val LocalXyColors = staticCompositionLocalOf { LightXyColors }

val MaterialTheme.xyColors: XyColors
    @Composable
    @ReadOnlyComposable
    get() = LocalXyColors.current
