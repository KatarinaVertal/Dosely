package com.dosely.app.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/** Flag logic of the time zone change notice (DESIGN.md section 4.4, step 10). */
class ZoneChangeNoticeTest {

    private val store = InMemoryZoneNoticeStore()
    private val notice = ZoneChangeNotice(store)

    @Test
    fun firstObservationOnlyStoresTheZone() {
        assertFalse(notice.observe("Europe/Budapest"))
        assertFalse(notice.pending.value)
        assertEquals("Europe/Budapest", store.lastZoneId())
        assertFalse(store.noticePending())
    }

    @Test
    fun sameZoneNeverSetsTheFlag() {
        notice.observe("Europe/Budapest")
        assertFalse(notice.observe("Europe/Budapest"))
        assertFalse(notice.observe("Europe/Budapest"))
        assertFalse(notice.pending.value)
    }

    @Test
    fun differentZoneStoresTheNewIdAndSetsTheFlag() {
        notice.observe("Europe/Budapest")
        assertTrue(notice.observe("Asia/Tokyo"))
        assertTrue(notice.pending.value)
        assertTrue(store.noticePending())
        assertEquals("Asia/Tokyo", store.lastZoneId())
    }

    @Test
    fun markShownClearsTheFlagAndItIsNotSetAgainBySameZone() {
        notice.observe("Europe/Budapest")
        notice.observe("Asia/Tokyo")
        notice.markShown()
        assertFalse(notice.pending.value)
        assertFalse(store.noticePending())
        assertFalse(notice.observe("Asia/Tokyo"))
        assertFalse(notice.pending.value)
        assertEquals("Asia/Tokyo", store.lastZoneId())
    }

    @Test
    fun anotherChangeAfterShownSetsTheFlagAgain() {
        notice.observe("Europe/Budapest")
        notice.observe("Asia/Tokyo")
        notice.markShown()
        assertTrue(notice.observe("Europe/Budapest"))
        assertTrue(notice.pending.value)
    }

    @Test
    fun aFlagSetWhileTheAppWasClosedSurvivesARestart() {
        notice.observe("Europe/Budapest")
        notice.observe("Asia/Tokyo")
        val restarted = ZoneChangeNotice(store)
        assertTrue(restarted.pending.value)
        restarted.markShown()
        assertFalse(ZoneChangeNotice(store).pending.value)
    }

    @Test
    fun twoChangesBeforeTodayIsShownGiveOneNotice() {
        notice.observe("Europe/Budapest")
        notice.observe("Asia/Tokyo")
        notice.observe("America/New_York")
        assertTrue(notice.pending.value)
        notice.markShown()
        assertFalse(notice.pending.value)
    }
}
