package com.dosely.app.domain

import kotlinx.coroutines.delay
import java.time.Instant
import java.time.ZoneId

/**
 * Injectable clock and zone provider (DESIGN.md section 5). Callers read both at use time so a
 * zone change is picked up on the next call.
 */
interface TimeProvider {
    fun now(): Instant
    fun zone(): ZoneId

    /**
     * Suspends until [now] reaches [target]. It may return early (for example after [MAX_WAIT_MS], or when a test
     * clock moves or changes zone); callers re-read the clock and wait again. The default waits in bounded steps,
     * so a wall-clock jump or a device sleep delays a refresh by at most [MAX_WAIT_MS].
     */
    suspend fun awaitInstant(target: Instant) {
        val remaining = target.toEpochMilli() - now().toEpochMilli()
        if (remaining > 0) delay(minOf(remaining, MAX_WAIT_MS))
    }

    companion object {
        const val MAX_WAIT_MS = 60_000L
    }
}

object SystemTimeProvider : TimeProvider {
    override fun now(): Instant = Instant.now()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}
