package com.xymusic.app.core.ui.component

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
import androidx.compose.ui.graphics.drawscope.DrawScope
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
    actions: (@Composable RowScope.() -> Unit)? = null,
    content: @Composable ColumnScope.() -> Unit,
) {
    val dialogWidth = maxWidth
    val colors = MaterialTheme.colorScheme
    val glass = MaterialTheme.xyColors.glass
    val spacing = MaterialTheme.spacing
    Dialog(
        onDismissRequest = onDismissRequest,
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        BoxWithConstraints(
            modifier = modifier.safeDrawingPadding().imePadding().padding(horizontal = 16.dp, vertical = 8.dp),
            contentAlignment = Alignment.Center,
        ) {
            // Keep the entire form reachable even when a landscape keyboard leaves only a few lines.
            val compact = maxHeight < 360.dp
            val scroll = rememberScrollState()
            val shape = RoundedCornerShape(26.dp)
            val backdrop = if (drawBackdrop != null) Modifier.clip(shape).drawBehind(drawBackdrop) else Modifier
            val tint = glass.panel.copy(alpha = if (drawBackdrop == null) 1f else 0.30f)
            val frame = Modifier
                .widthIn(max = dialogWidth)
                .fillMaxWidth()
                .then(backdrop)
                .glassSurface(GlassKind.Panel, shape, tint)
            CompositionLocalProvider(LocalContentColor provides colors.onSurface) {
                Column(modifier = if (compact) frame.verticalScroll(scroll) else frame) {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(start = spacing.semiLarge, end = spacing.controlGap, top = 8.dp, bottom = 6.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Text(
                            text = title,
                            modifier = Modifier.weight(1f).padding(vertical = 6.dp).semantics { heading() },
                            style = MaterialTheme.typography.headlineSmall,
                        )
                        IconButton(onClick = onDismissRequest, modifier = Modifier.size(spacing.touchTarget)) {
                            Icon(
                                imageVector = Icons.Default.Close,
                                contentDescription = stringResource(R.string.common_close),
                                modifier = Modifier.size(32.dp).background(glass.control, CircleShape).padding(7.dp),
                            )
                        }
                    }
                    if (!subtitle.isNullOrBlank()) {
                        Text(
                            text = subtitle,
                            modifier = Modifier.padding(start = 20.dp, end = 20.dp, bottom = 12.dp),
                            style = MaterialTheme.typography.bodySmall,
                            color = colors.onSurfaceVariant,
                        )
                    }
                    HorizontalDivider(thickness = 0.5.dp, color = glass.edge)
                    val body = if (compact) Modifier else Modifier.weight(1f, fill = false).verticalScroll(scroll)
                    Column(
                        modifier = body.fillMaxWidth().padding(
                            horizontal = spacing.cardPadding,
                            vertical = if (compact) spacing.small else spacing.medium,
                        ),
                        content = content,
                    )
                    if (actions != null) {
                        HorizontalDivider(thickness = 0.75.dp, color = glass.edge)
                        Row(
                            modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(spacing.small, Alignment.End),
                            verticalAlignment = Alignment.CenterVertically,
                            content = actions,
                        )
                    }
                }
            }
        }
    }
}
