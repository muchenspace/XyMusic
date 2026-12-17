package com.xymusic.app.feature.search.presentation

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.GlassSelectionTrack
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.feature.search.domain.model.SearchScope
import com.xymusic.app.ui.theme.spacing

private fun SearchScope.labelRes(): Int = when (this) {
    SearchScope.ALL -> R.string.search_scope_all
    SearchScope.TRACKS -> R.string.search_scope_tracks
    SearchScope.ARTISTS -> R.string.search_scope_artists
    SearchScope.ALBUMS -> R.string.search_scope_albums
}

@Composable
internal fun SearchScopePicker(selectedScope: SearchScope, onScopeSelected: (SearchScope) -> Unit) {
    val colors = MaterialTheme.colorScheme
    Box(
        Modifier
            .fillMaxWidth()
            .padding(horizontal = MaterialTheme.spacing.contentPadding, vertical = 4.dp)
            .glassSurface(GlassKind.Field, MaterialTheme.shapes.large)
            .padding(4.dp),
    ) {
        GlassSelectionTrack(
            selectedIndex = selectedScope.ordinal,
            count = SearchScope.entries.size,
            modifier = Modifier.matchParentSize(),
        )
        Row(Modifier.fillMaxWidth().selectableGroup()) {
            SearchScope.entries.forEach { scope ->
                val selected = scope == selectedScope
                Box(
                    modifier =
                    Modifier
                        .weight(1f)
                        .heightIn(min = 40.dp)
                        .clip(MaterialTheme.shapes.medium)
                        .testTag(SearchTestTags.scope(scope))
                        .selectable(selected = selected, role = Role.Tab) { onScopeSelected(scope) }
                        .padding(horizontal = 4.dp, vertical = 6.dp),
                    contentAlignment = Alignment.Center,
                ) {
                    Text(
                        text = stringResource(scope.labelRes()),
                        color = if (selected) colors.onSurface else colors.onSurfaceVariant,
                        style = MaterialTheme.typography.labelLarge,
                        fontWeight = if (selected) FontWeight.SemiBold else FontWeight.Medium,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis,
                    )
                }
            }
        }
    }
}
