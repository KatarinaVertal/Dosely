package com.dosely.app

import com.dosely.app.data.DoseRepository
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.ScheduleReconciler
import com.dosely.app.data.ScheduleSync
import com.dosely.app.data.InMemoryZoneNoticeStore
import com.dosely.app.data.StockRepository
import com.dosely.app.data.ZoneChangeNotice
import com.dosely.app.data.ZoneNoticeStore
import com.dosely.app.domain.TimeProvider
import com.dosely.app.reminders.NoOpReminderPlatform
import com.dosely.app.reminders.NotificationActionHandler
import com.dosely.app.reminders.ReminderCoordinator
import com.dosely.app.reminders.ReminderPlatform
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob

/**
 * Application-scoped dependencies, passed down by constructor injection (DESIGN.md section 5). [reminderPlatform] is
 * the Android adapter in the app; the default attaches no Android side, so tests never arm real alarms.
 */
class AppContainer(
    val database: DoselyDatabase,
    val timeProvider: TimeProvider,
    val reminderPlatform: ReminderPlatform = NoOpReminderPlatform,
    /** Where the last observed zone and the pending-notice flag are kept, outside Room (DESIGN.md section 4.4). */
    zoneNoticeStore: ZoneNoticeStore = InMemoryZoneNoticeStore(),
) {
    /** Work started by broadcast receivers; it outlives any screen. */
    val backgroundScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    /**
     * Android alarms, notifications and Low stock posting from stored state (DESIGN.md sections 7 and 8). Every
     * command below calls it after commit.
     */
    val reminderCoordinator: ReminderCoordinator = ReminderCoordinator(database, timeProvider, reminderPlatform, backgroundScope)

    /** Occurrence and reminder-plan reconciliation entry point (DESIGN.md section 4.4). */
    val scheduleReconciler: ScheduleReconciler = ScheduleReconciler(database, timeProvider)

    /** The one-time time zone change notice shown on Today (DESIGN.md section 4.4, step 10). */
    val zoneChangeNotice: ZoneChangeNotice = ZoneChangeNotice(zoneNoticeStore)

    /** Launch / resume / maintenance reconciliation that reports failures instead of crashing (DESIGN.md section 8). */
    val scheduleSync: ScheduleSync = ScheduleSync(scheduleReconciler, reminderCoordinator, zoneChangeNotice, timeProvider)

    /** The single manual count command and Low stock transition events (DESIGN.md section 7). */
    val stockRepository: StockRepository = StockRepository(database, timeProvider, reminderCoordinator)

    val itemRepository: ItemRepository =
        ItemRepository(database, timeProvider, scheduleReconciler, stockRepository, reminderCoordinator)

    /** Saved dose occurrences for Today and the shared dose commands (DESIGN.md sections 5 and 6). */
    val doseRepository: DoseRepository = DoseRepository(database, timeProvider, stockRepository, reminderCoordinator)

    /** Notification actions through the same dose command (DESIGN.md section 6). */
    val notificationActions: NotificationActionHandler =
        NotificationActionHandler(database, timeProvider, doseRepository, reminderCoordinator)
}
