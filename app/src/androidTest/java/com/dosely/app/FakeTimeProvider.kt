package com.dosely.app

import com.dosely.app.domain.TimeProvider
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import java.time.Instant
import java.time.ZoneId

/**
 * Test clock: tests move [instant] and [zoneId] directly. [awaitInstant] wakes on every move or zone change instead
 * of waiting in real time, so a screen waiting for midnight re-evaluates as soon as a test advances the clock.
 */
class FakeTimeProvider(
    instant: Instant,
    zoneId: ZoneId = ZoneId.systemDefault(),
) : TimeProvider {
    private val state = MutableStateFlow(instant to zoneId)

    var instant: Instant
        get() = state.value.first
        set(value) = state.update { value to it.second }

    var zoneId: ZoneId
        get() = state.value.second
        set(value) = state.update { it.first to value }

    override fun now(): Instant = instant
    override fun zone(): ZoneId = zoneId

    override suspend fun awaitInstant(target: Instant) {
        val start = state.value
        if (!start.first.isBefore(target)) return
        state.first { it != start }
    }
}
