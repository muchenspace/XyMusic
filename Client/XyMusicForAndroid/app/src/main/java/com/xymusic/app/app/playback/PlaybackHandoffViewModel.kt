package com.xymusic.app.app.playback

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.xymusic.app.domain.settings.AppSettingsUseCases
import com.xymusic.app.feature.player.domain.PlaybackHandoffOffer
import com.xymusic.app.feature.player.domain.PlaybackSnapshotUseCases
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.launch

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

    fun enterForeground() {
        if (foreground) return
        foreground = true
        val request = ++generation
        val initialVersion = snapshots.localPlaybackChanges.value
        work = viewModelScope.launch {
            var checked = false
            try {
                combine(settings.settings, snapshots.localPlaybackChanges) { preferences, version ->
                    preferences.playbackHandoffMode to version
                }.distinctUntilChanged().collectLatest { (mode, version) ->
                    // A local command or preference change cancels this check until the next foreground entry.
                    if (checked || version != initialVersion) {
                        pending.value = null
                        return@collectLatest
                    }
                    checked = true
                    val offer = snapshots.check(mode) {
                        foreground && request == generation && snapshots.localPlaybackChanges.value == initialVersion
                    } ?: return@collectLatest
                    if (request != generation) return@collectLatest
                    pending.value = offer
                    delay(CAPSULE_DURATION_MS)
                    pending.compareAndSet(offer, null)
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: Exception) {
                // Cloud availability must not block local playback on startup.
                if (request == generation) pending.value = null
            }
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
