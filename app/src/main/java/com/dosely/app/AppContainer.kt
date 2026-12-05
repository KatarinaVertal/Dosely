package com.dosely.app

import com.dosely.app.data.DoselyDatabase
import com.dosely.app.data.ItemRepository
import com.dosely.app.domain.TimeProvider

/** Application-scoped dependencies, passed down by constructor injection (DESIGN.md section 5). */
class AppContainer(
    val database: DoselyDatabase,
    val timeProvider: TimeProvider,
) {
    val itemRepository: ItemRepository = ItemRepository(database, timeProvider)
}
