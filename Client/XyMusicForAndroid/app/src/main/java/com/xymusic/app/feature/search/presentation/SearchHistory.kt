package com.xymusic.app.feature.search.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.outlined.Search
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.xymusic.app.R

@Composable
internal fun SearchHistory(
    history: List<SearchHistoryUi>,
    wideLandscape: Boolean,
    onSelect: (SearchHistoryUi) -> Unit,
    onDelete: (SearchHistoryUi) -> Unit,
    onClear: () -> Unit,
    modifier: Modifier = Modifier,
) {
    if (history.isEmpty()) return

    val horizontalPadding = if (wideLandscape) 8.dp else 20.dp
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(start = horizontalPadding, end = horizontalPadding, bottom = 32.dp),
    ) {
        item(key = "history-header") {
            SearchHistoryHeader(onClear = onClear)
        }
        items(
            items = history,
            key = { "${it.scope.name}:${it.query}" },
            contentType = { "search-history" },
        ) { item ->
            SearchHistoryRow(item = item, onSelect = onSelect, onDelete = onDelete)
        }
    }
}

@Composable
private fun SearchHistoryHeader(onClear: () -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth().padding(top = 14.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Text(
            text = stringResource(R.string.search_recent),
            modifier = Modifier.weight(1f),
            style = MaterialTheme.typography.headlineSmall,
            fontWeight = FontWeight.Bold,
        )
        TextButton(
            onClick = onClear,
            modifier = Modifier.testTag(SearchTestTags.ClearHistory),
        ) {
            Text(
                stringResource(R.string.search_clear_history),
                color = MaterialTheme.colorScheme.primary,
            )
        }
    }
}

@Composable
private fun SearchHistoryRow(
    item: SearchHistoryUi,
    onSelect: (SearchHistoryUi) -> Unit,
    onDelete: (SearchHistoryUi) -> Unit,
) {
    Row(
        modifier =
        Modifier
            .fillMaxWidth()
            .clickable(role = Role.Button) { onSelect(item) }
            .testTag(SearchTestTags.historyItem(item))
            .padding(start = 2.dp, top = 9.dp, bottom = 9.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Icon(
            imageVector = Icons.Outlined.Search,
            contentDescription = null,
            tint = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.size(20.dp),
        )
        Spacer(modifier = Modifier.width(12.dp))
        SearchHistoryText(item = item, modifier = Modifier.weight(1f))
        IconButton(onClick = { onDelete(item) }, modifier = Modifier.size(42.dp)) {
            Icon(
                imageVector = Icons.Default.Close,
                contentDescription = stringResource(R.string.search_delete_history),
                tint = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.size(18.dp),
            )
        }
    }
    HorizontalDivider(
        modifier = Modifier.padding(start = 34.dp),
        thickness = 0.5.dp,
        color = MaterialTheme.colorScheme.outlineVariant,
    )
}

@Composable
private fun SearchHistoryText(item: SearchHistoryUi, modifier: Modifier = Modifier) {
    Text(
        text = item.query,
        modifier = modifier,
        maxLines = 1,
        overflow = TextOverflow.Ellipsis,
        style = MaterialTheme.typography.bodyLarge,
    )
}
