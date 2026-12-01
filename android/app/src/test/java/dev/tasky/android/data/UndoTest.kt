package dev.tasky.android.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.data.db.putVisible
import dev.tasky.android.data.db.toData
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.api.Diet
import dev.tasky.api.EntityData
import dev.tasky.api.ListKind
import dev.tasky.api.MealSlot
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Destructive edits are committed at once; [TaskyRepository.undo] writes the old state back. */
@RunWith(RobolectricTestRunner::class)
class UndoTest {
    private lateinit var db: TaskyDatabase
    private lateinit var repo: TaskyRepository

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        repo = TaskyRepository(LocalStore(db) { "a" }, Hlc("t")) {}
    }

    @After
    fun tearDown() = db.close()

    private val q get() = db.queries()
    private val e get() = db.entities()

    private suspend fun outbox(): List<Op> = db.outbox().all().map { TaskyJson.decodeFromString(Op.serializer(), it.op) }

    @Test
    fun deletingAMealIsUndoneWithItsIngredientsAndPlanEntries() = runBlocking {
        val mealId = repo.createMeal("Pasta", 2, null, null)
        repo.addIngredient(mealId, "Tomatoes", 400.0, "g", null)
        repo.addIngredient(mealId, "Spaghetti", 500.0, "g", null)
        val entryId = repo.createPlanEntry(TaskyRepository.PlanEntryInput("2026-12-01", MealSlot.Dinner, null, mealId, null, null, null))
        val meal = e.meal(mealId)!!
        val ingredients = q.ingredientsNow(mealId).sortedBy { it.id }
        val entry = e.planEntry(entryId)!!

        val undo = repo.deleteMeal(meal, q.planEntriesForMeal(mealId))!!
        assertNull(e.meal(mealId))
        assertTrue(q.ingredientsNow(mealId).isEmpty())
        assertEquals("Pasta", e.planEntry(entryId)!!.freeText)
        val deletedAt = outbox().size

        repo.undo(undo)
        assertEquals(meal, e.meal(mealId))
        assertEquals(ingredients, q.ingredientsNow(mealId).sortedBy { it.id })
        assertEquals(entry, e.planEntry(entryId))

        // The meal is created again before anything refers to it, and the plan entry gets its
        // meal back before its free text is cleared (the server validates after every op).
        val undoOps = outbox().drop(deletedAt)
        assertEquals(mealId, undoOps.first().entity_id)
        assertTrue(undoOps.first().action is OpAction.Create)
        val entryOps = undoOps.filter { it.entity_id == entryId }.map { it.action }
        assertEquals(2, entryOps.size)
        assertTrue(entryOps[0].toString(), entryOps[0] is OpAction.SetPlanEntry && "MealId" in entryOps[0].toString())
        // Every undo op is newer than every op it reverts.
        val all = outbox()
        assertTrue(all.zipWithNext().all { (x, y) -> x.hlc < y.hlc })
    }

    @Test
    fun undoingAMealDeleteKeepsTheRecipeFields() = runBlocking {
        val mealId = repo.createMeal("Lasagne", 4, null, null)
        repo.addIngredient(mealId, "Flour", 300.0, "g", null)
        // Recipe fields arrive by sync (or, later, the recipe editor).
        val recipe = e.meal(mealId)!!.toData().copy(
            steps = listOf(RecipeStep("Make the ragù.", "Sauce"), RecipeStep("Layer and bake.", null)),
            prep_minutes = 30, cook_minutes = 45, image_url = "https://example.com/l.jpg",
            tags = listOf("freezer-friendly"), course = listOf("Main"), cuisine = "Italian",
            diets = listOf(Diet.Pescatarian), difficulty = RecipeDifficulty.Medium,
        )
        e.putVisible(mealId, EntityData.Meal(recipe))
        val ingredient = q.ingredientsNow(mealId).single()
        e.putVisible(ingredient.id, EntityData.MealIngredient(ingredient.toData().copy(section = "Dough")))
        val meal = e.meal(mealId)!!
        val ingredients = q.ingredientsNow(mealId)

        val undo = repo.deleteMeal(meal, q.planEntriesForMeal(mealId))!!
        repo.undo(undo)

        assertEquals(meal, e.meal(mealId))
        assertEquals(recipe, e.meal(mealId)!!.toData())
        assertEquals(ingredients, q.ingredientsNow(mealId))
        assertEquals("Dough", q.ingredientsNow(mealId).single().section)
        // The Create op that syncs the undo carries the recipe too.
        val create = outbox().last { it.entity_id == mealId }.action as OpAction.Create
        assertEquals(EntityData.Meal(recipe), create.value)
    }

    @Test
    fun clearCheckedIsUndoneByUnarchiving() = runBlocking {
        val listId = repo.createList("Groceries")
        repo.addToList(listId, "Milk", 1.0, "l")
        repo.addToList(listId, "Milk", 1.0, "l")
        val bread = repo.addToList(listId, "Bread", null, null)
        val eggs = repo.addToList(listId, "Eggs", 6.0, "pcs")
        repo.checkLine(listId, eggs)
        repo.checkLine(listId, bread)
        repo.checkLine(listId, q.itemByNormName("milk")!!.id)

        val undo = repo.clearChecked(listId)!!
        assertEquals("lines, not contributions", 3, undo.count)
        assertTrue(q.activeContributionsNow(listId).isEmpty())

        repo.undo(undo)
        val active = q.activeContributionsNow(listId)
        assertEquals(4, active.size)
        assertTrue(active.all { it.purchased && !it.archived })
    }

    @Test
    fun deletingAListIsUndoneWithItsEntries() = runBlocking {
        val listId = repo.createList("Packing", ListKind.Checklist)
        repo.addEntry(listId, "Socks")
        repo.addEntry(listId, "Charger")
        val entries = q.listEntriesNow(listId)
        entries.first().let { repo.setEntryChecked(it.id, true) }
        val before = q.listEntriesNow(listId)

        val undo = repo.deleteList(listId)!!
        assertNull(e.list(listId))
        assertTrue(q.listEntriesNow(listId).isEmpty())

        repo.undo(undo)
        assertNotNull(e.list(listId))
        assertEquals(before, q.listEntriesNow(listId))
    }

    @Test
    fun clearingCheckedEntriesCountsThem() = runBlocking {
        val listId = repo.createList("Todo", ListKind.Checklist)
        repo.addEntry(listId, "A")
        repo.addEntry(listId, "B")
        q.listEntriesNow(listId).forEach { repo.setEntryChecked(it.id, true) }

        val undo = repo.clearCheckedEntries(listId)!!
        assertEquals(2, undo.count)
        repo.undo(undo)
        assertEquals(2, q.listEntriesNow(listId).count { it.checked })
        assertNull("nothing to clear, nothing to undo", repo.clearCheckedEntries(repo.createList("Empty", ListKind.Checklist)))
    }

    @Test
    fun deletingACategoryIsUndoneWithItsItems() = runBlocking {
        val category = repo.createCategory("Snacks")
        val listId = repo.createList("Groceries")
        val chips = repo.addToList(listId, "Chips", null, null, categoryId = category)

        val undo = repo.deleteCategory(category)!!
        assertNull(e.item(chips)!!.categoryId)

        repo.undo(undo)
        assertNotNull(e.category(category))
        assertEquals(category, e.item(chips)!!.categoryId)
    }

    @Test
    fun deletingTheSelectedStoreSelectsItAgainOnUndo() = runBlocking {
        val store = repo.createStore("Corner shop")
        repo.selectStore(store)

        val undo = repo.deleteStore(store)!!
        assertNull(repo.selectedStore().first())

        repo.undo(undo)
        assertNotNull(e.store(store))
        assertEquals(store, repo.selectedStore().first())
    }

    @Test
    fun deletingAnExpenseIsUndone() = runBlocking {
        val id = repo.createExpense(TaskyRepository.ExpenseInput("Shop", 4_250, "EUR", "2026-12-01", "a", listOf("a", "b")))
        val before = e.expense(id)
        repo.undo(repo.deleteExpense(id)!!)
        assertEquals(before, e.expense(id))
    }
}
