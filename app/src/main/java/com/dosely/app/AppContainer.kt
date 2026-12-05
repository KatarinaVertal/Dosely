package com.dosely.app

import com.dosely.app.data.DoseRepository
import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemRepository
import com.dosely.app.data.ScheduleReconciler
import com.dosely.app.data.ScheduleSync
import com.dosely.app.data.StockRepository
import com.dosely.app.domain.TimeProvider

/** Application-scoped dependencies, passed down by constructor injection (DESIGN.md section 5). */
class AppContainer(
    val database: DoselyDatabase,
    val timeProvider: TimeProvider,
) {
    /** Occurrence and reminder-plan reconciliation entry point (DESIGN.md section 4.4). */
    val scheduleReconciler: ScheduleReconciler = ScheduleReconciler(database, timeProvider)

    /** Launch / resume reconciliation that reports failures instead of crashing (DESIGN.md section 8). */
    val scheduleSync: ScheduleSync = ScheduleSync(scheduleReconciler)

    /** The single manual count command and Low stock transition events (DESIGN.md section 7). */
    val stockRepository: StockRepository = StockRepository(database, timeProvider)

    val itemRepository: ItemRepository = ItemRepository(database, timeProvider, scheduleReconciler, stockRepository)

    /** Saved dose occurrences for Today and the shared dose commands (DESIGN.md sections 5 and 6). */
    val doseRepository: DoseRepository = DoseRepository(database, timeProvider, stockRepository)
}
