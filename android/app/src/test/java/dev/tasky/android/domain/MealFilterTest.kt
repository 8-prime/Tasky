package dev.tasky.android.domain

import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.api.Diet
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.time.LocalDate

/** Details beyond the shared fixture (docs/fixtures/meal-filter.json, see MealFilterFixtureTest). */
class MealFilterTest {
    private val today = LocalDate.of(2026, 12, 1)

    @Test
    fun foldsAccentsCaseAndSpaces() {
        assertEquals("creme brulee", fold("  Crème\tBRÛLÉE "))
        assertEquals("aou", fold("ÄÖÜ")) // umlauts lose their dots; ß is left as it is
        assertEquals("straße", fold("Straße"))
        assertEquals("cafe", fold("café")) // combining accent
        assertEquals("", fold("   "))
    }

    @Test
    fun uuidV7Time() {
        assertEquals(0x0190a1b2c3d4L, uuidV7Millis("0190a1b2-c3d4-7abc-8def-0123456789ab"))
        assertNull(uuidV7Millis("6f1c2a9e-3b4d-4e5f-8a6b-7c8d9e0f1a2b"))
        assertNull(uuidV7Millis("not-a-uuid"))
    }

    @Test
    fun totalTime() {
        fun facts(prep: Int?, cook: Int?) = MealCatalog.facts(
            listOf(MealRow("m", "M", 2, null, null, prepMinutes = prep, cookMinutes = cook)), emptyList(), emptyMap(), emptyList(), today,
        ).single().totalMinutes
        assertEquals(30, facts(10, 20))
        assertEquals(10, facts(10, null))
        assertEquals(20, facts(null, 20))
        assertNull(facts(null, null))
    }

    @Test
    fun lastCookedIgnoresFutureAndOtherMeals() {
        val meals = listOf(MealRow("a", "A", 2, null, null), MealRow("b", "B", 2, null, null))
        val entries = listOf(
            PlanEntryRow("1", "2026-11-20", "dinner", null, "a", null, null, null),
            PlanEntryRow("2", "2026-12-01", "lunch", null, "a", null, null, null),
            PlanEntryRow("3", "2026-12-02", "dinner", null, "a", null, null, null),
            PlanEntryRow("4", "2026-12-05", "dinner", null, "b", null, null, null),
        )
        val f = MealCatalog.facts(meals, emptyList(), emptyMap(), entries, today).associateBy { it.id }
        assertEquals(today, f.getValue("a").lastCooked)
        assertNull(f.getValue("b").lastCooked)
    }

    @Test
    fun dietHierarchy() {
        assertTrue(MealCatalog.suits(listOf(Diet.Vegan), Diet.Vegetarian))
        assertTrue(MealCatalog.suits(listOf(Diet.Vegan), Diet.Pescatarian))
        assertTrue(MealCatalog.suits(listOf(Diet.Vegetarian), Diet.Pescatarian))
        assertFalse(MealCatalog.suits(listOf(Diet.Vegetarian), Diet.Vegan))
        assertFalse(MealCatalog.suits(listOf(Diet.Pescatarian), Diet.Vegetarian))
        assertFalse(MealCatalog.suits(listOf(Diet.Vegan), Diet.GlutenFree))
    }

    @Test
    fun facetsKeepFirstSpellingSortedFolded() {
        val meals = listOf(
            MealRow("1", "A", 2, null, null, course = """["Main","Soup"]""", cuisine = "italian", tags = """["quick"]"""),
            MealRow("2", "B", 2, null, null, course = """["main"," Dessert "]""", cuisine = "Italian", tags = """["Quick","Ëasy"]"""),
        )
        val facets = MealCatalog.facets(MealCatalog.facts(meals, emptyList(), emptyMap(), emptyList(), today))
        assertEquals(listOf("Dessert", "Main", "Soup"), facets.courses)
        assertEquals(listOf("italian"), facets.cuisines)
        assertEquals(listOf("Ëasy", "quick"), facets.tags)
    }

    @Test
    fun activeCountAndClear() {
        val f = MealFilter(
            query = "x", includeItems = setOf("a", "b"), excludeItems = setOf("c"), maxMinutes = 30,
            diets = setOf(Diet.Vegan), cooked = CookedFilter.Never,
        )
        assertEquals(6, f.activeCount)
        assertEquals(MealFilter(query = "x"), f.clearedChips())
    }

    @Test
    fun ingredientNamesComeFromItems() {
        val meals = listOf(MealRow("m", "Soup", 2, null, null))
        val ings = listOf(MealIngredientRow("i", "m", "leek", 1.0, null, null), MealIngredientRow("j", "m", "gone", 1.0, null, null))
        val f = MealCatalog.facts(meals, ings, mapOf("leek" to "Leek"), emptyList(), today)
        assertEquals(listOf("Leek"), f.single().ingredientNames)
        assertEquals(1, MealCatalog.apply(f, MealFilter(query = "lee"), MealSort.Name, today).size)
        assertEquals(setOf("leek", "gone"), f.single().ingredientItemIds)
    }
}
