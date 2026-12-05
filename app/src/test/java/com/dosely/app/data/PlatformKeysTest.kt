package com.dosely.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Test

/** Stable Android identities recorded in pending_platform_cancellations (DESIGN.md section 4.2). */
class PlatformKeysTest {

    @Test
    fun alarmKeysAreDistinctPerDoseAndRevisionAndRoundTrip() {
        val key = PlatformKeys.alarm(42, 7)
        assertEquals(42L to 7L, PlatformKeys.parseAlarm(key))
        assertNotEquals(key, PlatformKeys.alarm(42, 8))
        assertNotEquals(key, PlatformKeys.alarm(427, 7))
        assertEquals(Long.MAX_VALUE to 1L, PlatformKeys.parseAlarm(PlatformKeys.alarm(Long.MAX_VALUE, 1)))
    }

    @Test
    fun notificationKeysAreDistinctPerKindAndNotParsedAsAlarms() {
        assertNotEquals(PlatformKeys.doseNotification(5), PlatformKeys.stockNotification(5))
        assertNull(PlatformKeys.parseAlarm(PlatformKeys.doseNotification(5)))
        assertNull(PlatformKeys.parseAlarm(PlatformKeys.stockNotification(5)))
        assertNull(PlatformKeys.parseAlarm("alarm:dose:x:rev:1"))
        assertNull(PlatformKeys.parseAlarm("alarm:dose:1"))
    }
}
