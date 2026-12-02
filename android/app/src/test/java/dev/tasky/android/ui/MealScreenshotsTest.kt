package dev.tasky.android.ui

import android.graphics.Bitmap
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.isEnabled
import androidx.compose.ui.test.isRoot
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.foundation.layout.padding
import androidx.compose.ui.unit.dp
import androidx.compose.ui.test.printToString
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.domain.CookedFilter
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import androidx.compose.ui.test.performClick
import dev.tasky.android.cooking.CookingTimers
import dev.tasky.android.ui.cooking.CookingScreen
import dev.tasky.android.ui.cooking.CookingViewModel
import dev.tasky.android.ui.meals.MealEditScreen
import kotlinx.coroutines.flow.first
import dev.tasky.android.ui.meals.MealEditViewModel
import dev.tasky.android.ui.meals.MealPageScreen
import dev.tasky.android.ui.meals.MealPageViewModel
import dev.tasky.android.ui.meals.MealsScreen
import dev.tasky.android.ui.meals.MealsViewModel
import dev.tasky.android.ui.theme.TaskyTheme
import dev.tasky.api.Diet
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/**
 * Renders the meal screens to `build/screenshots/meals/` (or -Dtasky.screenshots=<dir>) for
 * eyeballing and docs/screenshots. There's no network here, so photos show their placeholder tiles.
 */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class MealScreenshotsTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private lateinit var lasagne: String
    private val outDir = File(System.getProperty("tasky.screenshots") ?: "build/screenshots/meals")

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "me" }, Hlc("ui")) {}
        runBlocking {
            lasagne = repo.createMeal(
                TaskyRepository.MealInput(
                    "Lasagne", 4, notes = "Rest 10 minutes before cutting.", url = "https://www.example.com/lasagne",
                    steps = listOf(
                        RecipeStep("Brown the minced beef with onion.", "Ragù"),
                        RecipeStep("Add the tomatoes and simmer for 90 minutes.", "Ragù"),
                        RecipeStep("Melt the butter, stir in the flour, then whisk in the milk.", "Béchamel"),
                        RecipeStep("Layer pasta, ragù and béchamel; finish with parmesan.", "Assembly"),
                        RecipeStep("Bake at 180 °C for 30 minutes.", "Assembly"),
                    ),
                    prepMinutes = 40, cookMinutes = 120, course = listOf("Main"), cuisine = "Italian",
                    difficulty = RecipeDifficulty.Medium, tags = listOf("weekend", "freezes well"),
                ),
            )
            for ((item, amount, unit, section) in listOf(
                Quad("Minced beef", 500.0, "g", "Ragù"), Quad("Onion", 1.0, "pcs", "Ragù"), Quad("Chopped tomatoes", 800.0, "g", "Ragù"),
                Quad("Butter", 50.0, "g", "Béchamel"), Quad("Milk", 750.0, "ml", "Béchamel"), Quad("Lasagne sheets", 250.0, "g", "Assembly"),
                Quad("Salt", null, null, null),
            )) repo.addIngredient(lasagne, item, amount, unit, null, section)
            for ((name, prep, cook, diets) in listOf(
                Quad("Pasta al pomodoro", 5, 15, listOf(Diet.Vegan)),
                Quad("Mushroom risotto", 10, 35, listOf(Diet.Vegetarian, Diet.GlutenFree)),
                Quad("Salmon bowl", 15, null, listOf(Diet.Pescatarian)),
                Quad("Crème brûlée", 20, 40, listOf(Diet.Vegetarian)),
                Quad("Chicken curry", 15, 30, listOf(Diet.GlutenFree)),
            )) {
                val id = repo.createMeal(
                    TaskyRepository.MealInput(name, 2, prepMinutes = prep, cookMinutes = cook, diets = diets, difficulty = RecipeDifficulty.Easy, course = listOf("Main")),
                )
                repo.addIngredient(id, if (name.startsWith("Salmon")) "Rice" else "Garlic", 1.0, "pcs", null)
            }
        }
    }

    private data class Quad<A, B, C, D>(val a: A, val b: B, val c: C, val d: D)

    @After
    fun tearDown() = db.close()

    private fun shoot(name: String, waitText: String) {
        compose.waitUntil(15_000) { compose.onAllNodes(hasText(waitText, substring = true)).fetchSemanticsNodes().isNotEmpty() }
        compose.waitForIdle()
        outDir.mkdirs()
        // A bottom sheet is its own window: capture the root that shows [waitText].
        val roots = compose.onAllNodes(isRoot())
        val root = (0 until roots.fetchSemanticsNodes().size).map { roots[it] }
            .last { it.printToString(maxDepth = Int.MAX_VALUE).contains(waitText) }
        val bitmap = root.captureToImage().asAndroidBitmap()
        File(outDir, "$name.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun catalog() {
        val vm = MealsViewModel(repo)
        vm.update { it.copy(maxMinutes = 60, cooked = CookedFilter.Never) }
        compose.setContent { TaskyTheme { MealsScreen(vm, onOpen = {}, onNewMeal = {}) } }
        shoot("android-meal-catalog", "Pasta al pomodoro")
    }

    /** The sheet's content in the main window: Robolectric doesn't draw the sheet's own window. */
    @Test
    fun filterSheet() {
        val vm = MealsViewModel(repo)
        vm.update { it.copy(diets = setOf(Diet.Vegetarian), maxMinutes = 45, courses = setOf("Main")) }
        compose.setContent {
            TaskyTheme {
                androidx.compose.material3.Surface(color = androidx.compose.material3.MaterialTheme.colorScheme.surfaceContainerLow) {
                    val s by vm.state.collectAsState()
                    androidx.compose.foundation.layout.Column(androidx.compose.ui.Modifier.padding(top = 24.dp)) {
                        dev.tasky.android.ui.meals.FilterSheet(s, vm, onDone = {})
                    }
                }
            }
        }
        shoot("android-meal-filters", "Doesn’t contain")
    }

    @Test
    fun mealPage() {
        val vm = MealPageViewModel(repo, lasagne, null)
        compose.setContent { TaskyTheme { MealPageScreen(vm, onBack = {}, onEdit = {}) } }
        shoot("android-meal-page", "Minced beef")
    }

    @Test
    fun cookingGather() {
        val vm = CookingViewModel(repo, timers(), lasagne, null, servings = 6)
        vm.toggle(runBlocking { repo.queries.ingredients(lasagne).first() }.minBy { it.id }.id)
        compose.setContent { TaskyTheme { CookingScreen(vm, onClose = {}) } }
        shoot("android-cooking-gather", "Minced beef")
    }

    @Test
    fun cookingStep() {
        val timers = timers()
        // A paused timer: a running one would keep the test clock ticking forever.
        timers.pause(timers.start("Brown beef", 480, null))
        val vm = CookingViewModel(repo, timers, lasagne, null, servings = 6)
        compose.setContent { TaskyTheme { CookingScreen(vm, onClose = {}) } }
        // The button is enabled once the steps have loaded. Wait on the UI, not on vm.state: Robolectric runs the
        // test on the main thread, and only tree queries let the queued Room emission through to the ViewModel.
        compose.waitUntil(15_000) { compose.onAllNodes(hasText("Start cooking") and isEnabled()).fetchSemanticsNodes().isNotEmpty() }
        compose.onNode(hasText("Start cooking")).performClick()
        compose.onNode(hasText("Next")).performClick()
        shoot("android-cooking-step", "Step 2 of 5")
    }

    private fun timers() = CookingTimers(ApplicationProvider.getApplicationContext(), clock = { 0L }, startService = {})

    @Test
    fun editor() {
        val vm = MealEditViewModel(repo, lasagne)
        compose.setContent { TaskyTheme { MealEditScreen(vm) {} } }
        shoot("android-meal-editor", "Prep (min)")
    }
}
