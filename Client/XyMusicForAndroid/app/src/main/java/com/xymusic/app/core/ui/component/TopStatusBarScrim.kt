package com.xymusic.app.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.asPaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.statusBars
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp
import com.xymusic.app.ui.theme.LocalMainBackdropActive

/**
 * Soft top status-bar mist that lets scrolled edge-to-edge content fade smoothly behind system
 * status icons instead of clipping along a hard line.
 */
@Composable
fun TopStatusBarScrim(modifier: Modifier = Modifier, containerColor: Color = MaterialTheme.colorScheme.background) {
    val statusTop = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    if (statusTop <= 0.dp) return
    val opacity = if (LocalMainBackdropActive.current) 0.58f else 1f
    val gradient =
        remember(containerColor, opacity) {
            Brush.verticalGradient(
                0f to containerColor.copy(alpha = containerColor.alpha * opacity),
                0.68f to containerColor.copy(alpha = 0.88f * opacity),
                1f to containerColor.copy(alpha = 0f),
            )
        }
    Box(
        modifier =
        modifier
            .fillMaxWidth()
            .height(statusTop + 14.dp)
            .background(gradient),
    )
}
