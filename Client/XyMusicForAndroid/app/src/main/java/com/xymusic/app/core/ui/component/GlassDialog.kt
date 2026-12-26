package com.xymusic.app.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import com.xymusic.app.R
import com.xymusic.app.ui.theme.spacing
import com.xymusic.app.ui.theme.xyColors

@Composable
internal fun GlassDialog(
    onDismissRequest: () -> Unit,
    title: String,
    modifier: Modifier = Modifier,
    subtitle: String? = null,
    maxWidth: Dp = 420.dp,
    drawBackdrop: (DrawScope.() -> Unit)? = null,
    fillWindow: Boolean = false,
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val colors = MaterialTheme.colorScheme
    val glass = MaterialTheme.xyColors.glass
    val spacing = MaterialTheme.spacing
    val frame = Modifier.widthIn(max = maxWidth).fillMaxWidth().glassDialogFrame(drawBackdrop, fillWindow)
    GlassDialogWindow(onDismissRequest, modifier, fillWindow) { compact ->
        val verticalPadding = if (compact) spacing.small else spacing.medium
        val scroll = rememberScrollState()
        CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
            Column(modifier = if (compact) frame.verticalScroll(scroll) else frame) {
                GlassDialogHeader(title, subtitle, onDismissRequest)
                HorizontalDivider(thickness = 0.5.dp, color = glass.edge)
                val body = if (compact) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)
                Column(
                    modifier = body.fillMaxWidth().padding(
                        horizontal = spacing.cardPadding,
                        vertical = verticalPadding,
                    ),
                    content = content,
                )
                GlassDialogActions(actions)
            }
        }
    }
}

@Composable
private fun Modifier.glassDialogFrame(drawBackdrop: (DrawScope.() -> Unit)?, fillWindow: Boolean): Modifier {
    val shape = MaterialTheme.shapes.large
    val xy = MaterialTheme.xyColors
    val surface = if (drawBackdrop == null) xy.glass.panel.copy(alpha = 1f) else Color.Transparent
    val frame = if (fillWindow) {
        clip(shape)
            .background(surface)
            .border(0.5.dp, xy.floatingBorder, shape)
            .pointerInput(Unit) {} // Taps on empty panel areas must not reach the dismissal layer.
    } else {
        glassSurface(GlassKind.Panel, shape, surface)
    }
    if (drawBackdrop == null) return frame
    val veil = xy.glass.panel.copy(alpha = if (xy.isLight) 0.26f else 0.24f)
    return frame.graphicsLayer().drawBehind {
        drawBackdrop()
        drawRect(veil)
    }
}

/** Keep the controls in their own layer while the clipped background and soft veil render behind them. */
@Composable
internal fun Modifier.panelBackdrop(shape: Shape, drawBackdrop: (DrawScope.() -> Unit)?): Modifier {
    if (drawBackdrop == null) return this
    val xy = MaterialTheme.xyColors
    val veil = xy.glass.panel.copy(alpha = if (xy.isLight) 0.26f else 0.24f)
    return clip(shape).graphicsLayer().drawBehind {
        drawBackdrop()
        drawRect(veil)
    }
}

@Composable
private fun GlassDialogWindow(
    onDismissRequest: () -> Unit,
    modifier: Modifier,
    fillWindow: Boolean,
    content: @Composable (compact: Boolean) -> Unit,
) {
    // Read the already measured host window, not the dialog's initial sizing pass or IME insets.
    val compactWindow = if (fillWindow) {
        val size = LocalWindowInfo.current.containerSize
        size.height < with(LocalDensity.current) { 360.dp.roundToPx() } || size.width > size.height
    } else {
        false
    }
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        val margins = Modifier.padding(horizontal = 16.dp, vertical = 8.dp)
        if (fillWindow) {
            Box(modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                Spacer(
                    Modifier.matchParentSize().pointerInput(onDismissRequest) {
                        detectTapGestures { onDismissRequest() }
                    },
                )
                Box(Modifier.safeDrawingPadding().then(margins)) { content(compactWindow) }
            }
        } else {
            BoxWithConstraints(
                modifier = modifier.safeDrawingPadding().imePadding().then(margins),
                contentAlignment = Alignment.Center,
            ) {
                content(maxHeight < 360.dp)
            }
        }
    }
}

@Composable
private fun GlassDialogHeader(title: String, subtitle: String?, onDismissRequest: () -> Unit) {
    val colors = MaterialTheme.colorScheme
    val spacing = MaterialTheme.spacing
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .padding(start = spacing.cardPadding, end = spacing.controlGap, top = 8.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = title,
            modifier = Modifier.weight(1f).padding(vertical = 6.dp).semantics { heading() },
            style = MaterialTheme.typography.titleLarge,
        )
        IconButton(onClick = onDismissRequest, modifier = Modifier.size(spacing.touchTarget)) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.common_close),
                modifier = Modifier.size(20.dp),
                tint = colors.onSurfaceVariant,
            )
        }
    }
    if (!subtitle.isNullOrBlank()) {
        Text(
            text = subtitle,
            modifier = Modifier.padding(start = 16.dp, end = 16.dp, bottom = 12.dp),
            style = MaterialTheme.typography.bodySmall,
            color = colors.onSurfaceVariant,
        )
    }
}

@Composable
private fun GlassDialogActions(actions: (@Composable RowScope.() -> Unit)?) {
    if (actions != null) {
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.xyColors.glass.edge)
        Row(
            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
            horizontalArrangement = Arrangement.spacedBy(MaterialTheme.spacing.small, Alignment.End),
            verticalAlignment = Alignment.CenterVertically,
            content = actions,
        )
    }
}
