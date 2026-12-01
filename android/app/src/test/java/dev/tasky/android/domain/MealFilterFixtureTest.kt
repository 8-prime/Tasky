package dev.tasky.android.domain

import dev.tasky.android.api.TaskyJson
import dev.tasky.android.data.db.MealIngredientRow
import dev.tasky.android.data.db.PlanEntryRow
import dev.tasky.android.data.db.toRow
import dev.tasky.api.Diet
import dev.tasky.api.MealData
import dev.tasky.api.RecipeDifficulty
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.int
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File
import java.time.LocalDate

/**
 * Runs docs/fixtures/meal-filter.json, the cases shared with the web client (see
 * docs/fixtures/README.md). A failure here means the platforms would disagree.
 */
class MealFilterFixtureTest {
    private fun fixtureFile(): File {
        var dir: File? = File(System.getProperty("user.dir")).absoluteFile
        while (dir != null) {
            val f = File(dir, "docs/fixtures/meal-filter.json")
            if (f.isFile) return f
            dir = dir.parentFile
        }
        error("docs/fixtures/meal-filter.json not found above ${System.getProperty("user.dir")}")
    }

    private fun JsonElement?.strings(): List<String> = (this as? JsonArray)?.map { it.jsonPrimitive.content }.orEmpty()
    private fun JsonElement?.textOrNull(): String? = if (this == null || this is JsonNull) null else jsonPrimitive.content

    private fun filterOf(o: JsonObject): MealFilter {
        val history = o["history"]?.takeIf { it !is JsonNull }?.jsonObject
        return MealFilter(
            query = o["query"].textOrNull().orEmpty(),
            includeItems = o["include_items"].strings().toSet(),
            excludeItems = o["exclude_items"].strings().toSet(),
            maxMinutes = o["max_minutes"]?.takeIf { it !is JsonNull }?.jsonPrimitive?.int,
            difficulties = o["difficulties"].strings().map { c -> RecipeDifficulty.entries.single { it.string == c } }.toSet(),
            courses = o["courses"].strings().toSet(),
            cuisines = o["cuisines"].strings().toSet(),
            diets = o["diets"].strings().map { c -> Diet.entries.single { it.string == c } }.toSet(),
            tags = o["tags"].strings().toSet(),
            cooked = when (history?.get("kind").textOrNull()) {
                null -> null
                "never_cooked" -> CookedFilter.Never
                "not_cooked_in_weeks" -> CookedFilter.NotInWeeks(history!!.getValue("weeks").jsonPrimitive.int)
                else -> error("unknown history $history")
            },
        )
    }

    private fun sortOf(code: String) = when (code) {
        "name" -> MealSort.Name
        "recently_added" -> MealSort.RecentlyAdded
        "last_cooked" -> MealSort.LastCooked
        "quickest" -> MealSort.Quickest
        else -> error("unknown sort $code")
    }

    @Test
    fun sharedCasesPass() {
        val root = TaskyJson.parseToJsonElement(fixtureFile().readText()).jsonObject
        val today = LocalDate.parse(root.getValue("today").jsonPrimitive.content)
        val meals = root.getValue("meals").jsonArray.map { m ->
            TaskyJson.decodeFromJsonElement(MealData.serializer(), m).toRow(m.jsonObject.getValue("id").jsonPrimitive.content)
        }
        val itemNames = root.getValue("items").jsonArray.associate { i ->
            i.jsonObject.getValue("id").jsonPrimitive.content to i.jsonObject.getValue("name").jsonPrimitive.content
        }
        val ingredients = root.getValue("ingredients").jsonArray.mapIndexed { n, i ->
            val o = i.jsonObject
            MealIngredientRow("ing$n", o.getValue("meal_id").jsonPrimitive.content, o.getValue("item_id").jsonPrimitive.content, null, null, null)
        }
        val entries = root.getValue("plan_entries").jsonArray.mapIndexed { n, e ->
            val o = e.jsonObject
            PlanEntryRow("pe$n", o.getValue("date").jsonPrimitive.content, "dinner", null, o["meal_id"].textOrNull(), "x", null, null)
        }
        val facts = MealCatalog.facts(meals, ingredients, itemNames, entries, today)
        val cases = root.getValue("cases").jsonArray
        assertTrue(cases.size >= 20)
        val failures = cases.mapNotNull { c ->
            val o = c.jsonObject
            val expected = o.getValue("expected").strings()
            val actual = MealCatalog.apply(facts, filterOf(o.getValue("filter").jsonObject), sortOf(o.getValue("sort").jsonPrimitive.content), today)
                .map { it.id }
            if (actual == expected) null
            else "${o.getValue("description").jsonPrimitive.content}: expected ${names(expected, meals)} got ${names(actual, meals)}"
        }
        assertEquals("", failures.joinToString("\n"))
    }

    private fun names(ids: List<String>, meals: List<dev.tasky.android.data.db.MealRow>) =
        ids.map { id -> meals.first { it.id == id }.name }
}
