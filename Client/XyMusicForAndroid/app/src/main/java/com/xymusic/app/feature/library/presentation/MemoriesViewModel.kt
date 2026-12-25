package com.xymusic.app.feature.library.presentation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.R
import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.domain.error.DomainError
import com.xymusic.app.feature.library.domain.JournalEntry
import com.xymusic.app.feature.library.domain.LibraryResult
import com.xymusic.app.feature.library.domain.ListeningReport
import com.xymusic.app.feature.library.domain.MemoriesUseCases
import com.xymusic.app.feature.library.domain.NoteWrite
import com.xymusic.app.feature.player.domain.PlayerResult
import com.xymusic.app.feature.player.domain.PlayerUseCases
import dagger.Lazy
import dagger.hilt.android.lifecycle.HiltViewModel
import java.time.LocalDate
import java.time.ZoneId
import java.util.UUID
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class JournalDraft(
    val trackId: String,
    val title: String,
    val positionMs: Long?,
    val body: String = "",
    val version: Int = 0,
    id: String? = null,
) {
    // A retry must reuse the same ID even if the response to the first write was lost.
    val id: String by lazy { id ?: UUID.randomUUID().toString() }
}

internal data class MemoriesState(
    val date: LocalDate = LocalDate.now(),
    val query: String = "",
    val notes: List<JournalEntry> = emptyList(),
    val cursor: String? = null,
    val report: ListeningReport? = null,
    val loading: Boolean = false,
    val deleting: Boolean = false,
    val error: Int? = null,
)

@HiltViewModel
internal class MemoriesViewModel
@Inject
constructor(
    private val memories: MemoriesUseCases,
    private val player: PlayerUseCases,
) : ViewModel() {
    private val mutable = MutableStateFlow(MemoriesState())
    val state = mutable.asStateFlow()
    val canWrite = player.state.map { it.currentItem != null }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(), player.state.value.currentItem != null)
    private var request: Job? = null
    private var playback: Job? = null

    fun currentDraft(): JournalDraft? {
        val sample = player.state.value
        val track = sample.currentItem ?: return null
        return JournalDraft(track.trackId, track.title, sample.positionMs)
    }

    fun loadJournal(query: String = state.value.query, more: Boolean = false) {
        val before = state.value
        if (before.deleting || (before.loading && query == before.query && more)) return
        val cursor = if (more) before.cursor ?: return else null
        request?.cancel()
        mutable.value = before.copy(
            query = query,
            notes = if (query == before.query) before.notes else emptyList(),
            cursor = if (query == before.query) before.cursor else null,
            loading = true,
            error = null,
        )
        request = viewModelScope.launch {
            when (val result = memories.journal(query, cursor)) {
                is LibraryResult.Success -> mutable.update {
                    it.copy(
                        notes = if (more) it.notes + result.value.items else result.value.items,
                        cursor = result.value.nextCursor,
                        loading = false,
                    )
                }
                is LibraryResult.Failure -> failed(result)
            }
        }
    }

    fun selectDate(date: LocalDate) {
        if (date != state.value.date || state.value.error != null) loadReport(date)
    }

    fun loadReport(date: LocalDate = state.value.date) {
        val before = state.value
        if (before.loading && before.date == date) return
        request?.cancel()
        val sameMonth = date.year == before.date.year && date.month == before.date.month
        mutable.update {
            val report = when {
                date == it.date -> it.report
                sameMonth -> it.report?.copy(timeline = emptyList(), onThisDay = emptyList())
                else -> null
            }
            it.copy(date = date, report = report, loading = true, error = null)
        }
        request = viewModelScope.launch {
            when (val result = memories.report(date.toString(), ZoneId.systemDefault().id)) {
                is LibraryResult.Success -> mutable.update { it.copy(report = result.value, loading = false) }
                is LibraryResult.Failure -> failed(result)
            }
        }
    }

    fun delete(note: JournalEntry) {
        if (state.value.deleting) return
        request?.cancel()
        mutable.update { it.copy(deleting = true, loading = false, error = null) }
        viewModelScope.launch {
            when (val result = memories.delete(note)) {
                is LibraryResult.Success -> {
                    mutable.update {
                        it.copy(deleting = false, notes = it.notes.filterNot { row -> row.id == note.id })
                    }
                }
                is LibraryResult.Failure -> failed(result)
            }
        }
    }

    private fun failed(result: LibraryResult.Failure) {
        mutable.update { it.copy(error = result.message(), loading = false, deleting = false) }
    }

    fun play(track: Track, positionMs: Long?) {
        playback?.cancel()
        playback = viewModelScope.launch {
            val result = player.replayTrack(track, positionMs ?: 0L)
            if (result is PlayerResult.Failure) mutable.update { it.copy(error = R.string.player_command_failed) }
        }
    }
}

@HiltViewModel
internal class JournalEditorViewModel
@Inject
constructor(
    private val memories: Lazy<MemoriesUseCases>,
    @IoDispatcher private val io: CoroutineDispatcher,
) : ViewModel() {
    suspend fun save(draft: JournalDraft, body: String, anchor: Boolean): Int? = withContext(io) {
        val note = NoteWrite(draft.id, draft.trackId, body, draft.positionMs.takeIf { anchor }, draft.version)
        (memories.get().save(note) as? LibraryResult.Failure)?.message()
    }
}

private fun LibraryResult.Failure.message() = when (error) {
    is DomainError.Conflict -> R.string.journal_conflict
    else -> R.string.memory_error
}
