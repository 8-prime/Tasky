package dev.tasky.android.data

import androidx.room.Room
import androidx.test.core.app.ApplicationProvider
import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.ServerEntityRow
import dev.tasky.android.data.db.TaskyDatabase
import dev.tasky.android.data.db.courseList
import dev.tasky.android.data.db.dietList
import dev.tasky.android.data.db.recipeDifficulty
import dev.tasky.android.data.db.stepList
import dev.tasky.android.data.db.tagList
import dev.tasky.android.data.db.toData
import dev.tasky.android.sync.Hlc
import dev.tasky.android.sync.LocalStore
import dev.tasky.api.Diet
import dev.tasky.api.Entity
import dev.tasky.api.EntityData
import dev.tasky.api.ItemData
import dev.tasky.api.MealData
import dev.tasky.api.MealField
import dev.tasky.api.MealIngredientData
import dev.tasky.api.MealIngredientField
import dev.tasky.api.Op
import dev.tasky.api.OpAction
import dev.tasky.api.RecipeDifficulty
import dev.tasky.api.RecipeStep
import dev.tasky.api.SyncResponse
import kotlinx.coroutines.runBlocking
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner

/** Recipe fields through the repository: create, edit (only changed fields are sent) and sync. */
@RunWith(RobolectricTestRunner::class)
class MealRecipeTest {
    private lateinit var db: TaskyDatabase
    private lateinit var store: LocalStore
    private lateinit var repo: TaskyRepository

    private val recipe = MealData(
        name = "Pizza", default_servings = 4, notes = "Hot oven.", url = null,
        steps = listOf(RecipeStep("Knead, then rest.", "Dough"), RecipeStep("Bake.")),
        prep_minutes = 30, cook_minutes = 12, image_url = "https://example.com/pizza.jpg",
        tags = listOf("weekend, lazy", "kid-friendly"), course = listOf("Main"), cuisine = "Italian",
        diets = listOf(Diet.Vegetarian), difficulty = RecipeDifficulty.Medium,
    )

    @Before
    fun setUp() {
        db = Room.inMemoryDatabaseBuilder(ApplicationProvider.getApplicationContext(), TaskyDatabase::class.java)
            .allowMainThreadQueries().build()
        store = LocalStore(db) { "a" }
        repo = TaskyRepository(store, Hlc("t")) {}
    }

    @After
    fun tearDown() = db.close()

    private fun entity(id: String, data: EntityData, seq: Long) = Entity(id, seq, false, data, null, 0)

    private suspend fun receive(vararg changes: Entity) {
        store.applySyncResponse(
            emptyList(),
            SyncResponse(changes.toList(), emptyList(), emptyList(), changes.size.toLong(), false, false, 0),
        )
    }

    private suspend fun outbox(): List<OpAction> =
        db.outbox().all().map { TaskyJson.decodeFromString(Op.serializer(), it.op).action }

    @Test
    fun recipeFieldsSurviveSyncAndEdits() = runBlocking {
        receive(
            entity("flour", EntityData.Item(ItemData("Flour", default_unit = "g")), 1),
            entity("m", EntityData.Meal(recipe), 2),
            entity("i", EntityData.MealIngredient(MealIngredientData("m", "flour", 500.0, "g", null, "Dough")), 3),
        )
        val row = db.entities().meal("m")!!
        assertEquals(recipe.steps, row.stepList)
        assertEquals(recipe.tags, row.tagList)
        assertEquals(listOf("Main"), row.courseList)
        assertEquals(listOf(Diet.Vegetarian), row.dietList)
        assertEquals(RecipeDifficulty.Medium, row.recipeDifficulty)
        assertEquals(recipe, row.toData())

        // Editing the meal and its ingredient sends only what changed and keeps the rest.
        repo.updateMeal(row, "Pizza margherita", 4, "Hot oven.", null)
        val ingredient = db.entities().mealIngredient("i")!!
        repo.updateIngredient(ingredient, "Flour", 600.0, "g", null)
        assertEquals(
            listOf<OpAction>(
                OpAction.SetMeal(MealField.Name("Pizza margherita")),
                OpAction.SetMealIngredient(MealIngredientField.Amount(600.0)),
            ),
            outbox(),
        )
        assertEquals(recipe.copy(name = "Pizza margherita"), db.entities().meal("m")!!.toData())
        assertEquals("Dough", db.entities().mealIngredient("i")!!.section)

        // Changes from other devices apply field by field.
        val changed = recipe.copy(name = "Pizza margherita", steps = listOf(RecipeStep("Order in.")), difficulty = null)
        receive(entity("m", EntityData.Meal(changed), 4))
        assertEquals(changed, db.entities().meal("m")!!.toData())
    }

    @Test
    fun mealsStoredBeforeRecipesStillLoad() = runBlocking {
        // Server state saved by an app from before API version 3: no recipe fields at all.
        db.entities().upsertServer(ServerEntityRow("m", "meal", """{"type":"meal","value":{"name":"Bread","default_servings":1}}"""))
        db.entities().upsertServer(
            ServerEntityRow("i", "meal_ingredient", """{"type":"meal_ingredient","value":{"meal_id":"m","item_id":"x"}}"""),
        )
        store.recompute(listOf("m", "i"))
        val row = db.entities().meal("m")!!
        assertEquals(emptyList<RecipeStep>(), row.stepList)
        assertEquals("[]", row.tags)
        assertNull(row.recipeDifficulty)
        assertEquals(MealData("Bread", 1, steps = emptyList(), tags = emptyList(), course = emptyList(), diets = emptyList()), row.toData())
        assertNull(db.entities().mealIngredient("i")!!.section)
    }

    private fun input(data: MealData) = TaskyRepository.MealInput(
        data.name, data.default_servings, data.notes, data.url, data.steps.orEmpty(), data.prep_minutes, data.cook_minutes,
        data.image_url, data.tags.orEmpty(), data.course.orEmpty(), data.cuisine, data.diets.orEmpty(), data.difficulty,
    )

    @Test
    fun createsAWholeRecipeInOneOp() = runBlocking {
        val id = repo.createMeal(input(recipe).copy(name = "  Pizza ", steps = recipe.steps!! + RecipeStep("   "), cuisine = " Italian "))
        val created = outbox().single() as OpAction.Create
        assertEquals(EntityData.Meal(recipe), created.value)
        assertEquals(recipe, db.entities().meal(id)!!.toData())
    }

    @Test
    fun updateSendsOnlyChangedRecipeFields() = runBlocking {
        receive(entity("m", EntityData.Meal(recipe), 1))
        val row = db.entities().meal("m")!!

        // Same content (diets in another order, padded text, a blank step): nothing to send.
        repo.updateMeal(
            row,
            input(recipe).copy(
                cuisine = "Italian ", diets = listOf(Diet.Vegetarian), steps = recipe.steps!! + RecipeStep(""),
                notes = " Hot oven. ",
            ),
        )
        assertEquals(emptyList<OpAction>(), outbox())

        val steps = listOf(RecipeStep("Bake.", "Oven"), RecipeStep("Knead, then rest.", "Dough"))
        repo.updateMeal(
            row,
            input(recipe).copy(
                steps = steps, prepMinutes = 45, cookMinutes = null, imageUrl = " ", tags = listOf("kid-friendly"),
                course = listOf("Main", "Baking"), cuisine = null, diets = listOf(Diet.Vegan, Diet.Vegetarian), difficulty = RecipeDifficulty.Hard,
            ),
        )
        assertEquals(
            listOf<OpAction>(
                OpAction.SetMeal(MealField.Steps(steps)),
                OpAction.SetMeal(MealField.PrepMinutes(45)),
                OpAction.SetMeal(MealField.CookMinutes(null)),
                OpAction.SetMeal(MealField.ImageUrl(null)),
                OpAction.SetMeal(MealField.Tags(listOf("kid-friendly"))),
                OpAction.SetMeal(MealField.Course(listOf("Main", "Baking"))),
                OpAction.SetMeal(MealField.Cuisine(null)),
                OpAction.SetMeal(MealField.Diets(listOf(Diet.Vegetarian, Diet.Vegan))),
                OpAction.SetMeal(MealField.Difficulty(RecipeDifficulty.Hard)),
            ),
            outbox(),
        )
        val after = db.entities().meal("m")!!
        assertEquals(steps, after.stepList)
        assertNull(after.imageUrl)
        assertEquals(listOf(Diet.Vegetarian, Diet.Vegan), after.dietList)
        assertEquals("Pizza", after.name)
    }

    @Test
    fun ingredientSections() = runBlocking {
        receive(entity("m", EntityData.Meal(recipe), 1))
        repo.addIngredient("m", "Flour", 500.0, "g", null, " Dough ")
        val ing = db.queries().ingredientsNow("m").single()
        assertEquals("Dough", ing.section)
        val before = outbox().size

        // Not passing a section keeps it; passing one changes only that field.
        repo.updateIngredient(ing, "Flour", 500.0, "g", null)
        assertEquals(before, outbox().size)
        repo.updateIngredient(ing, "Flour", 500.0, "g", null, "Topping")
        repo.updateIngredient(db.queries().ingredientsNow("m").single(), "Flour", 500.0, "g", null, " ")
        assertEquals(
            listOf<OpAction>(
                OpAction.SetMealIngredient(MealIngredientField.Section("Topping")),
                OpAction.SetMealIngredient(MealIngredientField.Section(null)),
            ),
            outbox().drop(before),
        )
        assertNull(db.queries().ingredientsNow("m").single().section)
    }
}
