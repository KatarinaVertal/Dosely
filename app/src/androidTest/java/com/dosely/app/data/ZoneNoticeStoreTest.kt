package com.dosely.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith

/** The SharedPreferences store keeps the zone and the flag outside Room and across instances (step 10). */
@RunWith(AndroidJUnit4::class)
class ZoneNoticeStoreTest {

    private val context: Context = ApplicationProvider.getApplicationContext()

    @Before
    @After
    fun clear() {
        context.getSharedPreferences("dosely_zone_notice", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun freshStoreHasNoZoneAndNoFlag() {
        val store = SharedPreferencesZoneNoticeStore(context)
        assertNull(store.lastZoneId())
        assertFalse(store.noticePending())
    }

    @Test
    fun flagLogicPersistsAcrossNewInstances() {
        ZoneChangeNotice(SharedPreferencesZoneNoticeStore(context)).apply {
            assertFalse(observe("Europe/Budapest")) // first launch
            assertTrue(observe("Asia/Tokyo"))
        }
        val reopened = ZoneChangeNotice(SharedPreferencesZoneNoticeStore(context))
        assertTrue(reopened.pending.value)
        assertFalse(reopened.observe("Asia/Tokyo"))
        reopened.markShown()
        val again = SharedPreferencesZoneNoticeStore(context)
        assertFalse(again.noticePending())
        assertEquals("Asia/Tokyo", again.lastZoneId())
    }
}
