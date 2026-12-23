package com.xymusic.app.feature.player.data.controller

import android.os.Bundle
import android.os.SystemClock
import androidx.media3.session.MediaController
import androidx.media3.session.SessionResult
import com.xymusic.app.feature.player.adapter.media3.PlaybackSessionCommands
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch

/** Projects the service deadline to the minute label on the controller thread. */
internal class ControllerSleepTimer(
    private val scope: CoroutineScope,
    private val nowMs: () -> Long = SystemClock::elapsedRealtime,
    private val publish: (Long?) -> Unit,
) {
    private var refreshJob: Job? = null
    private var ticker: Job? = null
    private var deadlineMs: Long? = null

    fun refresh(controller: MediaController) {
        clear()
        if (!controller.isSessionCommandAvailable(PlaybackSessionCommands.GET_SLEEP_TIMER)) return
        refreshJob = scope.launch {
            val result = try {
                controller.sendCustomCommand(PlaybackSessionCommands.GET_SLEEP_TIMER, Bundle.EMPTY).awaitFuture()
            } catch (failure: CancellationException) {
                throw failure
            } catch (_: Exception) {
                return@launch
            }
            refreshJob = null
            if (result.resultCode == SessionResult.RESULT_SUCCESS) {
                update(PlaybackSessionCommands.sleepTimerDeadline(result.extras))
            }
        }
    }

    fun update(deadline: Long?) {
        // A service broadcast supersedes a pending GET, even when the timer was cleared.
        refreshJob?.cancel()
        refreshJob = null
        if (deadline == deadlineMs && ticker?.isActive == true) return
        ticker?.cancel()
        deadlineMs = deadline
        if (deadline == null) {
            ticker = null
            publish(null)
            return
        }
        ticker = scope.launch {
            while (isActive) {
                val remaining = remainingSleepTimerMs(deadline, nowMs()) ?: break
                publish(quantizeSleepTimerRemainingMs(remaining))
                delay(nextSleepTimerLabelDelayMs(remaining))
            }
            deadlineMs = null
            publish(null)
        }
    }

    fun clear() = update(null)
}

internal fun remainingSleepTimerMs(deadlineElapsedRealtimeMs: Long?, nowElapsedRealtimeMs: Long): Long? =
    deadlineElapsedRealtimeMs
        ?.takeIf { it > nowElapsedRealtimeMs }
        ?.minus(nowElapsedRealtimeMs)

/**
 * Rounds up to the next whole minute. The sleep timer label renders
 * `(remaining + 59_999) / 60_000` minutes, so quantizing upward keeps the
 * displayed value identical while collapsing 1 Hz emissions into 1/min.
 */
internal fun quantizeSleepTimerRemainingMs(remainingMs: Long): Long {
    if (remainingMs <= 0L) return 0L
    val minutes = (remainingMs - 1L) / SLEEP_TIMER_MINUTE_MS + 1L
    return minutes * SLEEP_TIMER_MINUTE_MS
}

private const val SLEEP_TIMER_MINUTE_MS = 60_000L

internal fun nextSleepTimerLabelDelayMs(remainingMs: Long): Long = (remainingMs - 1L) % SLEEP_TIMER_MINUTE_MS + 1L
