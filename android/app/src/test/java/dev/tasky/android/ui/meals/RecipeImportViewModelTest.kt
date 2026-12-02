package dev.tasky.android.ui.meals

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.ApiException
import dev.tasky.android.api.RecipeApi
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.data.db.stepList
import dev.tasky.android.domain.RecipeImport
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.api.Diet
import dev.tasky.api.ErrorCode
import dev.tasky.api.IngredientDraft
import dev.tasky.api.RecipeDraft
import dev.tasky.api.RecipeStep
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.io.IOException

/** The import flow against an in-memory store and a fake server. */
@OptIn(ExperimentalCoroutinesApi::class)
@RunWith(RobolectricTestRunner::class)
class RecipeImportViewModelTest {
    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository
    private val requested = mutableListOf<String>()

    private val draft = RecipeDraft(
        recipe_found = true,
        source_url = "https://example.com/lasagne",
        name = "Lasagne",
        servings = 4,
        prep_minutes = 20,
        cook_minutes = 40,
        image_url = "https://example.com/l.jpg",
        tags = listOf("oven"),
        course = listOf("Main"),
        cuisine = "Italian",
        diets = listOf(Diet.Vegetarian),
        steps = listOf(RecipeStep("Cook the sauce.", "Sauce"), RecipeStep("Bake.")),
        ingredients = listOf(
            IngredientDraft("1 onion, chopped", 1.0, null, "onion", "chopped", "Sauce"),
            IngredientDraft("500 g passata", 500.0, "g", "passata", null, "Sauce"),
            IngredientDraft("1 more Onion", 1.0, null, "Onion"),
            IngredientDraft("2 Prisen Liebe und 1 Handvoll", null, null, "2 Prisen Liebe und 1 Handvoll"),
        ),
    )

    private fun api(result: () -> RecipeDraft) = RecipeApi { url -> requested += url; result() }

    @Before
    fun setUp() {
        Dispatchers.setMain(UnconfinedTestDispatcher())
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "a" }, Hlc("t")) {}
    }

    @After
    fun tearDown() {
        db.close()
        Dispatchers.resetMain()
    }

    private fun vm(api: RecipeApi?, url: String? = null, autoStart: Boolean = false) =
        RecipeImportViewModel(repo, { api }, url, autoStart)

    private fun RecipeImportViewModel.await(predicate: (RecipeImportState) -> Boolean): RecipeImportState =
        runBlocking { withTimeout(5_000) { state.first(predicate) } }

    @Test
    fun `a shared link is read right away and opens the review`() {
        val vm = vm(api { draft }, "Lasagne https://example.com/lasagne", autoStart = true)
        val s = vm.await { it.review != null }
        assertEquals(listOf("https://example.com/lasagne"), requested)
        assertFalse(s.loading)
        val review = s.review!!
        assertTrue(review.recipeFound)
        assertEquals("Lasagne", review.form.name)
        assertEquals(4, review.lines.size)
        assertEquals(listOf(false, false, false, true), review.lines.map { it.unparsed })
    }

    @Test
    fun `without autoStart nothing is requested until the user asks`() {
        val vm = vm(api { draft }, "https://example.com/lasagne")
        vm.await { true }
        assertTrue(requested.isEmpty())
        vm.parse()
        vm.await { it.review != null }
        assertEquals(1, requested.size)
    }

    @Test
    fun `errors and being offline show a failure and keep the url`() {
        val vm = vm(api { throw ApiException(400, ErrorCode.BlockedAddress, "blocked") }, "http://192.168.1.2/")
        vm.parse()
        assertEquals(RecipeImport.Failure.BlockedAddress, vm.await { it.failure != null }.failure)

        val offline = vm(api { throw IOException("no route") }, "https://example.com/x")
        offline.parse()
        val s = offline.await { it.failure != null }
        assertEquals(RecipeImport.Failure.Offline, s.failure)
        assertEquals("https://example.com/x", s.url)
        assertNull(s.review)
        // Typing clears the message.
        offline.setUrl("https://example.com/y")
        assertNull(offline.await { it.url.endsWith("y") }.failure)
    }

    @Test
    fun `saving creates meal and ingredients in one go, matching existing items`() {
        val existing = runBlocking {
            val other = repo.createMeal("Soup", 2, null, null)
            repo.addIngredient(other, "Onion", null, null, null)
            db.queries().itemsNow().single()
        }
        val vm = vm(api { draft }, "https://example.com/lasagne", autoStart = true)
        val s = vm.await { it.review != null && it.matches.size == 4 }
        assertEquals(RecipeImport.Match.Existing(existing), s.matches[0])
        assertTrue(s.matches[1] is RecipeImport.Match.New)

        // The user fixes the unparsed line and drops another one.
        vm.updateLine(3) { it.copy(amount = "2", unit = "pinch", name = "Salt") }
        vm.removeLine(1)
        vm.updateForm { it.copy(servings = "6") }
        assertTrue(vm.canSave)
        vm.save()
        val mealId = vm.await { it.savedMealId != null }.savedMealId!!

        runBlocking {
            val meal = db.queries().mealsNow().single { it.id == mealId }
            assertEquals("https://example.com/lasagne", meal.url)
            assertEquals(6, meal.defaultServings)
            assertEquals(draft.steps, meal.stepList)
            assertEquals(20, meal.prepMinutes)
            assertEquals("https://example.com/l.jpg", meal.imageUrl)
            val ingredients = db.queries().ingredientsNow(mealId)
            assertEquals(3, ingredients.size)
            // Both onion lines use the existing item; only Salt is new.
            val items = db.queries().itemsNow().associateBy { it.id }
            assertEquals(listOf("Onion", "Onion", "Salt"), ingredients.map { items[it.itemId]!!.name }.sorted())
            assertEquals(2, items.size)
            val onion = ingredients.first { it.note == "chopped" }
            assertEquals("Sauce", onion.section)
            assertEquals(1.0, onion.amount!!, 0.0)
            val salt = ingredients.first { items[it.itemId]!!.name == "Salt" }
            assertEquals("pinch", salt.unit)
        }
    }

    @Test
    fun `an invalid line blocks saving`() {
        val vm = vm(api { draft }, "https://example.com/lasagne", autoStart = true)
        vm.await { it.review != null }
        vm.updateLine(0) { it.copy(amount = "lots") }
        assertFalse(vm.canSave)
        vm.updateLine(0) { it.copy(amount = "") }
        assertTrue(vm.canSave)
    }

    @Test
    fun `a page without recipe keeps name, image and link only`() {
        val bare = draft.copy(recipe_found = false, servings = null, steps = emptyList(), tags = emptyList(), course = emptyList(), diets = emptyList(), cuisine = null, prep_minutes = null, cook_minutes = null)
        val vm = vm(api { bare }, "https://example.com/lasagne", autoStart = true)
        val review = vm.await { it.review != null }.review!!
        assertFalse(review.recipeFound)
        assertTrue(review.lines.isEmpty())
        assertEquals("2", review.form.servings)
        vm.save()
        val id = vm.await { it.savedMealId != null }.savedMealId!!
        runBlocking {
            val meal = db.queries().mealsNow().single { it.id == id }
            assertEquals("Lasagne", meal.name)
            assertEquals("https://example.com/lasagne", meal.url)
            assertTrue(db.queries().ingredientsNow(id).isEmpty())
        }
    }

    @Test
    fun `a meal with the same link asks first, then imports anyway`() {
        val existing = runBlocking { repo.createMeal("My lasagne", 4, null, "http://www.example.com/lasagne/") }
        val vm = vm(api { draft }, "https://example.com/lasagne", autoStart = true)
        val s = vm.await { it.duplicates.isNotEmpty() }
        assertEquals(existing, s.duplicates.single().id)
        assertNull(s.review)
        vm.importAnyway()
        val after = vm.await { it.review != null }
        assertTrue(after.duplicates.isEmpty())
    }

    @Test
    fun `not signed in counts as offline`() {
        val vm = vm(null, "https://example.com/lasagne", autoStart = true)
        assertEquals(RecipeImport.Failure.Offline, vm.await { it.failure != null }.failure)
    }
}
