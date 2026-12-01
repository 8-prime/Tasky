package dev.tasky.android.domain

import dev.tasky.android.api.ApiException
import dev.tasky.android.api.Compatibility
import dev.tasky.android.api.IncompatibleVersionException
import dev.tasky.android.data.TaskyRepository
import dev.tasky.android.data.db.CategoryRow
import dev.tasky.android.data.db.ItemRow
import dev.tasky.api.Diet
import dev.tasky.api.ErrorCode
import dev.tasky.api.IngredientDraft
import dev.tasky.api.RecipeDraft
import dev.tasky.api.RecipeStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.UnknownHostException

class RecipeImportTest {
    @Test
    fun `finds the first link in shared text`() {
        assertEquals("https://example.com/lasagne", RecipeImport.firstUrl("https://example.com/lasagne"))
        assertEquals(
            "https://www.chefkoch.de/rezepte/123/Lasagne.html",
            RecipeImport.firstUrl("Lasagne – Chefkoch https://www.chefkoch.de/rezepte/123/Lasagne.html"),
        )
        assertEquals("http://a.example/x?y=1&z=2", RecipeImport.firstUrl("Look: http://a.example/x?y=1&z=2. Nice!"))
        assertEquals("https://a.example/1", RecipeImport.firstUrl("first https://a.example/1 then https://b.example/2"))
        assertEquals("https://example.com/r", RecipeImport.firstUrl("(see https://example.com/r)"))
        assertEquals("https://en.wikipedia.org/wiki/Ragù_(sauce)", RecipeImport.firstUrl("https://en.wikipedia.org/wiki/Ragù_(sauce)"))
        assertEquals("HTTPS://EXAMPLE.COM/A", RecipeImport.firstUrl("HTTPS://EXAMPLE.COM/A"))
    }

    @Test
    fun `text without a link has no url`() {
        assertNull(RecipeImport.firstUrl("2 eggs\n200 g flour"))
        assertNull(RecipeImport.firstUrl("ftp://example.com/file"))
        assertNull(RecipeImport.firstUrl("https://"))
        assertNull(RecipeImport.firstUrl(null))
        assertNull(RecipeImport.sharedUrl("Milk, bread", null))
        assertEquals("https://example.com/s", RecipeImport.sharedUrl("A recipe", "https://example.com/s"))
    }

    @Test
    fun `same url ignores scheme, www, trailing slash and fragment`() {
        assertTrue(RecipeImport.sameUrl("https://www.Example.com/r/lasagne/", "http://example.com/r/lasagne#comments"))
        assertFalse(RecipeImport.sameUrl("https://example.com/r/lasagne", "https://example.com/r/pizza"))
        assertFalse(RecipeImport.sameUrl("https://example.com/r?id=1", "https://example.com/r?id=2"))
        assertFalse(RecipeImport.sameUrl(null, "https://example.com"))
        assertFalse(RecipeImport.sameUrl("", ""))
    }

    @Test
    fun `server errors map to friendly failures`() {
        fun api(code: ErrorCode?, status: Int = 400) = ApiException(status, code, "x")
        assertEquals(RecipeImport.Failure.InvalidUrl, RecipeImport.failureOf(api(ErrorCode.InvalidUrl)))
        assertEquals(RecipeImport.Failure.BlockedAddress, RecipeImport.failureOf(api(ErrorCode.BlockedAddress)))
        assertEquals(RecipeImport.Failure.FetchFailed, RecipeImport.failureOf(api(ErrorCode.FetchFailed, 502)))
        assertEquals(RecipeImport.Failure.TooLarge, RecipeImport.failureOf(api(ErrorCode.TooLarge, 413)))
        assertEquals(RecipeImport.Failure.NotHtml, RecipeImport.failureOf(api(ErrorCode.NotHtml, 415)))
        assertEquals(RecipeImport.Failure.Unsupported, RecipeImport.failureOf(api(ErrorCode.NotFound, 404)))
        assertEquals(RecipeImport.Failure.Unsupported, RecipeImport.failureOf(api(null, 404)))
        assertEquals(RecipeImport.Failure.Other, RecipeImport.failureOf(api(ErrorCode.Internal, 500)))
        assertEquals(RecipeImport.Failure.Offline, RecipeImport.failureOf(UnknownHostException("tasky.example")))
        assertEquals(RecipeImport.Failure.Offline, RecipeImport.failureOf(IOException("timeout")))
        assertEquals(RecipeImport.Failure.AppOutdated, RecipeImport.failureOf(IncompatibleVersionException(Compatibility.AppOutdated)))
        assertEquals(RecipeImport.Failure.Other, RecipeImport.failureOf(IllegalStateException()))
    }

    @Test
    fun `lines keep the parsed parts and flag what could not be split`() {
        val onion = RecipeImport.lineOf(IngredientDraft("1 onion, finely chopped", 1.0, null, "onion", "finely chopped", "Sauce"))
        assertEquals(RecipeImport.Line("1 onion, finely chopped", "1", "", "onion", "finely chopped", "Sauce", unparsed = false), onion)
        assertEquals("1.5", RecipeImport.lineOf(IngredientDraft("1 1/2 cups milk", 1.5, "cup", "milk")).amount)

        // The whole line as the name, without an amount.
        assertTrue(RecipeImport.lineOf(IngredientDraft("1 Handvoll Basilikum", null, null, "1 Handvoll Basilikum")).unparsed)
        assertTrue(RecipeImport.lineOf(IngredientDraft("A good glug of olive oil for frying", null, null, "A good glug of olive oil for frying")).unparsed)
        assertTrue(RecipeImport.lineOf(IngredientDraft("???", null, null, "  ")).unparsed)
        // Short lines without an amount are normal.
        assertFalse(RecipeImport.lineOf(IngredientDraft("Salt", null, null, "Salt")).unparsed)
        assertFalse(RecipeImport.lineOf(IngredientDraft("salt to taste", null, null, "salt", "to taste")).unparsed)
    }

    @Test
    fun `line validity follows the amount and name`() {
        val line = RecipeImport.Line("x", "1,5", "kg", "Flour", null, null, false)
        assertEquals(1.5, line.amountValue!!, 0.0)
        assertTrue(line.valid)
        assertTrue(line.copy(amount = "").valid)
        assertFalse(line.copy(amount = "a lot").valid)
        assertFalse(line.copy(name = " ").valid)
    }

    @Test
    fun `names match existing items like adding by hand, new ones get an automatic category`() {
        val onions = ItemRow("i1", "Onions", "onions", null)
        val byNorm = mapOf(onions.normName to onions)
        val key = Categorizer.keyFor("garlic")!!
        val produce = CategoryRow("c1", "Fruit & vegetables", key)
        val categories = CategoryIndex(listOf(produce))

        assertEquals(RecipeImport.Match.Existing(onions), RecipeImport.match("  ONIONS ", byNorm, categories))
        assertEquals(RecipeImport.Match.New(produce), RecipeImport.match("Garlic", byNorm, categories))
        assertEquals(RecipeImport.Match.New(null), RecipeImport.match("Unobtainium", byNorm, categories))
        assertNull(RecipeImport.match(" ", byNorm, categories))
    }

    private val draft = RecipeDraft(
        recipe_found = true,
        source_url = "https://example.com/lasagne",
        name = " Lasagne ",
        servings = 6,
        prep_minutes = 30,
        cook_minutes = 45,
        image_url = "https://example.com/l.jpg",
        tags = listOf("pasta", " Pasta", "oven"),
        course = listOf("Main"),
        cuisine = "Italian",
        diets = listOf(Diet.Vegetarian),
        steps = listOf(RecipeStep("Make the sauce.", "Sauce"), RecipeStep("Layer and bake.")),
        ingredients = listOf(
            IngredientDraft("500 g passata", 500.0, "g", "passata", null, "Sauce"),
            IngredientDraft("2 eggs", 2.0, null, "eggs"),
        ),
    )

    @Test
    fun `draft becomes a meal with its link and recipe fields`() {
        val form = RecipeImport.formOf(draft)
        assertEquals("6", form.servings)
        assertEquals(listOf("pasta", "oven"), form.tags)
        assertTrue(form.valid)
        assertEquals(
            TaskyRepository.MealInput(
                name = "Lasagne", defaultServings = 6, url = "https://example.com/lasagne", steps = draft.steps,
                prepMinutes = 30, cookMinutes = 45, imageUrl = "https://example.com/l.jpg", tags = listOf("pasta", "oven"),
                course = listOf("Main"), cuisine = "Italian", diets = listOf(Diet.Vegetarian),
            ),
            RecipeImport.mealInput(form),
        )
    }

    @Test
    fun `missing or odd servings fall back to the default`() {
        assertEquals("2", RecipeImport.formOf(draft.copy(servings = null)).servings)
        assertEquals("2", RecipeImport.formOf(draft.copy(servings = 0)).servings)
        val notFound = RecipeImport.formOf(draft.copy(recipe_found = false, name = ""))
        assertFalse(notFound.valid)
    }

    @Test
    fun `lines become ingredients with sections, nameless ones are dropped`() {
        val lines = draft.ingredients.map(RecipeImport::lineOf) + RecipeImport.Line("—", "", "", " ", null, null, true)
        assertEquals(
            listOf(
                TaskyRepository.IngredientInput("passata", 500.0, "g", null, "Sauce"),
                TaskyRepository.IngredientInput("eggs", 2.0, "", null, null),
            ),
            RecipeImport.ingredientInputs(lines),
        )
    }
}
