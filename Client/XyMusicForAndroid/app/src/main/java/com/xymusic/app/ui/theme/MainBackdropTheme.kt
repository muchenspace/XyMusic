package com.xymusic.app.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.runtime.remember
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.lerp

internal val LocalMainBackdropActive = compositionLocalOf { false }

/** Only opt in page backgrounds. Cards, dialog surfaces and menus keep their own fill. */
@Composable
@ReadOnlyComposable
internal fun screenContainerColor(default: Color = MaterialTheme.colorScheme.background): Color =
    if (LocalMainBackdropActive.current) Color.Transparent else default

@Composable
internal fun MainBackdropTheme(active: Boolean, content: @Composable () -> Unit) {
    val scheme = MaterialTheme.colorScheme
    val colors = remember(scheme, active) {
        if (active) {
            scheme.copy(onSurfaceVariant = lerp(scheme.onSurfaceVariant, scheme.onSurface, 0.45f))
        } else {
            scheme
        }
    }
    CompositionLocalProvider(LocalMainBackdropActive provides active) {
        MaterialTheme(colorScheme = colors, content = content)
    }
}
