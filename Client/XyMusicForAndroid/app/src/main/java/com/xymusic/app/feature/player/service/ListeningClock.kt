package com.xymusic.app.feature.player.service

/** Media3 isPlaying excludes buffering and suppression. Media position and speed never enter this clock. */
internal class ListeningClock(private val now: () -> Long) {
    private var elapsed = 0L
    private var started: Long? = null

    fun reset(playing: Boolean) {
        elapsed = 0L
        started = if (playing) now() else null
    }

    fun setPlaying(playing: Boolean) {
        if (playing == (started != null)) return
        elapsed = elapsedMs()
        started = if (playing) now() else null
    }

    fun elapsedMs(): Long = elapsed + (started?.let { (now() - it).coerceAtLeast(0L) } ?: 0L)
}
