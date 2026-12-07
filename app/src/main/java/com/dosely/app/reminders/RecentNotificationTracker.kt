package com.dosely.app.reminders

/**
 * Android applies `cancel` and `notify` asynchronously, so `activeNotifications` read right afterwards can still show
 * a notification that was just cancelled (or miss one that was just posted). This tracker remembers the tags this
 * process cancelled or posted during the last [ttlMs] milliseconds, so deciding whether a group still has a child
 * does not depend on how far Android has got. Several cancellations in one pass are all remembered, not only the last.
 */
internal class RecentNotificationTracker(
    private val now: () -> Long,
    private val ttlMs: Long = DEFAULT_TTL_MS,
) {
    /** Tag to (still present, time of the call). */
    private val events = HashMap<String, Pair<Boolean, Long>>()

    @Synchronized
    fun posted(tag: String) {
        events[tag] = true to now()
    }

    @Synchronized
    fun cancelled(tag: String) {
        events[tag] = false to now()
    }

    /**
     * The tags that start with [prefix] and count as present: the active ones that were not cancelled during the
     * last [ttlMs], plus the ones posted during that time even if Android does not list them yet.
     */
    @Synchronized
    fun children(activeTags: Collection<String>, prefix: String): Set<String> {
        val cutoff = now() - ttlMs
        events.entries.removeAll { it.value.second < cutoff }
        val result = activeTags.filterTo(HashSet()) { it.startsWith(prefix) }
        for ((tag, event) in events) {
            if (!tag.startsWith(prefix)) continue
            if (event.first) result += tag else result -= tag
        }
        return result
    }

    companion object {
        const val DEFAULT_TTL_MS = 30_000L
    }
}
