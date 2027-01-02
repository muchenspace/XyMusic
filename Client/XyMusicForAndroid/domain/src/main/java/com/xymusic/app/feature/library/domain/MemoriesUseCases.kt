package com.xymusic.app.feature.library.domain

import com.xymusic.app.core.model.media.Artwork
import com.xymusic.app.core.model.media.Track

data class JournalEntry(
    val id: String,
    val trackId: String,
    val trackTitle: String,
    val body: String,
    val positionMs: Long?,
    val version: Int,
    val createdAt: String,
    val track: Track?,
)

data class JournalPage(val items: List<JournalEntry>, val nextCursor: String?)

data class NoteWrite(val id: String, val trackId: String, val body: String, val positionMs: Long?, val version: Int)

data class ListeningDay(val date: String, val plays: Long, val listenedMs: Long)

data class MemoryTrack(val track: Track, val plays: Long, val listenedMs: Long, val at: String?)

data class ListeningRank(val id: String, val name: String, val artwork: Artwork?, val plays: Long)

data class ListeningSummary(
    val plays: Long,
    val trackCount: Int,
    val listenedMs: Long,
    val tracks: List<MemoryTrack>,
    val artists: List<ListeningRank>,
    val albums: List<ListeningRank>,
)

data class ListeningReport(
    val allTime: ListeningSummary,
    val year: ListeningSummary,
    val month: ListeningSummary,
    val days: List<ListeningDay>,
    val timeline: List<MemoryTrack>,
    val onThisDay: List<MemoryTrack>,
)

interface MemoriesRepository {
    suspend fun report(date: String, zone: String): LibraryResult<ListeningReport>

    suspend fun journal(query: String, cursor: String?): LibraryResult<JournalPage>

    suspend fun save(note: NoteWrite): LibraryResult<Unit>

    suspend fun delete(id: String, version: Int): LibraryResult<Unit>
}

class MemoriesUseCases(private val repository: MemoriesRepository) {
    suspend fun report(date: String, zone: String) = repository.report(date, zone)

    suspend fun journal(query: String, cursor: String?) = repository.journal(query.trim(), cursor)

    suspend fun save(note: NoteWrite) = repository.save(note.copy(body = note.body.trim()))

    suspend fun delete(entry: JournalEntry) = repository.delete(entry.id, entry.version)
}
