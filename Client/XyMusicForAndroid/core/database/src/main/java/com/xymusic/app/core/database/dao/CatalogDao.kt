package com.xymusic.app.core.database.dao

import androidx.paging.PagingSource
import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import androidx.room.Upsert
import com.xymusic.app.core.database.entity.AlbumArtistCreditEntity
import com.xymusic.app.core.database.entity.AlbumEntity
import com.xymusic.app.core.database.entity.ArtistEntity
import com.xymusic.app.core.database.entity.LyricsEntity
import com.xymusic.app.core.database.entity.TrackArtistCreditEntity
import com.xymusic.app.core.database.entity.TrackEntity
import com.xymusic.app.core.database.model.AlbumReadModel
import com.xymusic.app.core.database.model.TrackDetailReadModel
import com.xymusic.app.core.database.model.TrackSummaryReadModel
import kotlinx.coroutines.flow.Flow

@Dao
abstract class CatalogDao {
    @Upsert
    abstract suspend fun upsertArtists(artists: List<ArtistEntity>)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertArtistsIfMissing(artists: List<ArtistEntity>)

    @Update
    protected abstract suspend fun updateArtists(artists: List<ArtistEntity>)

    @Query("SELECT * FROM artists WHERE id IN (:artistIds)")
    protected abstract suspend fun artistsByIds(artistIds: List<String>): List<ArtistEntity>

    @Upsert
    abstract suspend fun upsertAlbum(album: AlbumEntity)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    protected abstract suspend fun insertAlbumsIfMissing(albums: List<AlbumEntity>)

    @Update
    protected abstract suspend fun updateAlbums(albums: List<AlbumEntity>)

    @Query("SELECT * FROM albums WHERE id IN (:albumIds)")
    protected abstract suspend fun albumsByIds(albumIds: List<String>): List<AlbumEntity>

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertAlbumCredits(credits: List<AlbumArtistCreditEntity>)

    @Query("DELETE FROM album_artist_credits WHERE album_id = :albumId")
    protected abstract suspend fun deleteAlbumCredits(albumId: String)

    @Query("DELETE FROM album_artist_credits WHERE album_id IN (:albumIds)")
    protected abstract suspend fun deleteAlbumCredits(albumIds: List<String>)

    @Upsert
    abstract suspend fun upsertTrack(track: TrackEntity)

    @Upsert
    protected abstract suspend fun upsertTracks(tracks: List<TrackEntity>)

    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertTrackCredits(credits: List<TrackArtistCreditEntity>)

    @Query("DELETE FROM track_artist_credits WHERE track_id = :trackId")
    protected abstract suspend fun deleteTrackCredits(trackId: String)

    @Query("DELETE FROM track_artist_credits WHERE track_id IN (:trackIds)")
    protected abstract suspend fun deleteTrackCredits(trackIds: List<String>)

    @Upsert
    protected abstract suspend fun upsertLyrics(lyrics: List<LyricsEntity>)

    @Query("DELETE FROM lyrics WHERE track_id = :trackId")
    protected abstract suspend fun deleteLyrics(trackId: String)

    @Transaction
    open suspend fun mergeArtistReferences(artists: List<ArtistEntity>) {
        mergeArtistsBatch(artists) { existing, incoming ->
            existing.copy(name = incoming.name, cachedAtEpochMs = incoming.cachedAtEpochMs)
        }
    }

    @Transaction
    open suspend fun mergeArtistSummaries(artists: List<ArtistEntity>) {
        mergeArtistsBatch(artists) { existing, incoming ->
            existing.copy(
                name = incoming.name,
                artwork = incoming.artwork,
                cachedAtEpochMs = incoming.cachedAtEpochMs,
            )
        }
    }

    @Transaction
    open suspend fun mergeAlbumReferences(albums: List<AlbumEntity>) {
        mergeAlbumsBatch(albums) { existing, incoming ->
            existing.copy(title = incoming.title, cachedAtEpochMs = incoming.cachedAtEpochMs)
        }
    }

    @Transaction
    open suspend fun mergeAlbumSummaries(albums: List<AlbumEntity>) {
        mergeAlbumsBatch(albums) { existing, incoming ->
            existing.copy(
                title = incoming.title,
                releaseDateEpochMs = incoming.releaseDateEpochMs,
                trackCount = incoming.trackCount,
                cover = incoming.cover,
                cachedAtEpochMs = incoming.cachedAtEpochMs,
            )
        }
    }

    private suspend fun mergeArtistsBatch(
        artists: List<ArtistEntity>,
        merge: (existing: ArtistEntity, incoming: ArtistEntity) -> ArtistEntity,
    ) {
        if (artists.isEmpty()) return
        val existingById = loadExistingArtists(artists.map(ArtistEntity::id))
        val toInsert = LinkedHashMap<String, ArtistEntity>()
        val toUpdate = LinkedHashMap<String, ArtistEntity>()
        for (incoming in artists) {
            val existing = existingById[incoming.id]
            if (existing != null) {
                val base = toUpdate[incoming.id] ?: existing
                val merged = merge(base, incoming)
                if (merged != existing) toUpdate[incoming.id] = merged
            } else {
                val pending = toInsert[incoming.id]
                toInsert[incoming.id] = if (pending != null) {
                    merge(pending, incoming).copy(detailCachedAtEpochMs = null)
                } else {
                    incoming.copy(detailCachedAtEpochMs = null)
                }
            }
        }
        if (toInsert.isNotEmpty()) insertArtistsIfMissing(toInsert.values.toList())
        if (toUpdate.isNotEmpty()) updateArtists(toUpdate.values.toList())
    }

    private suspend fun mergeAlbumsBatch(
        albums: List<AlbumEntity>,
        merge: (existing: AlbumEntity, incoming: AlbumEntity) -> AlbumEntity,
    ) {
        if (albums.isEmpty()) return
        val existingById = loadExistingAlbums(albums.map(AlbumEntity::id))
        val toInsert = LinkedHashMap<String, AlbumEntity>()
        val toUpdate = LinkedHashMap<String, AlbumEntity>()
        for (incoming in albums) {
            val existing = existingById[incoming.id]
            if (existing != null) {
                val base = toUpdate[incoming.id] ?: existing
                val merged = merge(base, incoming)
                if (merged != existing) toUpdate[incoming.id] = merged
            } else {
                val pending = toInsert[incoming.id]
                toInsert[incoming.id] = if (pending != null) {
                    merge(pending, incoming).copy(detailCachedAtEpochMs = null)
                } else {
                    incoming.copy(detailCachedAtEpochMs = null)
                }
            }
        }
        if (toInsert.isNotEmpty()) insertAlbumsIfMissing(toInsert.values.toList())
        if (toUpdate.isNotEmpty()) updateAlbums(toUpdate.values.toList())
    }

    private suspend fun loadExistingArtists(ids: List<String>): Map<String, ArtistEntity> {
        val result = HashMap<String, ArtistEntity>()
        ids.distinct().chunked(SQLITE_SAFE_QUERY_PARAMETER_COUNT).forEach { batch ->
            for (entity in artistsByIds(batch)) result[entity.id] = entity
        }
        return result
    }

    private suspend fun loadExistingAlbums(ids: List<String>): Map<String, AlbumEntity> {
        val result = HashMap<String, AlbumEntity>()
        ids.distinct().chunked(SQLITE_SAFE_QUERY_PARAMETER_COUNT).forEach { batch ->
            for (entity in albumsByIds(batch)) result[entity.id] = entity
        }
        return result
    }

    @Transaction
    open suspend fun mergeAlbumSummary(album: AlbumEntity, credits: List<AlbumArtistCreditEntity>) {
        require(credits.all { it.albumId == album.id }) { "Album credit belongs to a different album" }
        mergeAlbumSummaries(listOf(album))
        deleteAlbumCredits(album.id)
        if (credits.isNotEmpty()) insertAlbumCredits(credits)
    }

    @Transaction
    open suspend fun mergeAlbumSummaries(albums: List<AlbumEntity>, credits: List<AlbumArtistCreditEntity>) {
        if (albums.isEmpty()) {
            require(credits.isEmpty()) { "Album credits require an album" }
            return
        }
        val albumIds = albums.map(AlbumEntity::id)
        val uniqueAlbumIds = albumIds.toHashSet()
        require(uniqueAlbumIds.size == albumIds.size) { "Album IDs must be unique" }
        require(credits.all { it.albumId in uniqueAlbumIds }) { "Album credit belongs to another batch" }
        require(credits.map { Triple(it.albumId, it.artistId, it.role) }.distinct().size == credits.size) {
            "Album credits must be unique"
        }
        mergeAlbumSummaries(albums)
        albumIds.chunked(SQLITE_SAFE_QUERY_PARAMETER_COUNT).forEach { ids -> deleteAlbumCredits(ids) }
        if (credits.isNotEmpty()) insertAlbumCredits(credits)
    }

    @Transaction
    open suspend fun replaceArtist(artist: ArtistEntity) {
        upsertArtists(
            listOf(
                artist.copy(
                    detailCachedAtEpochMs = artist.detailCachedAtEpochMs ?: artist.cachedAtEpochMs,
                ),
            ),
        )
    }

    @Transaction
    open suspend fun replaceAlbum(album: AlbumEntity, credits: List<AlbumArtistCreditEntity>) {
        require(credits.all { it.albumId == album.id }) { "Album credit belongs to a different album" }
        upsertAlbum(
            album.copy(
                detailCachedAtEpochMs = album.detailCachedAtEpochMs ?: album.cachedAtEpochMs,
            ),
        )
        deleteAlbumCredits(album.id)
        if (credits.isNotEmpty()) insertAlbumCredits(credits)
    }

    @Transaction
    open suspend fun replaceTrackMetadata(track: TrackEntity, credits: List<TrackArtistCreditEntity>) {
        require(credits.all { it.trackId == track.id }) { "Track credit belongs to a different track" }
        upsertTrack(track)
        deleteTrackCredits(track.id)
        if (credits.isNotEmpty()) insertTrackCredits(credits)
    }

    @Transaction
    open suspend fun replaceTrackMetadata(tracks: List<TrackEntity>, credits: List<TrackArtistCreditEntity>) {
        if (tracks.isEmpty()) {
            require(credits.isEmpty()) { "Track credits require a track" }
            return
        }
        val trackIds = tracks.map(TrackEntity::id)
        val uniqueTrackIds = trackIds.toHashSet()
        require(uniqueTrackIds.size == trackIds.size) { "Track IDs must be unique" }
        require(credits.all { it.trackId in uniqueTrackIds }) { "Track credit belongs to another batch" }
        require(credits.map { Triple(it.trackId, it.artistId, it.role) }.distinct().size == credits.size) {
            "Track credits must be unique"
        }
        upsertTracks(tracks)
        trackIds.chunked(SQLITE_SAFE_QUERY_PARAMETER_COUNT).forEach { ids -> deleteTrackCredits(ids) }
        if (credits.isNotEmpty()) insertTrackCredits(credits)
    }

    @Transaction
    open suspend fun replaceLyrics(trackId: String, lyrics: List<LyricsEntity>) {
        require(lyrics.all { it.trackId == trackId }) { "Lyrics belong to a different track" }
        deleteLyrics(trackId)
        if (lyrics.isNotEmpty()) upsertLyrics(lyrics)
    }

    @Query("SELECT * FROM artists WHERE id = :artistId")
    abstract suspend fun artist(artistId: String): ArtistEntity?

    @Query("SELECT * FROM artists WHERE id = :artistId")
    abstract fun observeArtist(artistId: String): Flow<ArtistEntity?>

    @Query("SELECT * FROM albums WHERE id = :albumId")
    abstract suspend fun album(albumId: String): AlbumEntity?

    @Transaction
    @Query("SELECT * FROM albums WHERE id = :albumId")
    abstract fun observeAlbum(albumId: String): Flow<AlbumReadModel?>

    @Query("SELECT * FROM tracks WHERE id = :trackId")
    abstract suspend fun track(trackId: String): TrackEntity?

    @Transaction
    @Query("SELECT * FROM tracks WHERE id IN (:trackIds)")
    abstract suspend fun tracks(trackIds: List<String>): List<TrackSummaryReadModel>

    @Transaction
    @Query(
        """
        SELECT * FROM tracks
        WHERE album_id = :albumId
        ORDER BY disc_number ASC, COALESCE(track_number, 2147483647) ASC, title ASC, id ASC
        """,
    )
    abstract suspend fun tracksForAlbum(albumId: String): List<TrackSummaryReadModel>

    @Transaction
    open suspend fun tracksInBatches(trackIds: List<String>): List<TrackSummaryReadModel> {
        if (trackIds.isEmpty()) return emptyList()
        return trackIds
            .distinct()
            .chunked(SQLITE_SAFE_QUERY_PARAMETER_COUNT)
            .flatMap { batch -> tracks(batch) }
    }

    @Transaction
    @Query("SELECT * FROM tracks WHERE id = :trackId")
    abstract fun observeTrack(trackId: String): Flow<TrackDetailReadModel?>

    @Query("SELECT * FROM lyrics WHERE track_id = :trackId ORDER BY is_default DESC, language, format")
    abstract fun observeLyrics(trackId: String): Flow<List<LyricsEntity>>

    @Query(
        """
        SELECT artists.* FROM artists
        INNER JOIN track_artist_credits ON artists.id = track_artist_credits.artist_id
        WHERE track_artist_credits.track_id = :trackId
        ORDER BY track_artist_credits.sort_order
        """,
    )
    abstract suspend fun artistsForTrack(trackId: String): List<ArtistEntity>

    @Query(
        """
        SELECT artists.* FROM artists
        INNER JOIN album_artist_credits ON artists.id = album_artist_credits.artist_id
        WHERE album_artist_credits.album_id = :albumId
        ORDER BY album_artist_credits.sort_order
        """,
    )
    abstract suspend fun artistsForAlbum(albumId: String): List<ArtistEntity>

    @Transaction
    @Query(
        """
        SELECT tracks.* FROM tracks
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = tracks.id
            AND remote_key.item_type = 'TRACK'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        """,
    )
    abstract fun pagedTracks(collectionKey: String): PagingSource<Int, TrackSummaryReadModel>

    @Transaction
    @Query(
        """
        SELECT artists.* FROM artists
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = artists.id
            AND remote_key.item_type = 'ARTIST'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        """,
    )
    abstract fun pagedArtists(collectionKey: String): PagingSource<Int, ArtistEntity>

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = albums.id
            AND remote_key.item_type = 'ALBUM'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        """,
    )
    abstract fun pagedAlbums(collectionKey: String): PagingSource<Int, AlbumReadModel>

    @Transaction
    @Query(
        """
        SELECT tracks.* FROM tracks
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = tracks.id
            AND remote_key.item_type = 'TRACK'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        LIMIT 5
        """,
    )
    abstract fun observeSearchTrackOverview(collectionKey: String): Flow<List<TrackSummaryReadModel>>

    @Transaction
    @Query(
        """
        SELECT artists.* FROM artists
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = artists.id
            AND remote_key.item_type = 'ARTIST'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        LIMIT 5
        """,
    )
    abstract fun observeSearchArtistOverview(collectionKey: String): Flow<List<ArtistEntity>>

    @Transaction
    @Query(
        """
        SELECT albums.* FROM albums
        INNER JOIN catalog_remote_keys AS remote_key
            ON remote_key.item_id = albums.id
            AND remote_key.item_type = 'ALBUM'
        WHERE remote_key.collection_key = :collectionKey
        ORDER BY remote_key.position ASC
        LIMIT 5
        """,
    )
    abstract fun observeSearchAlbumOverview(collectionKey: String): Flow<List<AlbumReadModel>>

    private companion object {
        const val SQLITE_SAFE_QUERY_PARAMETER_COUNT = 900
    }
}
