package com.dosely.app.reminders

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The child check behind the empty group summary removal (DESIGN.md section 8): Android lists a notification that was
 * cancelled a moment ago, so every tag cancelled during the last [RecentNotificationTracker.DEFAULT_TTL_MS] counts as gone.
 */
class RecentNotificationTrackerTest {

    private var time = 1_000L
    private val tracker = RecentNotificationTracker({ time })

    @Test
    fun anActiveChildCountsWhenNothingWasCancelled() {
        assertEquals(setOf("dose:1"), tracker.children(listOf("dose:1", "summary:dose", "stock:7"), "dose:"))
    }

    @Test
    fun aSingleCancelledChildStillListedByAndroidIsIgnored() {
        tracker.cancelled("dose:1")
        assertTrue(tracker.children(listOf("dose:1", "summary:dose"), "dose:").isEmpty())
    }

    @Test
    fun everyChildCancelledInOnePassIsIgnoredNotOnlyTheLastOne() {
        tracker.cancelled("dose:1")
        tracker.cancelled("dose:2")
        tracker.cancelled("dose:3")
        assertTrue(tracker.children(listOf("dose:1", "dose:2", "dose:3", "summary:dose"), "dose:").isEmpty())
    }

    @Test
    fun aChildThatWasNotCancelledKeepsTheGroupAlive() {
        tracker.cancelled("dose:1")
        assertEquals(setOf("dose:2"), tracker.children(listOf("dose:1", "dose:2", "summary:dose"), "dose:"))
    }

    @Test
    fun theGroupsAreCountedApart() {
        tracker.cancelled("dose:1")
        assertEquals(setOf("stock:4"), tracker.children(listOf("dose:1", "stock:4", "summary:dose", "summary:stock"), "stock:"))
    }

    @Test
    fun aChildPostedAMomentAgoCountsEvenIfAndroidDoesNotListItYet() {
        tracker.posted("dose:5")
        assertEquals(setOf("dose:5"), tracker.children(listOf("summary:dose"), "dose:"))
    }

    @Test
    fun aTagPostedAgainAfterItsCancelCountsAgain() {
        tracker.cancelled("dose:1")
        tracker.posted("dose:1")
        assertEquals(setOf("dose:1"), tracker.children(listOf("dose:1", "summary:dose"), "dose:"))
    }

    @Test
    fun aCancelOlderThanTheWindowIsForgotten() {
        tracker.cancelled("dose:1")
        time += RecentNotificationTracker.DEFAULT_TTL_MS + 1
        assertEquals(setOf("dose:1"), tracker.children(listOf("dose:1", "summary:dose"), "dose:"))
    }
}
