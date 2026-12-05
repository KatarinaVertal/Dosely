package com.dosely.app

import com.dosely.app.domain.TimeProvider
import java.time.Instant
import java.time.ZoneId

/** Test clock: tests move [instant] and [zoneId] directly. */
class FakeTimeProvider(
    @Volatile var instant: Instant,
    @Volatile var zoneId: ZoneId = ZoneId.systemDefault(),
) : TimeProvider {
    override fun now(): Instant = instant
    override fun zone(): ZoneId = zoneId
}
