package com.dosely.app

import com.dosely.app.reminders.DoseReminderContent
import com.dosely.app.reminders.LowStockContent
import com.dosely.app.reminders.ReminderPlatform
import java.time.Instant

/**
 * Test double of the Android adapter: keeps the alarms and notifications Android would currently hold, plus a
 * history of every call, so tests can check what was armed, cancelled, posted and dismissed.
 */
class RecordingReminderPlatform : ReminderPlatform {

    /** Application notifications allowed (the AC 2.3.3 notice reads this). */
    @Volatile var enabled = true

    /** Channel-level permissions used before posting. */
    @Volatile var dosePermitted = true
    @Volatile var stockPermitted = true

    /** When true, every cancellation throws, as if the process stopped before the Android call. */
    @Volatile var failCancellations = false

    /** Currently armed reminder alarms: (dose ID, plan revision) to due instant. */
    val armed = LinkedHashMap<Pair<Long, Long>, Instant>()
    val armHistory = ArrayList<Triple<Long, Long, Instant>>()
    val cancelledAlarms = ArrayList<Pair<Long, Long>>()

    /** Currently shown notifications by tag. */
    val shown = LinkedHashMap<String, Any>()
    val dosePosts = ArrayList<DoseReminderContent>()
    val stockPosts = ArrayList<LowStockContent>()
    val cancelledNotifications = ArrayList<String>()

    /** Group summaries Android currently holds ("summary:dose" and "summary:stock"). */
    val summaries = LinkedHashSet<String>()

    /** Number of calls of [removeEmptyGroupSummaries], also those made by a cancellation. */
    var sweeps = 0

    /**
     * When true a cancellation leaves the group summary alone, as when Android has not applied the cancel yet by the
     * time Dosely looks for remaining children; only [removeEmptyGroupSummaries] removes it then.
     */
    @Volatile var leaveSummaryOnCancel = false

    var maintenanceAt: Instant? = null

    override fun notificationsEnabled() = enabled
    override fun canPostDoseReminders() = enabled && dosePermitted
    override fun canPostLowStock() = enabled && stockPermitted
    /** The Android 13+ runtime permission was never granted, so a save asks for it. */
    @Volatile var requestNeeded = false

    /**
     * Called for every notification cancellation before it takes effect, outside this object's lock, so a test can
     * interleave other work exactly between the cancellation pass reading a record and deleting it.
     */
    @Volatile var onCancelNotification: ((String) -> Unit)? = null

    override fun shouldRequestNotificationPermission() = requestNeeded

    @Synchronized
    override fun armReminder(doseId: Long, planRevision: Long, dueAt: Instant) {
        armed[doseId to planRevision] = dueAt
        armHistory += Triple(doseId, planRevision, dueAt)
    }

    @Synchronized
    override fun cancelReminder(doseId: Long, planRevision: Long) {
        check(!failCancellations) { "simulated interruption" }
        armed.remove(doseId to planRevision)
        cancelledAlarms += doseId to planRevision
    }

    @Synchronized
    override fun postDoseReminder(content: DoseReminderContent) {
        shown["dose:${content.doseId}"] = content
        summaries += "summary:dose"
        dosePosts += content
    }

    @Synchronized
    override fun postLowStock(content: LowStockContent) {
        shown["stock:${content.eventId}"] = content
        summaries += "summary:stock"
        stockPosts += content
    }

    override fun cancelNotification(key: String) {
        onCancelNotification?.invoke(key)
        synchronized(this) {
            check(!failCancellations) { "simulated interruption" }
            shown.remove(key)
            cancelledNotifications += key
        }
        if (!leaveSummaryOnCancel) removeEmptyGroupSummaries()
    }

    @Synchronized
    override fun removeEmptyGroupSummaries() {
        sweeps++
        if (shown.keys.none { it.startsWith("dose:") }) summaries.remove("summary:dose")
        if (shown.keys.none { it.startsWith("stock:") }) summaries.remove("summary:stock")
    }

    @Synchronized
    override fun armMaintenance(at: Instant) {
        maintenanceAt = at
    }

    /** Android delivered this one-shot alarm, so it is no longer armed. */
    @Synchronized
    fun fire(doseId: Long, planRevision: Long) {
        armed.remove(doseId to planRevision)
    }

    @Synchronized
    fun armedFor(doseId: Long): Map<Long, Instant> =
        armed.filterKeys { it.first == doseId }.mapKeys { it.key.second }

    @Synchronized
    fun everArmed(doseId: Long, afterIndex: Int = 0): Boolean =
        armHistory.drop(afterIndex).any { it.first == doseId }
}
