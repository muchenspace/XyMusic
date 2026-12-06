package com.xymusic.app.ui.theme

import android.app.Activity
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.SideEffect
import androidx.compose.ui.platform.LocalView
import androidx.core.view.WindowCompat

val MaterialTheme.spacing: Spacing
    @Composable get() = LocalSpacing.current

@Composable
fun XyMusicTheme(darkTheme: Boolean = false, content: @Composable () -> Unit) {
    val colorScheme = resolveColorScheme(darkTheme)
    val xyColors = resolveXyColors(darkTheme)
    val view = LocalView.current
    if (!view.isInEditMode) {
        SideEffect {
            val window = (view.context as? Activity)?.window ?: return@SideEffect
            val insetsController = WindowCompat.getInsetsController(window, view)
            // Edge-to-edge with translucent system bars; icons adapt to theme.
            WindowCompat.setDecorFitsSystemWindows(window, false)
            insetsController.isAppearanceLightStatusBars = !darkTheme
            insetsController.isAppearanceLightNavigationBars = !darkTheme
        }
    }

    CompositionLocalProvider(
        LocalSpacing provides Spacing(),
        LocalXyColors provides xyColors,
    ) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = XyShapes,
            content = content,
        )
    }
}

internal fun resolveColorScheme(darkTheme: Boolean): ColorScheme = if (darkTheme) DarkColors else LightColors

internal fun resolveXyColors(darkTheme: Boolean): XyColors = if (darkTheme) DarkXyColors else LightXyColors
