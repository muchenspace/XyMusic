package com.xymusic.app.core.network

import java.time.Clock
import java.time.Instant
import java.time.ZoneId
import java.util.concurrent.atomic.AtomicLong

class ServerSynchronizedClock private constructor(
    private val systemClock: Clock,
    private val offsetMillis: AtomicLong,
) : Clock() {
    constructor(systemClock: Clock = Clock.systemUTC()) : this(systemClock, AtomicLong())

    fun synchronize(serverEpochMillis: Long) {
        offsetMillis.set(Math.subtractExact(serverEpochMillis, systemClock.millis()))
    }

    fun synchronizeFromHttpDate(dateHeader: String?) {
        val normalized = dateHeader?.trim()?.takeIf { it.isNotEmpty() } ?: return
        try {
            val epochMillis =
                java.time.ZonedDateTime
                    .parse(normalized, java.time.format.DateTimeFormatter.RFC_1123_DATE_TIME)
                    .toInstant()
                    .toEpochMilli()
            synchronize(epochMillis)
        } catch (_: java.time.format.DateTimeParseException) {
            return
        } catch (_: ArithmeticException) {
            return
        }
    }

    override fun getZone(): ZoneId = systemClock.zone

    override fun withZone(zone: ZoneId): Clock = ServerSynchronizedClock(systemClock.withZone(zone), offsetMillis)

    override fun instant(): Instant = Instant.ofEpochMilli(millis())

    override fun millis(): Long = Math.addExact(systemClock.millis(), offsetMillis.get())
}
