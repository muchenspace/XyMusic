package com.xymusic.app.feature.settings.presentation

import androidx.annotation.StringRes
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.outlined.Logout
import androidx.compose.material.icons.outlined.AccountCircle
import androidx.compose.material.icons.outlined.MusicNote
import androidx.compose.material.icons.outlined.Wifi
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.TabIndicator
import com.xymusic.app.ui.theme.spacing

internal enum class SettingsPage(@StringRes val titleRes: Int, @StringRes val summaryRes: Int, val icon: ImageVector) {
    Profile(
        titleRes = R.string.settings_profile,
        summaryRes = R.string.settings_profile_summary,
        icon = Icons.Outlined.AccountCircle,
    ),
    Server(
        titleRes = R.string.settings_server,
        summaryRes = R.string.settings_server_summary,
        icon = Icons.Outlined.Wifi,
    ),
    Playback(
        titleRes = R.string.settings_playback,
        summaryRes = R.string.settings_playback_summary,
        icon = Icons.Outlined.MusicNote,
    ),
    Account(
        titleRes = R.string.settings_account,
        summaryRes = R.string.settings_account_summary,
        icon = Icons.AutoMirrored.Outlined.Logout,
    ),
}

internal object SettingsTestTags {
    const val Root = "settings_root"
    const val LandscapeLeft = "settings_landscape_left"
    const val LandscapeRight = "settings_landscape_right"

    fun page(page: SettingsPage): String = "settings_page_${page.name.lowercase()}"
}

@Composable
internal fun SettingsRootContent(onPageSelected: (SettingsPage) -> Unit, modifier: Modifier = Modifier) {
    SettingsGroup(modifier = modifier.testTag(SettingsTestTags.Root)) {
        SettingsPage.entries.forEachIndexed { index, page ->
            item(key = page.name) {
                SettingsActionItem(
                    icon = page.icon,
                    title = stringResource(page.titleRes),
                    summary = stringResource(page.summaryRes),
                    showDivider = index != SettingsPage.entries.lastIndex,
                    onClick = { onPageSelected(page) },
                    modifier = Modifier.testTag(SettingsTestTags.page(page)),
                )
            }
        }
    }
}

@Composable
internal fun SettingsLandscapeNavigation(
    selectedPage: SettingsPage,
    onPageSelected: (SettingsPage) -> Unit,
    modifier: Modifier = Modifier,
    compact: Boolean = false,
) {
    val spacing = MaterialTheme.spacing
    Box(
        modifier = modifier
            .padding(vertical = if (compact) spacing.extraSmall else spacing.small)
            .testTag(SettingsTestTags.LandscapeLeft)
            .verticalScroll(rememberScrollState())
            .padding(spacing.groupInset),
    ) {
        TabIndicator(
            selectedIndex = selectedPage.ordinal,
            count = SettingsPage.entries.size,
            modifier = Modifier.matchParentSize(),
            vertical = true,
        )
        Column(Modifier.fillMaxWidth().selectableGroup()) {
            SettingsPage.entries.forEach { page ->
                val selected = page == selectedPage
                val colors = MaterialTheme.colorScheme
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(if (compact) 48.dp else 56.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .testTag(SettingsTestTags.page(page))
                        .selectable(
                            selected = selected,
                            onClick = { onPageSelected(page) },
                            role = Role.Tab,
                        )
                        .padding(horizontal = spacing.compact),
                    horizontalArrangement = Arrangement.spacedBy(spacing.controlGap),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Icon(
                        imageVector = page.icon,
                        contentDescription = null,
                        tint = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        modifier = Modifier.size(20.dp),
                    )
                    Text(
                        text = stringResource(page.titleRes),
                        color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.bodyLarge,
                        fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
