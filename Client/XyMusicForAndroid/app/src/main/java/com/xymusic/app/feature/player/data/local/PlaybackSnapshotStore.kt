package com.xymusic.app.feature.player.data.local

import android.content.Context
import androidx.core.content.edit
import com.xymusic.app.feature.player.domain.SnapshotOwner
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import javax.inject.Singleton

/** A login renewal preserves the cursor, while changing server or account selects a different one. */
@Singleton
class PlaybackSnapshotStore
@Inject
constructor(@ApplicationContext context: Context) {
    private val preferences = context.getSharedPreferences("xy_music_playback_snapshots", Context.MODE_PRIVATE)

    fun lastLocalEvent(owner: SnapshotOwner): Long = preferences.getLong(owner.key("local"), 0)

    fun handledRevision(owner: SnapshotOwner): Long = preferences.getLong(owner.key("handled"), 0)

    fun markLocalEvent(owner: SnapshotOwner, timestamp: Long) = advance(owner.key("local"), timestamp)

    fun markHandled(owner: SnapshotOwner, revision: Long) = advance(owner.key("handled"), revision)

    @Synchronized
    private fun advance(key: String, value: Long) {
        if (value > preferences.getLong(key, 0)) {
            preferences.edit { putLong(key, value) }
        }
    }

    private fun SnapshotOwner.key(field: String) = "$server|$userId|$field"
}
