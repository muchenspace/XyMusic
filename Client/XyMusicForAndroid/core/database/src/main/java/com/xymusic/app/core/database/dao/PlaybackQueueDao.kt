package com.xymusic.app.core.database.dao

import androidx.room.ColumnInfo
import androidx.room.Dao
import androidx.room.Delete
import androidx.room.Embedded
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Update
import com.xymusic.app.core.database.entity.PlaybackQueueEntity
import kotlinx.coroutines.flow.Flow

data class PlaybackQueueItemWithAlbum(
    @Embedded val entity: PlaybackQueueEntity,
    @ColumnInfo(name = "album_id") val albumId: String?,
)

@Dao
abstract class PlaybackQueueDao {
    @Insert(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun insertItems(items: List<PlaybackQueueEntity>)

    @Delete
    protected abstract suspend fun deleteItems(items: List<PlaybackQueueEntity>)

    @Update(onConflict = OnConflictStrategy.ABORT)
    protected abstract suspend fun updateItems(items: List<PlaybackQueueEntity>)

    @Query("DELETE FROM playback_queue WHERE owner_user_id = :ownerUserId")
    abstract suspend fun clear(ownerUserId: String): Int

    @Transaction
    open suspend fun replace(ownerUserId: String, items: List<PlaybackQueueEntity>) {
        require(ownerUserId.isNotBlank()) { "Queue owner must not be blank" }
        require(items.all { it.ownerUserId == ownerUserId }) { "Queue item belongs to another owner" }
        require(items.map { it.itemId }.distinct().size == items.size) {
            "Queue item IDs must be unique"
        }
        require(items.all { it.itemId.isNotBlank() && it.trackId.isNotBlank() }) {
            "Queue item and track IDs must not be blank"
        }
        require(items.all { it.resumePositionMs >= 0 && it.enqueuedAtEpochMs >= 0 }) {
            "Queue timestamps and resume positions must not be negative"
        }
        items.sortedBy(PlaybackQueueEntity::position).forEachIndexed { index, item ->
            require(item.position == index) { "Queue positions must be contiguous from zero" }
        }
        require(items.isEmpty() || items.count(PlaybackQueueEntity::isCurrent) == 1) {
            "A non-empty queue must have exactly one current item"
        }
        if (items.isEmpty()) {
            clear(ownerUserId)
            return
        }
        val existing = snapshot(ownerUserId).associateBy(PlaybackQueueEntity::itemId)
        val requested = items.associateBy(PlaybackQueueEntity::itemId)
        val removedOrMoved = existing.values.filter { previous ->
            requested[previous.itemId]?.position != previous.position
        }
        val addedOrMoved = items.filter { item -> existing[item.itemId]?.position != item.position }
        val updatedInPlace = items.filter { item ->
            val previous = existing[item.itemId]
            previous != null && previous.position == item.position && previous != item
        }
        // Free positions before inserting any moved rows. The unique owner/position
        // index would reject a direct swap, even within the same transaction.
        if (removedOrMoved.isNotEmpty()) deleteItems(removedOrMoved)
        if (updatedInPlace.isNotEmpty()) updateItems(updatedInPlace)
        if (addedOrMoved.isNotEmpty()) insertItems(addedOrMoved)
    }

    @Query("SELECT * FROM playback_queue WHERE owner_user_id = :ownerUserId ORDER BY position, item_id")
    abstract fun observe(ownerUserId: String): Flow<List<PlaybackQueueEntity>>

    @Query(
        """
        SELECT playback_queue.*, tracks.album_id AS album_id
        FROM playback_queue
        LEFT JOIN tracks ON tracks.id = playback_queue.track_id
        WHERE playback_queue.owner_user_id = :ownerUserId
        ORDER BY playback_queue.position, playback_queue.item_id
        """,
    )
    abstract fun observeWithAlbum(ownerUserId: String): Flow<List<PlaybackQueueItemWithAlbum>>

    @Query("SELECT * FROM playback_queue WHERE owner_user_id = :ownerUserId ORDER BY position, item_id")
    abstract suspend fun snapshot(ownerUserId: String): List<PlaybackQueueEntity>

    @Query("SELECT * FROM playback_queue WHERE owner_user_id = :ownerUserId AND is_current = 1 LIMIT 1")
    abstract suspend fun current(ownerUserId: String): PlaybackQueueEntity?

    @Query(
        """
        UPDATE playback_queue
        SET resume_position_ms = :resumePositionMs
        WHERE owner_user_id = :ownerUserId AND item_id = :itemId
          AND resume_position_ms <> :resumePositionMs
        """,
    )
    protected abstract suspend fun updateResumePositionIfPresent(
        ownerUserId: String,
        itemId: String,
        resumePositionMs: Long,
    ): Int

    @Query("SELECT EXISTS (SELECT 1 FROM playback_queue WHERE owner_user_id = :ownerUserId AND item_id = :itemId)")
    protected abstract suspend fun hasItem(ownerUserId: String, itemId: String): Boolean

    @Transaction
    open suspend fun updateResumePosition(ownerUserId: String, itemId: String, resumePositionMs: Long) {
        require(ownerUserId.isNotBlank() && itemId.isNotBlank()) {
            "Queue owner and item IDs must not be blank"
        }
        require(resumePositionMs >= 0) { "Resume position must not be negative" }
        check(
            updateResumePositionIfPresent(
                ownerUserId = ownerUserId,
                itemId = itemId,
                resumePositionMs = resumePositionMs,
            ) == 1 ||
                hasItem(ownerUserId, itemId),
        ) {
            "Queue item does not exist for the requested owner"
        }
    }

    @Query(
        "UPDATE playback_queue SET is_current = 0 " +
            "WHERE owner_user_id = :ownerUserId AND is_current = 1 AND item_id <> :itemId",
    )
    protected abstract suspend fun clearOtherCurrent(ownerUserId: String, itemId: String): Int

    @Query(
        """
        UPDATE playback_queue
        SET is_current = 1,
            resume_position_ms = :resumePositionMs
        WHERE owner_user_id = :ownerUserId AND item_id = :itemId
          AND (is_current = 0 OR resume_position_ms <> :resumePositionMs)
        """,
    )
    protected abstract suspend fun setCurrentIfPresent(
        ownerUserId: String,
        itemId: String,
        resumePositionMs: Long,
    ): Int

    @Transaction
    open suspend fun setCurrent(ownerUserId: String, itemId: String, resumePositionMs: Long) {
        require(ownerUserId.isNotBlank() && itemId.isNotBlank()) {
            "Queue owner and item IDs must not be blank"
        }
        require(resumePositionMs >= 0) { "Resume position must not be negative" }
        clearOtherCurrent(ownerUserId, itemId)
        check(
            setCurrentIfPresent(
                ownerUserId = ownerUserId,
                itemId = itemId,
                resumePositionMs = resumePositionMs,
            ) == 1 ||
                current(ownerUserId)?.itemId == itemId,
        ) {
            "Queue item does not exist for the requested owner"
        }
    }
}
