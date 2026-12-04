package com.dosely.app.ui

import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.dosely.app.ui.items.MyItemsScreen
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.refills.RefillsScreen
import com.dosely.app.ui.today.TodayScreen

/** App shell: bottom navigation between Today, My Items and Refills plus the navigation host. */
@Composable
fun DoselyApp(navController: NavHostController = rememberNavController()) {
    val navigateToTab: (TopLevelDestination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        bottomBar = {
            DoselyBottomBar(navController = navController, onSelect = navigateToTab)
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.START.route,
            modifier = Modifier.padding(innerPadding),
        ) {
            composable(TopLevelDestination.TODAY.route) {
                TodayScreen(onGoToMyItems = { navigateToTab(TopLevelDestination.MY_ITEMS) })
            }
            composable(TopLevelDestination.MY_ITEMS.route) {
                MyItemsScreen()
            }
            composable(TopLevelDestination.REFILLS.route) {
                RefillsScreen(onGoToMyItems = { navigateToTab(TopLevelDestination.MY_ITEMS) })
            }
        }
    }
}

@Composable
private fun DoselyBottomBar(
    navController: NavHostController,
    onSelect: (TopLevelDestination) -> Unit,
) {
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentDestination = backStackEntry?.destination
    NavigationBar(containerColor = MaterialTheme.colorScheme.surface) {
        TopLevelDestination.entries.forEach { destination ->
            val selected = currentDestination?.hierarchy?.any { it.route == destination.route } == true
            NavigationBarItem(
                selected = selected,
                onClick = { onSelect(destination) },
                icon = { Icon(painterResource(destination.iconRes), contentDescription = null) },
                label = { Text(destination.label) },
                modifier = Modifier.testTag(destination.tabTestTag),
            )
        }
    }
}
