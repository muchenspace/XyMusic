package com.xymusic.app.core.ui.media

import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.compositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.sin

internal enum class TrackPlayback { Inactive, Current, Playing }

@Immutable
internal data class CatalogPlayback(
    val activeTrackId: String? = null,
    val animateTrack: Boolean = false,
    val playingAlbumId: String? = null,
    val loadingAlbumId: String? = null,
) {
    fun trackState(trackId: String): TrackPlayback = when {
        trackId != activeTrackId -> TrackPlayback.Inactive
        animateTrack -> TrackPlayback.Playing
        else -> TrackPlayback.Current
    }
}

// Only structural changes reach scrolling lists. Position ticks stay in the player.
internal val LocalCatalogPlayback = compositionLocalOf { CatalogPlayback() }

@Composable
internal fun TrackTitle(
    title: String,
    playback: TrackPlayback,
    color: Color = MaterialTheme.colorScheme.onSurface,
    compact: Boolean = false,
) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(5.dp),
    ) {
        if (playback != TrackPlayback.Inactive) {
            TrackPlaybackIndicator(playing = playback == TrackPlayback.Playing, color = color)
        }
        Text(
            text = title,
            maxLines = 1,
            overflow = TextOverflow.Ellipsis,
            style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge,
            fontWeight = if (playback == TrackPlayback.Inactive) FontWeight.Medium else FontWeight.Bold,
            color = color,
        )
    }
}

@Composable
private fun TrackPlaybackIndicator(playing: Boolean, color: Color) {
    val phase = if (playing) {
        rememberInfiniteTransition(label = "trackPlayback").animateFloat(
            initialValue = 0f,
            targetValue = (2 * PI).toFloat(),
            animationSpec = infiniteRepeatable(animation = tween(1_500, easing = LinearEasing)),
            label = "equalizerPhase",
        )
    } else {
        null
    }
    Canvas(Modifier.size(14.dp).graphicsLayer()) {
        val angle = phase?.value ?: 0f
        val step = size.width / 4
        repeat(4) { index ->
            val x = (index + 0.5f) * step
            val wave = sin(angle * (2 + index % 2) + index * 2f)
            val halfHeight = size.height * (0.25f + wave * 0.14f)
            drawLine(
                color = color,
                start = Offset(x, center.y - halfHeight),
                end = Offset(x, center.y + halfHeight),
                strokeWidth = 2.dp.toPx(),
                cap = StrokeCap.Round,
            )
        }
    }
}
