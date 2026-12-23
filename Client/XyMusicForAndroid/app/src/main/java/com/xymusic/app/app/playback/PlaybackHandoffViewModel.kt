package com.xymusic.app.app.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.domain.settings.PlaybackHandoffMode
import com.xymusic.app.feature.player.domain.PlaybackHandoffOffer
import com.xymusic.app.feature.player.domain.PlaybackSnapshotUseCases
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull

@HiltViewModel
class PlaybackHandoffViewModel
@Inject
constructor(
    private val snapshots: PlaybackSnapshotUseCases,
    private val settings: AppSettingsUseCases,
) : ViewModel() {
    private val pending = MutableStateFlow<PlaybackHandoffOffer?>(null)
    val offer = pending.asStateFlow()
    private var foreground = false
    private var generation = 0L
    private var work: Job? = null

    @OptIn(ExperimentalCoroutinesApi::class)
    fun enterForeground() {
        if (foreground) return
        foreground = true
        val request = ++generation
        val initialVersion = snapshots.localPlaybackChanges.value
        work = viewModelScope.launch {
            var checked = false
            try {
                combine(
                    settings.settings,
                    snapshots.localPlaybackChanges,
                    snapshots.canReceive,
                ) { preferences, version, idle ->
                    Triple(preferences.playbackHandoffMode, version, idle)
                }.distinctUntilChanged().mapLatest { (mode, version, idle) ->
                    // A change cancels the in-flight check. After one result or expiry
                    // stop observing settings and player samples until the next entry.
                    if (checked || version != initialVersion || !idle) return@mapLatest
                    checked = true
                    checkOnce(mode, request, initialVersion)
                }.first()
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Cloud availability must not block local playback on startup.
                if (request == generation) pending.value = null
            }
        }
    }

    private suspend fun checkOnce(mode: PlaybackHandoffMode, request: Long, initialVersion: Long) {
        val offer = snapshots.check(mode) {
            foreground && request == generation && snapshots.localPlaybackChanges.value == initialVersion
        } ?: return
        if (request != generation) return
        pending.value = offer
        try {
            withTimeoutOrNull(CAPSULE_DURATION_MS) {
                while (pending.value === offer) {
                    delay(1_000L)
                    if (!snapshots.stillAvailable(offer)) break
                }
            }
        } finally {
            pending.compareAndSet(offer, null)
        }
    }

    fun leaveForeground() {
        foreground = false
        dismiss()
    }

    fun dismiss() {
        generation++
        work?.cancel()
        work = null
        pending.value = null
    }

    fun accept(): Deferred<Boolean>? {
        val selected = pending.value ?: return null
        dismiss()
        val request = generation
        return viewModelScope.async {
            try {
                snapshots.accept(selected) { foreground && request == generation }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                false
            }
        }.also { work = it }
    }

    private companion object {
        const val CAPSULE_DURATION_MS = 8_000L
    }
}
