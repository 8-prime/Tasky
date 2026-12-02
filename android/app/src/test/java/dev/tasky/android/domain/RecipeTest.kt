package dev.tasky.android.domain

import dev.tasky.android.data.db.ItemRow
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.MealRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.sync.Uuids
import dev.tasky.api.RecipeStep
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class RecipeTest {
    @Test
    fun pastedStepsLoseNumberingAndBlankLines() {
        val text = """
            1. Preheat the oven to 200 °C.

            2) Chop the onions.
            Step 3: Fry them.
            step 4 - Add 2 eggs.
            STEP 5. Season.
            - Serve hot.
            • Enjoy.
              10.   Wash up.
            2 eggs go in last.
            1.5 cups of milk is plenty.
        """.trimIndent()
        assertEquals(
            listOf(
                "Preheat the oven to 200 °C.", "Chop the onions.", "Fry them.", "Add 2 eggs.", "Season.", "Serve hot.", "Enjoy.",
                "Wash up.", "2 eggs go in last.", "1.5 cups of milk is plenty.",
            ),
            Recipe.splitPastedSteps(text),
        )
        assertEquals(emptyList<String>(), Recipe.splitPastedSteps(" \n\n\t"))
        assertEquals(listOf("One", "Two"), Recipe.splitPastedSteps("One\r\nTwo\r\n"))
    }

    @Test
    fun stepsGroupByConsecutiveSectionAndNumberThrough() {
        val groups = Recipe.groupSteps(
            listOf(
                RecipeStep("Boil water."),
                RecipeStep("Make the roux.", "Sauce"),
                RecipeStep("Whisk in milk.", "Sauce"),
                RecipeStep("Layer.", "Assembly"),
                RecipeStep("Bake.", " "),
            ),
        )
        assertEquals(listOf(null, "Sauce", "Assembly", null), groups.map { it.title })
        assertEquals(listOf(listOf(1), listOf(2, 3), listOf(4), listOf(5)), groups.map { g -> g.entries.map { it.number } })
    }

    @Test
    fun ingredientsGroupUngroupedFirstThenFirstUse() {
        data class I(val name: String, val section: String?)
        val groups = Recipe.groupBySection(
            listOf(I("flour", "Dough"), I("salt", null), I("tomato", "Topping"), I("yeast", " dough "), I("oil", "")),
        ) { it.section }
        assertEquals(listOf(null, "Dough", "Topping"), groups.map { it.title })
        assertEquals(listOf(listOf("salt", "oil"), listOf("flour", "yeast"), listOf("tomato")), groups.map { g -> g.entries.map { it.name } })
        assertEquals(listOf("Dough", "Topping"), Recipe.sections(listOf("Dough", null, " dough", "Topping ", "")))
    }

    @Test
    fun moveClamps() {
        assertEquals(listOf("b", "a", "c"), Recipe.move(listOf("a", "b", "c"), 0, 1))
        assertEquals(listOf("c", "a", "b"), Recipe.move(listOf("a", "b", "c"), 2, -5))
        assertEquals(listOf("a", "b", "c"), Recipe.move(listOf("a", "b", "c"), 7, 0))
    }

    @Test
    fun minutesAndLists() {
        assertNull(Recipe.parseMinutes(" ").getOrThrow())
        assertEquals(25, Recipe.parseMinutes("25").getOrThrow())
        assertTrue(Recipe.parseMinutes("-1").isFailure)
        assertTrue(Recipe.parseMinutes("abc").isFailure)
        assertTrue(Recipe.parseMinutes("100001").isFailure)
        assertEquals(listOf("Quick", "Kid-friendly"), Recipe.cleanList(listOf(" Quick", "quick", "", "Kid-friendly")))
    }

    /** The meal page scales every amount by servings / the recipe's servings, like adding to the list. */
    @Test
    fun scalingOnThePage() {
        assertEquals(150.0, MealPlanning.scale(100.0, 3, 2)!!, 1e-9)
        assertEquals(1.0 / 3, MealPlanning.scale(1.0, 1, 3)!!, 1e-9)
        assertNull(MealPlanning.scale(null, 4, 2))
        assertEquals(400.0, MealPlanning.scale(100.0, 4, 0)!!, 1e-9) // a broken default counts as 1
        assertEquals("0.33 pcs", Units.formatAmount(MealPlanning.scale(1.0, 1, 3), "pcs"))
    }

    @Test
    fun proposalsFromThePage() {
        val meal = MealRow("m", "Soup", 2, null, null)
        val ings = listOf(MealIngredientRow("i1", "m", "leek", 2.0, null, null), MealIngredientRow("i2", "m", "salt", null, null, "a pinch"))
        val items = mapOf("leek" to ItemRow("leek", "Leek", "leek", "pcs"), "salt" to ItemRow("salt", "Salt", "salt", null))

        // Without a plan entry: new ids every time, no plan entry.
        val free = MealPlanning.proposeMeal(meal, ings, items, 5, null, today = "2026-12-01")
        assertEquals(listOf(5.0, null), free.map { it.amount })
        assertEquals("pcs", free[0].unit)
        assertTrue(free.all { it.planEntryId == null && it.date == "2026-12-01" })
        assertNotEquals(free.map { it.id }, MealPlanning.proposeMeal(meal, ings, items, 5, null).map { it.id })

        // From a plan entry: the entry's deterministic ids, at the servings chosen on the page.
        val entry = PlanEntryRow("e", "2026-12-03", "dinner", null, "m", null, 2, null)
        val planned = MealPlanning.proposeMeal(meal, ings, items, 3, entry)
        assertEquals(Uuids.contributionId("e", "i1"), planned[0].id)
        assertEquals(3.0, planned[0].amount)
        assertEquals("e", planned[0].planEntryId)
        assertEquals("2026-12-03", planned[0].date)
    }
}
