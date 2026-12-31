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
        if (items.isEmpty()) {
            clear(ownerUserId)
            return
        }
        val pending = arrayOfNulls<PlaybackQueueEntity>(items.size)
        val ids = HashSet<String>(items.size)
        var currentCount = 0
        for (item in items) {
            require(item.ownerUserId == ownerUserId) { "Queue item belongs to another owner" }
            require(item.itemId.isNotBlank() && item.trackId.isNotBlank()) {
                "Queue item and track IDs must not be blank"
            }
            require(ids.add(item.itemId)) { "Queue item IDs must be unique" }
            require(item.resumePositionMs >= 0 && item.enqueuedAtEpochMs >= 0) {
                "Queue timestamps and resume positions must not be negative"
            }
            require(item.position in pending.indices && pending[item.position] == null) {
                "Queue positions must be contiguous from zero"
            }
            pending[item.position] = item
            if (item.isCurrent) currentCount++
        }
        require(currentCount == 1) { "A non-empty queue must have exactly one current item" }
        val removedOrMoved = mutableListOf<PlaybackQueueEntity>()
        val updatedInPlace = mutableListOf<PlaybackQueueEntity>()
        for (previous in snapshot(ownerUserId)) {
            val item = pending.getOrNull(previous.position)
            if (item?.itemId != previous.itemId) {
                removedOrMoved += previous
            } else {
                pending[previous.position] = null
                if (item != previous) updatedInPlace += item
            }
        }
        // Free positions before inserting any moved rows. The unique owner/position
        // index would reject a direct swap, even within the same transaction.
        if (removedOrMoved.isNotEmpty()) deleteItems(removedOrMoved)
        if (updatedInPlace.isNotEmpty()) updateItems(updatedInPlace)
        val addedOrMoved = pending.filterNotNull()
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

    @Query("SELECT EXISTS (SELECT 1 FROM playback_queue WHERE owner_user_id = :ownerUserId)")
    abstract suspend fun hasItems(ownerUserId: String): Boolean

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
