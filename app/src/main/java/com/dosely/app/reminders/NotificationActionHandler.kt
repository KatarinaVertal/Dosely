package com.dosely.app.reminders

import com.dosely.app.data.DoseCommandResult
import com.dosely.app.data.DoseRepository
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.domain.DoseAction
import com.dosely.app.domain.DosePlanner
import com.dosely.app.domain.TimeProvider
import java.time.LocalDate

/**
 * Handles an action tapped on a dose notification (DESIGN.md sections 5, 6 and 8) with the same shared dose command
 * as Today. The intent's dose ID, response revision and plan revision are passed to [DoseRepository.perform], so an
 * action from a replaced or cancelled plan, a repeated tap or an action after Undo is rejected as stale. Remind later
 * is rejected once the dose's original date has passed, even if the notification still shows it. Undo is only offered
 * in the app. A rejected action refreshes the notification so it shows only the actions that are valid now.
 */
class NotificationActionHandler(
    database: DoselyDatabase,
    private val timeProvider: TimeProvider,
    private val doses: DoseRepository,
    private val coordinator: ReminderCoordinator,
) {
    private val doseDao = database.doseDao()

    suspend fun handle(doseId: Long, action: DoseAction, responseRevision: Long, planRevision: Long): DoseCommandResult {
        val result = when {
            action == DoseAction.UNDO -> DoseCommandResult.UNAVAILABLE
            action == DoseAction.REMIND_LATER && originalDatePassed(doseId) -> DoseCommandResult.UNAVAILABLE
            // The command's after-commit sync cancels the alarm and dismisses this notification.
            else -> doses.perform(doseId, action, responseRevision, expectedPlanRevision = planRevision)
        }
        if (result != DoseCommandResult.APPLIED) coordinator.refreshDoseNotification(doseId, planRevision)
        return result
    }

    private suspend fun originalDatePassed(doseId: Long): Boolean {
        val dose = doseDao.getDose(doseId) ?: return true
        val today = DosePlanner.today(timeProvider.now(), timeProvider.zone())
        return LocalDate.parse(dose.originalDate).isBefore(today)
    }
}
