package com.dosely.app.reminders

import com.dosely.app.data.LowStockPermissionWait

/**
 * Dosely's own Android notification permission request after a save (DESIGN.md sections 7 and 8).
 *
 * The save that is followed by the request opens a [LowStockPermissionWait] and passes it to the repository, which
 * registers the Low stock event(s) that save creates. Only those events stay pending while the request is
 * unanswered; every other event follows the normal rule (blocked and never replayed when notifications are not
 * allowed). Every wait ends exactly once:
 * - the user answers: granted re-checks and posts each held event at most once, denied blocks it for good;
 * - the save fails, is cancelled, or the screen is left before the request is launched: the held events are blocked
 *   for good, so a later grant in Settings never posts them.
 */
interface NotificationPermissionGate {
    /** The runtime permission has not been granted yet, so a save that can notify should ask for it. */
    fun shouldRequestPermission(): Boolean

    /** Opens a wait for the save that will be followed by the request. */
    fun openWait(): LowStockPermissionWait

    /** The request for [wait] is being launched now; its answer ([requestAnswered]) ends the wait. */
    fun handOff(wait: LowStockPermissionWait)

    /** Ends [wait] without an answer (save failed or cancelled, screen left): its events are blocked for good. */
    fun abandonWait(wait: LowStockPermissionWait)

    /** The user answered the launched request (or it could not be shown and [granted] reflects the current state). */
    suspend fun requestAnswered(granted: Boolean)
}
