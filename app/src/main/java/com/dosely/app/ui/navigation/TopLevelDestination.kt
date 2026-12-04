package com.dosely.app.ui.navigation

import androidx.annotation.DrawableRes
import com.dosely.app.R

/** The three bottom-navigation tabs, in display order (WIREFRAMES.md). */
enum class TopLevelDestination(
    val route: String,
    val label: String,
    @param:DrawableRes val iconRes: Int,
) {
    TODAY(route = "today", label = "Today", iconRes = R.drawable.ic_nav_today),
    MY_ITEMS(route = "my_items", label = "My Items", iconRes = R.drawable.ic_nav_items),
    REFILLS(route = "refills", label = "Refills", iconRes = R.drawable.ic_nav_refills),
    ;

    val tabTestTag: String get() = "tab_$route"
    val screenTestTag: String get() = "screen_$route"

    companion object {
        /** The app launches into Today (DESIGN.md section 3.1). */
        val START = TODAY
    }
}
