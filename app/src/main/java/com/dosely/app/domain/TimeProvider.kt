package com.dosely.app.domain

import java.time.Instant
import java.time.ZoneId

/**
 * Injectable clock and zone provider (DESIGN.md section 5). Callers read both at use time so a
 * zone change is picked up on the next call.
 */
interface TimeProvider {
    fun now(): Instant
    fun zone(): ZoneId
}

object SystemTimeProvider : TimeProvider {
    override fun now(): Instant = Instant.now()
    override fun zone(): ZoneId = ZoneId.systemDefault()
}
