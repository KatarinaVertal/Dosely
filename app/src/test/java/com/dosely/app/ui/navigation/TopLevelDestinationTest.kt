package com.dosely.app.ui.navigation

import org.junit.Assert.assertEquals
import org.junit.Test

class TopLevelDestinationTest {

    @Test
    fun bottomNavigationShowsTodayMyItemsRefillsInOrder() {
        assertEquals(
            listOf("Today", "My Items", "Refills"),
            TopLevelDestination.entries.map { it.label },
        )
    }

    @Test
    fun appStartsOnToday() {
        assertEquals(TopLevelDestination.TODAY, TopLevelDestination.START)
    }

    @Test
    fun routesAndTestTagsAreUnique() {
        val destinations = TopLevelDestination.entries
        assertEquals(destinations.size, destinations.map { it.route }.toSet().size)
        assertEquals(destinations.size, destinations.map { it.tabTestTag }.toSet().size)
        assertEquals(destinations.size, destinations.map { it.screenTestTag }.toSet().size)
    }
}
