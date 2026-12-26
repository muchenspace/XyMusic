package com.xymusic.app.feature.settings.presentation

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.RowScope
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentWidth
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.Cached
import androidx.compose.material.icons.outlined.ChevronRight
import androidx.compose.material.icons.outlined.FormatSize
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.scale
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.XySlider
import com.xymusic.app.core.ui.component.glassSwitchColors
import com.xymusic.app.domain.settings.AppSettings
import com.xymusic.app.feature.settings.domain.model.UserProfile
import com.xymusic.app.ui.theme.xyColors
import kotlin.math.roundToInt

@Composable
internal fun ProfileSection(profile: UserProfile?, onEdit: () -> Unit, onAvatarClick: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 12.dp),
        horizontalArrangement = Arrangement.spacedBy(12.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(
            modifier =
            Modifier
                .size(60.dp)
                .clickable(
                    enabled = profile != null,
                    role = Role.Button,
                    onClick = onAvatarClick,
                ),
        ) {
            MediaArtwork(
                url = profile?.avatar?.url,
                cacheKey = profile?.avatar?.cacheKey,
                contentDescription = stringResource(R.string.settings_change_avatar),
                fallbackIcon = Icons.Outlined.AccountCircle,
                shape = CircleShape,
                modifier = Modifier.fillMaxSize(),
            )
            Box(
                modifier =
                Modifier
                    .align(Alignment.BottomEnd)
                    .size(22.dp)
                    .clip(CircleShape)
                    .background(MaterialTheme.colorScheme.surfaceContainerHighest),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    imageVector = Icons.Default.Edit,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurface,
                    modifier = Modifier.size(12.dp),
                )
            }
        }
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = profile?.displayName ?: stringResource(R.string.settings_profile_loading),
                maxLines = 1,
                overflow = TextOverflow.Ellipsis,
                style = MaterialTheme.typography.titleLarge,
                fontWeight = FontWeight.SemiBold,
            )
            profile?.let {
                it.bio?.takeIf(String::isNotBlank)?.let { bio ->
                    Text(
                        text = bio,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
        }
        IconButton(
            onClick = onEdit,
            enabled = profile != null,
            modifier = Modifier.size(44.dp),
        ) {
            Icon(
                imageVector = Icons.Outlined.ChevronRight,
                contentDescription = stringResource(R.string.settings_edit_profile),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
    }
}

@Composable
internal fun SettingsToggleItem(
    icon: ImageVector,
    title: String,
    summary: String,
    checked: Boolean,
    enabled: Boolean = true,
    onCheckedChange: (Boolean) -> Unit,
    showDivider: Boolean = true,
) {
    SettingsRow(
        icon = icon,
        title = title,
        summary = summary,
        showDivider = showDivider,
        enabled = enabled,
        modifier = Modifier.toggleable(
            value = checked,
            enabled = enabled,
            role = Role.Switch,
            onValueChange = onCheckedChange,
        ),
        trailing = {
            Switch(
                checked = checked,
                onCheckedChange = null,
                modifier = Modifier.width(44.dp).wrapContentWidth(unbounded = true).scale(0.84f),
                enabled = enabled,
                colors = glassSwitchColors(),
            )
        },
    )
}

@Composable
internal fun SettingsActionItem(
    icon: ImageVector,
    title: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    summary: String? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    showDivider: Boolean = true,
    showChevron: Boolean = true,
) {
    SettingsRow(
        icon = icon,
        title = title,
        summary = summary,
        titleColor = titleColor,
        iconTint = iconTint,
        showDivider = showDivider,
        modifier = modifier.clickable(role = Role.Button, onClick = onClick),
        trailing =
        if (showChevron) {
            {
                Icon(
                    imageVector = Icons.Outlined.ChevronRight,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.65f),
                    modifier = Modifier.size(18.dp),
                )
            }
        } else {
            null
        },
    )
}

@Composable
internal fun LyricsFontSizeRow(valuePercent: Int, onValueChanged: (Int) -> Unit) {
    val title = stringResource(R.string.settings_lyrics_font_size)
    val min = AppSettings.MIN_LYRICS_FONT_SCALE_PERCENT
    val max = AppSettings.MAX_LYRICS_FONT_SCALE_PERCENT
    var percent by remember(valuePercent) { mutableIntStateOf(valuePercent) }
    val valueText = stringResource(R.string.settings_lyrics_font_size_value, percent)
    SettingsSliderRow(
        icon = Icons.Outlined.FormatSize,
        title = title,
        valueText = valueText,
        showDivider = true,
    ) {
        val labelColor = MaterialTheme.colorScheme.onSurfaceVariant
        Text(
            text = stringResource(R.string.settings_lyrics_font_size_small),
            style = MaterialTheme.typography.bodySmall,
            color = labelColor,
        )
        XySlider(
            modifier = Modifier.weight(1f).padding(horizontal = 8.dp).semantics {
                contentDescription = title
                stateDescription = valueText
            },
            value = percent.toFloat(),
            valueRange = min.toFloat()..max.toFloat(),
            steps = (max - min) / AppSettings.LYRICS_FONT_SCALE_STEP - 1,
            onValueChange = { percent = AppSettings.normalizeLyricsFontScalePercent(it.roundToInt()) },
            onValueChangeFinished = { if (percent != valuePercent) onValueChanged(percent) },
        )
        Text(
            text = stringResource(R.string.settings_lyrics_font_size_large),
            style = MaterialTheme.typography.titleLarge,
            color = labelColor,
        )
    }
}

@Composable
internal fun CacheLimitRow(valueMiB: Int, onValueChanged: (Int) -> Unit, showDivider: Boolean = true) {
    var sliderValue by remember(valueMiB) { mutableFloatStateOf(valueMiB.toFloat()) }
    SettingsSliderRow(
        icon = Icons.Outlined.Cached,
        title = stringResource(R.string.settings_cache_limit),
        valueText = stringResource(R.string.settings_cache_limit_value, sliderValue.roundToInt()),
        showDivider = showDivider,
    ) {
        XySlider(
            value = sliderValue,
            onValueChange = { sliderValue = it },
            onValueChangeFinished = { onValueChanged(sliderValue.roundToInt()) },
            valueRange = 128f..4_096f,
            steps = 30,
        )
    }
}

@Composable
private fun SettingsSliderRow(
    icon: ImageVector,
    title: String,
    valueText: String,
    showDivider: Boolean,
    slider: @Composable RowScope.() -> Unit,
) {
    SettingsRowContainer(showDivider = showDivider) {
        Column(
            modifier =
            Modifier
                .fillMaxWidth()
                .padding(start = 12.dp, end = 12.dp, top = 14.dp, bottom = 2.dp),
        ) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                SettingsIcon(icon, MaterialTheme.colorScheme.onSurfaceVariant)
                Spacer(modifier = Modifier.size(12.dp))
                Text(
                    text = title,
                    modifier = Modifier.weight(1f).padding(end = 8.dp),
                    style = MaterialTheme.typography.bodyLarge,
                )
                Text(
                    text = valueText,
                    color = MaterialTheme.colorScheme.onSurface,
                    style = MaterialTheme.typography.labelMedium.copy(fontFeatureSettings = "tnum"),
                )
            }
            Row(
                modifier = Modifier.padding(start = SettingsIconSize + 12.dp),
                verticalAlignment = Alignment.CenterVertically,
                content = slider,
            )
        }
    }
}

@Composable
internal fun SettingsHeading(text: String) {
    Text(
        text = text,
        modifier =
        Modifier.padding(
            start = 16.dp,
            end = 16.dp,
            top = 12.dp,
            bottom = 8.dp,
        ),
        color = MaterialTheme.colorScheme.onSurface,
        style = MaterialTheme.typography.titleLarge,
        fontWeight = FontWeight.SemiBold,
    )
}

@Composable
private fun SettingsRow(
    icon: ImageVector,
    title: String,
    showDivider: Boolean,
    modifier: Modifier,
    summary: String? = null,
    titleColor: Color = MaterialTheme.colorScheme.onSurface,
    iconTint: Color = MaterialTheme.colorScheme.onSurfaceVariant,
    enabled: Boolean = true,
    trailing: (@Composable () -> Unit)? = null,
) {
    SettingsRowContainer(showDivider = showDivider) {
        Row(
            modifier =
            modifier
                .fillMaxWidth()
                .heightIn(min = if (summary == null) 52.dp else 64.dp)
                .padding(horizontal = 12.dp, vertical = 12.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            SettingsIcon(
                icon = icon,
                tint = if (enabled) iconTint else MaterialTheme.colorScheme.onSurfaceVariant,
            )
            Spacer(modifier = Modifier.size(12.dp))
            Column(
                modifier = Modifier.weight(1f).padding(end = 8.dp),
                verticalArrangement = Arrangement.spacedBy(3.dp),
            ) {
                Text(
                    text = title,
                    color = if (enabled) titleColor else MaterialTheme.colorScheme.onSurfaceVariant,
                    style = MaterialTheme.typography.bodyLarge,
                )
                summary?.let {
                    Text(
                        text = it,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        style = MaterialTheme.typography.bodySmall,
                    )
                }
            }
            trailing?.invoke()
        }
    }
}

@Composable
private fun SettingsRowContainer(showDivider: Boolean, content: @Composable () -> Unit) {
    Column(modifier = Modifier.fillMaxWidth()) {
        content()
        if (showDivider) {
            HorizontalDivider(
                modifier = Modifier.padding(start = 12.dp + SettingsIconSize + 12.dp, end = 12.dp),
                thickness = 0.5.dp,
                color = MaterialTheme.xyColors.glass.edge,
            )
        }
    }
}

private val SettingsIconSize = 22.dp

@Composable
private fun SettingsIcon(icon: ImageVector, tint: Color) {
    Icon(
        imageVector = icon,
        contentDescription = null,
        tint = tint,
        modifier = Modifier.size(SettingsIconSize),
    )
}
