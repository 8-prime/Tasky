package dev.tasky.android.ui

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.longClick
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.performTextReplacement
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.printToString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.Compatibility
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.CategoryRow
import dev.tasky.android.data.db.MemberRow
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.domain.LineInput
import dev.tasky.android.domain.MealPlanning
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.sync.Uuids
import dev.tasky.android.ui.expenses.ExpensesScreen
import dev.tasky.android.ui.expenses.ExpensesViewModel
import dev.tasky.android.ui.list.ShoppingListScreen
import dev.tasky.android.ui.list.ShoppingListViewModel
import dev.tasky.android.ui.meals.MealEditScreen
import dev.tasky.android.ui.meals.MealEditViewModel
import dev.tasky.android.ui.meals.MealPageScreen
import dev.tasky.android.ui.meals.MealPageViewModel
import dev.tasky.android.ui.meals.MealsScreen
import dev.tasky.android.ui.meals.MealsViewModel
import dev.tasky.android.ui.plan.PlanScreen
import dev.tasky.android.ui.plan.PlanViewModel
import dev.tasky.android.ui.theme.TaskyTheme
import dev.tasky.api.Diet
import dev.tasky.api.ListKind
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import dev.tasky.api.MealSlot
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.time.LocalDate

/** Renders the main screens on Robolectric against an in-memory store and drives them. */
@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class ScreensTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private var edits = 0

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        val store = LocalStore(db) { "me" }
        repo = TaskyRepository(store, Hlc("ui")) { edits++ }
    }

    @After
    fun tearDown() = db.close()

    private fun waitFor(text: String) = try {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(text, substring = true)).fetchSemanticsNodes().isNotEmpty() }
    } catch (e: Throwable) {
        val roots = compose.onAllNodes(isRoot())
        (0 until roots.fetchSemanticsNodes().size).forEach { println(roots[it].printToString()) }
        throw e
    }

    /** Waits for a non-UI condition. Fetching the tree also lets queued Main-dispatcher work run. */
    private fun waitForCondition(timeoutMs: Long = 15_000, check: () -> Boolean) = compose.waitUntil(timeoutMs) {
        compose.onAllNodes(isRoot()).fetchSemanticsNodes()
        check()
    }

    private fun waitForDb(check: suspend () -> Boolean) = waitForCondition { runBlocking { check() } }

    /** The built-in categories the server creates, as the app would receive them. */
    private fun seedCategories() = runBlocking {
        listOf("produce" to "Fruit & vegetables", "dairy" to "Dairy & eggs", "drinks" to "Drinks")
            .forEach { (key, name) -> db.entities().upsert(CategoryRow("c-$key", name, key)) }
    }

    private fun top(text: String) = compose.onNodeWithText(text).fetchSemanticsNode().boundsInRoot.top

    @Test
    fun versionBannerSaysWhoHasToUpdate() {
        var status by mutableStateOf(Compatibility.Ok)
        compose.setContent { TaskyTheme { VersionBanner(status) } }
        compose.onAllNodes(hasText("update", substring = true, ignoreCase = true)).assertCountEquals(0)
        status = Compatibility.AppOutdated
        compose.onNodeWithText("Update Tasky", substring = true).assertExists()
        status = Compatibility.ServerOutdated
        compose.onNodeWithText("server needs an update", substring = true).assertExists()
    }

    @Test
    fun shoppingList() {
        seedCategories()
        runBlocking {
            val list = repo.createList("Groceries")
            repo.createList("Hardware")
            repo.addToList(list, "Tomatoes", 500.0, "g")
            repo.addToList(list, "tomatoes", 2.0, "pcs")
            repo.addToList(list, "Milk", 1.0, "l")
        }
        val vm = ShoppingListViewModel(repo)
        compose.setContent { TaskyTheme { ShoppingListScreen(vm) } }
        waitFor("500 g + 2 pcs")
        compose.onNodeWithText("Groceries").assertExists()
        // Sorted into categories automatically.
        compose.onNodeWithText("Fruit & vegetables").assertExists()
        compose.onNodeWithText("Dairy & eggs").assertExists()
        compose.onNodeWithText("Store: Default order").assertExists()

        // Tap a line to check it off.
        compose.onNodeWithText("Milk").performClick()
        waitFor("Checked (1)")
        val q = db.queries()
        waitForDb { q.activeContributionsNow(q.lists().first().first { it.name == "Groceries" }.id).any { it.purchased } }

        // Clear checked from the section header.
        compose.onNode(hasText("Clear checked") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Milk")).fetchSemanticsNodes().isEmpty() }

        // Add an item through the sheet.
        compose.onNodeWithText("Add item", useUnmergedTree = true).performClick()
        compose.onNode(hasSetTextAction() and hasText("Item")).performTextInput("Eggs")
        compose.onNode(hasSetTextAction() and hasText("Amount")).performTextInput("6")
        compose.onNode(hasSetTextAction() and hasText("Unit")).performTextInput("pcs")
        compose.onNode(hasText("Add") and hasClickAction()).performClick()
        waitFor("Added Eggs")
        waitForDb { q.itemByNormName("eggs") != null }
        assertTrue(edits >= 4)
    }

    @Test
    fun checklistClearsCheckedEntries() {
        val listId = runBlocking {
            val id = repo.createList("Chores", ListKind.Checklist)
            repo.addEntry(id, "Vacuum")
            repo.addEntry(id, "Water plants")
            id
        }
        val vm = ShoppingListViewModel(repo)
        compose.setContent { TaskyTheme { ShoppingListScreen(vm) } }
        waitFor("Water plants")
        compose.onAllNodes(hasText("Clear checked") and hasClickAction()).assertCountEquals(0)

        // Checking an entry moves it under the "Checked" header.
        compose.onNodeWithText("Vacuum").performClick()
        waitFor("Checked (1)")
        assertTrue(top("Checked (1)") < top("Vacuum"))

        // Clear checked from the section header deletes the checked entry only.
        compose.onNode(hasText("Clear checked") and hasClickAction()).performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Vacuum")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Water plants").assertExists()
        compose.onAllNodes(hasText("Checked", substring = true)).assertCountEquals(0)
        waitForDb { db.queries().listEntriesNow(listId).map { it.text } == listOf("Water plants") }
    }

    @Test
    fun categoriesCanBeChangedAndStoresReorderTheList() {
        seedCategories()
        val store = runBlocking {
            val list = repo.createList("Groceries")
            repo.addToList(list, "Äpfel", 1.0, "kg")
            repo.addToList(list, "Hafermilch", 1.0, "l")
            repo.createStore("Corner shop").also { repo.setStoreOrder(it, listOf("c-dairy", "c-produce")) }
        }
        val vm = ShoppingListViewModel(repo)
        compose.setContent { TaskyTheme { ShoppingListScreen(vm) } }
        waitFor("Hafermilch")
        assertTrue(top("Fruit & vegetables") < top("Dairy & eggs"))

        // Long-press the line, open the category picker and move it to Drinks.
        compose.onNodeWithText("Hafermilch").performTouchInput { longClick() }
        waitFor("Category: Dairy & eggs (automatic)")
        compose.onNodeWithText("Category: Dairy & eggs (automatic)").performClick()
        waitFor("Category for Hafermilch")
        compose.onNodeWithText("Drinks").performClick()
        waitForDb { db.queries().itemByNormName("hafermilch")?.categoryId == "c-drinks" }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Drinks")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Dairy & eggs").assertDoesNotExist()

        // Choosing the store puts its categories first.
        runBlocking { repo.setStoreOrder(store, listOf("c-drinks", "c-produce")) }
        compose.onNodeWithText("Store: Default order").performClick()
        compose.onNodeWithText("Corner shop").performClick()
        waitFor("Store: Corner shop")
        compose.waitUntil(5_000) { runCatching { top("Drinks") < top("Fruit & vegetables") }.getOrDefault(false) }
        assertEquals(store, runBlocking { repo.selectedStore().first() })
    }

    /** Balances and settle-up suggestions follow from the entries (dialog text fields aren't driven, see below). */
    @Test
    fun expensesShowBalancesAndSettleUp() {
        runBlocking { seedExpenses(db, repo) }
        val vm = ExpensesViewModel(repo, dev.tasky.android.data.SessionStore(ApplicationProvider.getApplicationContext(), PlainBox))
        compose.setContent { TaskyTheme { ExpensesScreen(vm) } }
        // Anna paid 1200 + 59 and owes 600 + 21.25 → +637.75, minus Ben's 300 repayment → +337.75.
        waitFor("gets back €337.75")
        compose.onNodeWithText("owes €337.75").assertExists()
        compose.onNodeWithText("Ben paid Anna").assertExists()
        compose.onNodeWithText("Ben paid, shared by everyone").assertExists()
        compose.onNodeWithText("Anna paid for Ben").assertExists()
        // Spending excludes the repayment.
        compose.onNodeWithText("Spent €1,301.50").assertExists()

        compose.onNode(hasText("Settle up") and hasClickAction()).performClick()
        waitFor("Ben pays Anna")
        compose.onNodeWithText("Other payment").assertExists()
    }

    /** Itemized expenses are marked in the list with each person's share, and balances follow the lines. */
    @Test
    fun itemizedExpensesShowTheirItemsAndShares() {
        runBlocking {
            db.queries().upsertMembers(
                listOf(MemberRow("anna", "anna", "Anna", "owner", 1), MemberRow("ben", "ben", "Ben", "member", 2)),
            )
            // Wine for Ben, the rest (€30) shared: Anna €15, Ben €35.
            repo.createExpense(
                TaskyRepository.ExpenseInput(
                    "Dinner", 5_000, "EUR", java.time.LocalDate.now().toString(), "anna", listOf("anna", "ben"),
                    lines = listOf(
                        LineInput(null, "Wine", 2_000, listOf("ben")),
                        LineInput(null, "Bread", 400, listOf("anna", "ben")),
                    ),
                ),
            )
        }
        val vm = ExpensesViewModel(repo, dev.tasky.android.data.SessionStore(ApplicationProvider.getApplicationContext(), PlainBox))
        compose.setContent { TaskyTheme { ExpensesScreen(vm) } }
        waitFor("2 items")
        compose.onNodeWithText("Anna paid").assertExists()
        compose.onNodeWithText("Anna €15.00 · Ben €35.00").assertExists()
        compose.onNodeWithText("gets back €35.00").assertExists()
    }

    /**
     * Text fields inside dialogs never let Compose idle under Robolectric (the cursor blink in a
     * dialog window), so the ingredient dialog itself isn't driven here; ingredients are added
     * through the repository and checked on screen.
     */
    @Test
    fun mealEditorCreatesAMealAndShowsIngredients() {
        val vm = MealEditViewModel(repo, null)
        compose.setContent { TaskyTheme { MealEditScreen(vm) {} } }
        compose.onNode(hasSetTextAction() and hasText("Name")).performTextInput("Pancakes")
        compose.onNode(hasText("Create meal") and hasClickAction()).performScrollTo().performClick()
        waitFor("Add ingredient")
        val q = db.queries()
        waitForDb { q.meals().first().singleOrNull()?.name == "Pancakes" }
        val meal = runBlocking { q.meals().first().single() }
        assertEquals(2, meal.defaultServings)
        runBlocking { repo.addIngredient(meal.id, "Flour", 250.0, "g", "sifted") }
        waitFor("250 g")
        compose.onNodeWithText("Flour").assertExists()
        compose.onNodeWithText("sifted").assertExists()

        // Editing the main form saves only the changed field.
        compose.onNode(hasSetTextAction() and hasText("Servings")).performTextReplacement("20")
        compose.onNode(hasText("Save") and hasClickAction()).performScrollTo().performClick()
        waitForDb { q.meals().first().single().defaultServings == 20 }
    }

    @Test
    fun plannerAddsTheWeekToTheList() {
        val monday = MealPlanning.weekStart(LocalDate.now())
        val entryId = runBlocking {
            repo.createList("Groceries")
            val meal = repo.createMeal("Curry", 4, null, null)
            repo.addIngredient(meal, "Rice", 400.0, "g", null)
            repo.addIngredient(meal, "Coconut milk", 2.0, "can", null)
            repo.createPlanEntry(
                TaskyRepository.PlanEntryInput(LocalDate.now().toString(), MealSlot.Dinner, null, meal, null, servings = 2, note = null),
            )
        }
        val sessions = dev.tasky.android.data.SessionStore(ApplicationProvider.getApplicationContext(), PlainBox)
        val vm = PlanViewModel(repo, sessions)
        compose.setContent { TaskyTheme { PlanScreen(vm) } }
        waitFor("Curry")
        compose.onNode(hasContentDescription("Add week to list")).performClick()
        waitFor("Coconut milk")
        compose.onNodeWithText("200 g").assertExists() // 400 g for 4 servings, planned for 2
        // Untick the rice: we have it at home.
        compose.onNodeWithText("Rice").performClick()
        compose.onNode(hasText("Add 1 item") and hasClickAction()).performClick()
        val q = db.queries()
        waitForDb { q.contributionsOfPlanEntry(entryId).size == 1 }
        runBlocking {
            val c = q.contributionsOfPlanEntry(entryId).single()
            val ingredient = q.allIngredients().first().single { it.amount == 2.0 }
            assertEquals(Uuids.contributionId(entryId, ingredient.id), c.id)
            assertEquals(1.0, c.amount)
        }
    }

    /** Seeds a small catalog: (pizza id, curry id). */
    private fun seedRecipes(): Pair<String, String> = runBlocking {
        val pizza = repo.createMeal(
            TaskyRepository.MealInput(
                "Pizza", 2, steps = listOf(RecipeStep("Knead the dough.", "Dough"), RecipeStep("Let it rise.", "Dough"), RecipeStep("Bake.")),
                prepMinutes = 20, cookMinutes = 12, course = listOf("Main"), cuisine = "Italian", diets = listOf(Diet.Vegetarian),
                difficulty = RecipeDifficulty.Medium, tags = listOf("weekend"),
            ),
        )
        repo.addIngredient(pizza, "Flour", 250.0, "g", null, "Dough")
        repo.addIngredient(pizza, "Basil", null, null, "fresh")
        val curry = repo.createMeal(TaskyRepository.MealInput("Chicken curry", 4, prepMinutes = 15, cookMinutes = 30))
        repo.addIngredient(curry, "Rice", 400.0, "g", null)
        repo.addIngredient(curry, "Chicken", 500.0, "g", null)
        pizza to curry
    }

    @Test
    fun catalogSearchesAndFilters() {
        seedRecipes()
        val vm = MealsViewModel(repo)
        var opened: String? = null
        compose.setContent { TaskyTheme { MealsScreen(vm, onOpen = { opened = it }, onNewMeal = {}) } }
        waitFor("Chicken curry")
        compose.onNodeWithText("Pizza").assertExists()
        compose.onNodeWithText("32 min · Medium", substring = true).assertExists()

        // Search matches ingredient names too.
        compose.onNode(hasSetTextAction()).performTextInput("RICE")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Pizza")).fetchSemanticsNodes().isEmpty() }
        compose.onNodeWithText("Chicken curry").assertExists()
        compose.onNode(hasContentDescription("Clear search")).performClick()
        waitFor("Pizza")

        // Filters show as removable chips and the count on the filter button.
        vm.update { it.copy(diets = setOf(Diet.Vegan)) }
        waitFor("No meals match")
        compose.onNode(hasContentDescription("Filters, 1 active")).assertExists()
        vm.update { it.copy(diets = setOf(Diet.Vegetarian)) } // vegetarian pizza
        waitFor("Pizza")
        compose.onAllNodes(hasText("Chicken curry")).assertCountEquals(0)
        compose.onNode(hasText("Clear all") and hasClickAction()).performClick()
        waitFor("Chicken curry")
        assertEquals(0, vm.state.value.filter.activeCount)

        compose.onNodeWithText("Pizza").performClick()
        assertEquals(runBlocking { db.queries().meals().first().single { it.name == "Pizza" }.id }, opened)
    }

    @Test
    fun catalogCardAddsAMealToTheListWithoutAPlanEntry() {
        seedRecipes()
        val list = runBlocking { repo.createList("Groceries") }
        val vm = MealsViewModel(repo)
        compose.setContent { TaskyTheme { MealsScreen(vm, onOpen = {}, onNewMeal = {}) } }
        waitFor("Chicken curry")
        vm.setQuery("curry")
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Pizza")).fetchSemanticsNodes().isEmpty() }
        compose.onNode(hasContentDescription("Add to list") and hasClickAction()).performClick()
        waitFor("Add 2 items")
        compose.onNode(hasText("Add 2 items") and hasClickAction()).performClick()
        val q = db.queries()
        waitForDb { q.activeContributions(list).first().size == 2 }
        runBlocking {
            // At the meal's default servings, and not tied to any plan entry.
            val added = q.activeContributions(list).first()
            assertEquals(setOf(400.0, 500.0), added.map { it.amount }.toSet())
            assertEquals(listOf(null, null), added.map { it.planEntryId })
        }
    }

    @Test
    fun mealPageScalesAndGroups() {
        val (pizza, _) = seedRecipes()
        val vm = MealPageViewModel(repo, pizza, null)
        compose.setContent { TaskyTheme { MealPageScreen(vm, onBack = {}, onEdit = {}) } }
        waitFor("250 g")
        compose.onNodeWithText("Prep 20 min · Cook 12 min · Total 32 min").assertExists()
        compose.onAllNodes(hasText("Dough")).assertCountEquals(2) // ingredient and step section
        compose.onNodeWithText("Knead the dough.").assertExists()
        compose.onNodeWithText("3.").assertExists()
        // No cooking mode yet: the button stays hidden.
        compose.onAllNodes(hasText("Cook") and hasClickAction()).assertCountEquals(0)

        compose.onNode(hasContentDescription("More servings")).performClick()
        waitFor("375 g")
        compose.onNodeWithText("The recipe is for 2 servings.").assertExists()
    }

    @Test
    fun mealPageFromThePlannerStartsAtPlannedServingsAndAddsWithTheEntrysIds() {
        val (_, curry) = seedRecipes()
        val entry = runBlocking {
            repo.createList("Groceries")
            repo.createPlanEntry(TaskyRepository.PlanEntryInput(LocalDate.now().toString(), MealSlot.Dinner, null, curry, null, 2, null))
        }
        val vm = MealPageViewModel(repo, curry, entry)
        compose.setContent { TaskyTheme { MealPageScreen(vm, onBack = {}, onEdit = {}) } }
        waitFor("200 g") // 400 g for 4, planned for 2
        compose.onNode(hasContentDescription("More servings")).performClick()
        waitFor("300 g")
        compose.onNode(hasText("Add to list") and hasClickAction()).performClick()
        waitFor("Add 2 items")
        compose.onNode(hasText("Add 2 items") and hasClickAction()).performClick()
        val q = db.queries()
        waitForDb { q.contributionsOfPlanEntry(entry).size == 2 }
        runBlocking {
            val rice = q.allIngredients().first().single { it.amount == 400.0 }
            val c = q.contributionsOfPlanEntry(entry).single { it.amount == 300.0 }
            assertEquals(Uuids.contributionId(entry, rice.id), c.id)
        }
    }

    @Test
    fun plannerOpensTheMealPage() {
        val (_, curry) = seedRecipes()
        val entry = runBlocking {
            repo.createPlanEntry(TaskyRepository.PlanEntryInput(LocalDate.now().toString(), MealSlot.Dinner, null, curry, null, 2, null))
        }
        val sessions = dev.tasky.android.data.SessionStore(ApplicationProvider.getApplicationContext(), PlainBox)
        var opened: Pair<String, String>? = null
        val vm = PlanViewModel(repo, sessions)
        compose.setContent { TaskyTheme { PlanScreen(vm) { m, e -> opened = m to e } } }
        waitFor("Chicken curry")
        compose.onNodeWithText("Chicken curry").performClick()
        assertEquals(curry to entry, opened)
        // Long press still offers the entry's actions.
        compose.onNodeWithText("Chicken curry").performTouchInput { longClick() }
        waitFor("Show recipe")
    }

    /** Opt-in (needs TASKY_TEST_SERVER/TASKY_TEST_SETUP_TOKEN): onboarding screens against a real server. */
    @Test
    fun onboardingCreatesAHousehold() {
        val server = System.getProperty("tasky.server").orEmpty()
        val token = System.getProperty("tasky.setupToken").orEmpty()
        org.junit.Assume.assumeTrue(server.isNotEmpty() && token.isNotEmpty())
        val context = ApplicationProvider.getApplicationContext<android.content.Context>()
        val sessions = dev.tasky.android.data.SessionStore(context, PlainBox)
        sessions.clear()
        val http = okhttp3.OkHttpClient()
        var signedIn = false
        val account = dev.tasky.android.data.AccountRepository(
            http, sessions, db,
            sessionApi = { sessions.current?.let { dev.tasky.android.api.ApiClient(http, it.serverUrl, it.token) } },
            onSignedIn = { signedIn = true },
        )
        val vm = dev.tasky.android.ui.onboarding.OnboardingViewModel(account, null, dev.tasky.android.BuildConfig.DEFAULT_SERVER_URL)
        compose.setContent { TaskyTheme { dev.tasky.android.ui.onboarding.OnboardingScreen(vm) } }

        // The build's default server is prefilled; switch to the test server.
        compose.onNodeWithText(dev.tasky.android.BuildConfig.DEFAULT_SERVER_URL).assertExists()
        compose.onNode(hasText("Change server") and hasClickAction()).performClick()
        compose.onNode(hasSetTextAction() and hasText("Server address")).performTextReplacement(server + "/")
        compose.onNode(hasText("Continue") and hasClickAction()).performClick()
        waitFor("Create a household")
        compose.onNodeWithText("Connected to", substring = true).assertExists()
        compose.onNode(hasText("Create a household") and hasClickAction()).performClick()

        val user = "ui_" + java.util.UUID.randomUUID().toString().take(8)
        compose.onNode(hasSetTextAction() and hasText("Household creation token")).performTextInput(token)
        compose.onNode(hasSetTextAction() and hasText("Household name")).performTextInput("UI test home")
        compose.onNode(hasSetTextAction() and hasText("Your name")).performTextInput("Uma")
        compose.onNode(hasSetTextAction() and hasText("Username")).performTextInput("x") // too short
        compose.onNode(hasSetTextAction() and hasText("Password")).performTextInput("short")
        compose.onNode(hasText("Create a household") and hasClickAction()).performScrollTo().performClick()
        waitFor("3–32 characters")
        compose.onNodeWithText("At least 8 characters.").assertExists()

        compose.onNode(hasSetTextAction() and hasText("Username")).performTextReplacement(user)
        compose.onNode(hasSetTextAction() and hasText("Password")).performTextReplacement("long enough password")
        compose.onNode(hasText("Create a household") and hasClickAction()).performScrollTo().performClick()
        waitForCondition { sessions.current != null && signedIn }
        val s = sessions.current!!
        assertEquals(user, s.username)
        assertEquals("UI test home", s.householdName)
        assertEquals(server, s.serverUrl)
        // Household details were fetched into the local cache.
        assertEquals(listOf("Uma"), runBlocking { db.queries().members().first().map { it.displayName } })
        sessions.clear()
    }
}

/** No Android Keystore under Robolectric. */
object PlainBox : dev.tasky.android.data.SecretBox {
    override fun seal(plain: String) = plain
    override fun open(sealed: String) = sealed
}
