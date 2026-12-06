package com.dosely.app.data

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/** The two values behind the time zone change notice. They live outside Room (DESIGN.md section 4.4, step 10). */
interface ZoneNoticeStore {
    /** ID of the zone the app saw at its last reconciliation entry point; null before the first one. */
    fun lastZoneId(): String?
    fun noticePending(): Boolean

    /** Writes both values together and durably. */
    fun write(lastZoneId: String, noticePending: Boolean)
}

/** Keeps the values in memory. The default for tests that do not care about the notice. */
class InMemoryZoneNoticeStore(private var zoneId: String? = null, private var pending: Boolean = false) : ZoneNoticeStore {
    @Synchronized override fun lastZoneId(): String? = zoneId
    @Synchronized override fun noticePending(): Boolean = pending

    @Synchronized override fun write(lastZoneId: String, noticePending: Boolean) {
        zoneId = lastZoneId
        pending = noticePending
    }
}

/** SharedPreferences file `dosely_zone_notice`: a small app preference, so Room needs no schema change. */
class SharedPreferencesZoneNoticeStore(context: Context) : ZoneNoticeStore {
    private val prefs = context.applicationContext.getSharedPreferences(FILE, Context.MODE_PRIVATE)

    override fun lastZoneId(): String? = prefs.getString(KEY_ZONE, null)
    override fun noticePending(): Boolean = prefs.getBoolean(KEY_PENDING, false)

    override fun write(lastZoneId: String, noticePending: Boolean) {
        // commit(): the process can end right after a broadcast, and the values are tiny.
        prefs.edit().putString(KEY_ZONE, lastZoneId).putBoolean(KEY_PENDING, noticePending).commit()
    }

    private companion object {
        const val FILE = "dosely_zone_notice"
        const val KEY_ZONE = "last_zone_id"
        const val KEY_PENDING = "notice_pending"
    }
}

/**
 * The time zone change notice (DESIGN.md section 4.4, SPEC AC 2.3.5). Every reconciliation entry point (launch,
 * resume, maintenance, `ACTION_TIMEZONE_CHANGED`, a zone change seen by an open Today) goes through
 * [ScheduleSync.run], which calls [observe]. The first observation only stores the zone. A later, different zone
 * stores the new ID and sets the pending flag, which survives a closed app. Today shows the snackbar when the flag is
 * set and calls [markShown], so the notice appears once per detected change.
 */
class ZoneChangeNotice(private val store: ZoneNoticeStore) {

    private val lock = Any()
    private val _pending = MutableStateFlow(store.noticePending())

    /** True while a detected zone change has not been shown on Today yet. */
    val pending: StateFlow<Boolean> = _pending.asStateFlow()

    /** Records [zoneId] as the current zone. Returns true when it differs from the stored one and the flag was set. */
    fun observe(zoneId: String): Boolean = synchronized(lock) {
        val last = store.lastZoneId()
        when {
            last == null -> {
                // First launch: nothing to compare with.
                store.write(zoneId, store.noticePending())
                false
            }
            last != zoneId -> {
                store.write(zoneId, true)
                _pending.value = true
                true
            }
            else -> false
        }
    }

    /**
     * The snackbar is displayed: clear the flag so it is not repeated. The in-memory flag drops first; the stored one
     * follows (a disk write, so callers on the main thread should dispatch this elsewhere).
     */
    fun markShown() = synchronized(lock) {
        _pending.value = false
        store.lastZoneId()?.let { store.write(it, false) }
    }
}
