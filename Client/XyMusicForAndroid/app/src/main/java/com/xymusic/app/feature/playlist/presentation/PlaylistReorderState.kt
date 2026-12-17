package com.xymusic.app.feature.playlist.presentation

import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.referentialEqualityPolicy
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.SnapshotStateList
import androidx.compose.runtime.toMutableStateList

@Stable
internal class PlaylistReorderState(initialEntries: List<PlaylistEntryUi> = emptyList()) {
    var entries: List<PlaylistEntryUi> by mutableStateOf(initialEntries, referentialEqualityPolicy())
        private set

    var draggedEntryId: String? by mutableStateOf(null)
        private set

    private var sourceEntries: List<PlaylistEntryUi> = initialEntries
    private var preview: SnapshotStateList<PlaylistEntryUi>? = null
    private var draggedIndex = -1

    fun sync(entries: List<PlaylistEntryUi>) {
        sourceEntries = entries
        if (draggedEntryId == null && preview == null) this.entries = entries
    }

    fun startDrag(entryId: String): Boolean {
        val index = entries.indexOfFirst { it.entryId == entryId }
        if (index < 0) return false
        draggedIndex = index
        draggedEntryId = entryId
        return true
    }

    fun move(entryId: String, direction: Int): Boolean {
        val previous = entries
        val oldIndex = if (entryId == draggedEntryId) {
            draggedIndex
        } else {
            previous.indexOfFirst { it.entryId == entryId }
        }
        val newIndex = oldIndex + direction
        if (oldIndex < 0 || direction == 0 || newIndex !in previous.indices) return false

        // SnapshotStateList.toList() publishes an immutable snapshot without copying the
        // entire playlist. Only entries crossed in this gesture change position.
        val next = preview ?: previous.toMutableStateList().also { preview = it }
        val step = if (newIndex > oldIndex) 1 else -1
        var index = oldIndex
        while (index != newIndex) {
            next[index] = previous[index + step].copy(position = previous.lastIndex - index)
            index += step
        }
        next[newIndex] = previous[oldIndex].copy(position = previous.lastIndex - newIndex)
        entries = next.toList()
        if (entryId == draggedEntryId) draggedIndex = newIndex
        return true
    }

    fun finish(): List<String>? {
        clearDrag()
        val ordered = entries
        if (ordered.size == sourceEntries.size &&
            ordered.indices.all { ordered[it].entryId == sourceEntries[it].entryId }
        ) {
            return null
        }
        return ordered.map(PlaylistEntryUi::entryId)
    }

    fun cancel() {
        clearDrag()
        entries = sourceEntries
    }

    private fun clearDrag() {
        preview = null
        draggedIndex = -1
        draggedEntryId = null
    }
}
