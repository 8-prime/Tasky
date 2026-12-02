package dev.tasky.android.ui

import android.view.View
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.junit4.createComposeRule
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.cooking.CookingTimers
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.android.ui.cooking.CookingScreen
import dev.tasky.android.ui.cooking.CookingViewModel
import dev.tasky.android.ui.meals.MealPageScreen
import dev.tasky.android.ui.meals.MealPageViewModel
import dev.tasky.android.ui.theme.TaskyTheme
import dev.tasky.api.RecipeStep
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(qualifiers = "w411dp-h891dp-xxhdpi")
class CookingScreenTest {
    @get:Rule
    val compose = createComposeRule()

    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private lateinit var mealId: String
    private var clock = 1_000L
    private var serviceStarts = 0
    private lateinit var timers: CookingTimers

    private class Host : VolumeKeyHost {
        override var volumeKeys: ((up: Boolean) -> Unit)? = null
    }

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "me" }, Hlc("ui")) {}
        timers = CookingTimers(ApplicationProvider.getApplicationContext(), clock = { clock }, startService = { serviceStarts++ })
        runBlocking {
            mealId = repo.createMeal(
                TaskyRepository.MealInput(
                    "Tomato soup", 2,
                    steps = listOf(
                        RecipeStep("Fry the onions in the olive oil.", "Soup"),
                        RecipeStep("Add the tomatoes and simmer for 10 minutes.", "Soup"),
                    ),
                ),
            )
            repo.addIngredient(mealId, "Onion", 1.0, "pcs", null, "Soup")
            repo.addIngredient(mealId, "Olive oil", 1.0, "tbsp", null, "Soup")
            repo.addIngredient(mealId, "Tomatoes", 400.0, "g", null, "Soup")
        }
    }

    @After
    fun tearDown() = db.close()

    @Test
    fun cookButtonOpensCookingAtTheChosenServings() {
        var opened: Int? = null
        val vm = MealPageViewModel(repo, mealId, null)
        vm.setServings(4)
        compose.setContent { TaskyTheme { MealPageScreen(vm, onBack = {}, onEdit = {}, onCook = { opened = it }) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Cook")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Cook").performClick()
        assertEquals(4, opened)
    }

    @Test
    fun cookButtonIsHiddenWithoutSteps() {
        val plain = runBlocking { repo.createMeal(TaskyRepository.MealInput("Toast", 1)) }
        val vm = MealPageViewModel(repo, plain, null)
        compose.setContent { TaskyTheme { MealPageScreen(vm, onBack = {}, onEdit = {}, onCook = {}) } }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("Toast")).fetchSemanticsNodes().isNotEmpty() }
        assertTrue(compose.onAllNodes(hasText("Cook")).fetchSemanticsNodes().isEmpty())
    }

    @Test
    fun gatherStepsTimersAndVolumeKeys() {
        val host = Host()
        var view: View? = null
        val vm = CookingViewModel(repo, timers, mealId, null, servings = 4)
        compose.setContent {
            TaskyTheme {
                CompositionLocalProvider(LocalVolumeKeyHost provides host) {
                    view = LocalView.current
                    CookingScreen(vm, onClose = {})
                }
            }
        }
        compose.waitUntil(10_000) { compose.onAllNodes(hasText("800 g", substring = true)).fetchSemanticsNodes().isNotEmpty() }
        // Gather: scaled from 2 to 4 servings, ticking is local.
        compose.onNodeWithText("Onion").performClick()
        compose.waitForIdle()
        assertEquals(1, vm.state.value.ticked.size)

        compose.onNodeWithText("Start cooking").performClick()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Step 1 of 2")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Onion · 2 pcs, Olive oil · 2 tbsp").assertExists()
        assertTrue(compose.onAllNodes(hasText("Soup")).fetchSemanticsNodes().isNotEmpty())

        // Volume up goes to the next step.
        compose.runOnIdle { host.volumeKeys!!.invoke(true) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Step 2 of 2")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Tomatoes · 800 g").assertExists()

        // The duration's chip starts a named timer, shown in the bar.
        compose.onNodeWithContentDescription("Start timer Simmer · 10:00").performClick()
        compose.waitForIdle()
        val timer = timers.timers.value.single()
        assertEquals("Simmer", timer.name)
        assertEquals(600_000L, timer.totalMs)
        assertEquals(4, timer.ref?.servings)
        assertEquals(1, serviceStarts)

        // Volume down goes back.
        compose.runOnIdle { host.volumeKeys!!.invoke(false) }
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Step 1 of 2")).fetchSemanticsNodes().isNotEmpty() }
        compose.runOnIdle { assertTrue(view!!.keepScreenOn) }

        // When it finishes, an in-app alert offers to stop it.
        clock += 600_000
        timers.finishDue()
        compose.waitUntil(5_000) { compose.onAllNodes(hasText("Simmer is done")).fetchSemanticsNodes().isNotEmpty() }
        compose.onNodeWithText("Stop").performClick()
        compose.waitForIdle()
        assertTrue(timers.timers.value.isEmpty())
    }

    @Test
    fun volumeKeysAreReleasedWhenCookingModeCloses() {
        val host = Host()
        var show by mutableStateOf(true)
        val vm = CookingViewModel(repo, timers, mealId, null, servings = 2)
        compose.setContent {
            TaskyTheme {
                CompositionLocalProvider(LocalVolumeKeyHost provides host) {
                    if (show) CookingScreen(vm, onClose = {})
                }
            }
        }
        compose.waitForIdle()
        assertTrue(host.volumeKeys != null)
        show = false
        compose.waitForIdle()
        assertFalse(host.volumeKeys != null)
    }
}
