package dev.tasky.android.ui

import kotlinx.coroutines.flow.MutableStateFlow
import dev.tasky.android.ui.meals.RecipeImportViewModel
import dev.tasky.android.ui.meals.RecipeImportScreen
import dev.tasky.android.ui.meals.NewMeal
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.consumeWindowInsets
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.List
import androidx.compose.material.icons.filled.CalendarMonth
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Payments
import androidx.compose.material.icons.filled.RestaurantMenu
import androidx.compose.material.icons.filled.SystemUpdate
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalResources
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavDestination.Companion.hasRoute
import androidx.navigation.NavDestination.Companion.hierarchy
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import androidx.navigation.toRoute
import dev.tasky.android.AppContainer
import dev.tasky.android.R
import dev.tasky.android.api.Compatibility
import dev.tasky.android.ui.expenses.ExpensesScreen
import dev.tasky.android.ui.expenses.ExpensesViewModel
import dev.tasky.android.ui.household.HouseholdScreen
import dev.tasky.android.ui.household.HouseholdViewModel
import dev.tasky.android.ui.household.ReceiptSettingsViewModel
import dev.tasky.android.ui.list.ShoppingListScreen
import dev.tasky.android.ui.list.ShoppingListViewModel
import dev.tasky.android.ui.meals.MealEditScreen
import dev.tasky.android.ui.meals.MealEditViewModel
import dev.tasky.android.ui.cooking.CookingScreen
import dev.tasky.android.ui.cooking.CookingViewModel
import dev.tasky.android.ui.meals.MealPageScreen
import dev.tasky.android.ui.meals.MealPageViewModel
import dev.tasky.android.ui.meals.MealsScreen
import dev.tasky.android.ui.meals.MealsViewModel
import dev.tasky.android.ui.plan.PlanScreen
import dev.tasky.android.ui.plan.PlanViewModel
import dev.tasky.android.ui.stores.StoreEditScreen
import dev.tasky.android.ui.stores.StoreEditViewModel
import dev.tasky.android.ui.stores.StoresScreen
import dev.tasky.android.ui.stores.StoresViewModel
import dev.tasky.android.ui.theme.TaskyColors
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch
import kotlinx.serialization.Serializable

@Serializable object ListRoute
@Serializable object PlanRoute
@Serializable object MealsRoute
@Serializable object ExpensesRoute
@Serializable object HouseholdRoute
@Serializable data class MealEditRoute(val mealId: String? = null)
/** A meal's page; from the planner with the entry, so it starts at the planned servings. */
@Serializable data class MealRoute(val mealId: String, val planEntryId: String? = null)
/** Import from URL; [url] comes from a shared link, which is read right away ([autoStart]). */
@Serializable data class RecipeImportRoute(val url: String? = null, val autoStart: Boolean = false)
/** Cooking mode for a meal at the servings chosen on its page. */
@Serializable data class CookRoute(val mealId: String, val planEntryId: String? = null, val servings: Int = 0)
@Serializable object StoresRoute
@Serializable data class StoreEditRoute(val storeId: String)

private data class Tab(val route: Any, val label: Int, val icon: ImageVector)

private val tabs = listOf(
    Tab(ListRoute, R.string.nav_list, Icons.AutoMirrored.Filled.List),
    Tab(PlanRoute, R.string.nav_plan, Icons.Filled.CalendarMonth),
    Tab(MealsRoute, R.string.nav_meals, Icons.Filled.RestaurantMenu),
    Tab(ExpensesRoute, R.string.nav_expenses, Icons.Filled.Payments),
    Tab(HouseholdRoute, R.string.nav_household, Icons.Filled.Home),
)

@Composable
fun MainScaffold(container: AppContainer, sharedUrl: MutableStateFlow<String?> = MutableStateFlow(null)) {
    val nav = rememberNavController()
    val snackbar = remember { SnackbarHostState() }
    val resources = LocalResources.current
    val backStack by nav.currentBackStackEntryAsState()
    val destination = backStack?.destination
    val onTab = tabs.any { tab -> destination?.hierarchy?.any { it.hasRoute(tab.route::class) } == true }

    // A timer notification was tapped: back to cooking mode for its meal.
    LaunchedEffect(Unit) {
        container.timers.openRequests.collect { ref ->
            if (ref == null) return@collect
            container.timers.openRequests.value = null
            nav.navigate(CookRoute(ref.mealId, ref.planEntryId, ref.servings)) { launchSingleTop = true }
        }
    }
    // Ops the server refused (e.g. invalid input that slipped through): tell the user.
    LaunchedEffect(Unit) {
        container.syncEngine.rejections.collect { snackbar.showSnackbar(resources.getString(R.string.error_rejected, it.message)) }
    }
    // Deletes offer an undo; a newer one replaces the snackbar (collectLatest cancels it).
    LaunchedEffect(Unit) {
        container.undo.offers.collectLatest { offer ->
            if (snackbar.showUndo(offer.message.resolve(resources), resources.getString(R.string.undo_action))) {
                // Not in this effect: a newer offer must not cancel an undo that has started.
                container.scope.launch { container.undo.undo(offer) }
            }
        }
    }

    // A recipe link shared to the app (cold start or while running): import it.
    val shared by sharedUrl.collectAsState()
    LaunchedEffect(shared) {
        shared?.let {
            sharedUrl.value = null
            nav.navigate(RecipeImportRoute(it, autoStart = true))
        }
    }

    val compatibility by container.versionGate.status.collectAsState()

    TabsScaffold(
        snackbar = snackbar,
        bottomBar = {
            Column {
                VersionBanner(compatibility, if (onTab) Modifier else Modifier.navigationBarsPadding())
                if (onTab) {
                    NavigationBar {
                        tabs.forEach { tab ->
                            NavigationBarItem(
                                selected = destination?.hierarchy?.any { it.hasRoute(tab.route::class) } == true,
                                onClick = {
                                    nav.navigate(tab.route) {
                                        popUpTo(nav.graph.findStartDestination().id) { saveState = true }
                                        launchSingleTop = true
                                        restoreState = true
                                    }
                                },
                                icon = { Icon(tab.icon, null) },
                                label = { Text(stringResource(tab.label)) },
                                colors = TaskyColors.navigationBarItem(),
                            )
                        }
                    }
                }
            }
        },
    ) { contentModifier ->
        NavHost(
            navController = nav,
            startDestination = ListRoute,
            modifier = contentModifier,
        ) {
            composable<ListRoute> {
                ShoppingListScreen(viewModel { ShoppingListViewModel(container.repository, container.undo) }) { nav.navigate(StoresRoute) }
            }
            composable<StoresRoute> {
                StoresScreen(
                    viewModel { StoresViewModel(container.repository, container.undo) },
                    onOpenStore = { id -> nav.navigate(StoreEditRoute(id)) },
                    onClose = { nav.popBackStack() },
                )
            }
            composable<StoreEditRoute> { entry ->
                val route = entry.toRoute<StoreEditRoute>()
                StoreEditScreen(viewModel { StoreEditViewModel(container.repository, route.storeId, container.undo) }) { nav.popBackStack() }
            }
            composable<PlanRoute> {
                PlanScreen(viewModel { PlanViewModel(container.repository, container.sessions, container.undo) }) { mealId, entryId ->
                    nav.navigate(MealRoute(mealId, entryId))
                }
            }
            composable<MealsRoute> {
                MealsScreen(
                    viewModel { MealsViewModel(container.repository, sharing = container.mealSharing) },
                    onOpen = { id -> nav.navigate(MealRoute(id)) },
                    onNewMeal = { kind ->
                        when (kind) {
                            NewMeal.Import -> nav.navigate(RecipeImportRoute())
                            NewMeal.Write -> nav.navigate(MealEditRoute(null))
                        }
                    },
                )
            }
            composable<RecipeImportRoute> { entry ->
                val route = entry.toRoute<RecipeImportRoute>()
                RecipeImportScreen(
                    viewModel { RecipeImportViewModel(container.repository, container::sessionApi, route.url, route.autoStart) },
                    onClose = { nav.popBackStack() },
                    onOpenMeal = { id ->
                        nav.navigate(MealRoute(id)) { popUpTo<RecipeImportRoute> { inclusive = true } }
                    },
                )
            }
            composable<MealRoute> { entry ->
                val route = entry.toRoute<MealRoute>()
                MealPageScreen(
                    viewModel { MealPageViewModel(container.repository, route.mealId, route.planEntryId, container.undo, container.mealSharing) },
                    onBack = { nav.popBackStack() },
                    onEdit = { nav.navigate(MealEditRoute(route.mealId)) },
                    onCook = { servings -> nav.navigate(CookRoute(route.mealId, route.planEntryId, servings)) },
                )
            }
            composable<CookRoute> { entry ->
                val route = entry.toRoute<CookRoute>()
                CookingScreen(
                    viewModel { CookingViewModel(container.repository, container.timers, route.mealId, route.planEntryId, route.servings) },
                    onClose = { nav.popBackStack() },
                )
            }
            composable<MealEditRoute> { entry ->
                val route = entry.toRoute<MealEditRoute>()
                MealEditScreen(viewModel { MealEditViewModel(container.repository, route.mealId, container.undo) }) { nav.popBackStack() }
            }
            composable<ExpensesRoute> {
                ExpensesScreen(viewModel { ExpensesViewModel(container.repository, container.sessions, container.undo, container.receiptScanning) })
            }
            composable<HouseholdRoute> {
                HouseholdScreen(
                    viewModel { HouseholdViewModel(container) },
                    viewModel {
                        ReceiptSettingsViewModel(container::sessionApi, { container.sessions.current?.householdId }) {
                            container.account.refreshHousehold()
                        }
                    },
                )
            }
        }
    }
}

/**
 * Tells the user when the app and the server can't work together, and who has to update.
 * Sync is paused meanwhile; edits stay queued on the phone.
 */
@Composable
internal fun VersionBanner(compatibility: Compatibility, modifier: Modifier = Modifier) {
    val text = when (compatibility) {
        Compatibility.AppOutdated -> R.string.banner_app_outdated
        Compatibility.ServerOutdated -> R.string.banner_server_outdated
        else -> return
    }
    Surface(color = MaterialTheme.colorScheme.errorContainer, modifier = modifier.fillMaxWidth()) {
        Row(Modifier.padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Icons.Filled.SystemUpdate, null, tint = MaterialTheme.colorScheme.onErrorContainer)
            Text(
                stringResource(text),
                color = MaterialTheme.colorScheme.onErrorContainer,
                style = MaterialTheme.typography.bodyMedium,
                modifier = Modifier.padding(start = 12.dp),
            )
        }
    }
}

/**
 * Outer scaffold holding the bottom navigation. It only reserves the bottom bar's height:
 * the status bar is left to each screen's own top app bar. (Previously it consumed all
 * system-bar insets while padding only the bottom, so inner top bars drew under the status bar.)
 */
@Composable
internal fun TabsScaffold(
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
    bottomBar: @Composable () -> Unit,
    content: @Composable (Modifier) -> Unit,
) {
    // Each screen shows the snackbar in its own Scaffold (TaskySnackbarHost), above its FAB.
    CompositionLocalProvider(LocalSnackbarHostState provides snackbar) {
        Scaffold(
            bottomBar = bottomBar,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
        ) { padding ->
            content(Modifier.padding(padding).consumeWindowInsets(padding))
        }
    }
}
