package com.dosely.app.ui

import android.Manifest
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarDuration
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.SnackbarResult
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import kotlinx.coroutines.launch
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavBackStackEntry
import androidx.navigation.NavDestination
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.NavHostController
import androidx.navigation.NavType
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.navArgument
import com.dosely.app.AppContainer
import com.dosely.app.ui.items.ItemDetailsRoute
import com.dosely.app.ui.items.ItemDetailsViewModel
import com.dosely.app.ui.items.ItemFormRoute
import com.dosely.app.ui.items.ItemFormViewModel
import com.dosely.app.ui.items.MyItemsRoute
import com.dosely.app.ui.items.MyItemsViewModel
import com.dosely.app.ui.navigation.FormSection
import com.dosely.app.ui.navigation.ItemRoutes
import com.dosely.app.ui.navigation.TopLevelDestination
import com.dosely.app.ui.refills.RefillsRoute
import com.dosely.app.ui.refills.RefillsViewModel
import com.dosely.app.ui.today.TodayRoute
import com.dosely.app.ui.today.TodayViewModel
import kotlinx.coroutines.flow.Flow

const val SCHEDULE_SYNC_ERROR = "Couldn't update your dose schedule. Your saved items are unchanged."
const val SCHEDULE_SYNC_RETRY = "Retry"
const val SCHEDULE_SYNC_SNACKBAR_TAG = "schedule_sync_snackbar"

/**
 * App shell: bottom navigation between Today, My Items and Refills plus the navigation host.
 * Item Details and the Add / Edit form are child screens without the bottom bar.
 */
@Composable
fun DoselyApp(
    container: AppContainer,
    navController: NavHostController = rememberNavController(),
    /** A dose notification was tapped while the app was open (DESIGN.md section 8). */
    openTodayRequests: Flow<Unit>? = null,
) {
    val navigateToTab: (TopLevelDestination) -> Unit = { destination ->
        navController.navigate(destination.route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }
    // Pops only when the entry is still on top, so a double callback cannot leave the list as well.
    val popIfCurrent: (NavBackStackEntry) -> Unit = { entry ->
        if (navController.currentBackStackEntry?.id == entry.id) navController.popBackStack()
    }

    LaunchedEffect(openTodayRequests) { openTodayRequests?.collect { navigateToTab(TopLevelDestination.TODAY) } }

    // Android 13+ notification runtime permission (DESIGN.md section 8). It is requested after the user saves an item
    // that can notify, never at launch. The answer is passed on so a Low stock event created by that save is posted
    // once on grant or blocked on denial (DESIGN.md section 7); screens re-read the permission state on resume.
    val gate = container.reminderCoordinator
    val notificationPermission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        container.backgroundScope.launch { gate.requestAnswered(granted) }
    }
    val requestNotificationPermission: () -> Unit = {
        val launched = container.reminderPlatform.shouldRequestNotificationPermission() &&
            runCatching { notificationPermission.launch(Manifest.permission.POST_NOTIFICATIONS) }.isSuccess
        // Not shown (already decided, or the launch failed): the current state is the answer, so the wait always ends.
        if (!launched) {
            container.backgroundScope.launch { gate.requestAnswered(container.reminderPlatform.notificationsEnabled()) }
        }
    }

    val backStackEntry by navController.currentBackStackEntryAsState()
    val showBottomBar = backStackEntry?.destination.isTopLevel()

    // A failed launch / resume reconciliation keeps the app open and the saved data unchanged; tell the user
    // briefly and offer Retry (DESIGN.md section 8). A later successful pass dismisses the message.
    val syncFailure by container.scheduleSync.failure.collectAsStateWithLifecycle()
    val snackbarHostState = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()
    LaunchedEffect(syncFailure) {
        if (syncFailure != null) {
            val result = snackbarHostState.showSnackbar(
                message = SCHEDULE_SYNC_ERROR,
                actionLabel = SCHEDULE_SYNC_RETRY,
                duration = SnackbarDuration.Indefinite,
            )
            if (result == SnackbarResult.ActionPerformed) scope.launch { container.scheduleSync.run() }
        }
    }

    Scaffold(
        containerColor = MaterialTheme.colorScheme.background,
        snackbarHost = { SnackbarHost(snackbarHostState, modifier = Modifier.testTag(SCHEDULE_SYNC_SNACKBAR_TAG)) },
        bottomBar = {
            if (showBottomBar) DoselyBottomBar(currentDestination = backStackEntry?.destination, onSelect = navigateToTab)
        },
    ) { innerPadding ->
        NavHost(
            navController = navController,
            startDestination = TopLevelDestination.START.route,
            modifier = Modifier
                .padding(innerPadding)
                .consumeWindowInsets(innerPadding),
        ) {
            composable(TopLevelDestination.TODAY.route) {
                TodayRoute(
                    viewModel = viewModel(factory = TodayViewModel.factory(container)),
                    onGoToMyItems = { navigateToTab(TopLevelDestination.MY_ITEMS) },
                    snackbarHostState = snackbarHostState,
                )
            }
            composable(TopLevelDestination.MY_ITEMS.route) {
                MyItemsRoute(
                    viewModel = viewModel(factory = MyItemsViewModel.factory(container)),
                    onOpenItem = { id -> navController.navigate(ItemRoutes.details(id)) },
                    onAddItem = { navController.navigate(ItemRoutes.ADD) { launchSingleTop = true } },
                )
            }
            composable(TopLevelDestination.REFILLS.route) {
                RefillsRoute(
                    viewModel = viewModel(factory = RefillsViewModel.factory(container)),
                    // Back from Item Details returns to Refills (WIREFRAMES.md navigation flows).
                    onOpenItem = { id -> navController.navigate(ItemRoutes.details(id)) },
                    onGoToMyItems = { navigateToTab(TopLevelDestination.MY_ITEMS) },
                )
            }
            composable(
                route = ItemRoutes.DETAILS,
                arguments = listOf(navArgument(ItemRoutes.ARG_ITEM_ID) { type = NavType.LongType }),
            ) { entry ->
                val itemId = entry.arguments!!.getLong(ItemRoutes.ARG_ITEM_ID)
                ItemDetailsRoute(
                    viewModel = viewModel(factory = ItemDetailsViewModel.factory(container, itemId)),
                    onBack = { popIfCurrent(entry) },
                    onEdit = { section -> navController.navigate(ItemRoutes.edit(itemId, section)) { launchSingleTop = true } },
                    // Returns to the list the item was opened from.
                    onDeleted = { popIfCurrent(entry) },
                )
            }
            composable(ItemRoutes.ADD) { entry ->
                ItemFormRoute(
                    viewModel = viewModel(factory = ItemFormViewModel.factory(container, null, FormSection.BASIC)),
                    onClose = { popIfCurrent(entry) },
                    onSaved = { popIfCurrent(entry) },
                    onRequestNotificationPermission = requestNotificationPermission,
                )
            }
            composable(
                route = ItemRoutes.EDIT,
                arguments = listOf(
                    navArgument(ItemRoutes.ARG_ITEM_ID) { type = NavType.LongType },
                    navArgument(ItemRoutes.ARG_SECTION) {
                        type = NavType.StringType
                        defaultValue = FormSection.BASIC.name
                    },
                ),
            ) { entry ->
                val itemId = entry.arguments!!.getLong(ItemRoutes.ARG_ITEM_ID)
                val section = FormSection.valueOf(entry.arguments?.getString(ItemRoutes.ARG_SECTION) ?: FormSection.BASIC.name)
                ItemFormRoute(
                    viewModel = viewModel(factory = ItemFormViewModel.factory(container, itemId, section)),
                    onClose = { popIfCurrent(entry) },
                    onSaved = { popIfCurrent(entry) },
                    onRequestNotificationPermission = requestNotificationPermission,
                )
            }
        }
    }
}

private fun NavDestination?.isTopLevel(): Boolean =
    this == null || TopLevelDestination.entries.any { destination -> hierarchy.any { it.route == destination.route } }

@Composable
private fun DoselyBottomBar(
    currentDestination: NavDestination?,
    onSelect: (TopLevelDestination) -> Unit,
) {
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
