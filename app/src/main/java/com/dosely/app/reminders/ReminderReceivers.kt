package com.dosely.app.reminders

import android.app.AlarmManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.dosely.app.AppContainer
import com.dosely.app.DoselyApplication
import com.dosely.app.domain.DoseAction
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.launch

/** Runs [block] off the main thread while keeping the broadcast alive until it finishes. */
private fun BroadcastReceiver.runAsync(context: Context, name: String, block: suspend (AppContainer) -> Unit) {
    val container = (context.applicationContext as DoselyApplication).container
    val pending = goAsync()
    container.backgroundScope.launch {
        try {
            block(container)
        } catch (e: Exception) {
            Log.w(name, "Broadcast handling failed", e)
        } finally {
            pending.finish()
        }
    }
}

/**
 * Reminder alarm delivery and the horizon maintenance alarm (DESIGN.md sections 4.4 and 8). A reminder callback
 * validates the persisted plan and posts at most once; a maintenance callback runs the reconciliation pass, which
 * extends the rolling horizon, arms the new plans and re-arms the next maintenance alarm.
 */
class ReminderAlarmReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.action) {
            ReminderIntents.ACTION_DOSE_REMINDER -> {
                val doseId = intent.getLongExtra(ReminderIntents.EXTRA_DOSE_ID, -1)
                val revision = intent.getLongExtra(ReminderIntents.EXTRA_PLAN_REVISION, -1)
                if (doseId < 0 || revision < 0) return
                runAsync(context, TAG) { it.reminderCoordinator.deliverReminder(doseId, revision) }
            }
            ReminderIntents.ACTION_MAINTENANCE -> runAsync(context, TAG) { it.scheduleSync.run() }
        }
    }

    private companion object {
        const val TAG = "ReminderAlarmReceiver"
    }
}

/** Taken, Skip and Remind later from a dose notification, through the shared dose command (DESIGN.md section 6). */
class NotificationActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ReminderIntents.ACTION_DOSE_RESPONSE) return
        val doseId = intent.getLongExtra(ReminderIntents.EXTRA_DOSE_ID, -1)
        val planRevision = intent.getLongExtra(ReminderIntents.EXTRA_PLAN_REVISION, -1)
        val responseRevision = intent.getLongExtra(ReminderIntents.EXTRA_RESPONSE_REVISION, -1)
        val action = intent.getStringExtra(ReminderIntents.EXTRA_ACTION)
            ?.let { name -> DoseAction.entries.firstOrNull { it.name == name } } ?: return
        if (doseId < 0 || planRevision < 0 || responseRevision < 0) return
        runAsync(context, TAG) { it.notificationActions.handle(doseId, action, responseRevision, planRevision) }
    }

    private companion object {
        const val TAG = "NotificationActionReceiver"
    }
}

/**
 * The device time zone or wall-clock time changed (DESIGN.md sections 4.4 and 8, step 9). Runs the same
 * reconciliation pass as launch and resume: the step 8 zone rules re-resolve future pending occurrences and scheduled
 * plans, then the reminder pass applies the 60-minute grace period, performs recorded cancellations and arms the
 * current plans. Android also fires at once every alarm the moved clock has passed; those callbacks apply the same
 * grace period at delivery.
 */
class SystemTimeReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!handles(intent.action)) return
        runAsync(context, TAG) { reconcile(it) }
    }

    companion object {
        private const val TAG = "SystemTimeReceiver"

        /** `ACTION_TIMEZONE_CHANGED` and `ACTION_TIME_CHANGED` (`android.intent.action.TIME_SET`). */
        fun handles(action: String?): Boolean =
            action == Intent.ACTION_TIMEZONE_CHANGED || action == Intent.ACTION_TIME_CHANGED

        /** What the receiver runs for a handled broadcast; returns false when the Room pass could not be written. */
        suspend fun reconcile(container: AppContainer): Boolean = container.scheduleSync.run()
    }
}

/**
 * The device finished starting (DESIGN.md sections 8 and 11, step 11, AC 2.3.6 and 2.3.7). A restart clears every
 * AlarmManager alarm, so this rebuilds them from Room: plans whose time passed during downtime expire at once without
 * a notification (no grace period), then the shared reconciliation pass ([ScheduleSync.run]) refills Today and
 * Yesterday, arms future scheduled reminders and unexpired snoozes and arms the midnight maintenance alarm.
 *
 * Only `BOOT_COMPLETED` is handled, not `LOCKED_BOOT_COMPLETED`: Room lives in credential-protected storage, which is
 * unavailable before the first unlock, and the receiver is not direct-boot aware, so the system delivers the
 * broadcast once the user has unlocked the device. The receiver is not exported; the system can still deliver it.
 */
class BootReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (!handles(intent.action)) return
        runAsync(context, TAG) { restore(it) }
    }

    companion object {
        private const val TAG = "BootReceiver"

        fun handles(action: String?): Boolean = action == Intent.ACTION_BOOT_COMPLETED

        /**
         * What the receiver runs. The expiry comes first, so a time pass started by the system broadcasts in parallel
         * never leaves a past plan inside its grace period after a restart. Returns false when the Room pass could not
         * be written; the next entry point repeats it. The shared pass observes the stored zone, so a boot in the same
         * zone raises no time zone notice.
         */
        suspend fun restore(container: AppContainer): Boolean {
            try {
                container.reminderCoordinator.expirePlansDueDuringDowntime()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w(TAG, "Expiring the plans due during downtime failed; the grace period ends them", e)
            }
            return container.scheduleSync.run()
        }
    }
}

/** Exact alarm access was granted: re-arm current plans so they use exact alarms (DESIGN.md section 8). */
class ExactAlarmPermissionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != AlarmManager.ACTION_SCHEDULE_EXACT_ALARM_PERMISSION_STATE_CHANGED) return
        runAsync(context, "ExactAlarmPermissionReceiver") { it.reminderCoordinator.sync() }
    }
}
