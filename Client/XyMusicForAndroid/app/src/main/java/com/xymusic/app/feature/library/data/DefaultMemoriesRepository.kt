package com.xymusic.app.feature.library.data

import androidx.room.withTransaction
import com.xymusic.app.core.common.IoDispatcher
import com.xymusic.app.core.data.media.CatalogLocalDataSource
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.core.data.media.toDomain
import com.xymusic.app.core.data.media.toDomainArtwork
import com.xymusic.app.core.data.media.toDomainTrack
import com.xymusic.app.core.database.XyMusicDatabase
import com.xymusic.app.core.model.media.Track
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.session.SessionMutationCoordinator
import com.xymusic.app.data.network.ProblemResponseParser
import com.xymusic.app.domain.session.AppSessionProvider
import com.xymusic.app.feature.library.data.remote.LibraryProtocolException
import com.xymusic.app.feature.library.data.remote.LibraryRemoteException
import com.xymusic.app.feature.library.data.remote.ListeningRankDto
import com.xymusic.app.feature.library.data.remote.ListeningSummaryDto
import com.xymusic.app.feature.library.data.remote.MemoriesApi
import com.xymusic.app.feature.library.data.remote.MemoryTrackDto
import com.xymusic.app.feature.library.data.remote.NoteWriteDto
import com.xymusic.app.feature.library.domain.JournalEntry
import com.xymusic.app.feature.library.domain.JournalPage
import com.xymusic.app.feature.library.domain.LibraryResult
import com.xymusic.app.feature.library.domain.ListeningDay
import com.xymusic.app.feature.library.domain.ListeningRank
import com.xymusic.app.feature.library.domain.ListeningReport
import com.xymusic.app.feature.library.domain.ListeningSummary
import com.xymusic.app.feature.library.domain.MemoriesRepository
import com.xymusic.app.feature.library.domain.MemoryTrack
import com.xymusic.app.feature.library.domain.NoteWrite
import java.time.Clock
import javax.inject.Inject
import kotlinx.coroutines.CoroutineDispatcher
import retrofit2.Response

class DefaultMemoriesRepository
@Inject
constructor(
    private val api: MemoriesApi,
    private val parser: ProblemResponseParser,
    private val catalog: CatalogLocalDataSource,
    private val database: XyMusicDatabase,
    private val clock: Clock,
    session: AppSessionProvider,
    coordinator: SessionMutationCoordinator,
    server: ServerRuntimeCoordinator,
    @IoDispatcher dispatcher: CoroutineDispatcher,
) : MemoriesRepository {
    private val context = LibraryRepositoryExecutionContext(session, coordinator, server, dispatcher)

    override suspend fun journal(query: String, cursor: String?) = request {
        val page = api.journal(query, cursor).requiredBody()
        val items = page.items.map {
            JournalEntry(
                it.id,
                it.trackId,
                it.trackTitle,
                it.body,
                it.positionMs,
                it.version,
                it.createdAt,
                it.track?.let(::resolve),
            )
        }
        JournalPage(items, page.nextCursor)
    }

    override suspend fun report(date: String, zone: String) = request {
        val data = api.report(date, zone).requiredBody()
        ListeningReport(
            summary(data.allTime),
            summary(data.year),
            summary(data.month),
            data.days.map { ListeningDay(it.date, it.plays, it.listenedMs) },
            data.timeline.map(::row),
            data.onThisDay.map(::row),
        )
    }

    override suspend fun save(note: NoteWrite) = request {
        api.save(note.id, NoteWriteDto(note.trackId, note.body, note.positionMs, note.version)).checkSuccess()
    }

    override suspend fun delete(id: String, version: Int) = request { api.delete(id, version).checkSuccess() }

    private suspend fun <T> request(block: suspend MemoryTracks.() -> T) = context.ioCall {
        val generation = context.captureServerGeneration()
        val owner = context.requireOwner()
        val tracks = MemoryTracks()
        val result = tracks.block()
        context.withActiveOwner(owner, generation) {
            if (tracks.summaries.isNotEmpty()) {
                database.withTransaction {
                    val cached = database.catalogDao().tracksInBatches(tracks.summaries.keys.toList())
                    val changed = tracks.changesSince(cached.map { it.toDomain() })
                    if (changed.isNotEmpty()) catalog.mergeTrackSummaries(changed, clock.millis())
                }
            }
        }
        LibraryResult.Success(result)
    }

    private fun <T> Response<T>.requiredBody(): T {
        checkSuccess()
        return body() ?: throw LibraryProtocolException("Missing music memories")
    }

    private fun Response<*>.checkSuccess() {
        if (isSuccessful) return
        throw LibraryRemoteException(
            parser.parse(
                status = code(),
                body = errorBody()?.string(),
                traceId = headers()["X-Trace-Id"],
                retryAfterSeconds = headers()["Retry-After"]?.toLongOrNull(),
            ),
        )
    }
}

/** One response can reference a song in three rankings, the timeline and prior years. */
internal class MemoryTracks {
    val summaries = mutableMapOf<String, TrackSummaryDto>()
    private val songs = mutableMapOf<String, Track>()

    fun resolve(dto: TrackSummaryDto): Track = songs.getOrPut(dto.id) {
        summaries[dto.id] = dto
        dto.toDomainTrack()
    }

    fun changesSince(cached: List<Track>): List<TrackSummaryDto> {
        val existing = cached.associateBy(Track::id)
        return summaries.values.filter { songs[it.id] != existing[it.id] }
    }

    fun row(dto: MemoryTrackDto) = MemoryTrack(resolve(dto.track), dto.plays, dto.listenedMs, dto.at)

    fun summary(dto: ListeningSummaryDto) = ListeningSummary(
        dto.plays,
        dto.trackCount,
        dto.listenedMs,
        dto.tracks.map(::row),
        ranks(dto.artists) { artist, plays ->
            ListeningRank(artist.id, artist.name, artist.artwork.toDomainArtwork(), plays)
        },
        ranks(dto.albums) { album, plays ->
            ListeningRank(album.id, album.title, album.cover.toDomainArtwork(), plays)
        },
    )

    private inline fun <T> ranks(
        rows: List<ListeningRankDto<T>>,
        map: (T, Long) -> ListeningRank,
    ): List<ListeningRank> {
        val ids = HashSet<String>(rows.size)
        return rows.map { row ->
            val rank = map(row.item, row.plays)
            if (rank.id.isBlank() || rank.name.isBlank() || rank.plays < 0 || !ids.add(rank.id)) {
                throw LibraryProtocolException("Invalid listening rank")
            }
            rank
        }
    }
}
