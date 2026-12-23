package com.xymusic.app.feature.player.data.remote

import android.app.Application
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.xymusic.app.app.di.NetworkModule
import com.xymusic.app.core.data.media.RoomCatalogLocalDataSource
import com.xymusic.app.core.data.media.remote.ArtistReferenceDto
import com.xymusic.app.core.data.media.remote.TrackSummaryDto
import com.xymusic.app.core.database.XyMusicDatabase
import com.xymusic.app.core.network.ServerRuntimeCoordinator
import com.xymusic.app.core.security.AccessToken
import com.xymusic.app.core.security.RefreshToken
import com.xymusic.app.core.security.SessionTokens
import com.xymusic.app.core.session.ActiveSessionIdentity
import com.xymusic.app.core.session.SessionIdentityProvider
import com.xymusic.app.core.session.SessionMutationCoordinator
import com.xymusic.app.data.network.SessionRequestContext
import com.xymusic.app.feature.player.data.local.PlaybackSnapshotStore
import com.xymusic.app.feature.player.domain.PlaybackSnapshotWrite
import com.xymusic.app.feature.player.domain.SnapshotState
import com.xymusic.app.feature.player.domain.SnapshotWriteResult
import com.xymusic.app.support.InMemoryServerConfigRepository
import com.xymusic.app.support.InMemoryTokenVault
import java.time.Clock
import java.time.Instant
import java.time.ZoneOffset
import java.util.UUID
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.encodeToString
import okhttp3.HttpUrl.Companion.toHttpUrl
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34], application = Application::class)
@OptIn(ExperimentalCoroutinesApi::class)
class HttpPlaybackSnapshotRepositoryTest {
    private lateinit var db: XyMusicDatabase
    private lateinit var repository: HttpPlaybackSnapshotRepository
    private val api = RecordingApi()
    private val runtime = ServerRuntimeCoordinator()
    private var identity = ActiveSessionIdentity(UUID.randomUUID().toString(), "login", runtime.captureGeneration())

    @Before
    fun setUp() {
        val context = ApplicationProvider.getApplicationContext<Application>()
        db = Room.inMemoryDatabaseBuilder(context, XyMusicDatabase::class.java).allowMainThreadQueries().build()
        val tokens = SessionTokens(
            userId = identity.userId,
            sessionId = identity.sessionId,
            accessToken = AccessToken.from("access"),
            accessTokenExpiresAtEpochMillis = Long.MAX_VALUE,
            refreshToken = RefreshToken.from("refresh"),
            refreshTokenExpiresAtEpochMillis = Long.MAX_VALUE,
        )
        repository = HttpPlaybackSnapshotRepository(
            api = api,
            store = PlaybackSnapshotStore(context),
            catalog = RoomCatalogLocalDataSource(db.catalogDao()),
            sessions = SessionIdentityProvider { identity },
            sessionMutations = SessionMutationCoordinator(),
            servers = InMemoryServerConfigRepository.from("https://music.test/".toHttpUrl()),
            runtime = runtime,
            tokenVault = InMemoryTokenVault(tokens),
            clock = Clock.fixed(Instant.parse(OCCURRED), ZoneOffset.UTC),
            ioDispatcher = UnconfinedTestDispatcher(),
        )
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun preservesRepeatedSongsAndCachesTheirMetadataForHistory() = runTest {
        val owner = checkNotNull(repository.activeOwner())
        val result = checkNotNull(repository.latest(owner))
        assertThat(result.revision).isEqualTo(7)
        assertThat(result.currentIndex).isEqualTo(1)
        assertThat(result.tracks.map { it.trackId }).containsExactly(TRACK, TRACK)
        assertThat(result.tracks[0].queueItemId).isNotEqualTo(result.tracks[1].queueItemId)
        assertThat(result.tracks[1].title).isEqualTo("Track")
        assertThat(result.positionMs).isEqualTo(12_345L)
        assertThat(result.occurredAtEpochMillis).isEqualTo(Instant.parse(OCCURRED).toEpochMilli())
        assertThat(repository.latestRemoteEvent(owner)).isEqualTo(result.occurredAtEpochMillis)
        assertThat(repository.latestRemoteEvent(owner.copy(sessionId = "other"))).isEqualTo(0L)
        assertThat(db.catalogDao().track(TRACK)).isNotNull()
        assertThat(repository.confirm(owner, result, claim = true)).isTrue()
        repository.markHandled(owner, 7, PAUSE)
        repository.markHandled(owner, 6, "other")
        assertThat(repository.handledPauseId(owner)).isEqualTo(PAUSE)
        assertThat(repository.latest(owner)).isNull()
        assertThat(repository.handledRevision(owner.copy(sessionId = "renewed"))).isEqualTo(7)
        assertThat(repository.handledRevision(owner.copy(userId = "other"))).isEqualTo(0)
        assertThat(repository.handledRevision(owner.copy(server = "https://other.test"))).isEqualTo(0)
    }

    @Test
    fun rejectsStaleIdentityBeforeCacheOrUploadAndDropsServerSwitchResponses() = runTest {
        val owner = checkNotNull(repository.activeOwner())
        val original = identity
        api.beforeResponse = { identity = identity.copy(sessionId = "another-login") }
        assertThat(repository.latest(owner)).isNull()
        assertThat(db.catalogDao().track(TRACK)).isNull()
        assertThat(repository.publish(owner, write())).isEqualTo(SnapshotWriteResult.FAILED)
        assertThat(api.writes).isEmpty()
        identity = original
        api.beforeResponse = { runtime.beginSwitch() }
        assertThat(repository.latest(owner)).isNull()
        assertThat(db.catalogDao().track(TRACK)).isNull()
        assertThat(repository.activeOwner()).isNull()
    }

    @Test
    fun sendsServerFiltersForHandledPauseAndLocalPlayback() = runTest {
        val owner = checkNotNull(repository.activeOwner())
        repository.latest(owner)
        assertThat(api.latestFilter).isEqualTo(SnapshotFilter(null, null, null))

        repository.markLocalEvent(owner, Instant.parse(OCCURRED).toEpochMilli())
        repository.markHandled(owner, 7, PAUSE)
        assertThat(repository.latest(owner)).isNull()
        assertThat(api.latestFilter).isEqualTo(SnapshotFilter(7, OCCURRED, PAUSE))
    }

    @Test
    fun nullInvalidCompletedOrOlderSnapshotDoesNotReplaceLocalState() = runTest {
        val owner = checkNotNull(repository.activeOwner())
        val valid = checkNotNull(api.snapshot)
        for (invalid in listOf(
            null,
            valid.copy(currentIndex = 2),
            valid.copy(state = "COMPLETED"),
            valid.copy(state = "PLAYING"),
        )) {
            api.snapshot = invalid
            assertThat(repository.latest(owner)).isNull()
        }
        api.snapshot = valid
        repository.markLocalEvent(owner, Instant.parse(OCCURRED).toEpochMilli() + 1)
        assertThat(repository.latest(owner)).isNull()
        assertThat(db.catalogDao().track(TRACK)).isNull()
    }

    @Test
    fun sendsBoundOwnerAndOmitsUnchangedQueueFromJson() = runTest {
        val owner = checkNotNull(repository.activeOwner())
        assertThat(repository.publish(owner, write())).isEqualTo(SnapshotWriteResult.SAVED)
        api.conflict = true
        assertThat(repository.publish(owner, write().copy(trackIds = null)))
            .isEqualTo(SnapshotWriteResult.QUEUE_CONFLICT)
        assertThat(api.context?.identityOrNull()).isEqualTo(identity)
        assertThat(api.writes.first().trackIds).containsExactly(TRACK, TRACK)
        assertThat(api.writes.first().occurredAt).isEqualTo(OCCURRED)
        val json = NetworkModule.provideJson().encodeToString(api.writes.last())
        assertThat(json).doesNotContain("trackIds")
        assertThat(json).contains("\"currentIndex\":1")
    }

    private data class SnapshotFilter(val revision: Long?, val occurredAt: String?, val pauseId: String?)

    private class RecordingApi : PlaybackSnapshotApi {
        val writes = mutableListOf<PlaybackSnapshotWriteDto>()
        var latestFilter: SnapshotFilter? = null
        var context: SessionRequestContext? = null
        var conflict = false
        var beforeResponse: () -> Unit = {}
        var snapshot: PlaybackSnapshotDto? = PlaybackSnapshotDto(
            revision = 7,
            sourcePlatform = "WINDOWS",
            queueId = QUEUE,
            tracks = List(2) { track() },
            currentIndex = 1,
            positionMs = 12_345,
            occurredAt = OCCURRED,
            state = "PAUSED",
            pauseId = PAUSE,
        )

        override suspend fun latest(
            context: SessionRequestContext,
            afterRevision: Long?,
            afterOccurredAt: String?,
            excludePauseId: String?,
        ): Response<PlaybackSnapshotResponseDto> {
            latestFilter = SnapshotFilter(afterRevision, afterOccurredAt, excludePauseId)
            beforeResponse()
            return Response.success(PlaybackSnapshotResponseDto(snapshot))
        }

        override suspend fun confirm(
            context: SessionRequestContext,
            request: ConfirmPlaybackDto,
        ): Response<PlaybackConfirmationDto> = Response.success(
            PlaybackConfirmationDto(request.pauseId == PAUSE && request.revision == 7L && request.claim),
        )

        override suspend fun publish(
            context: SessionRequestContext,
            request: PlaybackSnapshotWriteDto,
        ): Response<Unit> {
            this.context = context
            writes += request
            return if (conflict) Response.error(409, "{}".toResponseBody()) else Response.success(Unit)
        }
    }

    private companion object {
        const val OCCURRED = "2026-12-16T10:00:00.123Z"
        const val TRACK = "11111111-1111-1111-1111-111111111111"
        const val QUEUE = "22222222-2222-2222-2222-222222222222"
        const val PAUSE = "44444444-4444-4444-4444-444444444444"

        fun write() = PlaybackSnapshotWrite(
            queueId = QUEUE,
            trackIds = listOf(TRACK, TRACK),
            currentIndex = 1,
            positionMs = 12_345,
            occurredAtEpochMillis = Instant.parse(OCCURRED).toEpochMilli(),
            state = SnapshotState.PLAYING,
            pauseId = null,
        )

        fun track() = TrackSummaryDto(
            id = TRACK,
            title = "Track",
            artists = listOf(ArtistReferenceDto("33333333-3333-3333-3333-333333333333", "Artist")),
            album = null,
            artwork = null,
            durationMs = 180_000,
            trackNumber = 1,
            discNumber = 1,
            isFavorite = false,
            publishedAt = OCCURRED,
        )
    }
}
