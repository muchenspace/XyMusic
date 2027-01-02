package com.xymusic.app.feature.library.presentation

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Edit
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleStartEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.xymusic.app.R
import com.xymusic.app.core.ui.component.GlassDialog
import com.xymusic.app.core.ui.component.GlassKind
import com.xymusic.app.core.ui.component.MediaArtwork
import com.xymusic.app.core.ui.component.glassSurface
import com.xymusic.app.core.ui.media.formatDuration
import com.xymusic.app.feature.library.domain.JournalEntry
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter

@Composable
internal fun MemoriesScreen(
    journal: Boolean,
    onBack: () -> Unit,
    onArtistClick: (String) -> Unit,
    onAlbumClick: (String) -> Unit,
    viewModel: MemoriesViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val draft = remember { mutableStateOf<JournalDraft?>(null) }
    var removing by remember { mutableStateOf<JournalEntry?>(null) }
    val reload: () -> Unit = { if (journal) viewModel.loadJournal() else viewModel.loadReport() }
    LifecycleStartEffect(viewModel, journal) {
        reload()
        onStopOrDispose { }
    }
    Column(Modifier.fillMaxSize(), horizontalAlignment = Alignment.CenterHorizontally) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 6.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = onBack) {
                Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.common_back))
            }
            Text(
                stringResource(if (journal) R.string.music_journal else R.string.music_memories),
                Modifier.weight(1f),
                style = MaterialTheme.typography.titleLarge,
            )
            if (journal) {
                val canWrite by viewModel.canWrite.collectAsStateWithLifecycle()
                if (canWrite) {
                    TextButton(onClick = { draft.value = viewModel.currentDraft() }) {
                        Text(stringResource(R.string.journal_now))
                    }
                }
            }
            IconButton(onClick = reload, enabled = !state.loading && !state.deleting) {
                Icon(Icons.Default.Refresh, stringResource(R.string.catalog_refresh))
            }
        }
        state.error?.let { message ->
            TextButton(onClick = reload) {
                Text(stringResource(message) + " " + stringResource(R.string.common_retry))
            }
        }
        val content = Modifier.widthIn(max = 760.dp).fillMaxSize()
        if (journal) {
            JournalList(state, viewModel, { draft.value = it }, { removing = it }, content)
        } else {
            ListeningCalendar(
                state = state,
                onDate = viewModel::selectDate,
                onPlay = viewModel::play,
                onWrite = { draft.value = it },
                onArtistClick = onArtistClick,
                onAlbumClick = onAlbumClick,
                modifier = content,
            )
        }
    }
    JournalEditorHost(draft) { saved ->
        draft.value = null
        if (saved && journal) viewModel.loadJournal()
    }
    removing?.let { note ->
        GlassDialog(
            onDismissRequest = { removing = null },
            title = stringResource(R.string.journal_delete),
            subtitle = note.trackTitle,
            actions = {
                TextButton(onClick = { removing = null }) { Text(stringResource(R.string.common_cancel)) }
                TextButton(onClick = {
                    viewModel.delete(note)
                    removing = null
                }) {
                    Text(stringResource(R.string.playlist_delete), color = MaterialTheme.colorScheme.error)
                }
            },
        ) { Text(stringResource(R.string.journal_delete_info)) }
    }
}

@Composable
private fun JournalList(
    state: MemoriesState,
    viewModel: MemoriesViewModel,
    edit: (JournalDraft) -> Unit,
    remove: (JournalEntry) -> Unit,
    modifier: Modifier,
) {
    var search by rememberSaveable { mutableStateOf(state.query) }
    LazyColumn(
        modifier = modifier,
        contentPadding = PaddingValues(16.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp),
    ) {
        item(key = "search") {
            OutlinedTextField(
                value = search,
                onValueChange = { if (it.length <= 100) search = it },
                modifier = Modifier.fillMaxWidth(),
                label = { Text(stringResource(R.string.journal_search)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { viewModel.loadJournal(search) }),
                trailingIcon = {
                    TextButton(onClick = { viewModel.loadJournal(search) }) {
                        Text(stringResource(R.string.navigation_search))
                    }
                },
            )
        }
        if (state.notes.isEmpty() && !state.loading && state.error == null) {
            item {
                val text = if (state.query.isBlank()) R.string.journal_empty else R.string.journal_no_matches
                Text(stringResource(text), Modifier.padding(vertical = 16.dp))
            }
        }
        items(state.notes, key = { it.id }, contentType = { "note" }) { note ->
            JournalCard(
                note,
                onPlay = { note.track?.let { viewModel.play(it, note.positionMs) } },
                onEdit = {
                    edit(JournalDraft(note.trackId, note.trackTitle, note.positionMs, note.body, note.version, note.id))
                },
                onDelete = { remove(note) },
            )
        }
        if (state.cursor != null) {
            item {
                TextButton(
                    onClick = { viewModel.loadJournal(more = true) },
                    enabled = !state.loading && !state.deleting,
                    modifier = Modifier.fillMaxWidth(),
                ) { Text(stringResource(R.string.journal_more)) }
            }
        }
    }
}

@Composable
internal fun JournalCard(note: JournalEntry, onPlay: () -> Unit, onEdit: () -> Unit, onDelete: () -> Unit) {
    Column(Modifier.fillMaxWidth().glassSurface(GlassKind.Group).padding(14.dp)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Row(
                Modifier.weight(1f).clickable(enabled = note.track != null, onClick = onPlay),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(10.dp),
            ) {
                val artwork = note.track?.artwork
                MediaArtwork(artwork?.url, artwork?.cacheKey, null, Modifier.size(42.dp))
                Column(Modifier.weight(1f)) {
                    Text(note.track?.title ?: note.trackTitle, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    val label = when {
                        note.track == null -> stringResource(R.string.journal_missing)
                        note.positionMs != null -> formatDuration(requireNotNull(note.positionMs))
                        else -> stringResource(R.string.player_play)
                    }
                    Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                }
            }
            IconButton(onClick = onEdit) { Icon(Icons.Outlined.Edit, stringResource(R.string.journal_edit)) }
            IconButton(onClick = onDelete) { Icon(Icons.Outlined.Delete, stringResource(R.string.playlist_delete)) }
        }
        Text(note.body, Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyLarge)
        Text(
            remember(note.createdAt) { localMemoryTime(note.createdAt) },
            style = MaterialTheme.typography.labelSmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

private val memoryTimeFormat = DateTimeFormatter.ofPattern("yyyy-MM-dd HH:mm")

internal fun localMemoryTime(value: String): String =
    Instant.parse(value).atZone(ZoneId.systemDefault()).format(memoryTimeFormat)
